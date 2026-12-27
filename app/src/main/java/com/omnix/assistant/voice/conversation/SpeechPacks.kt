package com.omnix.assistant.voice.conversation

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.ModelDownloadListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi
import com.omnix.assistant.core.locale.AppLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/** Пакет языка для распознавания речи на телефоне без интернета. */
enum class SpeechPackStatus { INSTALLED, NOT_INSTALLED, DOWNLOADING, UNSUPPORTED, UNKNOWN }

/**
 * Пакеты языков распознавателя Android на устройстве (17.12): проверить, скачан ли язык
 * собеседника, и скачать его по кнопке прямо из переводчика — без поиска по настройкам.
 * Все вызовы распознавателя — на главном потоке.
 */
class SpeechPacks(context: Context) {

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val onMain = Executor { main.post(it) }

    /** До Android 13 распознаватель не принимает готовую запись, а без сервисов Google его нет вовсе. */
    val available: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && onDeviceAvailable()

    /** Есть ли язык на телефоне. До Android 13 узнать нельзя — [SpeechPackStatus.UNKNOWN]. */
    suspend fun status(languageTag: String): SpeechPackStatus =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && onDeviceAvailable()) {
            checkOnMain(languageTag)
        } else {
            SpeechPackStatus.UNKNOWN
        }

    /**
     * Скачивает язык. [onPercent] — проценты, если система их сообщает; [onDone] — true, когда
     * язык на телефоне (или загрузка поставлена в очередь системой). false — скачать отсюда
     * нельзя: нужны настройки телефона.
     */
    fun download(languageTag: String, onPercent: (Int) -> Unit, onDone: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && onDeviceAvailable()) {
            main.post { startDownload(languageTag, onPercent, onDone) }
        } else {
            onDone(false)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun checkOnMain(languageTag: String): SpeechPackStatus = withContext(Dispatchers.Main) {
        withTimeoutOrNull(CHECK_TIMEOUT_MS) { query(languageTag) } ?: SpeechPackStatus.UNKNOWN
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun startDownload(languageTag: String, onPercent: (Int) -> Unit, onDone: (Boolean) -> Unit) {
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext) }.getOrNull()
        if (recognizer == null) {
            onDone(false)
            return
        }
        val finish = { ok: Boolean ->
            runCatching { recognizer.destroy() }
            onDone(ok)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            downloadWithProgress(recognizer, languageTag, onPercent, finish)
        } else {
            // Android 13: прогресса нет — система качает сама и показывает уведомление.
            val ok = runCatching { recognizer.triggerModelDownload(intentFor(languageTag)) }.isSuccess
            finish(ok)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun downloadWithProgress(
        recognizer: SpeechRecognizer,
        languageTag: String,
        onPercent: (Int) -> Unit,
        finish: (Boolean) -> Unit
    ) {
        val listener = object : ModelDownloadListener {
            override fun onProgress(completedPercent: Int) = onPercent(completedPercent)
            override fun onSuccess() = finish(true)
            override fun onScheduled() = finish(true)
            override fun onError(error: Int) {
                Log.w(TAG, "language pack download failed: $error")
                finish(false)
            }
        }
        runCatching { recognizer.triggerModelDownload(intentFor(languageTag), onMain, listener) }
            .onFailure {
                Log.w(TAG, "language pack download unavailable: ${it.javaClass.simpleName}")
                finish(false)
            }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun query(languageTag: String): SpeechPackStatus = suspendCancellableCoroutine { cont ->
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext) }.getOrNull()
        if (recognizer == null) {
            cont.resume(SpeechPackStatus.UNSUPPORTED)
            return@suspendCancellableCoroutine
        }
        val done = { status: SpeechPackStatus ->
            runCatching { recognizer.destroy() }
            if (cont.isActive) cont.resume(status)
        }
        val callback = object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) = done(statusFrom(support, languageTag))
            override fun onError(error: Int) = done(SpeechPackStatus.UNKNOWN)
        }
        runCatching { recognizer.checkRecognitionSupport(intentFor(languageTag), onMain, callback) }
            .onFailure { done(SpeechPackStatus.UNKNOWN) }
        cont.invokeOnCancellation { main.post { runCatching { recognizer.destroy() } } }
    }

    private fun onDeviceAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)

    private fun intentFor(languageTag: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
    }

    companion object {
        private const val TAG = "SpeechPacks"
        private const val CHECK_TIMEOUT_MS = 5_000L

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        fun statusFrom(support: RecognitionSupport, languageTag: String): SpeechPackStatus {
            fun has(list: List<String>) = list.any { it.equals(languageTag, ignoreCase = true) } ||
                list.any { it.substringBefore('-').equals(languageTag.substringBefore('-'), ignoreCase = true) }
            return when {
                has(support.installedOnDeviceLanguages) -> SpeechPackStatus.INSTALLED
                has(support.pendingOnDeviceLanguages) -> SpeechPackStatus.DOWNLOADING
                has(support.supportedOnDeviceLanguages) -> SpeechPackStatus.NOT_INSTALLED
                else -> SpeechPackStatus.UNSUPPORTED
            }
        }

        /**
         * Языковой тег для распознавателя Android; null — языка у Google нет
         * (туркменский распознаёт модель OMNIX на телефоне).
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

        /** Настройки голосового ввода телефона — там скачиваются языки, если кнопкой не вышло. */
        fun settingsIntent(): Intent =
            Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
