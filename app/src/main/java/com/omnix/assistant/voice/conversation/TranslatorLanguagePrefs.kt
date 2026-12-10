package com.omnix.assistant.voice.conversation

import android.content.Context
import com.omnix.assistant.agent.translator.TranslationLanguages
import com.omnix.assistant.core.locale.AppLanguage

/**
 * Пара языков переводчика и ухо собеседника переживают выход с экрана: без этого
 * каждый разговор начинался с «Я говорю: Русский», даже на туркменском интерфейсе.
 * Без сохранённого выбора мой язык — язык приложения.
 */
object TranslatorLanguagePrefs {
    private const val PREFS = "omnix_translator"
    private const val KEY_MY = "my_lang"
    private const val KEY_THEIRS = "their_lang"
    private const val KEY_EAR = "their_ear"

    data class Saved(val myLanguage: String, val theirLanguage: String?, val theirEar: Ear)

    fun load(context: Context): Saved {
        val prefs = prefs(context)
        return resolve(
            savedMy = prefs.getString(KEY_MY, null),
            savedTheirs = prefs.getString(KEY_THEIRS, null),
            savedEar = prefs.getString(KEY_EAR, null),
            appLanguage = AppLanguage.current().code
        )
    }

    /** null у собеседника — «Определю сам»: ключ удаляется. */
    fun saveLanguages(context: Context, myLanguage: String, theirLanguage: String?) {
        prefs(context).edit().putString(KEY_MY, myLanguage).putString(KEY_THEIRS, theirLanguage).apply()
    }

    fun saveEar(context: Context, theirEar: Ear) {
        prefs(context).edit().putString(KEY_EAR, theirEar.name).apply()
    }

    /** Чистая логика выбора: неизвестные и совпадающие коды отбрасываются. */
    fun resolve(savedMy: String?, savedTheirs: String?, savedEar: String?, appLanguage: String): Saved {
        val my = savedMy?.takeIf(TranslationLanguages::isSupported)
            ?: appLanguage.takeIf(TranslationLanguages::isSupported)
            ?: AppLanguage.RU.code
        val theirs = savedTheirs?.takeIf { TranslationLanguages.isSupported(it) && it != my }
        val ear = if (savedEar == Ear.LEFT.name) Ear.LEFT else Ear.RIGHT
        return Saved(my, theirs, ear)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
