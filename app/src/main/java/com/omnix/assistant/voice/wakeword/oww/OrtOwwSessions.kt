package com.omnix.assistant.voice.wakeword.oww

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import com.omnix.assistant.voice.wakeword.ModelDigests
import com.omnix.assistant.voice.wakeword.WakeWordConfig
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Пингинг модели провален: sha256 ассета не совпадает с закреплённым в
 * ModelDigests (owner review 2026-09-26, п.7). Движок превращает в
 * громкую WakeWordEngineError.ModelCorrupted.
 */
class ModelDigestMismatch(
    val assetPath: String,
    val expectedSha256: String,
    val actualSha256: String,
) : IOException(
    "wakeword model digest mismatch: $assetPath expected=$expectedSha256 actual=$actualSha256"
)

/**
 * ORT-реализация трёх стадий openWakeWord (§3 ТЗ).
 *
 * Ключевое отличие от сторонних портов: сессии создаются ОДИН раз в [open]
 * и переиспользуются на каждый 80-мс чанк. Создание OrtSession на каждый чанк
 * (как в Re-MENTIA) — production-киллер для CPU и батареи.
 *
 * Каждая сессия считает в одном потоке. Без этого ONNX Runtime заводит на сессию пул по числу
 * ядер, и потоки ждут следующий кадр в холостом цикле: на Alcatel 3L «Омни» занимала почти
 * 4 ядра всё время, пока слушала (замер 23.12), а VPN и запросы к серверу не успевали.
 *
 * Сеть эмбеддингов потоковая (scripts/wake_stream_model.py): отдаёт вместе с эмбеддингом своё
 * состояние и получает его обратно со следующими строками, поэтому считает только новое.
 *
 * Не потокобезопасен: вызывается только из однопоточного цикла
 * NeuralWakeWordEngine.
 */
class OrtOwwSessions(
    private val assets: AssetManager,
    private val config: WakeWordConfig,
) : MelComputer, EmbeddingComputer, WakeClassifier, Closeable {

    private companion object {
        const val ALLOW_SPINNING = "session.intra_op.allow_spinning"
        /** Входы и выходы embedding_stream.onnx. */
        const val EMB_ROWS = "mel"
        const val EMB_STATE = "state"
        const val EMB_NEXT_STATE = "next_state"
        const val EMB_STATE_SIZE = 9472L
    }

    /**
     * Вход сети в прямой памяти: ORT читает её без копии, а тензор и буфер служат, пока та же
     * форма, — иначе каждые 80 мс это новая память вне кучи.
     */
    private class InputTensor(env: OrtEnvironment, vararg shape: Long) : Closeable {
        private val buffer: FloatBuffer = ByteBuffer
            .allocateDirect(shape.fold(Float.SIZE_BYTES) { bytes, side -> bytes * side.toInt() })
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        val tensor: OnnxTensor = OnnxTensor.createTensor(env, buffer, shape)
        val size: Int get() = buffer.capacity()

        fun fill(values: FloatArray): OnnxTensor {
            require(values.size == size) { "input size ${values.size}, expected $size" }
            // Пишем через копию указателя: позиция самого буфера остаётся в начале.
            buffer.duplicate().put(values)
            return tensor
        }

        override fun close() = tensor.close()
    }

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var melSession: OrtSession? = null
    private var embSession: OrtSession? = null
    private var clfSession: OrtSession? = null
    private var melInput: InputTensor? = null
    private var embInput: InputTensor? = null
    private var clfInput: InputTensor? = null
    /** Нулевое состояние: с него поток начинается после сброса. */
    private var emptyState: InputTensor? = null
    /** Прошлый ответ сети эмбеддингов: в его памяти лежит состояние для следующего вызова. */
    private var stream: OrtSession.Result? = null

    /**
     * Открыть все три сессии. Fail-fast: при отсутствующем/битом ассете
     * кидает IOException с путём — движок превращает это в громкую ошибку.
     */
    @Throws(IOException::class)
    fun open() {
        if (melSession != null) return
        try {
            melSession = openSession(config.melAssetPath)
            embSession = openSession(config.embeddingAssetPath)
            clfSession = openSession(config.modelAssetPath)
        } catch (e: Exception) {
            close()
            throw IOException("wakeword model load failed: ${e.message}", e)
        }
    }

    private fun openSession(assetPath: String): OrtSession {
        val bytes = try {
            assets.open(assetPath).use { it.readBytes() }
        } catch (e: IOException) {
            throw IOException("wakeword model asset missing: $assetPath", e)
        }
        // Пин по дайджесту ДО загрузки в ORT: подменённую/повреждённую
        // модель не должно быть даже можно запустить (owner review п.7).
        ModelDigests.verify(assetPath, bytes)?.let { ok ->
            if (!ok) {
                throw ModelDigestMismatch(
                    assetPath,
                    ModelDigests.expectedFor(assetPath).orEmpty(),
                    ModelDigests.sha256Hex(bytes),
                )
            }
        }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            options.addConfigEntry(ALLOW_SPINNING, "0")
            env.createSession(bytes, options)
        }
    }

    override fun compute(samples: FloatArray): FloatArray {
        val session = checkNotNull(melSession) { "mel session not open" }
        val input = melInput?.takeIf { it.size == samples.size } ?: run {
            // Длина меняется только на первом чанке после сброса: оверлапа ещё нет.
            melInput?.close()
            melInput = null
            InputTensor(env, 1, samples.size.toLong()).also { melInput = it }
        }
        return session.run(mapOf(session.inputNames.first() to input.fill(samples))).use { result ->
            // Выход [1, 1, T, 32] подряд; дальше x/10+2 как в эталоне.
            val rows = floats(result[0])
            for (i in rows.indices) rows[i] = rows[i] / 10f + 2f
            rows
        }
    }

    override fun push(rows: FloatArray): FloatArray {
        val session = checkNotNull(embSession) { "embedding session not open" }
        val input = embInput ?: InputTensor(
            env, 1, OpenWakeWordPipeline.EMB_STEP.toLong(), OpenWakeWordPipeline.MEL_BINS.toLong(), 1,
        ).also { embInput = it }
        val previous = stream
        val state = previous?.get(EMB_NEXT_STATE)?.get() as OnnxTensor?
            ?: (emptyState ?: InputTensor(env, 1, EMB_STATE_SIZE).also { emptyState = it }).tensor
        // Ошибка здесь оставляет прошлый ответ на месте: его закроет reset() или close().
        val result = session.run(mapOf(EMB_ROWS to input.fill(rows), EMB_STATE to state))
        stream = result
        previous?.close()
        return floats(result[0])
    }

    override fun reset() {
        stream?.close()
        stream = null
    }

    override fun score(features: FloatArray): Float {
        val session = checkNotNull(clfSession) { "classifier session not open" }
        val input = clfInput ?: InputTensor(
            env, 1, OpenWakeWordPipeline.FEATURE_FRAMES.toLong(), OpenWakeWordPipeline.EMB_DIM.toLong(),
        ).also { clfInput = it }
        // Выход [1, 1].
        return session.run(mapOf(session.inputNames.first() to input.fill(features))).use { floats(it[0])[0] }
    }

    /** Выход сети плоским массивом, строка за строкой. */
    private fun floats(value: OnnxValue): FloatArray {
        val buffer = (value as OnnxTensor).floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    override fun close() {
        // Память тензоров — раньше сессий: состояние потока выделено сессией эмбеддингов.
        listOf(stream, melInput, embInput, clfInput, emptyState, melSession, embSession, clfSession).forEach {
            try {
                it?.close()
            } catch (_: Exception) {
            }
        }
        stream = null
        melInput = null
        embInput = null
        clfInput = null
        emptyState = null
        melSession = null
        embSession = null
        clfSession = null
        // OrtEnvironment общий — не закрываем.
    }
}
