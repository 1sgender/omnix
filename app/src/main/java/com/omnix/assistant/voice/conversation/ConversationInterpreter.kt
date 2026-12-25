package com.omnix.assistant.voice.conversation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.omnix.assistant.R
import com.omnix.assistant.agent.translator.InterpreterContext
import com.omnix.assistant.agent.translator.LiveInterpretCommand
import com.omnix.assistant.agent.translator.LiveTranslatorEngine
import com.omnix.assistant.agent.translator.TranslationResult
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.data.remote.OmnixApiClient
import com.omnix.assistant.data.remote.SttResultDto
import com.omnix.assistant.voice.audio.BluetoothAudioRouter
import com.omnix.assistant.voice.audio.SpeechUpload
import com.omnix.assistant.voice.offline.LocalSpeechRecognizer
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import com.omnix.assistant.voice.stt.RecognitionRouting
import com.omnix.assistant.voice.stt.SpokenLanguageDetector
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

/** Одна реплика разговора: кто сказал, что и как это перевели. */
data class ConversationLine(
    val id: Long,
    val speaker: Speaker,
    val original: String,
    val translated: String,
    val sourceLang: String,
    val targetLang: String,
    /** false — перевод не получился, в [translated] причина. */
    val translatedOk: Boolean = true,
    /** false — для языка нет голоса, перевод только на экране. */
    val spoken: Boolean = true
)

data class ConversationState(
    val running: Boolean = false,
    /** Идёт фраза — экран показывает «слушаю». */
    val hearing: Boolean = false,
    /** Фраза распознаётся и переводится. */
    val working: Boolean = false,
    val myLanguage: String = "ru",
    /** null — язык собеседника определится по его первой фразе. */
    val theirLanguage: String? = null,
    /** Ухо собеседника; моё — другое. */
    val theirEar: Ear = Ear.RIGHT,
    val lines: List<ConversationLine> = emptyList(),
    /** Сервер не отвечает, а языка собеседника на телефоне нет — экран предлагает скачать. */
    val pack: SpeechPackUi? = null,
    /** Почему тихо: микрофон занят или фраза не распозналась (сеть, лимит). */
    val problem: ConversationProblem? = null,
    /** Текст ошибки сервера для [ConversationProblem.RECOGNITION]. */
    val problemDetail: String? = null
)

/** Карточка «скачайте язык»: [language] — код языка собеседника. */
data class SpeechPackUi(
    val language: String,
    val downloading: Boolean = false,
    /** Проценты загрузки, если система их сообщает. */
    val progress: Int? = null,
    /** Скачать кнопкой не вышло — экран объясняет, как через настройки. */
    val failed: Boolean = false
)

enum class ConversationProblem { MICROPHONE, PERMISSION, RECOGNITION }

/**
 * Переводчик «один наушник» (17.12; раньше — по наушнику на каждого, но без прошивки
 * наушников раздельный звук работал плохо). Наушник у владельца. Микрофон телефона
 * слушает обоих, сервер распознаёт фразу и называет язык (туркменскую — только сам телефон,
 * см. [PhraseRoute]), OMNIX понимает, кто говорит, и переводит только собеседника — владельцу в наушник. Речь владельца не переводится
 * (двусторонний режим выключен 17.12 до прошивки наушников).
 *
 * Микрофон слушает и пока звучит перевод: собеседник не ждёт, пока OMNIX договорит, и раньше
 * его следующая фраза терялась целиком (проверка 17.12). Перевод, услышанный телефоном, звучит
 * на моём языке — такую фразу переводчик пропускает, обратно она не переводится.
 *
 * Микрофон всегда свой и не прерывается (25.12). Распознаватель Google, который слушал сам,
 * в тишине и на тихом звуке перезапускался без конца, каждый раз с бипом, и не переводил ничего.
 */
class ConversationInterpreter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: OmnixApiClient,
    private val translator: LiveTranslatorEngine,
    private val audioRouter: BluetoothAudioRouter,
    private val speechModels: OfflineSpeechModelStore,
    private val localSpeech: LocalSpeechRecognizer,
    private val languageDetector: SpokenLanguageDetector
) {
    private val _state = MutableStateFlow(
        TranslatorLanguagePrefs.load(context).let { saved ->
            ConversationState(myLanguage = saved.myLanguage, theirLanguage = saved.theirLanguage, theirEar = saved.theirEar)
        }
    )
    val state: StateFlow<ConversationState> = _state.asStateFlow()

    private var captureJob: Job? = null
    private var workJob: Job? = null
    private var player: EarSplitPlayer? = null
    private var resolver = SpeakerResolver(_state.value.myLanguage, _state.value.theirLanguage)

    /** «Перевод в наушники» включён; без наушников перевод всё равно звучит вслух. */
    @Volatile
    private var splitEars = true
    private var nextId = 0L

    fun configure(myLanguage: String, theirLanguage: String?, theirEar: Ear) {
        _state.update { it.copy(myLanguage = myLanguage, theirLanguage = theirLanguage, theirEar = theirEar, pack = null) }
        resolver = SpeakerResolver(myLanguage, theirLanguage)
        // Язык, определённый по первой фразе, не сохраняется: «Определю сам» остаётся выбором.
        TranslatorLanguagePrefs.saveLanguages(context, myLanguage, theirLanguage)
    }

    fun setSplitEars(enabled: Boolean) {
        splitEars = enabled
    }

    fun swapEars() {
        _state.update { it.copy(theirEar = it.theirEar.other) }
        TranslatorLanguagePrefs.saveEar(context, _state.value.theirEar)
    }

    fun start(scope: CoroutineScope) {
        if (_state.value.running) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _state.update { it.copy(problem = ConversationProblem.PERMISSION, problemDetail = null) }
            return
        }
        val current = _state.value
        resolver = SpeakerResolver(current.myLanguage, current.theirLanguage)
        // Звук перевода — стерео по A2DP; режим гарнитуры (SCO) это ломает.
        audioRouter.routeAudioToSpeaker()
        // Прошлый запуск мог закончиться сам (микрофон отказал) без stop().
        player?.release()
        player = EarSplitPlayer(context, TranslatorOwnVoice(speechModels))
        // Прошлый запуск мог закончиться сам: его задачи не должны жить рядом с новыми.
        captureJob?.cancel()
        workJob?.cancel()
        // Без предела: при речи без пауз фразы не выбрасываются, а ждут своей очереди.
        val phrases = Channel<ShortArray>(Channel.UNLIMITED)
        runScope = scope
        busy.set(0)
        phoneFirstUntil = 0L
        _state.update { it.copy(running = true, problem = null, problemDetail = null, pack = null) }
        workJob = scope.launch(Dispatchers.IO) { work(phrases) }
        prepareOnDevice(current.theirLanguage)
        prewarmPhone(scope)
        captureJob = scope.launch(Dispatchers.IO) { capture(phrases) }
    }

    fun stop() {
        captureJob?.cancel()
        workJob?.cancel()
        captureJob = null
        workJob = null
        player?.release()
        player = null
        _state.update { it.copy(running = false, hearing = false, working = false) }
    }

    private val packs = SpeechPacks(context)
    private val packScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Сервер не ответил, а языка собеседника на телефоне нет: приложение само просит его скачать и
     * объясняет зачем (17.12, просьба владельца). Пока связь есть, карточка никому не нужна.
     */
    private fun offerPack(language: String) {
        val tag = SpeechPacks.tagFor(language) ?: return
        packScope.launch {
            val status = packs.status(tag)
            if (resolver.theirs != language) return@launch
            _state.update {
                it.copy(
                    pack = when (status) {
                        SpeechPackStatus.NOT_INSTALLED -> it.pack?.takeIf { p -> p.language == language } ?: SpeechPackUi(language)
                        SpeechPackStatus.DOWNLOADING -> SpeechPackUi(language, downloading = true)
                        else -> null
                    }
                )
            }
        }
    }

    /** Кнопка «Скачать»: язык качается прямо отсюда. */
    fun downloadPack() {
        val pack = _state.value.pack ?: return
        val tag = SpeechPacks.tagFor(pack.language) ?: return
        _state.update { it.copy(pack = pack.copy(downloading = true, progress = null, failed = false)) }
        packs.download(
            tag,
            onPercent = { percent ->
                _state.update { st -> st.pack?.let { st.copy(pack = it.copy(progress = percent)) } ?: st }
            },
            onDone = { ok ->
                if (!ok) {
                    _state.update { it.copy(pack = pack.copy(downloading = false, failed = true)) }
                } else {
                    packScope.launch { waitForPack(tag) }
                }
            }
        )
    }

    /** Система качает язык в фоне: ждём, пока он появится, и убираем карточку. */
    private suspend fun waitForPack(tag: String) {
        repeat(PACK_POLLS) {
            if (packs.status(tag) == SpeechPackStatus.INSTALLED) {
                _state.update { it.copy(pack = null) }
                Log.i(TAG, "language pack installed: $tag")
                return
            }
            kotlinx.coroutines.delay(PACK_POLL_MS)
        }
        _state.update { st -> st.pack?.let { st.copy(pack = it.copy(downloading = false, failed = true)) } ?: st }
    }

    private var runScope: CoroutineScope? = null
    private val phraseOnPhone = PhraseOnPhone(context)

    /** До этого времени фразу сначала разбирает телефон: сервер только что не ответил. */
    @Volatile
    private var phoneFirstUntil = 0L

    /** Перевод звучит прямо сейчас (динамик или наушник): бип распознавателя не должен его глушить. */
    @Volatile private var translationPlaying = false

    fun clear() {
        _state.update { it.copy(lines = emptyList(), problem = null, problemDetail = null) }
    }

    @SuppressLint("MissingPermission") // start() проверяет разрешение на микрофон.
    private suspend fun capture(out: Channel<ShortArray>) {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, FRAME * 2 * 8)
            )
        } catch (e: Exception) {
            Log.w(TAG, "microphone unavailable: ${e.javaClass.simpleName}")
            microphoneFailed()
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            microphoneFailed()
            return
        }
        val effects = com.omnix.assistant.voice.audio.MicEffects.attach(record.audioSessionId)
        // Длинная фраза режется на вдохе: перевод не ждёт, пока собеседник замолчит.
        val segmenter = UtteranceSegmenter(
            SAMPLE_RATE,
            endSilenceMs = END_SILENCE_MS,
            maxUtteranceMs = MAX_UTTERANCE_MS,
            absoluteFloor = QUIETEST_VOICE,
            quickEndAfterMs = QUICK_END_AFTER_MS,
            quickEndSilenceMs = QUICK_END_SILENCE_MS,
            floorWindowMs = NOISE_WINDOW_MS
        )
        val frame = ShortArray(FRAME)
        try {
            runCatching { record.startRecording() }
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                // Микрофон держит звонок или другое приложение.
                microphoneFailed()
                return
            }
            while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                val read = record.read(frame, 0, FRAME)
                if (read == 0) continue
                if (read < 0) {
                    // Запись умерла (смена Bluetooth-маршрута, микрофон отобран): не крутим пустой цикл.
                    Log.w(TAG, "microphone read error $read")
                    microphoneFailed()
                    break
                }
                val utterance = segmenter.accept(if (read == FRAME) frame.copyOf() else frame.copyOf(read))
                _state.update { if (it.hearing != segmenter.isCapturing) it.copy(hearing = segmenter.isCapturing) else it }
                if (utterance != null) {
                    val enhanced = runCatching { com.omnix.assistant.voice.audio.SpeechEnhancer.process(utterance, SAMPLE_RATE) }
                        .getOrDefault(utterance)
                    out.trySend(enhanced)
                }
            }
        } finally {
            runCatching { record.stop() }
            effects.release()
            record.release()
        }
    }

    /** Микрофон не слушает: разговор остановлен, кнопка снова «Начать». */
    private fun microphoneFailed() {
        _state.update { it.copy(running = false, hearing = false, problem = ConversationProblem.MICROPHONE) }
    }

    /** Распознанная и переведённая фраза собеседника. */
    private class Heard(val text: String, val translated: String, val source: String, val target: String, val ok: Boolean)

    /** Строка на экране и её озвучка, которая синтезируется заранее. */
    private class Voiced(val lineId: Long, val audio: Deferred<EarSplitPlayer.Prepared?>)

    /** Сколько фраз распознаётся и переводится сейчас: экран показывает «перевожу». */
    private val busy = AtomicInteger(0)

    /**
     * Фразы идут внахлёст (17.12): пока звучит перевод одной, следующие уже распознаются,
     * переводятся и синтезируются. Раньше всё шло строго по одной, очередь на 4 фразы
     * переполнялась, и при речи без пауз фразы молча терялись, а перевод отставал всё больше.
     * Порядок на экране и в звуке — порядок речи.
     */
    private suspend fun work(phrases: Channel<ShortArray>) = coroutineScope {
        val heard = Channel<Deferred<Heard?>>(Channel.UNLIMITED)
        val voiced = Channel<Voiced>(Channel.UNLIMITED)
        val inFlight = Semaphore(MAX_IN_FLIGHT)
        val backlog = AtomicInteger(0)
        launch {
            for (phrase in phrases) {
                heard.send(async { inFlight.withPermit { recognize(phrase) } })
            }
            heard.close()
        }
        launch {
            for (next in heard) {
                val phrase = next.await() ?: continue
                // Строка на экране сразу, не после озвучки предыдущих: перевод видно, пока они звучат.
                val lineId = addLine(Speaker.THEM, phrase.text, phrase.translated, phrase.source, phrase.target, phrase.ok, spoken = phrase.ok)
                val voice = player
                if (!phrase.ok || voice == null) continue
                // Собеседник говорит без пауз и перевод отстаёт — говорим быстрее, чтобы догнать.
                val speed = speedFor(backlog.getAndIncrement())
                voiced.send(Voiced(lineId, async { voice.prepare(phrase.translated, phrase.target, ear = null, speed = speed) }))
            }
            voiced.close()
        }
        for (item in voiced) {
            val audio = item.audio.await()
            // Один наушник (17.12): он у владельца — перевод в наушник.
            // «Вслух на телефоне» или без наушника — из динамика.
            val headset = audioRouter.isHeadsetConnected()
            val phoneSpeaker = !splitEars && headset
            val spoken = try {
                translationPlaying = audio != null
                audio != null && player?.play(audio, phoneSpeaker = phoneSpeaker) == true
            } finally {
                translationPlaying = false
            }
            backlog.decrementAndGet()
            if (!spoken) {
                _state.update { st -> st.copy(lines = st.lines.map { if (it.id == item.lineId) it.copy(spoken = false) else it }) }
            }
        }
    }

    private fun speedFor(waiting: Int): Float = when {
        waiting <= 0 -> 1f
        waiting == 1 -> 1.15f
        else -> 1.3f
    }

    private val onDevice = OnDeviceTranslator()

    /** Качает модели перевода на телефоне для пары заранее, чтобы первая фраза не ждала. */
    private fun prepareOnDevice(source: String?) {
        val scope = runScope ?: return
        val target = resolver.mine
        if (!onDevice.supports(source, target)) return
        scope.launch(Dispatchers.IO) { onDevice.prepare(source, target) }
    }

    /**
     * Перевод: сервер, если ответил быстро (он точнее и держит нить разговора), иначе —
     * на телефоне (17.12): через VPN сервер бывал медленным, а без интернета молчал совсем.
     * Перевод на телефоне идёт параллельно и ждёт, пока сервер не уложится в [SERVER_BUDGET_MS].
     */
    private suspend fun translateBest(text: String, source: String, target: String): Pair<String, Boolean> = coroutineScope {
        val local = if (onDevice.isReady(source, target)) async { onDevice.translate(text, source, target) } else null
        val budget = if (local != null) SERVER_BUDGET_MS else Long.MAX_VALUE
        val server = withTimeoutOrNull(budget) { translator.translateStructured(text, source, target, conversationContext()) }
        if (server is TranslationResult.Success) {
            local?.cancel()
            return@coroutineScope server.translatedText to true
        }
        local?.await()?.let {
            Log.i(TAG, "translated on device")
            return@coroutineScope it to true
        }
        // Сервер не уложился, а на телефоне не вышло — ждём сервер до конца.
        val late = server ?: translator.translateStructured(text, source, target, conversationContext())
        translator.describeFailure(late) to (late is TranslationResult.Success)
    }

    /** Распознанная фраза и её язык (null — неизвестен). */
    private class Phrase(val text: String, val language: String?)

    /** Модели на телефоне грузятся заранее, чтобы первая фраза их не ждала. */
    private fun prewarmPhone(scope: CoroutineScope) {
        val theirs = resolver.theirs
        if (!PhraseRoute.needsLanguage(resolver.mine, theirs)) return
        scope.launch(Dispatchers.Default) {
            runCatching { languageDetector.prewarm() }
            if (theirs == RecognitionRouting.LANG_ON_DEVICE_ONLY) runCatching { localSpeech.prewarm(theirs) }
        }
    }

    /** Чей это язык и где распознавать; язык по звуку нужен только разговору с туркменским. */
    private fun routeOf(utterance: ShortArray): PhraseRoute {
        val mine = resolver.mine
        val theirs = resolver.theirs
        if (!PhraseRoute.needsLanguage(mine, theirs)) return PhraseRoute.SERVER
        return PhraseRoute.of(mine, theirs, languageDetector.detect(utterance, SAMPLE_RATE))
    }

    /**
     * Сервер знает все языки и сам отличает мою речь от чужой, поэтому он первый. Молчит (нет сети
     * или VPN) — фразу разбирает телефон, и следующие полминуты сервер уже не ждём.
     */
    private suspend fun hearAnyLanguage(utterance: ShortArray): Phrase? {
        val theirs = resolver.theirs
        val phoneFirst = SystemClock.elapsedRealtime() < phoneFirstUntil
        if (phoneFirst && theirs != null) hearOnPhone(utterance, theirs)?.let { return it }
        val answer = if (theirs != null && phoneKnows(theirs)) {
            withTimeoutOrNull(SERVER_HEARING_MS) { hearOnServer(utterance) }
        } else {
            hearOnServer(utterance)
        }
        if (answer is Resource.Success) return Phrase(answer.data.text, answer.data.language)
        if (theirs != null && !phoneFirst) {
            hearOnPhone(utterance, theirs)?.let {
                phoneFirstUntil = SystemClock.elapsedRealtime() + PHONE_FIRST_MS
                return it
            }
        }
        theirs?.let(::offerPack)
        _state.update {
            it.copy(problem = ConversationProblem.RECOGNITION, problemDetail = (answer as? Resource.Error)?.message)
        }
        return null
    }

    private suspend fun hearOnServer(utterance: ShortArray): Resource<SttResultDto> {
        val speech = SpeechUpload.encode(utterance, SAMPLE_RATE, context.cacheDir)
        val answer = api.transcribe(speech)
        val hint = (answer as? Resource.Success)?.let { resolver.retryHint(it.data.language) } ?: return answer
        val again = api.transcribe(speech, languageHint = hint)
        return if (again is Resource.Success && again.data.text.isNotBlank()) again else answer
    }

    /** Поймёт ли телефон этот язык сам: русский — модель OMNIX, остальные — скачанный язык Google. */
    private suspend fun phoneKnows(language: String): Boolean {
        if (localSpeech.isReady(language)) return true
        val tag = SpeechPacks.tagFor(language) ?: return false
        return packs.status(tag) == SpeechPackStatus.INSTALLED
    }

    private suspend fun hearOnPhone(utterance: ShortArray, language: String): Phrase? {
        if (!phoneKnows(language)) return null
        val text = if (localSpeech.isReady(language)) {
            localSpeech.transcribe(utterance, language)
        } else {
            SpeechPacks.tagFor(language)?.let {
                phraseOnPhone.transcribe(utterance, SAMPLE_RATE, it, muteMusic = !translationPlaying)
            }
        }
        return text?.let { Phrase(it, language) }
    }

    private suspend fun hearTurkmen(utterance: ShortArray): Phrase? {
        val language = RecognitionRouting.LANG_ON_DEVICE_ONLY
        if (!localSpeech.isReady(language)) {
            speechModels.download(OfflineSpeechModels.TK_ASR, overMetered = null)
            _state.update {
                it.copy(problem = ConversationProblem.RECOGNITION, problemDetail = context.getString(R.string.tk_model_downloading))
            }
            return null
        }
        return localSpeech.transcribe(utterance, language)?.let { Phrase(it, language) }
    }

    /** «Стоп» на моём языке — всегда короткая фраза; длинную мою речь распознавать незачем. */
    private suspend fun stopIfAsked(utterance: ShortArray): Boolean {
        val mine = resolver.mine
        if (utterance.size > SAMPLE_RATE * STOP_PHRASE_SECONDS || !localSpeech.isReady(mine)) return false
        if (!LiveInterpretCommand.isStop(localSpeech.transcribe(utterance, mine).orEmpty())) return false
        stop()
        return true
    }

    /** Распознаёт и переводит фразу; null — фраза не собеседника, пустая или не распозналась. */
    private suspend fun recognize(utterance: ShortArray): Heard? {
        val now = busy.incrementAndGet()
        _state.update { it.copy(working = now > 0) }
        try {
            val route = routeOf(utterance)
            if (route != PhraseRoute.SERVER && stopIfAsked(utterance)) return null
            val phrase = when (route) {
                PhraseRoute.MINE -> null
                PhraseRoute.TURKMEN_ON_PHONE -> hearTurkmen(utterance)
                PhraseRoute.SERVER -> hearAnyLanguage(utterance)
            } ?: return null
            val text = phrase.text.trim()
            if (text.length < 2) return null
            // «Стоп», «хватит», «bes» на своём языке выключают переводчик голосом.
            val language = phrase.language
            if (LiveInterpretCommand.isStop(text) && (language == null || language == resolver.mine)) {
                stop()
                return null
            }
            // Только в одну сторону (17.12, решение владельца): всё, что сказано не на моём
            // языке, — собеседник, и переводится мне. Раньше фраза с языком не из пары или
            // без языка молча пропадала: ни перевода, ни строки на экране.
            val mine = resolver.mine
            val resolution = resolver.resolve(language)
            if (language == mine || resolution?.speaker == Speaker.ME) {
                // Моя речь или эхо своего же перевода из динамика — не переводится и не мешает.
                return null
            }
            if (_state.value.theirLanguage == null && resolver.theirs != null) {
                _state.update { it.copy(theirLanguage = resolver.theirs) }
            }
            prepareOnDevice(resolver.theirs ?: language)
            val source = resolver.theirs ?: language ?: AUTO
            val (translated, ok) = translateBest(text, source, mine)
            // Отказ микрофона остаётся на экране: он и остановил разговор.
            _state.update { if (it.problem == ConversationProblem.RECOGNITION) it.copy(problem = null, problemDetail = null) else it }
            return Heard(text, translated, source, mine, ok)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Сбой одной фразы не останавливает разговор.
            Log.w(TAG, "phrase failed: ${e.javaClass.simpleName}")
            return null
        } finally {
            val left = busy.decrementAndGet()
            _state.update { it.copy(working = left > 0) }
        }
    }

    /** Последние удачные реплики обеих сторон: перевод держит нить разговора. */
    private fun conversationContext(): List<String> =
        _state.value.lines
            .filter { it.translatedOk && it.translated.isNotBlank() }
            .takeLast(InterpreterContext.CONTEXT_LINES)
            .map { InterpreterContext.line(it.sourceLang, it.original, it.targetLang, it.translated) }

    private fun addLine(
        speaker: Speaker,
        original: String,
        translated: String,
        source: String,
        target: String,
        translatedOk: Boolean,
        spoken: Boolean
    ): Long {
        val line = ConversationLine(nextId++, speaker, original, translated, source, target, translatedOk, spoken)
        _state.update { it.copy(lines = it.lines + line) }
        return line.id
    }

    private companion object {
        const val TAG = "ConversationInterpreter"
        /** Язык собеседника не выбран и не распознан — переводчик поймёт его сам. */
        const val AUTO = "auto"
        const val SAMPLE_RATE = 16_000
        const val FRAME = 320
        const val END_SILENCE_MS = 600
        /** Без единого вдоха фраза режется здесь: перевод не отстаёт больше чем на семь секунд. */
        const val MAX_UTTERANCE_MS = 7_000
        const val QUICK_END_AFTER_MS = 3_000
        const val QUICK_END_SILENCE_MS = 220
        /** Тише голоса из колонок в метре от телефона уже не бывает (у голоса рядом — 1000 и больше). */
        const val QUIETEST_VOICE = 120.0
        const val NOISE_WINDOW_MS = 3_000
        /** Сколько фраз распознаётся и переводится одновременно. */
        const val MAX_IN_FLIGHT = 3
        /** Сколько ждём распознавания на сервере, если телефон умеет сам. */
        const val SERVER_HEARING_MS = 5_000L
        /** Сервер промолчал: столько времени первым пробуем телефон. */
        const val PHONE_FIRST_MS = 30_000L
        /** Сколько ждём сервер, прежде чем взять перевод, сделанный на телефоне. */
        const val SERVER_BUDGET_MS = 1_500L
        /** Длиннее «стоп» и «хватит» не бывают. */
        const val STOP_PHRASE_SECONDS = 2
        const val PACK_POLLS = 60
        const val PACK_POLL_MS = 3_000L
    }
}
