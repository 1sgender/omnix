package com.omnix.assistant.voice.conversation

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.omnix.assistant.core.locale.AppLanguage

/**
 * Потоковый режим переводчика (17.12): речь собеседника распознаёт сам телефон — текст
 * появляется по ходу речи, а готовый кусок фразы сразу уходит на перевод. На сервер идёт
 * только текст, без звука: несжатый звук через VPN доходил до сервера до 27 секунд
 * (замер 17.12), и перевод отставал на всю эту задержку.
 *
 * Сначала распознаватель на устройстве (работает и без интернета), если его нет или он не
 * знает язык — системный с предпочтением офлайна. Не вышло и с ним —
 * [Listener.onUnavailable]: переводчик возвращается к распознаванию на сервере.
 * Все вызовы распознавателя — на главном потоке, как требует Android.
 */
class StreamingRecognizer(
    context: Context,
    private val listener: Listener,
    /** Сейчас звучит перевод: музыкальный поток не глушим, чтобы бип не съел его голос. */
    private val translationPlaying: () -> Boolean = { false }
) {

    interface Listener {
        /** Текст фразы, которая ещё звучит; меняется по ходу речи. */
        fun onPartial(text: String)

        /** Готовый кусок речи. */
        fun onSegment(text: String)

        /** Потоковое распознавание недоступно — нужен запасной путь. */
        fun onUnavailable(reason: String)
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val beepMuter = com.omnix.assistant.voice.stt.RecognizerBeepMuter(appContext)
    private var recognizer: SpeechRecognizer? = null
    private var languageTag = "en-US"
    private var running = false
    private var onDevice = false
    private var failures = 0
    private var listenStartedAt = 0L

    /** Громкость в сессии и был ли текст: звук есть, а текста нет — распознаватель «глухой». */
    private var loudest = 0f
    private var heardText = false
    private var deafSessions = 0
    private var lastIntent: Intent? = null

    /**
     * Последний промежуточный текст, ещё не отданный как фраза. Распознаватель Google на телефоне
     * (проверка 17.12, S24, en-US) после фразы часто шлёт не итог, а ERROR_NO_MATCH — без этого
     * услышанное терялось и перевод не начинался.
     */
    private var pendingPartial: String? = null

    /** Отдать недоговорённую фразу как готовую. */
    private fun flushPartial() {
        val text = pendingPartial ?: return
        pendingPartial = null
        if (running) listener.onSegment(text)
    }

    fun start(languageTag: String) {
        main.post {
            this.languageTag = languageTag
            running = true
            failures = 0
            onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)
            if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(appContext)) {
                giveUp("no recognizer")
                return@post
            }
            listen()
        }
    }

    fun stop() {
        main.post {
            running = false
            main.removeCallbacksAndMessages(null)
            destroy()
            beepMuter.unmute()
        }
    }

    private fun destroy() {
        recognizer?.let {
            runCatching { it.cancel() }
            runCatching { it.destroy() }
        }
        recognizer = null
    }

    private fun create(): SpeechRecognizer? = runCatching {
        if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        } else {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        }
    }.getOrNull()?.also { it.setRecognitionListener(callbacks) }

    private fun listen() {
        if (!running) return
        val current = recognizer ?: create()?.also { recognizer = it }
        if (current == null) {
            fallBack("cannot create")
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            // Числа — Int: распознаватель Google читает их как Integer, Long молча игнорирует (проверка 17.12).
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, END_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, END_SILENCE_MS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Длинная сессия кусками: распознаватель не останавливается после первой фразы.
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SESSION_MS)
            }
        }
        listenStartedAt = SystemClock.elapsedRealtime()
        loudest = 0f
        heardText = false
        lastIntent = intent
        beepMuter.mute(includeMusic = !translationPlaying())
        runCatching { current.startListening(intent) }.onFailure {
            Log.w(TAG, "start failed: ${it.javaClass.simpleName}")
            retry(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun first(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    private val callbacks = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            Log.i(TAG, "listening ${if (onDevice) "on device" else "system"} $languageTag")
            beepMuter.unmuteAfter(com.omnix.assistant.voice.stt.RecognizerBeepMuter.AFTER_EVENT_MS)
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) {
            if (rmsdB > loudest) loudest = rmsdB
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            if (!running) return
            first(partialResults)?.let {
                heardText = true
                deafSessions = 0
                pendingPartial = it
                listener.onPartial(it)
            }
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            if (!running) return
            failures = 0
            val segment = first(segmentResults)
            if (segment == null) flushPartial() else pendingPartial = null
            segment?.let {
                heardText = true
                deafSessions = 0
                listener.onSegment(it)
            }
        }

        override fun onEndOfSegmentedSession() {
            flushPartial()
            if (running) main.post { listen() }
        }

        override fun onResults(results: Bundle?) {
            if (!running) return
            failures = 0
            val result = first(results)
            if (result == null) flushPartial() else pendingPartial = null
            result?.let {
                heardText = true
                deafSessions = 0
                listener.onSegment(it)
            }
            // Распознаватель без длинных сессий останавливается после фразы — слушаем дальше.
            main.post { listen() }
        }

        override fun onError(error: Int) {
            beepMuter.unmuteAfter(com.omnix.assistant.voice.stt.RecognizerBeepMuter.AFTER_EVENT_MS)
            if (running) retry(error)
        }
    }

    private fun retry(error: Int) {
        val quick = SystemClock.elapsedRealtime() - listenStartedAt < QUICK_ERROR_MS
        Log.i(TAG, "recognizer error $error${if (quick) " (at once)" else ""}")
        // Фраза оборвалась ошибкой, но текст уже был — переводим его, а не теряем.
        flushPartial()
        when (error) {
            // Тишина или неразборчиво — обычное дело в разговоре: слушаем дальше.
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> if (!quick) {
                // Речь звучала, а текста нет: распознаватель не работает (нет пакета языка, а до
                // Google без VPN не достучаться — проверка 17.12). Дважды так — переходим на сервер.
                if (loudest >= SPEECH_RMS_DB && !heardText && ++deafSessions >= MAX_DEAF_SESSIONS) {
                    fallBack("speech but no text")
                    return
                }
                main.post { listen() }
                return
            }
            ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                // Пакета языка на телефоне нет — просим скачать: со следующего разговора заработает офлайн.
                if (onDevice && error == ERROR_LANGUAGE_UNAVAILABLE) requestLanguagePack()
                fallBack("error $error")
                return
            }
        }
        failures++
        if (failures >= MAX_FAILURES) {
            fallBack("error $error x$failures")
            return
        }
        destroy()
        main.postDelayed({ listen() }, RETRY_DELAY_MS)
    }

    private fun requestLanguagePack() {
        val intent = lastIntent ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { recognizer?.triggerModelDownload(intent) }
                .onSuccess { Log.i(TAG, "language pack download requested: $languageTag") }
        }
    }

    /** Распознаватель на устройстве не справился — пробуем системный, потом сдаёмся. */
    private fun fallBack(reason: String) {
        destroy()
        if (onDevice && SpeechRecognizer.isRecognitionAvailable(appContext)) {
            Log.i(TAG, "on-device recognizer failed ($reason), trying system one")
            onDevice = false
            failures = 0
            deafSessions = 0
            main.postDelayed({ listen() }, RETRY_DELAY_MS)
            return
        }
        giveUp(reason)
    }

    private fun giveUp(reason: String) {
        running = false
        destroy()
        Log.w(TAG, "streaming recognition unavailable: $reason")
        listener.onUnavailable(reason)
    }

    companion object {
        private const val TAG = "StreamingRecognizer"
        private const val END_SILENCE_MS = 500
        private const val SESSION_MS = 10 * 60_000
        private const val MAX_FAILURES = 4
        private const val RETRY_DELAY_MS = 300L
        private const val QUICK_ERROR_MS = 400L
        private const val SPEECH_RMS_DB = 6f
        private const val MAX_DEAF_SESSIONS = 2

        // Коды из API 31+, своими числами: minSdk 29.
        private const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
        private const val ERROR_LANGUAGE_UNAVAILABLE = 13

        /**
         * Языковой тег для распознавателя Android; null — потокового распознавания для языка нет
         * (туркменского у Google нет — он идёт через сервер).
         */
        fun tagFor(code: String?): String? {
            val c = code?.lowercase() ?: return null
            if (c == "tk" || c == "tuk") return null
            AppLanguage.fromCode(c)?.let { return it.speechTag }
            return when (c) {
                "de" -> "de-DE"
                "fr" -> "fr-FR"
                "es" -> "es-ES"
                "it" -> "it-IT"
                "ar" -> "ar-SA"
                "zh" -> "zh-CN"
                "fa" -> "fa-IR"
                "az" -> "az-AZ"
                "uk" -> "uk-UA"
                "ja" -> "ja-JP"
                "ko" -> "ko-KR"
                "hi" -> "hi-IN"
                else -> c
            }
        }
    }
}
