package com.omnix.assistant.voice.wakeword

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.omnix.assistant.core.admin.AdminModelStore
import com.omnix.assistant.data.preferences.SettingsDataStore
import com.omnix.assistant.voice.wakeword.oww.ModelDigestMismatch
import com.omnix.assistant.voice.wakeword.oww.OpenWakeWordPipeline
import com.omnix.assistant.voice.wakeword.oww.OrtOwwSessions
import com.omnix.assistant.voice.wakeword.phrase.PhraseFrameDetector
import com.omnix.assistant.voice.wakeword.phrase.WakeEngineKind
import com.omnix.assistant.voice.wakeword.phrase.WakePhrase
import com.omnix.assistant.voice.wakeword.personal.PersonalWakeStore
import com.omnix.assistant.voice.wakeword.personal.PersonalWakeVerifier
import com.omnix.assistant.voice.wakeword.personal.WakeFeatures
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import com.omnix.assistant.core.crash.CrashCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Neural wake-word движок (§4 ТЗ): AudioRecord 16 кГц -> [FrameDetector]
 * -> DetectionPolicy (+ NoiseAdaptiveThreshold, owner review 2026-09-26).
 * Детектор по умолчанию — фраза «Окей, Омни» на sherpa-onnx
 * ([PhraseFrameDetector]); прежняя модель «Omni» ([OwwFrameDetector])
 * осталась для сравнения админом.
 *
 * Владение микрофоном: AudioRecord создаётся в [start] и освобождается в
 * [stop]. Оркестратор держит движок запущенным ТОЛЬКО в STANDBY — перед
 * STT движок останавливается, конфликта за микрофон нет по построению.
 *
 * Сессии ONNX и пайплайн живут на уровне движка (вытеснено из runLoop,
 * owner review 2026-09-26, п.3/п.4): раньше каждый вход в STANDBY перечитывал
 * ~3.7 МБ ассетов и создавал три OrtSession заново — теперь один раз до
 * [destroy] (или до смены путей моделей в конфиге). Это же инфраструктура
 * для «тёплого» буфера: на каждом старте контекст прогревается тишиной
 * ([FrameDetector.prime]), и «Омни» слышно с первого кадра, а не через 2 с.
 *
 * Ошибки громкие: отсутствующая модель, ПОВРЕЖДЁННАЯ модель (digest
 * mismatch), падение инференса, занятый микрофон, МЁРТВЫЙ микрофон
 * (константный поток, баг прошивок) и отозванный пермишен уходят в [errors].
 */
@Singleton
class NeuralWakeWordEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsDataStore,
    private val personal: PersonalWakeStore,
    /** Вторая ступень «Омни»: проверка окна звука моделью GigaAM. */
    private val verifier: com.omnix.assistant.voice.wakeword.verify.WakeVerifier,
) : WakeWordEngine {

    companion object {
        private const val TAG = "NeuralWakeWord"

        /** Теневой режим: каталог записей, кап (~1800 отрезков по 2.5 с) и фон раз в ~3 мин (кадр 80 мс). */
        private const val SHADOW_DIR = "wake-data"
        private const val SHADOW_MAX_BYTES = 150L * 1024 * 1024
        private const val SHADOW_AMBIENT_EVERY_CHUNKS = 2250

        /** Порог детектора, когда личный фильтр обучен. */
        private const val VERIFIED_STAGE_THRESHOLD = 0.5f

        /** С какой вероятностью фильтр должен узнать хозяина. */
        private const val VERIFIER_ACCEPT = 0.5f

        /** Как часто проверять, играет ли музыка: 25 кадров по 80 мс ≈ 2 с. */
        private const val MEDIA_CHECK_CHUNKS = 25

        /** Разметка «я / не я» принимается в течение минуты после срабатывания. */
        private const val LABEL_MAX_AGE_MS = 60_000L
        private const val SAMPLE_RATE = 16000
        /** Хвост аудио для метрик/будущего локального STT: 640 мс. */
        private const val RING_SAMPLES = (SAMPLE_RATE * 640) / 1000
        private const val LABEL_RING_SAMPLES = SAMPLE_RATE * 2
        /** Период debug-лога скоров (каждый N-й чанк), чтобы не спамить. */
        private const val DEBUG_LOG_EVERY_CHUNK = 25
        /** Ошибок чтения микрофона подряд до остановки (~1 с с паузами). */
        private const val MAX_READ_ERRORS_IN_ROW = 50
        private const val READ_ERROR_PAUSE_MS = 20L
        /** Порог для фразы: детектор отдаёт скор 0 или 1. */
        private const val PHRASE_THRESHOLD = 0.5f

        /** Звук для второй ступени: 3 с (окно проверки 2,1 с с запасом). */
        private const val VERIFY_RING_SAMPLES = SAMPLE_RATE * 3
        private const val VERIFY_WINDOW_SAMPLES = SAMPLE_RATE *
            (com.omnix.assistant.voice.wakeword.verify.WakeVerifier.WINDOW_BEFORE_MS +
                com.omnix.assistant.voice.wakeword.verify.WakeVerifier.WINDOW_AFTER_MS) / 1000

        /** Сколько кадров по 80 мс дослушать после срабатывания детектора до проверки. */
        private const val VERIFY_AFTER_CHUNKS =
            (com.omnix.assistant.voice.wakeword.verify.WakeVerifier.WINDOW_AFTER_MS + 79) / 80
    }

    // Любая ошибка движка (ONNX Runtime, нативная библиотека, AudioRecord)
    // останавливает распознавание «Omni», но не роняет приложение: без
    // обработчика исключение фоновой корутины убивало процесс при включении.
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "wakeword engine failed", throwable)
        CrashCapture.recordHandled("wakeword", throwable)
        running.set(false)
        lastProblem = "engine failed: ${throwable.javaClass.simpleName}"
        _errors.tryEmit(WakeWordEngineError.InferenceFailed(throwable.javaClass.simpleName))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)

    /** Личный фильтр «Омни» (учится на срабатываниях хозяина); null — ещё мало примеров. */
    @Volatile
    private var personalVerifier: PersonalWakeVerifier? = null

    /** Последнее срабатывание: время, признаки и звук — для разметки «я / не я». */
    private class LastDetection(val atMs: Long, val features: FloatArray, val audio: ShortArray)

    @Volatile
    private var lastDetection: LastDetection? = null

    /** Срабатываний, отсечённых личным фильтром (для журнала). */
    @Volatile
    var personalRejects: Long = 0
        private set

    override fun labelLastDetection(wasReal: Boolean) {
        // Умная защита: серия срабатываний без команды делает проверку строгой на 10 минут.
        if (wasReal) verifier.burst.onConfirmed() else verifier.burst.onUnconfirmed(SystemClock.elapsedRealtime())
        val d = lastDetection ?: return
        lastDetection = null
        if (SystemClock.elapsedRealtime() - d.atMs > LABEL_MAX_AGE_MS) return
        scope.launch {
            if (wasReal) personal.addPositive(d.features, d.audio) else personal.addNegative(d.features, d.audio)
            personalVerifier = personal.verifier()
            Log.i(TAG, "wake labeled real=$wasReal; filter=${personalVerifier != null}")
        }
    }
    private val running = AtomicBoolean(false)

    /**
     * Номер текущего запуска. stop() его меняет, и прошлый цикл выходит на
     * следующем кадре, даже если start() уже снова поднял [running]: раньше
     * старый цикл продолжал работать рядом с новым на тех же сессиях ONNX.
     */
    private val generation = AtomicInteger(0)

    /** Циклы и закрытие сессий — строго по очереди, никогда во время вычисления. */
    private val loopMutex = Mutex()
    private var worker: Job? = null

    private val _detections = MutableSharedFlow<WakeWordDetection>(extraBufferCapacity = 4)
    override val detections: SharedFlow<WakeWordDetection> = _detections

    private val _errors = MutableSharedFlow<WakeWordEngineError>(extraBufferCapacity = 4)
    override val errors: SharedFlow<WakeWordEngineError> = _errors

    private val policy = DetectionPolicy()
    private val ring = AudioRingBuffer(RING_SAMPLES)

    /** Последние 2 с звука — пример «я / не я» для выгрузки и переобучения. */
    private val labelRing = AudioRingBuffer(LABEL_RING_SAMPLES)

    /** Последние 3 с звука — окно для второй ступени (проверка GigaAM). */
    private val verifyRing = AudioRingBuffer(VERIFY_RING_SAMPLES)

    /** Срабатываний детектора, отсечённых второй ступенью (для журнала). */
    @Volatile
    var verifierRejects: Long = 0
        private set
    private val metrics = WakeWordMetrics()

    // Живёт на уровне движка: переиспользуется между start/stop (owner
    // review п.3). Создаётся в ensureDetector (worker-поток), закрывается в
    // [destroy] (произвольный поток) — volatile-видимость обязательна.
    @Volatile
    private var detector: FrameDetector? = null
    @Volatile
    private var detectorKey: DetectorKey? = null

    /** Near-miss (owner review п.1): кольцо 2.5 с + рекордер, живут между запусками. */
    private val nearMissRing = AudioRingBuffer(
        SAMPLE_RATE * NearMissRecorder.CAPTURE_WINDOW_MS / 1000
    )
    @Volatile
    private var recorder: NearMissRecorder? = null
    @Volatile
    private var shadowRecorder: NearMissRecorder? = null

    /** Сколько ложных срабатываний поймал теневой режим с запуска приложения (для «Диагностики»). */
    @Volatile
    var shadowFalseAlarms = 0
        private set

    @Volatile
    private var debugLogging = false

    /** Что слушает текущий запуск: «Окей, Омни» или «Omni» прежней модели (для «Диагностики»). */
    @Volatile
    var activeWakeWord = WakePhrase.ALL.displayName
        private set

    /**
     * Почему движок последний раз остановился сам (ошибка или выключен в
     * настройках); null, пока текущий запуск слушает. Для «Диагностики»:
     * [errors] не хранит прошлых событий.
     */
    @Volatile
    var lastProblem: String? = null
        private set

    /** Базовый порог из настроек и действующий порог последнего кадра (с поправкой на шум). */
    @Volatile
    var baseThreshold: Float = 0f
        private set

    @Volatile
    var effectiveThreshold: Float = 0f
        private set

    /** Сколько раз AudioRecord.read вернул ошибку и её последний код (0 — ошибок не было). */
    @Volatile
    var micReadErrors: Long = 0
        private set

    @Volatile
    var lastMicReadError: Int = 0
        private set

    /**
     * Прослушивание заказано ([start] без последующего [stop]), даже если запуск сам
     * закончился (выключен в настройках, ошибка). По нему смена настроек перезапускает цикл.
     */
    @Volatile
    private var requested = false

    // Выключатель «Омни» и ползунок чувствительности действуют сразу: раньше конфиг читался
    // только на старте, и включённый обратно «Омни» молчал до перезапуска OMNIX.
    init {
        scope.launch {
            settings.wakeWordConfig
                .distinctUntilChanged()
                .drop(1)
                .catch { e -> Log.w(TAG, "wake config watch failed", e) }
                .collect { restartIfRequested() }
        }
    }

    private suspend fun report(error: WakeWordEngineError) {
        lastProblem = error.toString()
        _errors.emit(error)
    }

    @Synchronized
    override fun start() {
        // Микрофон у переводчика: он вернёт его сам, когда закончит.
        if (com.omnix.assistant.voice.conversation.TranslatorMicHold.held) {
            requested = false
            return
        }
        requested = true
        if (!running.compareAndSet(false, true)) return
        val run = generation.incrementAndGet()
        // Новый цикл ждёт, пока прошлый выйдет (он видит смену номера на
        // следующем кадре), и только потом открывает микрофон.
        worker = scope.launch {
            loopMutex.withLock {
                if (generation.get() == run) runLoop(run)
            }
        }
    }

    @Synchronized
    override fun stop() {
        requested = false
        halt()
    }

    private fun halt() {
        if (!running.compareAndSet(true, false)) return
        generation.incrementAndGet()
        worker?.cancel()
        worker = null
        policy.reset()
    }

    /** Настройки сменились: заказанное прослушивание перезапускаем с новым конфигом. */
    @Synchronized
    private fun restartIfRequested() {
        if (!requested) return
        halt()
        start()
    }

    override fun isRunning(): Boolean = running.get()

    override fun destroy() {
        stop()
        // Сессии закрываются под замком цикла — никогда посреди вычисления
        // (закрытие сессии ONNX во время run() роняет процесс нативно).
        // Область не отменяем: движок один на приложение и снова нужен при
        // следующем включении ассистента.
        scope.launch {
            loopMutex.withLock {
                if (running.get()) return@withLock
                detector?.close()
                detector = null
                detectorKey = null
            }
        }
    }

    /** Закончить ТОЛЬКО свой запуск: новый, уже поднятый start(), не трогаем. */
    private fun endRun(run: Int) {
        if (generation.get() == run) running.set(false)
    }

    /**
     * Сброс patience-серии без перезапуска (owner review п.6): потеря
     * аудиопути (клип/наушники отключились) не должна допускать
     * «додумывания» детекции в новой акустике. Дёшево: только счётчики
     * [DetectionPolicy], запуск не трогаем.
     */
    override fun resetDetectionSeries() {
        policy.reset()
    }

    /** Снапшот метрик для device-validation (§12 ТЗ). */
    fun metricsSnapshot(): WakeWordMetrics.Snapshot = metrics.snapshot()

    /** То, от чего зависит детектор (остальной конфиг его не меняет). */
    private data class DetectorKey(
        val engine: WakeEngineKind,
        val phrase: WakePhrase,
        val model: String,
        val mel: String,
        val embedding: String,
    )

    private suspend fun runLoop(run: Int) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            report(WakeWordEngineError.PermissionDenied)
            endRun(run)
            return
        }

        val stored = try {
            settings.wakeWordConfig.first()
        } catch (e: Exception) {
            Log.e(TAG, "wakeword config read failed", e)
            WakeWordConfig()
        }
        val listening = wakeListening(stored.enabled, AdminModelStore.isAdmin(context))
        if (listening == WakeListening.OFF) {
            Log.i(TAG, "wakeword disabled in settings")
            // Человек выключил сам: это не поломка, прошлую ошибку «Диагностика» показывать не должна.
            lastProblem = null
            endRun(run)
            return
        }
        // Две ступени возможны только с GigaAM на телефоне; пока она качается — слушает фраза.
        val config = if (stored.engine == WakeEngineKind.TWO_STAGE && !verifier.isReady()) {
            verifier.requestModel()
            Log.i(TAG, "two-stage wake: GigaAM not on the phone yet, listening with the phrase engine")
            stored.copy(engine = WakeEngineKind.PHRASE)
        } else if (stored.engine == WakeEngineKind.OWNER) {
            stored.copy(modelAssetPath = OwnerWakeModel.ASSET)
        } else {
            stored
        }
        val twoStage = config.engine == WakeEngineKind.TWO_STAGE
        // Владелец 13.12: на телефоне админа «Омни» выключен — но детектор всё равно слушает («теневой режим»):
        // срабатывания не будят OMNIX, а сохраняются как ложные (каждое срабатывание при
        // выключенном «Омни» — ложное), плюс near-miss и редкие отрезки фона. Это данные для
        // дообучения; лежат только на телефоне, в каталоге приложения ([shadowDir]).
        val shadow = listening == WakeListening.SHADOW
        if (shadow) Log.i(TAG, "wakeword off: shadow mode, collecting false alarms and ambient audio")
        applyConfig(config)

        val p = try {
            // Прогрев тишиной: без него после каждого старта «Омни» 2 с не слышно.
            ensureDetector(config).also { it.prime() }
        } catch (e: ModelDigestMismatch) {
            Log.e(TAG, "wakeword model digest mismatch", e)
            report(
                WakeWordEngineError.ModelCorrupted(
                    e.assetPath, e.expectedSha256, e.actualSha256
                )
            )
            endRun(run)
            return
        } catch (e: IOException) {
            Log.e(TAG, "wakeword model load failed", e)
            val missing = missingAssetPath(config, e)
            if (missing != null) {
                report(WakeWordEngineError.ModelMissing(missing))
            } else {
                report(WakeWordEngineError.InferenceFailed(e.message ?: "model load failed"))
            }
            endRun(run)
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // OrtException, UnsatisfiedLinkError и прочее из нативного движка:
            // распознавание «Omni» недоступно, приложение продолжает работать.
            Log.e(TAG, "wakeword sessions failed", e)
            CrashCapture.recordHandled("wakeword sessions", e)
            report(WakeWordEngineError.InferenceFailed(e.javaClass.simpleName))
            endRun(run)
            return
        }

        // Играет музыка или видео: слушаем с эхоподавлением, чтобы «Омни» не тонул в звуке телефона.
        var withEchoCancel = mediaPlaying()
        val firstRecord = createAudioRecord(withEchoCancel)
        if (firstRecord == null || firstRecord.state != AudioRecord.STATE_INITIALIZED) {
            firstRecord?.release()
            report(WakeWordEngineError.MicrophoneUnavailable)
            endRun(run)
            return
        }
        var record: AudioRecord = firstRecord
        var effects = if (withEchoCancel) attachEchoEffects(record.audioSessionId) else emptyList()

        // Компоненты кадра — на цикл: шумовой пол и окно мёртвого сигнала
        // перенабатываются с каждого входа в STANDBY (акустика могла
        // сменить комнату/устройство).
        val noise = NoiseAdaptiveThreshold()
        val dead = DeadSignalDetector()
        personalVerifier = if (config.engine.usesPersonalFilter) personal.verifier() else null
        // Вторая ступень: срабатывание детектора ждёт VERIFY_AFTER_CHUNKS кадров, затем проверка.
        var pendingChunks = -1
        var pendingScore = 0f
        var pendingSummary: FloatArray? = null
        val verifying = AtomicBoolean(false)
        val nearMiss = when {
            !config.engine.usesOww -> null
            shadow -> shadowRecorder ?: NearMissRecorder(
                config.nearMissMinScore,
                maxTotalBytes = SHADOW_MAX_BYTES
            ).also { shadowRecorder = it }
            config.nearMissCapture -> recorder ?: NearMissRecorder(config.nearMissMinScore).also { recorder = it }
            else -> null
        }
        val clipDir = if (shadow) shadowDir() else context.filesDir.nearMissDir()
        var ambientChunks = 0

        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                record.startRecording()
            } catch (e: SecurityException) {
                // Гонка: пермишен отозвали между проверкой и стартом.
                // Громко в errors, без тихой смерти (§21); release в finally ниже.
                Log.e(TAG, "startRecording denied", e)
                report(WakeWordEngineError.PermissionDenied)
                endRun(run)
                return
            }
            lastProblem = null
            val chunk = ShortArray(OpenWakeWordPipeline.CHUNK_SAMPLES)
            var chunkIndex = 0L
            var readErrorsInRow = 0
            var mediaCheck = 0
            while (running.get() && generation.get() == run) {
                // Раз в ~2 с: началась или кончилась музыка — переоткрываем микрофон с/без эхоподавления.
                if (++mediaCheck >= MEDIA_CHECK_CHUNKS) {
                    mediaCheck = 0
                    val nowMedia = mediaPlaying()
                    if (nowMedia != withEchoCancel) {
                        val next = createAudioRecord(nowMedia)
                        if (next != null && next.state == AudioRecord.STATE_INITIALIZED) {
                            effects.forEach { runCatching { it.release() } }
                            runCatching { record.stop() }
                            record.release()
                            record = next
                            withEchoCancel = nowMedia
                            effects = if (nowMedia) attachEchoEffects(record.audioSessionId) else emptyList()
                            try {
                                record.startRecording()
                            } catch (e: SecurityException) {
                                Log.e(TAG, "startRecording denied after switch", e)
                                report(WakeWordEngineError.PermissionDenied)
                                endRun(run)
                                break
                            }
                            Log.i(TAG, "wake microphone switched: echoCancel=$nowMedia")
                        } else {
                            next?.release()
                        }
                    }
                }
                val read = record.read(chunk, 0, chunk.size)
                if (read < 0) {
                    // Раньше ошибка чтения молча повторялась без паузы: движок
                    // «работал», но ничего не слышал. Микрофон потерян
                    // (DEAD_OBJECT) или ошибки идут подряд — говорим об этом.
                    Log.w(TAG, "AudioRecord.read error=$read")
                    micReadErrors++
                    lastMicReadError = read
                    readErrorsInRow++
                    if (read == AudioRecord.ERROR_DEAD_OBJECT || readErrorsInRow >= MAX_READ_ERRORS_IN_ROW) {
                        report(WakeWordEngineError.MicrophoneUnavailable)
                        endRun(run)
                        break
                    }
                    delay(READ_ERROR_PAUSE_MS)
                    continue
                }
                readErrorsInRow = 0
                if (read == 0) continue
                val frame = if (read == chunk.size) chunk else chunk.copyOf(read)

                // «Мёртвый» микрофон: 20 с константного потока (owner review п.5).
                if (dead.observe(frame)) {
                    Log.e(TAG, "microphone dead signal: constant stream for 20s")
                    report(WakeWordEngineError.MicrophoneDeadSignal)
                    endRun(run)
                    break
                }

                // RMS до мел-спектрограммы: один проход, для шумового пола.
                val rms = noise.rmsLsb(frame)
                noise.update(rms)

                ring.write(chunk, 0, read)
                labelRing.write(chunk, 0, read)
                if (twoStage) verifyRing.write(chunk, 0, read)
                if (nearMiss != null) nearMissRing.write(chunk, 0, read)
                // Пайплайн сам добирает 1280-сэмпловые чанки из потока.
                val result = try {
                    p.accept(frame)
                } catch (e: Exception) {
                    Log.e(TAG, "wakeword inference failed", e)
                    report(WakeWordEngineError.InferenceFailed(e.message ?: "inference failed"))
                    endRun(run)
                    break
                }
                chunkIndex++
                // Теневой режим: раз в несколько минут — отрезок обычного фона (негатив для дообучения).
                if (shadow && nearMiss != null && ++ambientChunks >= SHADOW_AMBIENT_EVERY_CHUNKS) {
                    ambientChunks = 0
                    saveClip(nearMiss, clipDir, "amb", nearMissRing.snapshotLast(nearMissRing.sizeSamples), 0f, rms, noise, config)
                }
                if (twoStage && pendingChunks >= 0 && --pendingChunks < 0) {
                    launchVerification(
                        run, verifyRing.snapshotLast(VERIFY_WINDOW_SAMPLES), labelRing.snapshotLast(LABEL_RING_SAMPLES),
                        pendingScore, pendingSummary, verifying,
                        shadowClip = if (shadow && nearMiss != null) {
                            { samples, score -> saveClip(nearMiss, clipDir, "fa", samples, score, rms, noise, config) }
                        } else {
                            null
                        }
                    )
                }
                if (result == null) continue

                // Динамический порог: базовый + буст по SNR (owner review п.2b).
                // Фраза даёт скор 0 или 1 — поправка на шум ей не нужна.
                val threshold = if (config.noiseAdaptiveThreshold && config.engine == WakeEngineKind.LEGACY_OMNI) {
                    noise.effectiveThreshold(config.threshold, rms)
                } else {
                    baseThreshold
                }
                if (twoStage) {
                    // Чуткий детектор только предлагает кандидата; решает вторая ступень.
                    val candidate = policy.observe(result.score, baseThreshold)
                    metrics.recordFrame(result.score, false, result.melMs, result.embMs, result.clfMs)
                    if (candidate && pendingChunks < 0 && !verifying.get()) {
                        pendingChunks = VERIFY_AFTER_CHUNKS
                        pendingScore = result.score
                        pendingSummary = result.features?.let { WakeFeatures.summarize(it) }
                    }
                    continue
                }
                // Личный фильтр обучен: детектор ставим чувствительнее (ловит почти любое «Омни»),
                // а лишнее отсекает фильтр по голосу хозяина. Разметка «я / не я» обновляет фильтр
                // в фоне при любом движке — без проверки движка личная модель слушала бы на 0.5.
                val verifier = if (config.engine.usesPersonalFilter) personalVerifier else null
                val stageThreshold = if (verifier != null) minOf(threshold, VERIFIED_STAGE_THRESHOLD) else threshold
                effectiveThreshold = stageThreshold
                var fired = policy.observe(result.score, stageThreshold)
                val summary = if (fired) result.features?.let { WakeFeatures.summarize(it) } else null
                if (fired && verifier != null && summary != null && verifier.probability(summary) < VERIFIER_ACCEPT) {
                    fired = false
                    personalRejects++
                    if (debugLogging) Log.d(TAG, "WAKE rejected by personal filter score=${result.score}")
                }
                metrics.recordFrame(result.score, fired, result.melMs, result.embMs, result.clfMs)
                if (debugLogging && chunkIndex % DEBUG_LOG_EVERY_CHUNK == 0L) {
                    Log.d(
                        TAG,
                        "score=${result.score} infer=${result.melMs + result.embMs + result.clfMs}ms" +
                            " (mel=${result.melMs} emb=${result.embMs} clf=${result.clfMs}) " +
                            "thr=$threshold floor=${noise.noiseFloorLsb}"
                    )
                }
                if (fired && shadow) {
                    // «Омни» выключен — значит, срабатывание ложное: сохраняем, OMNIX не будим.
                    if (nearMiss != null) {
                        saveClip(nearMiss, clipDir, "fa", nearMissRing.snapshotLast(nearMissRing.sizeSamples), result.score, rms, noise, config)
                    }
                    shadowFalseAlarms++
                } else if (fired) {
                    val onset = ring.snapshotLast(RING_SAMPLES)
                    if (summary != null) {
                        lastDetection = LastDetection(SystemClock.elapsedRealtime(), summary, labelRing.snapshotLast(LABEL_RING_SAMPLES))
                    }
                    if (debugLogging) {
                        Log.d(TAG, "WAKE score=${result.score} onsetSamples=${onset.size}")
                    }
                    _detections.emit(
                        WakeWordDetection(
                            wakeWord = activeWakeWord,
                            score = result.score,
                            timestampMs = SystemClock.elapsedRealtime(),
                            inferenceLatencyMs = result.melMs + result.embMs + result.clfMs,
                        ),
                    )
                } else {
                    captureNearMiss(nearMiss, clipDir, result.score, rms, noise, config)
                }
            }
        } finally {
            effects.forEach { runCatching { it.release() } }
            try {
                record.stop()
            } catch (_: Exception) {
            }
            record.release()
            // Детектор НЕ закрываем (переиспользуется в следующем start);
            // накопленный звук сбрасываем — без stale-фич после STT.
            p.reset()
            ring.clear()
            labelRing.clear()
            verifyRing.clear()
            nearMissRing.clear()
            policy.reset()
        }
    }

    /**
     * Проверка кандидата GigaAM вне аудиопотока (детектор слушает дальше). Принято — срабатывание
     * уходит в [detections] как обычно; нет — считаем в [verifierRejects]. Пока идёт проверка,
     * новые кандидаты не берутся. Звук снимается в потоке микрофона (кольцевые буферы не
     * потокобезопасны) и передаётся сюда готовым.
     */
    private fun launchVerification(
        run: Int,
        window: ShortArray,
        labelAudio: ShortArray,
        score: Float,
        summary: FloatArray?,
        verifying: AtomicBoolean,
        shadowClip: ((ShortArray, Float) -> Unit)? = null
    ) {
        if (!verifying.compareAndSet(false, true)) return
        scope.launch {
            try {
                val now = SystemClock.elapsedRealtime()
                val strict = mediaPlaying() || verifier.burst.strict(now)
                val checked = verifier.verify(window, strict)
                if (!checked.accepted) {
                    verifierRejects++
                    return@launch
                }
                if (!running.get() || generation.get() != run) return@launch
                if (shadowClip != null) {
                    shadowClip(window, score)
                    shadowFalseAlarms++
                    return@launch
                }
                if (summary != null) {
                    lastDetection = LastDetection(SystemClock.elapsedRealtime(), summary, labelAudio)
                }
                _detections.emit(
                    WakeWordDetection(
                        wakeWord = activeWakeWord,
                        score = score,
                        timestampMs = SystemClock.elapsedRealtime(),
                        inferenceLatencyMs = 0,
                    ),
                )
            } finally {
                verifying.set(false)
            }
        }
    }

    private fun applyConfig(config: WakeWordConfig) {
        val phrase = config.engine == WakeEngineKind.PHRASE
        // Фраза: скор кадра 0/1, одного кадра достаточно. Две ступени: чуткий порог детектора.
        val threshold = when {
            phrase -> PHRASE_THRESHOLD
            config.engine == WakeEngineKind.TWO_STAGE -> com.omnix.assistant.voice.wakeword.verify.WakeVerifier.STAGE1_THRESHOLD
            config.engine == WakeEngineKind.OWNER -> OwnerWakeModel.threshold(config.threshold)
            else -> config.threshold
        }
        baseThreshold = threshold
        effectiveThreshold = threshold
        policy.threshold = threshold
        policy.patienceFrames = if (phrase) 1 else config.patienceFrames
        policy.cooldownMs = config.cooldownMs
        policy.reset()
        debugLogging = config.debugLogging
        activeWakeWord = if (phrase) config.phrase.displayName else config.wakeWord
    }

    /**
     * Детектор текущего конфига: переиспользуется, пока движок, фраза и пути
     * моделей не поменялись; при смене старый закрывается, создаётся новый.
     */
    private fun ensureDetector(config: WakeWordConfig): FrameDetector {
        val key = DetectorKey(
            config.engine, config.phrase,
            config.modelAssetPath, config.melAssetPath, config.embeddingAssetPath,
        )
        val current = detector
        if (current != null && detectorKey == key) return current
        current?.close()
        detector = null
        val fresh = when (config.engine) {
            WakeEngineKind.PHRASE -> PhraseFrameDetector(context.assets, config.phrase)
            WakeEngineKind.LEGACY_OMNI, WakeEngineKind.TWO_STAGE, WakeEngineKind.OWNER ->
                OwwFrameDetector(OrtOwwSessions(context.assets, config).also { it.open() })
        }
        detector = fresh
        detectorKey = key
        return fresh
    }

    /**
     * Near-miss захват (owner review п.1): аудио-хвост кадра с скором ≥
     * nearMissMinScore, который НЕ стал детекцией — будущие негативы v0.2.
     * Только app-private, с капом и манифестом без метаданных пользователя.
     */
    private fun captureNearMiss(
        nearMiss: NearMissRecorder?,
        dir: File,
        score: Float,
        rms: Float,
        noise: NoiseAdaptiveThreshold,
        config: WakeWordConfig,
    ) {
        if (nearMiss == null) return
        val decision = nearMiss.shouldCapture(score, fired = false)
        if (!decision.capture) return
        saveClip(nearMiss, dir, "nm", nearMissRing.snapshotLast(nearMissRing.sizeSamples), score, rms, noise, config)
    }

    /**
     * WAV + строка манифеста. [kind]: nm — почти сработал, fa — сработал при выключенном
     * «Омни» (ложное), amb — обычный фон. Кап хранилища: самые старые уходят первыми.
     */
    @Suppress("LongParameterList")
    private fun saveClip(
        store: NearMissRecorder,
        dir: File,
        kind: String,
        samples: ShortArray,
        score: Float,
        rms: Float,
        noise: NoiseAdaptiveThreshold,
        config: WakeWordConfig,
    ) {
        val epochMs = System.currentTimeMillis()
        val file = File(dir, "$kind-$epochMs-${String.format(Locale.US, "score%.3f", score)}.wav")
        try {
            val bytes = store.writeWav(file, samples, NearMissRecorder.SAMPLE_RATE)
            val line = store.manifestLine(
                epochMs = epochMs,
                score = score,
                model = config.modelAssetPath.substringAfterLast('/'),
                threshold = config.threshold,
                snrDb = noise.snrDb(rms),
            ).dropLast(1) + ",\"kind\":\"$kind\"}"
            File(dir, "manifest.jsonl").appendText(line + "\n", Charsets.UTF_8)
            val wavs = dir.listFiles { f -> f.name.endsWith(".wav") }?.sortedBy { it.name.substringAfter('-') }.orEmpty()
            store.filesToDelete(wavs).forEach { it.delete() }
            if (debugLogging) Log.d(TAG, "wake clip $kind ${bytes}B -> ${file.name}")
        } catch (e: Exception) {
            // Сбор данных не должен ронять детекцию: лог и дальше.
            Log.w(TAG, "wake clip capture failed", e)
        }
    }

    /**
     * Теневые записи: app-specific внешний каталог — другим приложениям недоступен, а владелец
     * забирает его по USB: adb pull /sdcard/Android/data/<пакет>/files/wake-data
     */
    private fun shadowDir(): File =
        context.getExternalFilesDir(SHADOW_DIR) ?: File(context.filesDir, SHADOW_DIR)

    /** Звучит ли сейчас музыка или видео (любое приложение). */
    private fun mediaPlaying(): Boolean =
        runCatching { (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive }.getOrDefault(false)

    /** Эхоподавление и шумоподавление сессии записи (без автоусиления — оно мешало бы детектору). */
    private fun attachEchoEffects(sessionId: Int): List<AudioEffect> {
        if (sessionId <= 0) return emptyList()
        val list = ArrayList<AudioEffect>(2)
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()?.let(list::add)
        }
        if (NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()?.let(list::add)
        }
        return list
    }

    private fun createAudioRecord(echoCancel: Boolean = false): AudioRecord? {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) return null
            AudioRecord(
                // Источник голосовой связи включает обработку под эхоподавление (музыка телефона).
                if (echoCancel) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, OpenWakeWordPipeline.CHUNK_SAMPLES * 8),
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "AudioRecord create denied (RECORD_AUDIO revoked?)", e)
            null
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord create failed", e)
            null
        }
    }

    private fun missingAssetPath(config: WakeWordConfig, e: IOException): String? {
        val msg = e.message ?: return null
        val paths = when (config.engine) {
            WakeEngineKind.PHRASE -> PhraseFrameDetector.ASSETS
            WakeEngineKind.LEGACY_OMNI, WakeEngineKind.TWO_STAGE, WakeEngineKind.OWNER ->
                listOf(config.modelAssetPath, config.melAssetPath, config.embeddingAssetPath)
        }
        return paths.firstOrNull { msg.contains(it) }
    }
}
