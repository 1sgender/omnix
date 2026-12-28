package com.omnix.assistant.voice.tts

import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.core.locale.SpeechLanguage
import com.omnix.assistant.domain.chat.PhoneOnlyText
import com.omnix.assistant.voice.offline.OfflineVoice
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.*
import javax.inject.Inject
import javax.inject.Singleton

sealed interface TtsState {
    data object Idle : TtsState
    data object Initializing : TtsState
    data object Ready : TtsState
    data object Speaking : TtsState
    data object Done : TtsState
    data object Error : TtsState
}

/**
 * Text-to-Speech Manager v2.0
 * 
 * Управляет синтезом речи с поддержкой:
 * - Настройки скорости и высоты голоса
 * - Очереди utterances
 * - Состояния воспроизведения через StateFlow
 * - Корректного shutdown при уничтожении
 */
@Singleton
class TextToSpeechManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val offlineVoice: OfflineVoice
) {
    companion object {
        private const val TAG = "TtsManager"
        private const val UTTERANCE_ID_PREFIX = "omnix_tts_"
        private const val INIT_TIMEOUT_MS = 4000L

        /**
         * EAR-MODE (audio focus): реакция на чужой audio focus. LOSS (фокус
         * забрали насовсем — навигация, другой плеер) — останавливаем речь;
         * LOSS_TRANSIENT / LOSS_TRANSIENT_CAN_DUCK (звонок ожидания, короткая
         * чужая подсказка) — продолжаем: прерывать шёпот перевода из-за
         * секундного чужого звука хуже, чем он его перекроет. JVM-тестируется
         * напрямую (TextToSpeechFocusPolicyTest).
         */
        enum class FocusReaction { STOP_SPEECH, CONTINUE }

        fun mapFocusChange(change: Int): FocusReaction =
            if (change == AudioManager.AUDIOFOCUS_LOSS) FocusReaction.STOP_SPEECH
            else FocusReaction.CONTINUE
    }

    private val audioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var holdingFocus = false

    /**
     * EAR-MODE: число не доигравших utterance. Фокус держим, пока > 0 —
     * QUEUE_ADD переводчика не должен терять duck между фразами диалога.
     */
    private val activeUtterances = java.util.concurrent.atomic.AtomicInteger(0)

    /** Предложение, которое звучит сейчас (субтитры голосового режима); null — тишина. */
    private val _spokenSentence = MutableStateFlow<String?>(null)
    val spokenSentence: StateFlow<String?> = _spokenSentence.asStateFlow()

    /**
     * Текст каждой фразы системного голоса (по позиции из onRangeStart находим предложение) и
     * признак конца ответа: «Done» — только когда договорена последняя фраза очереди.
     */
    private val utteranceTexts = PendingUtterances()

    private val disposed = java.util.concurrent.atomic.AtomicBoolean(false)

    // CR-13/CR-24: именованный SupervisorJob + CoroutineExceptionHandler,
    // чтобы можно было безопасно отменить scope на shutdown().
    private val ttsJob = SupervisorJob()
    private val exceptionHandler = CoroutineExceptionHandler { _, t ->
        Log.e(TAG, "uncaught exception in tts scope", t)
    }
    private val scope = CoroutineScope(
        Dispatchers.Main.immediate + ttsJob + exceptionHandler
    )

    private var tts: TextToSpeech? = null
    private var utteranceCounter = 0L
    private var initializationGeneration = 0L

    /**
     * CR-09: буфер для фразы, которая поступила до готовности движка. Играется
     * ровно один раз сразу после успешной инициализации.
     *
     * Структура: (text, speechRate, pitch, queueMode).
     */
    @Volatile
    private var pendingUtterance: PendingUtterance? = null

    /** CR-09: защита от гонок между concurrent speak()/init(). */
    private val speakMutex = Mutex()

    private val _ttsState = MutableStateFlow<TtsState>(TtsState.Idle)
    val ttsState: StateFlow<TtsState> = _ttsState.asStateFlow()

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    /**
     * Фразы, которые ждут, пока договорит другой голос. Свой офлайн-голос и системный играют
     * независимо: поставленные «в очередь» разным голосам, они зазвучали бы одновременно.
     */
    private val waiting = java.util.concurrent.ConcurrentLinkedDeque<PendingUtterance>()

    /** Язык ответа, который звучит сейчас. Меняется под [speakMutex]. */
    private var answerLanguage: AppLanguage? = null

    /** Последнюю фразу взял офлайн-голос (иначе системный). Меняется под [speakMutex]. */
    private var offlineTurn = false

    private data class PendingUtterance(
        val text: String,
        val speechRate: Float,
        val pitch: Float,
        val queueMode: Int,
        val stream: Int? = null,
        val language: AppLanguage
    )

    init {
        initializeTts()
    }

    private fun initializeTts() {
        if (_ttsState.value == TtsState.Initializing) return
        _ttsState.value = TtsState.Initializing
        val generation = ++initializationGeneration
        var candidate: TextToSpeech? = null

        // CR-09: таймаут инициализации — не молчим бесконечно.
        scope.launch {
            delay(INIT_TIMEOUT_MS)
            if (generation == initializationGeneration && _ttsState.value == TtsState.Initializing) {
                Log.e(TAG, "TTS init timed out after ${INIT_TIMEOUT_MS}ms")
                _isInitialized.value = false
                _ttsState.value = TtsState.Error
                // Сбрасываем pending, чтобы он не «завис» навечно.
                pendingUtterance = null
                waiting.clear()
                runCatching { candidate?.shutdown() }
                tts = null
            }
        }

        // Важно: присваиваем tts = candidate ДО того, как init-callback может
        // сработать (на некоторых версиях Android callback вызывается прямо из
        // конструктора TextToSpeech синхронно). Иначе configureTts()/drainPendingUtterance()
        // увидят tts == null и фраза будет потеряна / NPE.
        candidate = TextToSpeech(context) { status ->
            if (generation != initializationGeneration) {
                runCatching { candidate?.shutdown() }
                return@TextToSpeech
            }
            if (status == TextToSpeech.SUCCESS) {
                configureTts()
                _isInitialized.value = true
                _ttsState.value = TtsState.Ready
                Log.d(TAG, "TTS initialized successfully")
                // CR-09: если во время init пришла фраза — озвучиваем ровно один раз.
                scope.launch {
                    speakMutex.withLock { drainPendingUtterance() }
                }
            } else {
                _isInitialized.value = false
                _ttsState.value = TtsState.Error
                Log.e(TAG, "TTS initialization failed with status: $status")
                pendingUtterance = null
                waiting.clear()
            }
        }
        tts = candidate
    }

    /** CR-09: разыгрывает ровно один pending-utterance после успешного init. */
    private fun drainPendingUtterance() {
        val pending = pendingUtterance ?: return
        pendingUtterance = null
        Log.d(TAG, "Draining pending utterance after init (chars=${pending.text.length})")
        speakInternal(
            text = pending.text,
            speechRate = pending.speechRate,
            pitch = pending.pitch,
            queueMode = pending.queueMode,
            stream = pending.stream,
            language = pending.language
        )
    }

    private fun configureTts() {
        tts?.apply {
            applyAppLanguage(this, AppLanguage.current())
            
            // Listener для отслеживания состояния
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    _ttsState.value = TtsState.Speaking
                    utteranceId?.let { id -> utteranceTexts.textOf(id)?.let { _spokenSentence.value = SpokenSentence.at(it, 0) } }
                    Log.d(TAG, "TTS started: $utteranceId")
                }

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    val text = utteranceId?.let { utteranceTexts.textOf(it) } ?: return
                    val sentence = SpokenSentence.at(text, start)
                    if (sentence != _spokenSentence.value) _spokenSentence.value = sentence
                }

                override fun onDone(utteranceId: String?) {
                    // Ответ идёт по предложению: «Done» — только после последней фразы очереди,
                    // иначе оркестратор открывает микрофон, пока OMNIX ещё говорит.
                    if (utteranceTexts.finish(utteranceId) && !continueWaiting()) _ttsState.value = TtsState.Done
                    onUtteranceFinished()
                    Log.d(TAG, "TTS done: $utteranceId")
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    onSystemVoiceError(utteranceId)
                    Log.e(TAG, "TTS error: $utteranceId")
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    onSystemVoiceError(utteranceId)
                    Log.e(TAG, "TTS error: $utteranceId, code: $errorCode")
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    _ttsState.value = TtsState.Ready
                    onUtteranceFinished()
                    Log.d(TAG, "TTS stopped: $utteranceId, interrupted: $interrupted")
                }
            })
        }
    }

    /**
     * Озвучивает текст с заданными параметрами.
     *
     * CR-09: если движок ещё не готов, фраза сохраняется в pendingUtterance,
     * запускается (ре)инициализация, и после успешного init воспроизводится
     * РОВНО ОДИН РАЗ. Вместо silent-drop возвращаем TtsState.Error по таймауту.
     * Гонки между concurrent speak() исключены speakMutex.
     *
     * @param text Текст для озвучивания
     * @param speechRate Скорость речи (0.5 - 2.0, по умолчанию 1.0)
     * @param pitch Высота голоса (0.5 - 2.0, по умолчанию 1.0)
     * @param queueMode Режим очереди (FLUSH - прервать текущее, ADD - добавить в очередь)
     */
    fun speak(
        text: String,
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        // Аудиопоток вывода; null — поток движка по умолчанию. STREAM_VOICE_CALL
        // ведёт речь за коммуникационным устройством (переводчик «вслух на телефоне»).
        stream: Int? = null
    ) {
        if (disposed.get()) return
        if (text.isBlank()) {
            Log.w(TAG, "Empty text, skipping TTS")
            return
        }

        scope.launch {
            speakMutex.withLock {
                if (disposed.get()) return@withLock
                // Голос — по языку самого текста: ответ бывает не на языке интерфейса, а цитата
                // («Мама в Telegram: «Nirede sen?»») — не на языке ответа.
                val continues = queueMode == TextToSpeech.QUEUE_ADD && isBusy()
                val segments = VoiceSegments.next(PhoneOnlyText.plain(text), answerLanguage.takeIf { continues })
                answerLanguage = segments.firstOrNull()?.language
                val phrases = segments.mapIndexed { i, segment ->
                    PendingUtterance(
                        text = segment.text,
                        speechRate = speechRate,
                        pitch = pitch,
                        queueMode = if (i == 0) queueMode else TextToSpeech.QUEUE_ADD,
                        stream = stream,
                        language = segment.language
                    )
                }
                if (queueMode == TextToSpeech.QUEUE_FLUSH) waiting.clear()
                for (phrase in phrases) {
                    if (mustWait(phrase)) waiting.add(phrase) else speakNowLocked(phrase)
                }
            }
        }
    }

    /** Фраза в очередь другого голоса, пока этот ещё говорит, — ждёт в [waiting]. */
    private fun mustWait(phrase: PendingUtterance): Boolean {
        if (phrase.queueMode == TextToSpeech.QUEUE_FLUSH) return false
        if (waiting.isNotEmpty() || pendingUtterance != null) return true
        return activeUtterances.get() > 0 && offlineVoice.canSpeak(phrase.language) != offlineTurn
    }

    private fun speakNowLocked(phrase: PendingUtterance) {
        // Собственный офлайн-голос OMNIX: системный движок не нужен.
        offlineTurn = offlineVoice.canSpeak(phrase.language)
        with(phrase) {
            if (offlineTurn) speakOffline(text, speechRate, pitch, queueMode, stream, language)
            else speakWithSystemLocked(text, speechRate, pitch, queueMode, stream, language)
        }
    }

    /**
     * Голос договорил всё своё: очередь следующего.
     * @return false — ждать некому, ответ договорён целиком.
     */
    private fun continueWaiting(): Boolean {
        if (waiting.isEmpty()) return false
        scope.launch {
            speakMutex.withLock {
                var next = waiting.poll() ?: return@withLock
                val offline = offlineVoice.canSpeak(next.language)
                while (true) {
                    speakNowLocked(next)
                    val following = waiting.peek() ?: break
                    if (pendingUtterance != null || offlineVoice.canSpeak(following.language) != offline) break
                    next = waiting.poll() ?: break
                }
            }
        }
        return true
    }

    /** Системный голос Android. Вызывать под [speakMutex]. */
    private fun speakWithSystemLocked(
        text: String,
        speechRate: Float,
        pitch: Float,
        queueMode: Int,
        stream: Int?,
        language: AppLanguage
    ) {
        val engine = tts
        if (engine != null && _isInitialized.value && _ttsState.value !is TtsState.Initializing) {
            speakInternal(text, speechRate, pitch, queueMode, stream, language)
            return
        }
        // Движок не готов — сохраняем текст (последний вызов «выигрывает»),
        // (ре)стартуем init, после чего drainPendingUtterance() произнесёт его.
        Log.w(TAG, "TTS not ready — buffering utterance and (re)initializing")
        pendingUtterance = PendingUtterance(
            text = text,
            speechRate = speechRate.coerceIn(0.5f, 2.0f),
            pitch = pitch.coerceIn(0.5f, 2.0f),
            queueMode = queueMode,
            stream = stream,
            language = language
        )
        if (_ttsState.value == TtsState.Error || _ttsState.value == TtsState.Idle || tts == null) {
            initializeTts()
        }
    }

    /** Фраза сорвалась: остальное ещё можно договорить другим голосом. */
    private fun onSystemVoiceError(utteranceId: String?) {
        val last = utteranceTexts.finish(utteranceId)
        if (!last || !continueWaiting()) _ttsState.value = TtsState.Error
        onUtteranceFinished()
    }

    /** Число фраз офлайн-голоса, поставленных и ещё не завершённых. */
    private val offlineActive = java.util.concurrent.atomic.AtomicInteger(0)

    private fun speakOffline(
        text: String,
        speechRate: Float,
        pitch: Float,
        queueMode: Int,
        stream: Int?,
        language: AppLanguage
    ) {
        acquireFocusIfNeeded()
        activeUtterances.incrementAndGet()
        offlineActive.incrementAndGet()
        offlineVoice.speak(
            text = text,
            language = language,
            speed = speechRate,
            flush = queueMode == TextToSpeech.QUEUE_FLUSH,
            voiceCall = stream == AudioManager.STREAM_VOICE_CALL,
            listener = object : OfflineVoice.Listener {
                override fun onStart() {
                    _ttsState.value = TtsState.Speaking
                }

                override fun onSentence(text: String) {
                    _spokenSentence.value = text
                }

                override fun onFinished(completed: Boolean) {
                    if (offlineActive.decrementAndGet() <= 0) {
                        offlineActive.set(0)
                        if (!completed) _ttsState.value = TtsState.Ready
                        else if (!continueWaiting()) _ttsState.value = TtsState.Done
                    }
                    onUtteranceFinished()
                }

                override fun onUnavailable() {
                    // Свой голос не сказал ни звука — эту фразу (и следующие) говорит системный.
                    Log.w(TAG, "offline voice unavailable, falling back to system voice")
                    if (offlineActive.decrementAndGet() <= 0) offlineActive.set(0)
                    scope.launch {
                        speakMutex.withLock {
                            if (!disposed.get()) {
                                speakWithSystemLocked(text, speechRate, pitch, TextToSpeech.QUEUE_ADD, stream, language)
                            }
                        }
                        onUtteranceFinished()
                    }
                }
            }
        )
    }

    /** Собственный голос загружается, пока человек ещё говорит: первая фраза ждала его до секунды. */
    fun getReady() = offlineVoice.getReady(AppLanguage.current())

    /**
     * Голос на языке фразы (6 языков, см. [SpeechLanguage.voiceLanguageFor]); если движок его
     * не знает — русский, затем английский. Язык меняется от фразы к фразе, поэтому он
     * сверяется перед каждой.
     */
    private var appliedLanguage: AppLanguage? = null

    private fun applyAppLanguage(engine: TextToSpeech, language: AppLanguage) {
        if (language == appliedLanguage) return
        val locale = SpeechLanguage.ttsLocale(language) {
            engine.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE
        }
        engine.setLanguage(locale)
        appliedLanguage = language
        if (locale.language != language.code) {
            Log.w(TAG, "no ${language.code} voice, speaking ${locale.language}")
        }
    }

    /** Внутренний вызов speak, вызывается ТОЛЬКО когда движок гарантированно готов. */
    private fun speakInternal(
        text: String,
        speechRate: Float,
        pitch: Float,
        queueMode: Int,
        stream: Int?,
        language: AppLanguage
    ) {
        val engine = tts
        if (engine == null) {
            Log.e(TAG, "speakInternal: engine is null unexpectedly")
            _ttsState.value = TtsState.Error
            return
        }
        applyAppLanguage(engine, language)
        engine.setSpeechRate(speechRate.coerceIn(0.5f, 2.0f))
        engine.setPitch(pitch.coerceIn(0.5f, 2.0f))

        // EAR-MODE (audio focus): фокус запрашивается ДО старта звука — музыка
        // приглушается на время речи, а не играет поверх перевода/ответа.
        acquireFocusIfNeeded()
        val utteranceId = "${UTTERANCE_ID_PREFIX}${++utteranceCounter}"
        // QUEUE_FLUSH снимает с очереди прежние фразы: их callback может не прийти.
        if (queueMode == TextToSpeech.QUEUE_FLUSH) utteranceTexts.clear()
        utteranceTexts.add(utteranceId, text)
        // Счёт — до speak(): короткая фраза может закончиться (onDone) раньше, чем speak() вернётся.
        activeUtterances.incrementAndGet()
        val params = stream?.let { Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, it) } }
        val result = engine.speak(text, queueMode, params, utteranceId)
        if (result == TextToSpeech.ERROR) {
            Log.e(TAG, "TTS speak() returned error")
            utteranceTexts.finish(utteranceId)
            _ttsState.value = TtsState.Error
            onUtteranceFinished()
        }
    }

    /**
     * EAR-MODE: GAIN_TRANSIENT_MAY_DUCK + USAGE_ASSISTANT — музыка duck-ится
     * на время речи и продолжается после. Не owns-фокус, если уже держим.
     */
    private fun acquireFocusIfNeeded() {
        if (holdingFocus) return
        val am = audioManager ?: return
        val request = focusRequest ?: AudioFocusRequest.Builder(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        ).setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        ).setOnAudioFocusChangeListener(::onFocusChange).build()
            .also { focusRequest = it }
        holdingFocus = try {
            am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (e: Exception) {
            Log.w(TAG, "requestAudioFocus failed — играем без фокуса", e)
            false
        }
    }

    private fun releaseFocusIfIdle() {
        if (!holdingFocus) return
        if (activeUtterances.get() > 0) return
        abandonFocus()
    }

    private fun abandonFocus() {
        holdingFocus = false
        val am = audioManager
        val request = focusRequest
        if (am != null && request != null) {
            runCatching { am.abandonAudioFocusRequest(request) }
                .onFailure { Log.w(TAG, "abandonAudioFocusRequest failed", it) }
        }
    }

    private fun onFocusChange(change: Int) {
        when (mapFocusChange(change)) {
            // Чужой фокус забрал эфир насовсем — молчим, не переговариваемся.
            FocusReaction.STOP_SPEECH -> stop()
            FocusReaction.CONTINUE -> Unit
        }
    }

    /** Терминальный callback одного utterance: done / error / stop. */
    private fun onUtteranceFinished() {
        if (activeUtterances.decrementAndGet() <= 0) {
            activeUtterances.set(0)
            if (waiting.isNotEmpty()) return
            _spokenSentence.value = null
            releaseFocusIfIdle()
        }
    }

    /**
     * Добавляет текст в очередь озвучивания (не прерывает текущее)
     */
    fun speakQueued(text: String, speechRate: Float = 1.0f, pitch: Float = 1.0f, stream: Int? = null) {
        speak(text, speechRate, pitch, TextToSpeech.QUEUE_ADD, stream)
    }

    /**
     * Останавливает текущее воспроизведение.
     * CR-09: также сбрасывает pendingUtterance, чтобы не всплыл отменённый текст.
     */
    fun stop() {
        if (disposed.get()) return
        scope.launch {
            speakMutex.withLock {
                pendingUtterance = null
                waiting.clear()
                tts?.stop()
                offlineVoice.stop()
                // EAR-MODE: tts.stop() шлёт onStop только для ГОВОРЯЩЕЙ фразы —
                // стоявшие в очереди (QUEUE_ADD) не принесут callback, поэтому
                // счётчик активных фраз сбрасываем принудительно.
                activeUtterances.set(0)
                utteranceTexts.clear()
                _spokenSentence.value = null
                releaseFocusIfIdle()
                if (_isInitialized.value) {
                    _ttsState.value = TtsState.Ready
                }
            }
        }
    }

    /**
     * Синтезатор занят в широком смысле: играет, синтезирует офлайн либо в очереди
     * есть невыданные фразы. Нужен стражу субтитров: [isSpeaking] видит офлайн-голос
     * только после первого звука.
     */
    fun isBusy(): Boolean = !disposed.get() && (activeUtterances.get() > 0 || waiting.isNotEmpty() || isSpeaking())

    /** Проверяет, идёт ли сейчас воспроизведение. */
    fun isSpeaking(): Boolean {
        return if (disposed.get()) false else tts?.isSpeaking == true || offlineActive.get() > 0
    }

    /**
     * Полное освобождение ресурсов TTS.
     * ОБЯЗАТЕЛЬНО вызывать при уничтожении сервиса/активности!
     * Идемпотентен.
     */
    fun shutdown() {
        if (!disposed.compareAndSet(false, true)) return
        Log.d(TAG, "Shutting down TTS")
        initializationGeneration++
        pendingUtterance = null
        waiting.clear()
        abandonFocus() // EAR-MODE: не держим audio focus после уничтожения движка
        activeUtterances.set(0)
        utteranceTexts.clear()
        ttsJob.cancel()
        try {
            offlineVoice.stop()
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            Log.e(TAG, "Error shutting down TTS", e)
        } finally {
            tts = null
            _isInitialized.value = false
            _ttsState.value = TtsState.Idle
        }
    }

    /**
     * Перезапуск TTS (например, после ошибки)
     */
    fun restart() {
        shutdown()
        initializeTts()
    }

    /**
     * Устанавливает язык TTS
     */
    fun setLanguage(locale: Locale): Boolean {
        val result = tts?.setLanguage(locale)
        return result != TextToSpeech.LANG_MISSING_DATA && 
               result != TextToSpeech.LANG_NOT_SUPPORTED
    }
}
