package com.omnix.assistant.voice.conversation

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** Голоса самого телефона: на русском и туркменском говорит OMNIX, на остальных языках — они. */
class SystemVoices(context: Context) {

    private val appContext = context.applicationContext

    /** Скажет ли телефон перевод на этом языке без интернета; null — узнать не вышло. */
    suspend fun speakOffline(language: String): Boolean? = withContext(Dispatchers.IO) {
        val started = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(appContext) { started.complete(it == TextToSpeech.SUCCESS) }
        try {
            when (withTimeoutOrNull(START_TIMEOUT_MS) { started.await() }) {
                null -> null
                false -> false
                true -> {
                    val voices = runCatching { engine.voices }.getOrNull().orEmpty()
                    if (voices.isNotEmpty()) hasOffline(voices, language) else knows(engine, language)
                }
            }
        } finally {
            runCatching { engine.shutdown() }
        }
    }

    /** Движок не перечисляет голоса: остаётся спросить про язык. */
    private fun knows(engine: TextToSpeech, language: String): Boolean =
        engine.isLanguageAvailable(Locale.forLanguageTag(language)) >= TextToSpeech.LANG_AVAILABLE

    companion object {
        private const val START_TIMEOUT_MS = 5_000L

        /** Google перечисляет и те голоса, которые ещё не скачаны, и те, что звучат только через сеть. */
        internal fun hasOffline(voices: Collection<Voice>, language: String): Boolean = voices.any {
            iso3(it.locale) == iso3(Locale.forLanguageTag(language)) &&
                !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        }

        /** Голоса Samsung подписаны «eng», голоса Google — «en». */
        private fun iso3(locale: Locale): String = runCatching { locale.isO3Language }.getOrDefault(locale.language)

        /** Страница «Преобразование текста в речь»: там скачиваются голоса. */
        fun settingsIntent(): Intent = Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
