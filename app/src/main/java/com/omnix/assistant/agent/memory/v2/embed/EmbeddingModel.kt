package com.omnix.assistant.agent.memory.v2.embed

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import com.omnix.assistant.agent.localai.downloader.ModelDownloadPolicy
import com.omnix.assistant.agent.localai.downloader.ModelDownloadStatus
import com.omnix.assistant.agent.localai.downloader.ModelDownloader
import com.omnix.assistant.agent.localai.downloader.ModelFileIntegrity
import com.omnix.assistant.agent.localai.downloader.ModelIntegrity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.nio.LongBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/** Файл модели смыслового поиска: где лежит, откуда скачать, как проверить. */
data class EmbeddingModelFile(val name: String, val url: String, val sizeBytes: Long, val sha256: String)

/**
 * multilingual-e5-small (MIT, intfloat), ONNX int8 из Xenova: 384 измерения,
 * RU и EN в обучении, туркменский — только через близкие тюркские (замеры в
 * docs/memory2/OMNIX_MEMORY_2_BENCHMARK.md).
 */
object E5Small {
    const val MODEL_ID = "multilingual-e5-small-int8"
    const val DIMENSIONS = 384
    /** Закреплён коммит репозитория: файл по ссылке не может тихо смениться; SHA-256 сверяется после загрузки. */
    private const val BASE = "https://huggingface.co/Xenova/multilingual-e5-small/resolve/761b726dd34fb83930e26aab4e9ac3899aa1fa78/"
    val MODEL = EmbeddingModelFile(
        "model_quantized.onnx", BASE + "onnx/model_quantized.onnx", 118_308_185L,
        "f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193"
    )
    val TOKENIZER = EmbeddingModelFile(
        "tokenizer.json", BASE + "tokenizer.json", 17_082_730L,
        "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39"
    )
    val FILES = listOf(MODEL, TOKENIZER)
    val TOTAL_BYTES: Long = FILES.sumOf { it.sizeBytes }
}

sealed interface EmbeddingModelState {
    data object NotInstalled : EmbeddingModelState
    data class Downloading(val percent: Int) : EmbeddingModelState
    data object Ready : EmbeddingModelState
    data class Failed(val reason: String) : EmbeddingModelState
}

/** Вектор текста: среднее скрытых состояний по токенам, нормированное (как у e5). */
class OnnxTextEmbedder(modelFile: File, private val tokenizer: XlmRobertaTokenizer) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        modelFile.path,
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(THREADS) }
    )
    private val withTokenTypes = "token_type_ids" in session.inputNames

    @Synchronized
    fun embed(text: String): FloatArray {
        val ids = tokenizer.encode(text)
        val shape = longArrayOf(1, ids.size.toLong())
        val tensors = ArrayList<OnnxTensor>()
        try {
            val idsT = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() }), shape).also { tensors += it }
            val maskT = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1L }), shape).also { tensors += it }
            val feeds = HashMap<String, OnnxTensor>()
            feeds["input_ids"] = idsT
            feeds["attention_mask"] = maskT
            if (withTokenTypes) feeds["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size)), shape).also { tensors += it }
            session.run(feeds).use { result ->
                @Suppress("UNCHECKED_CAST")
                val hidden = (result[0].value as Array<Array<FloatArray>>)[0]
                val out = FloatArray(hidden[0].size)
                for (row in hidden) for (d in out.indices) out[d] = out[d] + row[d]
                val count = hidden.size.toFloat()
                var norm = 0f
                for (d in out.indices) {
                    out[d] = out[d] / count
                    norm += out[d] * out[d]
                }
                val inv = if (norm > 0f) 1f / sqrt(norm) else 0f
                for (d in out.indices) out[d] = out[d] * inv
                return out
            }
        } finally {
            tensors.forEach { it.close() }
        }
    }

    override fun close() {
        runCatching { session.close() }
    }

    private companion object {
        const val THREADS = 2
    }
}

/**
 * Модель смыслового поиска на телефоне: загрузка по согласию пользователя
 * (через системный DownloadManager, как локальная Qwen), проверка размера и
 * SHA-256, ленивая загрузка в память и выгрузка после простоя.
 */
@Singleton
class EmbeddingModelManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloader: ModelDownloader
) {
    private val dir: File get() = File(File(context.filesDir, "models"), "e5-small")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _state = MutableStateFlow<EmbeddingModelState>(EmbeddingModelState.NotInstalled)
    val state: StateFlow<EmbeddingModelState> = _state.asStateFlow()

    @Volatile private var embedder: OnnxTextEmbedder? = null
    @Volatile private var lastUsedAt = 0L
    private var unloadJob: Job? = null

    init {
        scope.launch { if (filesPresent()) _state.value = EmbeddingModelState.Ready }
    }

    private fun file(f: EmbeddingModelFile) = File(dir, f.name)

    private fun filesPresent(): Boolean = E5Small.FILES.all { file(it).length() == it.sizeBytes }

    fun isReady(): Boolean = _state.value == EmbeddingModelState.Ready

    /** Скачать модель (≈ 135 МБ). [anyNetwork] = false — только Wi-Fi. */
    fun download(anyNetwork: Boolean) {
        if (_state.value is EmbeddingModelState.Downloading || isReady()) return
        _state.value = EmbeddingModelState.Downloading(0)
        scope.launch {
            try {
                val ids = E5Small.FILES.filter { file(it).length() != it.sizeBytes }.associateWith { f ->
                    downloader.enqueue(f.url, file(f), "OMNIX: смысловой поиск памяти", allowedOverMetered = anyNetwork)
                }
                while (true) {
                    val obs = ids.values.map { downloader.observe(it) }
                    if (obs.any { it == null || it.status == ModelDownloadStatus.FAILED }) {
                        val reason = obs.firstOrNull { it?.status == ModelDownloadStatus.FAILED }?.reason ?: 0
                        _state.value = EmbeddingModelState.Failed(ModelDownloadPolicy.reasonText(reason))
                        return@launch
                    }
                    if (obs.all { it?.status == ModelDownloadStatus.SUCCESS }) break
                    val done = obs.sumOf { it?.downloadedBytes ?: 0L }
                    _state.value = EmbeddingModelState.Downloading(ModelDownloadPolicy.progressPercent(done, E5Small.TOTAL_BYTES))
                    delay(ModelDownloadPolicy.POLL_INTERVAL_MS)
                }
                val bad = E5Small.FILES.firstOrNull { f -> verify(f) != ModelIntegrity.VALID }
                if (bad != null) {
                    ModelFileIntegrity.deleteWithMarker(file(bad))
                    _state.value = EmbeddingModelState.Failed("integrity ${bad.name}")
                } else {
                    _state.value = EmbeddingModelState.Ready
                }
            } catch (e: Exception) {
                Log.w(TAG, "embedding model download failed: ${e.javaClass.simpleName}")
                _state.value = EmbeddingModelState.Failed(e.javaClass.simpleName)
            }
        }
    }

    private suspend fun verify(f: EmbeddingModelFile): ModelIntegrity =
        ModelFileIntegrity.verify(file(f), f.sizeBytes, f.sha256, Dispatchers.IO)

    /** Готовая модель в памяти или null (не скачана, повреждена). Выгружается после простоя. */
    suspend fun embedder(): OnnxTextEmbedder? = mutex.withLock {
        if (!isReady()) return null
        embedder?.let { touch(); return it }
        return try {
            withContext(Dispatchers.IO) {
                val tokenizer = XlmRobertaTokenizer.fromTokenizerJson(file(E5Small.TOKENIZER).readText())
                OnnxTextEmbedder(file(E5Small.MODEL), tokenizer)
            }.also {
                embedder = it
                touch()
            }
        } catch (e: OrtException) {
            Log.w(TAG, "embedding model load failed: ${e.message}")
            _state.value = EmbeddingModelState.Failed("load")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "embedding model load: out of memory")
            null
        }
    }

    private fun touch() {
        lastUsedAt = System.currentTimeMillis()
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(IDLE_UNLOAD_MS)
            mutex.withLock {
                if (System.currentTimeMillis() - lastUsedAt >= IDLE_UNLOAD_MS) {
                    embedder?.close()
                    embedder = null
                }
            }
        }
    }

    suspend fun delete() = mutex.withLock {
        embedder?.close()
        embedder = null
        E5Small.FILES.forEach { ModelFileIntegrity.deleteWithMarker(file(it)) }
        _state.value = EmbeddingModelState.NotInstalled
    }

    private companion object {
        const val TAG = "OmnixEmbeddings"
        /** Модель (~120 МБ в памяти) держится, пока ею пользуются, и выгружается через 3 минуты простоя. */
        const val IDLE_UNLOAD_MS = 3 * 60 * 1000L
    }
}
