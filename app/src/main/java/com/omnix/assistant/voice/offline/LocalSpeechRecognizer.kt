package com.omnix.assistant.voice.offline

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.omnix.assistant.core.dispatcher.CoroutineDispatchers
import com.omnix.assistant.voice.wakeword.phrase.PhraseFrameDetector
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Распознавание речи на телефоне, без интернета (sherpa-onnx):
 *  - туркменский — whisper-base-turkmen-v3, скачивается отдельным пакетом
 *    ([OfflineSpeechModels.TK_ASR]), только на телефоне, в облако не уходит;
 *  - русский — если скачана улучшенная модель GigaAM v3 ([OfflineSpeechModels.RU_ASR]), то она;
 *    иначе маленькая потоковая модель Vosk, она уже лежит в APK ради слова вызова.
 *
 * Фраза записывается целиком (границы по паузе ставит UtteranceSegmenter), поэтому
 * потоковость не нужна: модель получает готовые отсчёты 16 кГц.
 */
@Singleton
class LocalSpeechRecognizer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: OfflineSpeechModelStore,
    private val dispatchers: CoroutineDispatchers
) {
    private val mutex = Mutex()

    /** Свой замок: пока туркменская модель грузится или читает, русские слова не ждут. */
    private val turkmenMutex = Mutex()
    private var turkmen: OfflineRecognizer? = null

    /**
     * Туркменская модель — около 200 МБ памяти, а нужна и при русском интерфейсе (фраза, в которой
     * русская модель не уверена). Без дела она выгружается через [TURKMEN_IDLE_MS].
     */
    private val idle = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "omnix-tk-asr-idle").apply { isDaemon = true }
    }
    private var idleRelease: ScheduledFuture<*>? = null
    private var russian: OnlineRecognizer? = null
    private var russianHq: OfflineRecognizer? = null

    /** Модель для языка [languageHint] ("tk", "ru") готова к работе. */
    fun isReady(languageHint: String): Boolean = when (languageHint) {
        LANG_TK -> store.isInstalled(OfflineSpeechModels.TK_ASR)
        LANG_RU -> russianAssetsPresent()
        else -> false
    }

    /**
     * Текст фразы или null, если модели нет, она не загрузилась или ничего не услышала.
     * Тяжёлая работа идёт вне главного потока.
     */
    suspend fun transcribe(samples: ShortArray, languageHint: String): String? = lockOf(languageHint).withLock {
        withContext(dispatchers.default) {
            try {
                val floats = FloatArray(samples.size) { samples[it] / PCM_SCALE }
                when (languageHint) {
                    LANG_TK -> decodeTurkmen(floats)
                    LANG_RU -> decodeRussianHq(floats) ?: decodeRussian(floats)
                    else -> null
                }?.trim()?.takeIf { it.isNotEmpty() }
            } catch (e: Exception) {
                Log.e(TAG, "local recognition failed ($languageHint)", e)
                null
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "sherpa native library missing", e)
                null
            }
        }
    }

    /**
     * Загрузить модель языка [languageHint] заранее — пока человек ещё говорит, — чтобы после
     * конца фразы не ждать загрузки (первая фраза после запуска приложения).
     * Если распознаватель занят, разогрев пропускается: он никогда не ждёт и не держит очередь.
     * Грузит в потоке вызывающего (фоновый scope), без переключения диспетчера под замком.
     */
    fun prewarm(languageHint: String) {
        val lock = lockOf(languageHint)
        if (!lock.tryLock()) return
        try {
            load(languageHint)
        } finally {
            lock.unlock()
        }
    }

    private fun lockOf(languageHint: String): Mutex = if (languageHint == LANG_TK) turkmenMutex else mutex

    private fun load(languageHint: String) {
        when (languageHint) {
            LANG_TK -> if (turkmen == null) turkmen = createTurkmen()
            LANG_RU -> if (russianHq == null) russianHq = createRussianHq()
        }
    }

    /** Улучшенная русская модель (GigaAM) на телефоне — ею проверяется слово вызова «Омни». */
    fun gigaAmReady(): Boolean = store.isInstalled(OfflineSpeechModels.RU_ASR)

    /**
     * Текст окна звука только моделью GigaAM (без запасной Vosk, которая слышит «Омни» как «он»).
     * null — модели нет или ошибка. Вторая ступень слова вызова, см. WakeVerifier.
     */
    suspend fun transcribeGigaAm(samples: ShortArray): String? = mutex.withLock {
        withContext(dispatchers.default) {
            try {
                decodeRussianHq(FloatArray(samples.size) { samples[it] / PCM_SCALE })?.trim()
            } catch (e: Exception) {
                Log.e(TAG, "wake verification failed", e)
                null
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "sherpa native library missing", e)
                null
            }
        }
    }

    /** Освободить модели (нехватка памяти, удаление пакета). */
    suspend fun release() {
        turkmenMutex.withLock {
            turkmen?.release()
            turkmen = null
        }
        mutex.withLock {
            russian?.release()
            russian = null
            russianHq?.release()
            russianHq = null
        }
    }

    private fun releaseTurkmenWhenIdle() {
        idleRelease?.cancel(false)
        idleRelease = idle.schedule({
            if (turkmenMutex.tryLock()) {
                try {
                    turkmen?.release()
                    turkmen = null
                } finally {
                    turkmenMutex.unlock()
                }
            }
        }, TURKMEN_IDLE_MS, TimeUnit.MILLISECONDS)
    }

    private fun decodeTurkmen(samples: FloatArray): String? {
        releaseTurkmenWhenIdle()
        val recognizer = turkmen ?: createTurkmen()?.also { turkmen = it } ?: return null
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            return WhisperText.clean(recognizer.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    private fun createTurkmen(): OfflineRecognizer? {
        if (!store.isInstalled(OfflineSpeechModels.TK_ASR)) return null
        val dir = store.dirOf(OfflineSpeechModels.TK_ASR)
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = FEATURE_DIM),
            modelConfig = OfflineModelConfig(
                // Модель обучена с началом <|startoftranscript|><|notimestamps|>, без языка и задачи
                // (это записано в метаданных пакета), поэтому язык пустой.
                whisper = OfflineWhisperModelConfig(
                    encoder = "${dir.path}/encoder.onnx",
                    decoder = "${dir.path}/decoder.int8.onnx",
                    language = "",
                    task = "transcribe",
                    tailPaddings = -1
                ),
                modelType = "whisper",
                tokens = "${dir.path}/tokens.txt",
                numThreads = THREADS,
                provider = "cpu"
            )
        )
        return runCatching { OfflineRecognizer(config = config) }
            .onFailure { Log.e(TAG, "cannot load turkmen recognizer", it) }
            .getOrNull()
    }

    /** Улучшенная русская модель; null, если она не скачана или не загрузилась (тогда Vosk). */
    private fun decodeRussianHq(samples: FloatArray): String? {
        val recognizer = russianHq ?: createRussianHq()?.also { russianHq = it } ?: return null
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    private fun createRussianHq(): OfflineRecognizer? {
        if (!store.isInstalled(OfflineSpeechModels.RU_ASR)) return null
        val dir = store.dirOf(OfflineSpeechModels.RU_ASR)
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = FEATURE_DIM),
            modelConfig = OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model = "${dir.path}/model.int8.onnx"),
                tokens = "${dir.path}/tokens.txt",
                numThreads = THREADS,
                provider = "cpu"
            )
        )
        return runCatching { OfflineRecognizer(config = config) }
            .onFailure { Log.e(TAG, "cannot load improved russian recognizer", it) }
            .getOrNull()
    }

    private fun decodeRussian(samples: FloatArray): String? {
        val recognizer = russian ?: createRussian()?.also { russian = it } ?: return null
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            // Хвост тишины, чтобы потоковая модель выдала последние слова.
            stream.acceptWaveform(FloatArray(SAMPLE_RATE / 2), SAMPLE_RATE)
            stream.inputFinished()
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            return recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    private fun createRussian(): OnlineRecognizer? {
        if (!russianAssetsPresent()) return null
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = FEATURE_DIM),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = PhraseFrameDetector.ENCODER,
                    decoder = PhraseFrameDetector.DECODER,
                    joiner = PhraseFrameDetector.JOINER
                ),
                tokens = PhraseFrameDetector.TOKENS,
                numThreads = THREADS,
                provider = "cpu"
            ),
            enableEndpoint = false,
            decodingMethod = "greedy_search"
        )
        return runCatching { OnlineRecognizer(assetManager = context.assets, config = config) }
            .onFailure { Log.e(TAG, "cannot load russian recognizer", it) }
            .getOrNull()
    }

    private fun russianAssetsPresent(): Boolean = listOf(
        PhraseFrameDetector.ENCODER,
        PhraseFrameDetector.DECODER,
        PhraseFrameDetector.JOINER,
        PhraseFrameDetector.TOKENS
    ).all { path ->
        try {
            context.assets.open(path).close()
            true
        } catch (e: IOException) {
            false
        }
    }

    companion object {
        private const val TAG = "LocalSpeechRecognizer"
        const val LANG_TK = "tk"
        const val LANG_RU = "ru"
        private const val SAMPLE_RATE = 16_000
        private const val FEATURE_DIM = 80
        private const val PCM_SCALE = 32768f
        private const val THREADS = 2
        private const val TURKMEN_IDLE_MS = 300_000L
    }
}
