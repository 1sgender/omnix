package com.omnix.assistant.voice.stt

import com.omnix.assistant.core.locale.SpeechLanguage
import com.omnix.assistant.R
import com.omnix.assistant.voice.offline.LocalSpeechRecognizer
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SpeechRecognitionEvent {
    data object Idle : SpeechRecognitionEvent
    data object ReadyForSpeech : SpeechRecognitionEvent

    /** [quietMs] — сколько человек молчит после этих слов, 0 — ещё говорит; null — распознаватель (Android) не сообщает. */
    data class PartialResult(val partialText: String, val quietMs: Int? = null) : SpeechRecognitionEvent
    data class FinalResult(val recognizedText: String) : SpeechRecognitionEvent

    /**
     * Не data class намеренно: [SpeechRecognizerManager.speechState] — StateFlow, он не отдаёт
     * значение, равное предыдущему. Ошибки до onReadyForSpeech (5, 8, 12/13) повторяются один в
     * один, и вторая не доходила до оркестратора — OMNIX навсегда оставался в «Слушаю».
     * Каждая ошибка — отдельное событие (равенство по ссылке).
     */
    class RecognitionError(val errorMessage: String, val errorCode: Int) : SpeechRecognitionEvent {
        /** Человек просто ничего не сказал: сообщать не о чем. */
        val heardNothing: Boolean
            get() = errorCode == SpeechRecognizer.ERROR_NO_MATCH || errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

        override fun toString(): String = "RecognitionError(errorCode=$errorCode)"
    }
}

/**
 * SpeechRecognizerManager v4.0 (CR-08: generation/session для защиты от stale callbacks).
 *
 * Вместо пересоздания SpeechRecognizer на каждый startListening мы держим один
 * экземпляр (recreating создаёт lifecycle-race, когда callback старой сессии
 * прилетает ПОСЛЕ старта новой).
 *
 * Для защиты от stale callbacks введён [sessionId] — поколение (generation):
 * каждый вызов startListening инкрементирует поколение; любой callback проверяет,
 * что он принадлежит текущему поколению — если нет, молча игнорируется.
 *
 * restart (непрерывный режим переводчика) происходит ровно из одного места —
 * [scheduleContinuousRestart], и тоже переиспользует тот же recognizer.
 */
@Singleton
class SpeechRecognizerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val serverCapture: ServerSpeechCapture,
    private val local: LocalSpeechRecognizer,
    private val hints: AsrHintsProvider
) : RecognitionListener {

    /** Бип распознавателя Google в начале и конце прослушивания глушится (просьба владельца 2026-11-30). */
    private val beepMuter = RecognizerBeepMuter(context)

    companion object {
        private const val TAG = "SpeechRecognizerManager"

        /** Silence floor of SpeechRecognizer.onRmsChanged, in dB. */
        private const val RMS_FLOOR_DB = -2f

        /** Loud-speech ceiling of SpeechRecognizer.onRmsChanged, in dB. */
        private const val RMS_CEILING_DB = 10f

        /**
         * Терпеливое ожидание конца фразы: Android по умолчанию режет речь на паузе
         * около 0,5-1 с, а человек думает вслух («напомни... в шесть... позвонить маме»).
         * Ниже значения, которые распознаватель получает в EXTRA_SPEECH_INPUT_*.
         */
        const val COMPLETE_SILENCE_MS = 2_200L

        /** Частота нашего звука для EXTRA_AUDIO_SOURCE (как у LiveAudioCapture). */
        private const val AUDIO_SOURCE_RATE = 16_000
        const val POSSIBLY_COMPLETE_SILENCE_MS = 1_800L
    }

    private val disposed = AtomicBoolean(false)

    /**
     * CR-08: поколение сессии. Инкрементируется при каждом startListening и при
     * destroy; все callbacks сверяются с текущим значением.
     */
    private val generation = AtomicInteger(0)

    private var recognizer: SpeechRecognizer? = null
    private val _speechState = MutableStateFlow<SpeechRecognitionEvent>(SpeechRecognitionEvent.Idle)
    val speechState: StateFlow<SpeechRecognitionEvent> = _speechState.asStateFlow()

    /**
     * Live microphone amplitude, normalised to 0..1.
     *
     * The recogniser reports RMS in dB, roughly within [-2, 10]. The UI Core is
     * audio-reactive (specification §16) and must be driven by a real signal —
     * never by a timer or a placeholder — so the value is published here and
     * reset to 0 whenever recognition stops.
     */
    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    @Volatile
    private var isListening = false

    @Volatile
    private var isContinuousMode = false

    /** Прослушивание начал чат ([startDictation]). */
    @Volatile
    private var dictation = false

    /** «Готово»: дослушивать паузу не нужно ([finishListening]). */
    @Volatile
    private var finishRequested = false

    /** Человек диктует текст в чат: слово «Омни» в нём не вызывает ассистента. */
    val isDictating: Boolean get() = dictation && isListening
    private var currentLanguageTag = SpeechLanguage.recognitionTag()

    /**
     * Свой источник звука (синхронный перевод, Android 13+): на каждую сессию распознавания
     * даёт новый канал с нашим звуком вместо микрофона. null — распознаватель слушает сам.
     */
    @Volatile
    private var audioSourceProvider: (() -> ParcelFileDescriptor?)? = null

    /** Наш конец канала текущей сессии: закрываем, когда сессия сменилась. */
    private var currentAudioSource: ParcelFileDescriptor? = null

    private val exceptionHandler = CoroutineExceptionHandler { _, t ->
        if (t is CancellationException) throw t
        Log.e(TAG, "uncaught exception in stt scope", t)
    }
    private val sttJob = SupervisorJob()
    private val scope = CoroutineScope(
        Dispatchers.Main.immediate + sttJob + exceptionHandler
    )
    private var restartJob: Job? = null
    private var serverJob: Job? = null
    private var startMutex = Any() // грубая синхронизация start/stop.

    /** Убеждаемся, что recognizer существует и слушатель назначен. */
    private fun ensureRecognizer(): SpeechRecognizer? {
        if (disposed.get()) return null
        recognizer?.let { return it }
        return try {
            SpeechRecognizer.createSpeechRecognizer(context).also {
                it.setRecognitionListener(this)
                recognizer = it
            }
        } catch (t: Throwable) {
            Log.e(TAG, "ensureRecognizer: не удалось создать", t)
            null
        }
    }

    /** Язык по умолчанию — язык приложения (решение владельца: 6 языков). */
    fun startListening(
        languageTag: String = SpeechLanguage.recognitionTag(),
        continuous: Boolean = false,
        audioSource: (() -> ParcelFileDescriptor?)? = null
    ) {
        synchronized(startMutex) {
            if (disposed.get()) return

            // Отменяем запланированный restart, чтобы старт был единственным
            // источником truth.
            restartJob?.cancel()
            restartJob = null

            // Если уже слушаем — останавливаем текущее распознавание через
            // recognizer, НЕ уничтожая его и инкрементируя поколение, чтобы
            // stale callbacks от него были проигнорированы.
            cancelCurrentRecognitionLocked()

            isContinuousMode = continuous
            dictation = false
            currentLanguageTag = languageTag
            audioSourceProvider = audioSource

            // Туркменского у распознавателя Android нет, а русскую речь своя модель понимает не
            // хуже и без бипа: такие фразы слушает OMNIX.
            // Явно заданный другой язык (речь собеседника в синхронном переводе) слушает Android:
            // серверный путь не даёт промежуточного текста.
            if (RecognitionRouting.ownCapture(
                    languageTag = languageTag,
                    appTag = SpeechLanguage.recognitionTag(),
                    usesOwnRecognizer = listensItself(),
                    hasAudioSource = audioSource != null,
                    continuous = continuous
                )
            ) {
                // Фраза, которой перебили OMNIX (Android 13+): звук идёт каналом от слушателя
                // перебивания. Раньше его слушал распознаватель Android по-русски, и туркменские
                // «Dur», «Bes» не останавливали ответ.
                val pipe = audioSource?.invoke()?.also { currentAudioSource = it }
                startServerListening(continuous, audioSource = pipe)
                return
            }

            val rec = ensureRecognizer()
            if (rec == null) {
                isListening = false
                _speechState.value = SpeechRecognitionEvent.RecognitionError(
                    context.getString(R.string.ne_udalos_otkryt_mikrofon), -1
                )
                return
            }

            val session = generation.incrementAndGet()
            // Имена контактов подтянутся в кэш для следующей фразы (чтение вне главного потока).
            scope.launch { hints.refreshIfStale() }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                if (languageTag != "auto") {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                }
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, COMPLETE_SILENCE_MS)
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                    POSSIBLY_COMPLETE_SILENCE_MS
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putStringArrayListExtra(
                        RecognizerIntent.EXTRA_BIASING_STRINGS,
                        ArrayList(hints.cachedBiasing())
                    )
                    audioSource?.invoke()?.let { pfd ->
                        currentAudioSource = pfd
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AUDIO_SOURCE_RATE)
                    }
                }
            }

            isListening = true
            try {
                beepMuter.mute()
                rec.startListening(intent)
                Log.d(TAG, "startListening session=$session continuous=$continuous lang=$languageTag")
            } catch (t: Throwable) {
                isListening = false
                Log.e(TAG, "startListening: recognizer rejected start", t)
                _speechState.value = SpeechRecognitionEvent.RecognitionError(
                    context.getString(R.string.ne_udalos_otkryt_mikrofon), -1
                )
            }
        }
    }

    /**
     * Голосовой ввод в чате. Язык, который OMNIX слушает сам, слушается до [finishListening]: в
     * событиях — всё сказанное с начала. Распознаватель Google пищит на каждой фразе, поэтому с
     * ним ввод кончается вместе с фразой.
     */
    fun startDictation() {
        synchronized(startMutex) {
            if (disposed.get()) return
            if (listensItself()) {
                restartJob?.cancel()
                restartJob = null
                cancelCurrentRecognitionLocked()
                isContinuousMode = false
                audioSourceProvider = null
                startServerListening(continuous = false, dictate = true)
            } else {
                startListening()
            }
            dictation = true
        }
    }

    /** Человек закончил говорить. Последние слова придут обычным результатом; false — ждать нечего. */
    fun finishListening(): Boolean = synchronized(startMutex) {
        isContinuousMode = false
        if (!isListening) return@synchronized false
        finishRequested = true
        if (serverJob?.isActive != true) runCatching { recognizer?.stopListening() }
        true
    }

    /** Язык приложения слушает OMNIX, а не распознаватель Android. */
    private fun listensItself(): Boolean =
        SpeechLanguage.usesServerRecognition(russianModel = local.gigaAmReady(), online = ::isOnline)

    /** Есть ли сейчас интернет (для выбора распознавателя русского). */
    private fun isOnline(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(true)

    /** Одна фраза через сервер: слушаем сами, отправляем в Whisper, отдаём как обычный результат. */
    private fun startServerListening(
        continuous: Boolean,
        languageHint: String = SpeechLanguage.serverHint(),
        audioSource: ParcelFileDescriptor? = null,
        dictate: Boolean = false
    ) {
        val session = generation.incrementAndGet()
        isListening = true
        finishRequested = false
        _speechState.value = SpeechRecognitionEvent.ReadyForSpeech
        // Имена контактов для пост-коррекции результата (только в памяти телефона).
        scope.launch { hints.refreshIfStale() }
        val onLevel: (Float) -> Unit = { if (isCurrentSession(session)) _audioLevel.value = it }
        val onWords: (String, Int?) -> Unit = { text, quietMs ->
            if (isCurrentSession(session)) _speechState.value = SpeechRecognitionEvent.PartialResult(corrected(text), quietMs)
        }
        serverJob = scope.launch {
            val outcome = if (dictate) {
                serverCapture.dictate(languageHint, onLevel, { onWords(it, null) }, finished = { finishRequested })
            } else {
                serverCapture.listen(
                    languageHint,
                    prompt = AsrContextHints.serverPrompt(),
                    onLevel = onLevel,
                    onWords = onWords,
                    audioSource = audioSource
                )
            }
            if (!isCurrentSession(session)) return@launch
            isListening = false
            _audioLevel.value = 0f
            when (outcome) {
                is ServerSpeechCapture.Outcome.Heard -> {
                    _speechState.value = finalResult(outcome.text)
                    if (isContinuousMode) scheduleContinuousRestart(30)
                }
                ServerSpeechCapture.Outcome.Silence -> {
                    if (continuous && isContinuousMode) {
                        scheduleContinuousRestart(50)
                    } else {
                        _speechState.value = SpeechRecognitionEvent.RecognitionError(
                            context.getString(R.string.vy_nichego_ne_skazali), SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        )
                    }
                }
                ServerSpeechCapture.Outcome.OnDeviceModelMissing -> {
                    _speechState.value = SpeechRecognitionEvent.RecognitionError(
                        context.getString(R.string.tk_model_downloading), -1
                    )
                }
                ServerSpeechCapture.Outcome.MicrophoneBusy -> {
                    _speechState.value = SpeechRecognitionEvent.RecognitionError(
                        context.getString(R.string.ne_udalos_otkryt_mikrofon), -1
                    )
                }
                is ServerSpeechCapture.Outcome.Failed -> {
                    _speechState.value = SpeechRecognitionEvent.RecognitionError(
                        outcome.message.ifBlank { context.getString(R.string.net_podklyucheniya_k_internetu) },
                        SpeechRecognizer.ERROR_NETWORK
                    )
                }
            }
        }
    }

    /**
     * Полный останов: завершает Continuous режим, отменяет restart-job,
     * останавливает текущее распознавание (но не уничтожает recognizer,
     * он может быть переиспользован следующим startListening).
     */
    fun stopListening() {
        synchronized(startMutex) {
            isContinuousMode = false
            audioSourceProvider = null
            restartJob?.cancel()
            restartJob = null
            cancelCurrentRecognitionLocked()
        }
        beepMuter.unmute()
    }

    /** Через сколько станет слышен свой сигнал: на время бипа Google музыка приглушена. */
    fun soundBackInMs(): Long = beepMuter.musicBackInMs()

    /** Уничтожение менеджера: закрывает recognizer, отменяет scope. Идемпотентно. */
    fun destroy() {
        if (!disposed.compareAndSet(false, true)) return
        Log.d(TAG, "destroy: releasing speech recognizer")
        synchronized(startMutex) {
            restartJob?.cancel()
            restartJob = null
            isContinuousMode = false
            cancelCurrentRecognitionLocked()
            val rec = recognizer
            recognizer = null
            if (rec != null) {
                runCatching { rec.destroy() }
                    .onFailure { Log.w(TAG, "destroy: recognizer.destroy() failed", it) }
            }
        }
        sttJob.cancel()
        _speechState.value = SpeechRecognitionEvent.Idle
        _audioLevel.value = 0f
    }

    /**
     * Останавливает текущее распознавание, не трогая recognizer. Вызывать
     * под [startMutex].
     */
    private fun cancelCurrentRecognitionLocked() {
        val wasListening = isListening
        serverJob?.cancel()
        serverJob = null
        isListening = false
        _audioLevel.value = 0f
        // Инкремент поколения: все долетевшие callbacks от текущей сессии
        // будут молча проигнорированы.
        generation.incrementAndGet()
        currentAudioSource?.let { runCatching { it.close() } }
        currentAudioSource = null
        val rec = recognizer ?: return
        // Распознаватель простаивает (прошлая фраза закончилась onResults/onError): отменять
        // нечего. Сервис Google выполнял такой cancel() уже ПОСЛЕ следующего startListening
        // и убивал новую сессию с ERROR_CLIENT (5) — окно продолжения закрывалось сразу после
        // ответа, а после «Омни» команда терялась (logcat владельца 2026-12-07:
        // «#cancel … User cancelled» → «Speech recognition error code: 5»).
        if (!wasListening) return
        try {
            // stopListening может бросить если recognizer не слушает.
            runCatching { rec.stopListening() }
            runCatching { rec.cancel() }
        } catch (t: Throwable) {
            Log.w(TAG, "cancelCurrentRecognition: сбой остановки", t)
        }
    }

    // --------------------------------------------------------- RecognitionListener

    private fun isCurrentSession(session: Int): Boolean {
        // Колбэчи могут прийти из старой сессии после того, как startListening
        // или destroy уже переключили поколение.
        return !disposed.get() && session == generation.get()
    }

    override fun onReadyForSpeech(params: Bundle?) {
        val session = generation.get()
        if (!isCurrentSession(session)) return
        _speechState.value = SpeechRecognitionEvent.ReadyForSpeech
        beepMuter.unmuteAfter(RecognizerBeepMuter.AFTER_EVENT_MS)
    }

    override fun onBeginningOfSpeech() { /* no-op; guarded via onReady */ }

    override fun onRmsChanged(rmsdB: Float) {
        val session = generation.get()
        if (!isCurrentSession(session)) return
        // SpeechRecognizer reports roughly -2 dB (silence) to 10 dB (loud).
        _audioLevel.value = ((rmsdB - RMS_FLOOR_DB) / (RMS_CEILING_DB - RMS_FLOOR_DB))
            .coerceIn(0f, 1f)
    }

    override fun onBufferReceived(buffer: ByteArray?) {}

    // Решения принимаем в onResults / onError; здесь только глушим бип конца прослушивания.
    override fun onEndOfSpeech() {
        if (isCurrentSession(generation.get())) beepMuter.mute()
    }

    override fun onError(error: Int) {
        val session = generation.get()
        if (!isCurrentSession(session)) {
            Log.d(TAG, "onError discarded (stale session=$session current=${generation.get()} error=$error)")
            return
        }
        Log.w(TAG, "Speech recognition error code: $error")
        beepMuter.unmuteAfter(RecognizerBeepMuter.AFTER_EVENT_MS)

        // Нет интернета, а на телефоне есть своя модель языка — слушаем ею (офлайн).
        if (isNetworkError(error)) {
            val hint = currentLanguageTag.substringBefore('-')
            if (local.isReady(hint)) {
                Log.d(TAG, "network error — switching to on-device recognition ($hint)")
                startServerListening(isContinuousMode, hint)
                return
            }
        }

        isListening = false
        _audioLevel.value = 0f

        if (isContinuousMode && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
            // Непрерывный режим: пауза собеседника — не конец сессии.
            scheduleContinuousRestart(50)
            return
        }

        val friendlyMessage = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH -> context.getString(R.string.ya_ne_rasslyshal_zapros)
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> context.getString(R.string.vy_nichego_ne_skazali)
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> context.getString(R.string.net_podklyucheniya_k_internetu)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> context.getString(R.string.net_razresheniya_na_mikrofon)
            else -> context.getString(R.string.oshibka_raspoznavaniya_rechi, error)
        }
        _speechState.value = SpeechRecognitionEvent.RecognitionError(friendlyMessage, error)
    }

    override fun onResults(results: Bundle?) {
        val session = generation.get()
        if (!isCurrentSession(session)) {
            Log.d(TAG, "onResults discarded (stale session=$session current=${generation.get()})")
            return
        }
        beepMuter.unmuteAfter(RecognizerBeepMuter.AFTER_EVENT_MS)

        isListening = false
        _audioLevel.value = 0f
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val best = matches?.firstOrNull()?.trim().orEmpty()

        if (best.isNotEmpty()) {
            _speechState.value = finalResult(best)
        }

        if (isContinuousMode) {
            scheduleContinuousRestart(30)
        } else if (best.isEmpty()) {
            // Пустой результат — тоже конец фразы: без события оркестратор ждал бы вечно.
            _speechState.value = SpeechRecognitionEvent.RecognitionError(
                context.getString(R.string.ya_ne_rasslyshal_zapros), SpeechRecognizer.ERROR_NO_MATCH
            )
        }
    }

    /**
     * Единая точка выхода финального текста всех движков (Android, сервер, телефон):
     * здесь он проходит пост-коррекцию [AsrPostProcessor]. Её результат читают и
     * оркестратор голосового ассистента, и диктовка в чате.
     */
    private fun finalResult(text: String) = SpeechRecognitionEvent.FinalResult(corrected(text))

    private fun corrected(text: String): String = AsrHintCorrector.correct(
        AsrPostProcessor.process(text),
        hints.cachedContactNames(),
        AsrContextHints.APP_WORDS
    )

    private fun isNetworkError(error: Int): Boolean =
        error == SpeechRecognizer.ERROR_NETWORK ||
            error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
            error == SpeechRecognizer.ERROR_SERVER

    private fun scheduleContinuousRestart(delayMs: Long) {
        if (disposed.get()) return
        restartJob?.cancel()
        restartJob = scope.launch {
            delay(delayMs)
            if (!isContinuousMode || disposed.get()) return@launch
            restartJob = null
            // Синхронный перезапуск; не трогаем сам recognizer — только
            // startListening на текущем экземпляре.
            startListening(currentLanguageTag, continuous = true, audioSource = audioSourceProvider)
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val session = generation.get()
        if (!isCurrentSession(session)) return
        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val partial = matches?.firstOrNull()?.trim().orEmpty()
        if (partial.isNotEmpty()) {
            _speechState.value = SpeechRecognitionEvent.PartialResult(partial)
        }
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}
}
