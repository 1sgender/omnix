package com.omnix.assistant.voice.stt

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.data.remote.OmnixApiClient
import com.omnix.assistant.voice.audio.MicEffects
import com.omnix.assistant.voice.audio.SpeechEnhancer
import com.omnix.assistant.voice.audio.SpeechUpload
import com.omnix.assistant.voice.conversation.UtteranceSegmenter
import com.omnix.assistant.voice.offline.LocalSpeechRecognizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Одна фраза со своего микрофона, без распознавателя Android и его бипа: её разбирает модель на
 * телефоне (русский, туркменский), а если модели нет — сервер. Конец фразы определяет
 * [UtteranceSegmenter] по паузе, как в переводчике.
 */
@Singleton
class ServerSpeechCapture @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: OmnixApiClient,
    private val local: LocalSpeechRecognizer,
    /** Язык фразы по звуку: английскую речь он узнаёт, туркменскую — нет ([RussianOrTurkmen]). */
    private val languageDetector: SpokenLanguageDetector,
    /** Пакеты моделей: туркменская модель докачивается, если её ещё нет. */
    private val modelStore: com.omnix.assistant.voice.offline.OfflineSpeechModelStore,
    /** V012: серверное распознавание — облачная функция, только с подключённой парой OMNIX. */
    private val pairAccess: com.omnix.assistant.agent.decision.CloudPairAccess =
        com.omnix.assistant.agent.decision.CloudPairAccess.OPEN
) {

    sealed interface Outcome {
        data class Heard(val text: String) : Outcome
        data object Silence : Outcome
        data object MicrophoneBusy : Outcome
        /** Туркменская модель ещё не на телефоне; её загрузка уже запущена. */
        data object OnDeviceModelMissing : Outcome
        data class Failed(val message: String) : Outcome
    }

    /**
     * Ждёт начала речи до [waitForSpeechMs], пишет фразу и отправляет на сервер.
     *
     * @param languageHint код языка для Whisper, например «tk».
     * @param prompt подсказка Whisper (слово вызова, названия функций); без личных данных.
     * @param onLevel громкость 0..1 для индикатора на экране.
     * @param onWords слова, пока человек ещё говорит (если на телефоне есть улучшенная русская модель);
     *  второй довод — сколько он уже молчит, 0 — ещё говорит.
     * @param audioSource канал со звуком (PCM 16 кГц, моно) вместо своего микрофона: фраза,
     *  которой перебили OMNIX, — микрофон уже держит слушатель перебивания. Канал закрывает вызывающий.
     */
    @SuppressLint("MissingPermission") // Голосовой ввод запускается только с разрешением на микрофон.
    suspend fun listen(
        languageHint: String,
        waitForSpeechMs: Long = WAIT_FOR_SPEECH_MS,
        prompt: String? = null,
        onLevel: (Float) -> Unit = {},
        onWords: (String, Int) -> Unit = { _, _ -> },
        audioSource: ParcelFileDescriptor? = null
    ): Outcome = withContext(Dispatchers.IO) {
        prewarm(languageHint)
        coroutineScope {
            val reader = PhraseReader(languageHint)
            val words = liveWords(this, reader, onWords)
            val ear = Ear(
                language = languageHint,
                prompt = prompt,
                reader = reader,
                words = words,
                segmenter = UtteranceSegmenter(
                    SAMPLE_RATE,
                    // Слова видны сразу, и законченную команду выполняют раньше ([CommandPace]) — думать вслух можно дольше.
                    endSilenceMs = if (hasBestRussian(languageHint)) SpeechRecognizerManager.COMPLETE_SILENCE_MS.toInt() else END_OF_PHRASE_SILENCE_MS,
                    // Начал говорить сразу после «Омни» — первые слова не должны сойти за фоновый шум.
                    floorWindowMs = NOISE_WINDOW_MS
                ),
                onLevel = onLevel
            )
            try {
                if (audioSource != null) {
                    // Поток из дескриптора не закрываем: дескриптор закрывает вызывающий.
                    val reader = PcmFrameReader(FileInputStream(audioSource.fileDescriptor))
                    hear(ear, waitForSpeechMs) { frame -> reader.read(frame) }
                } else {
                    record { read -> hearDespiteNoise(ear, waitForSpeechMs, read) }
                }
            } finally {
                words?.stop()
            }
        }
    }

    /**
     * Диктовка: фраза за фразой, пока человек не закончит ([finished]) или надолго не замолчит.
     * Микрофон между фразами открыт, поэтому слова на стыке не теряются. [onWords] получает весь
     * продиктованный текст, он же в итоге.
     */
    @SuppressLint("MissingPermission") // Голосовой ввод запускается только с разрешением на микрофон.
    suspend fun dictate(
        languageHint: String,
        onLevel: (Float) -> Unit,
        onWords: (String) -> Unit,
        finished: () -> Boolean
    ): Outcome = withContext(Dispatchers.IO) {
        prewarm(languageHint)
        coroutineScope {
            val said = StringBuilder()
            fun with(phrase: String) = if (said.isEmpty()) phrase else "$said $phrase"
            val reader = PhraseReader(languageHint)
            val words = liveWords(this, reader) { text, _ -> onWords(with(text)) }
            val ear = Ear(
                language = languageHint,
                prompt = null,
                reader = reader,
                words = words,
                segmenter = UtteranceSegmenter(
                    SAMPLE_RATE,
                    endSilenceMs = DICTATION_PHRASE_SILENCE_MS,
                    // Говорит без остановки: режем на вдохе, а не посреди слова на пятнадцатой секунде.
                    quickEndAfterMs = DICTATION_LONG_PHRASE_MS,
                    floorWindowMs = NOISE_WINDOW_MS
                ),
                onLevel = onLevel,
                finished = finished
            )
            try {
                record { read ->
                    var outcome = hearDespiteNoise(ear, DICTATION_WAIT_MS, read)
                    while (outcome is Outcome.Heard) {
                        val text = with(outcome.text)
                        said.clear().append(text)
                        onWords(text)
                        outcome = hearDespiteNoise(ear, DICTATION_WAIT_MS, read)
                    }
                    if (outcome == Outcome.Silence && said.isNotEmpty()) Outcome.Heard(said.toString()) else outcome
                }
            } finally {
                words?.stop()
            }
        }
    }

    private fun liveWords(scope: CoroutineScope, reader: PhraseReader, onWords: (String, Int) -> Unit): LiveWords? =
        if (knowsBoth() || hasBestRussian(reader.language)) {
            LiveWords(scope, { samples, whole -> reader.read(enhance(samples), whole) }, SystemClock::elapsedRealtime, onWords)
        } else {
            null
        }

    private val bilingual = RussianOrTurkmen(local::transcribe)

    /** Обе модели на телефоне: язык фразы не зависит от языка интерфейса. */
    private fun knowsBoth(): Boolean = local.gigaAmReady() && local.isReady(RecognitionRouting.LANG_ON_DEVICE_ONLY)

    /** В этом запуске говорили по-туркменски: вторую модель стоит грузить, пока человек ещё говорит. */
    @Volatile
    private var turkmenHeard = false

    /** Читает фразу по ходу речи и помнит, что и на каком языке прочитано последним. */
    private inner class PhraseReader(val language: String) {
        @Volatile
        var last: RussianOrTurkmen.Phrase? = null
            private set

        suspend fun read(samples: ShortArray, whole: Boolean): String? {
            val phrase = when {
                !knowsBoth() -> local.transcribe(samples, language)?.let { RussianOrTurkmen.Phrase(it, language, sure = true) }
                whole -> bilingual.read(samples, language)
                else -> bilingual.readSoFar(samples, language)
            }
            last = phrase
            return phrase?.text?.takeIf { it.isNotEmpty() }
        }
    }

    /** Одно прослушивание: язык, нарезка на фразы и знак, что человек сам закончил. */
    private class Ear(
        val language: String,
        val prompt: String?,
        val reader: PhraseReader,
        val words: LiveWords?,
        val segmenter: UtteranceSegmenter,
        val onLevel: (Float) -> Unit,
        val finished: () -> Boolean = { false }
    )

    /** Улучшенная русская модель точнее серверной, и слова из неё видны сразу. */
    private fun hasBestRussian(language: String): Boolean =
        language == RecognitionRouting.LANG_RU && local.gigaAmReady()

    /** Хлопок двери или кашель вместо слов — слушаем дальше, пока не вышло время ожидания. */
    private suspend fun hearDespiteNoise(ear: Ear, waitForSpeechMs: Long, readFrame: (ShortArray) -> Int): Outcome {
        val until = SystemClock.elapsedRealtime() + waitForSpeechMs
        while (true) {
            val left = until - SystemClock.elapsedRealtime()
            val outcome = hear(ear, left.coerceAtLeast(0), readFrame)
            if (outcome != Outcome.Silence || ear.finished() || SystemClock.elapsedRealtime() >= until) return outcome
        }
    }

    private suspend fun hear(ear: Ear, waitForSpeechMs: Long, readFrame: (ShortArray) -> Int): Outcome =
        when (val captured = segment(ear, waitForSpeechMs, readFrame)) {
            Captured.Busy -> Outcome.MicrophoneBusy
            Captured.Quiet -> Outcome.Silence
            is Captured.Speech -> {
                val ready = ear.reader.last?.takeIf { it.text == captured.text }
                val samples = enhance(captured.samples)
                // Слов в журнале нет, только числа: по ним видно, почему фразу расслышали плохо.
                val loudness = UtteranceSegmenter.rms(captured.samples).toInt()
                val seconds = captured.samples.size / SAMPLE_RATE.toFloat()
                Log.i(TAG, "phrase | seconds=$seconds | startedAfterMs=${captured.startedAfterMs} | loudness=$loudness")
                if (knowsBoth()) {
                    val phrase = ready ?: bilingual.read(samples, ear.language)
                    Log.i(TAG, "phrase | language=${phrase.language} | sure=${phrase.sure} | letters=${phrase.text.count(Char::isLetter)}")
                    recognizeEitherLanguage(samples, ear.prompt, phrase)
                } else {
                    recognizeOnPhoneThenServer(samples, ear.language, ear.prompt, ready = ready?.text)
                }
            }
        }

    /** Русский и туркменский — на телефоне; на третий язык похоже только то, что не похоже на них. */
    private suspend fun recognizeEitherLanguage(
        samples: ShortArray,
        prompt: String?,
        phrase: RussianOrTurkmen.Phrase
    ): Outcome {
        if (!phrase.sure) {
            val detected = runCatching { languageDetector.detect(samples, SAMPLE_RATE) }.getOrNull()
            val other = RecognitionRouting.thirdLanguage(detected, samples.size * 1000L / SAMPLE_RATE, phrase.text.isNotEmpty())
            if (other != null) {
                Log.i(TAG, "phrase language $other")
                (recognizeOnServer(samples, other, prompt, fallback = null) as? Outcome.Heard)?.let { return it }
            }
        }
        if (phrase.language == RecognitionRouting.LANG_ON_DEVICE_ONLY) turkmenHeard = true
        return if (phrase.text.length < MIN_TEXT_CHARS) Outcome.Silence else Outcome.Heard(phrase.text)
    }

    /** Модели грузятся, пока человек говорит; listen их не ждёт (тишина не задерживается). */
    private val warmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Модель языка интерфейса и определитель языка (выгружается после 2 минут без фраз)
     * грузятся параллельно с записью, а не после конца фразы — раньше первая команда после
     * паузы ждала их ещё 1–3 с. Для коротких русских фраз определитель не нужен вовсе.
     */
    private fun prewarm(languageHint: String) {
        warmScope.launch {
            runCatching { local.prewarm(languageHint) }
            if (knowsBoth()) {
                if (languageHint != RecognitionRouting.LANG_RU) runCatching { local.prewarm(RecognitionRouting.LANG_RU) }
                if (turkmenHeard) runCatching { local.prewarm(RecognitionRouting.LANG_ON_DEVICE_ONLY) }
            }
            if (languageHint != RecognitionRouting.LANG_RU || turkmenHeard) runCatching { languageDetector.prewarm() }
        }
    }

    /**
     * Офлайн прежде всего (решение владельца 2026-11-09): если на телефоне есть модель
     * для языка, фраза распознаётся без интернета. Не услышала или модели нет — сервер.
     * Туркменский — никогда не сервер: только модель на телефоне.
     */
    private suspend fun recognizeOnPhoneThenServer(
        samples: ShortArray,
        languageHint: String,
        prompt: String?,
        detectLanguage: Boolean = true,
        ready: String? = null
    ): Outcome {
        val durationMs = samples.size * 1000L / SAMPLE_RATE
        // Сказал по-туркменски при русском интерфейсе (или наоборот) — распознаём на языке фразы.
        val canTell = detectLanguage && RecognitionRouting.canTellLanguage(languageHint, durationMs)
        val detected = if (canTell) runCatching { languageDetector.detect(samples, SAMPLE_RATE) }.getOrNull() else null
        val hint = RecognitionRouting.effectiveLanguage(languageHint, detected)
        if (hint != languageHint) Log.i(TAG, "phrase language $detected -> recognizing as $hint")

        // Туркменский — только на телефоне (решение владельца 2026-11-27): сервер его почти не
        // понимает, а звук не должен уходить в облако.
        if (hint == RecognitionRouting.LANG_ON_DEVICE_ONLY) {
            if (local.isReady(hint)) return recognizeOnPhoneOnly(samples, hint)
            modelStore.download(com.omnix.assistant.voice.offline.OfflineSpeechModels.TK_ASR, overMetered = null)
            // Язык определился сам, а интерфейс другой — распознаём на языке интерфейса, как раньше.
            if (languageHint == hint) return Outcome.OnDeviceModelMissing
            return recognizeOnPhoneThenServer(samples, languageHint, prompt, detectLanguage = false)
        }

        // Своя русская модель точнее серверной: шум сервер превращает в выдуманные фразы.
        if (hasBestRussian(hint)) {
            return ready?.trim()?.takeIf { hint == languageHint && it.length >= MIN_TEXT_CHARS }?.let { Outcome.Heard(it) }
                ?: recognizeOnPhoneOnly(samples, hint)
        }

        var localText: String? = null
        if (local.isReady(hint)) {
            localText = local.transcribe(samples, hint)?.trim()
            val text = localText
            if (text != null && text.length >= MIN_TEXT_CHARS &&
                (!RecognitionRouting.looksIncomplete(text, durationMs) || !RecognitionRouting.serverCanImprove(hint))
            ) {
                return Outcome.Heard(text)
            }
        }
        // Модель на телефоне не справилась (или её нет) — переспрашиваем сервер; без сервера
        // отдаём то, что услышал телефон.
        val fallback = localText?.takeIf { it.length >= MIN_TEXT_CHARS }?.let { Outcome.Heard(it) }
        return recognizeOnServer(samples, hint, prompt, fallback)
    }

    private suspend fun recognizeOnServer(
        samples: ShortArray,
        language: String,
        prompt: String?,
        fallback: Outcome.Heard?
    ): Outcome {
        pairAccess.blockedMessage(com.omnix.assistant.agent.decision.CloudUse.FULL)?.let { return fallback ?: Outcome.Failed(it) }
        return when (val stt = api.transcribe(SpeechUpload.encode(samples, SAMPLE_RATE, context.cacheDir), language, prompt)) {
            is Resource.Success -> {
                val text = stt.data.text.trim()
                if (text.length < MIN_TEXT_CHARS) fallback ?: Outcome.Silence else Outcome.Heard(text)
            }
            is Resource.Error -> fallback ?: Outcome.Failed(stt.message.orEmpty())
            else -> fallback ?: Outcome.Silence
        }
    }

    private suspend fun recognizeOnPhoneOnly(samples: ShortArray, language: String): Outcome {
        val text = local.transcribe(samples, language)?.trim()
        return if (text == null || text.length < MIN_TEXT_CHARS) Outcome.Silence else Outcome.Heard(text)
    }

    private sealed interface Captured {
        /**
         * [text] — уже прочитанный текст фразы, если модель успела за человеком. [startedAfterMs] — через
         * сколько после включения микрофона заговорили: почти ноль — начало фразы могло потеряться.
         */
        class Speech(val samples: ShortArray, val text: String?, val startedAfterMs: Long) : Captured
        data object Quiet : Captured
        data object Busy : Captured
    }

    @SuppressLint("MissingPermission")
    private suspend fun record(hear: suspend (readFrame: (ShortArray) -> Int) -> Outcome): Outcome {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                // Пока телефон разбирает фразу, микрофон не читают: запас, чтобы не потерять следующие слова.
                maxOf(minBuffer, SAMPLE_RATE * 2 * MIC_BUFFER_SECONDS)
            )
        } catch (e: Exception) {
            Log.w(TAG, "microphone unavailable: ${e.javaClass.simpleName}")
            return Outcome.MicrophoneBusy
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return Outcome.MicrophoneBusy
        }
        val effects = MicEffects.attach(record.audioSessionId)
        try {
            record.startRecording()
            return hear { frame -> record.read(frame, 0, FRAME) }
        } finally {
            runCatching { record.stop() }
            effects.release()
            record.release()
        }
    }

    /**
     * Ждёт начала речи до [waitForSpeechMs] и отдаёт фразу целиком: конец — по паузе или когда
     * человек сам закончил. [readFrame] заполняет кадр и возвращает число отсчётов; ноль или
     * меньше — неудачное чтение.
     */
    private suspend fun segment(ear: Ear, waitForSpeechMs: Long, readFrame: (ShortArray) -> Int): Captured {
        val words = ear.words
        val segmenter = ear.segmenter
        words?.reset()
        val frame = ShortArray(FRAME)
        var waitedSamples = 0L
        val waitLimit = SAMPLE_RATE * waitForSpeechMs / 1000
        val failures = ReadFailureGuard()
        while (currentCoroutineContext().isActive) {
            val read = readFrame(frame)
            if (read <= 0) {
                if (failures.onFailure()) {
                    Log.w(TAG, "microphone lost while listening (read=$read)")
                    return Captured.Busy
                }
                delay(ReadFailureGuard.BACKOFF_MS)
                continue
            }
            failures.onSuccess()
            val chunk = if (read == FRAME) frame.copyOf() else frame.copyOf(read)
            ear.onLevel(level(chunk))
            var spoken = segmenter.spokenSamples
            var utterance = segmenter.accept(chunk)
            if (utterance == null && ear.finished()) {
                spoken = segmenter.spokenSamples
                utterance = segmenter.finish() ?: return Captured.Quiet
            }
            if (utterance != null) {
                return Captured.Speech(utterance, words?.whole(spoken), startedAfterMs = waitedSamples * 1000 / SAMPLE_RATE)
            }
            words?.follow(segmenter)
            if (!segmenter.isCapturing) {
                waitedSamples += read
                if (waitedSamples >= waitLimit) return Captured.Quiet
            }
        }
        return Captured.Quiet
    }

    /** Фильтр 80 Гц и выравнивание громкости; при любом сбое фраза уходит как записана. */
    private fun enhance(samples: ShortArray): ShortArray =
        runCatching { SpeechEnhancer.process(samples, SAMPLE_RATE) }.getOrDefault(samples)

    private fun level(frame: ShortArray): Float {
        if (frame.isEmpty()) return 0f
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        return (sqrt(sum / frame.size) / LEVEL_LOUD).toFloat().coerceIn(0f, 1f)
    }

    private companion object {
        const val TAG = "ServerSpeechCapture"
        const val SAMPLE_RATE = 16_000
        const val FRAME = 320
        const val WAIT_FOR_SPEECH_MS = 8_000L

        /**
         * Пауза, после которой фраза считается законченной. Стандартные 0,7 с режут
         * речь, когда человек задумывается; 1,6 с терпимо по задержке и не обрезает.
         */
        const val END_OF_PHRASE_SILENCE_MS = 1_600
        const val NOISE_WINDOW_MS = 3_000

        /** Диктовка: после такой паузы фраза дописана и читается следующая; микрофон открыт. */
        const val DICTATION_PHRASE_SILENCE_MS = 1_000
        const val DICTATION_LONG_PHRASE_MS = 8_000

        /** Столько молчат — диктовка окончена, даже если «Готово» не нажали. */
        const val DICTATION_WAIT_MS = 20_000L
        const val MIC_BUFFER_SECONDS = 4
        const val MIN_TEXT_CHARS = 2
        const val LEVEL_LOUD = 6_000.0
    }
}
