package com.omnix.assistant.core.locale

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import java.util.Locale

/**
 * Язык OMNIX на Android 10–12. Системный «язык приложения» появился в Android 13, а на телефоне без
 * туркменского в настройках выбрать его было негде (24.12). Здесь OMNIX помнит выбор сам, а приложение,
 * его экраны и службы получают контекст на этом языке при создании.
 */
object OwnAppLocale {
    private const val PREFS = "omnix_language"
    private const val KEY_CODE = "code"

    val needed: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

    /** null — язык как в телефоне. */
    fun chosen(context: Context): AppLanguage? =
        AppLanguage.fromCode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CODE, null))

    /** Действует после перезапуска процесса: контексты службы и приложения создаются один раз. */
    fun choose(context: Context, language: AppLanguage?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) {
            if (language == null) remove(KEY_CODE) else putString(KEY_CODE, language.code)
        }
    }

    fun wrap(base: Context): Context {
        if (!needed) return base
        val locale = Locale.forLanguageTag((chosen(base) ?: return base).code)
        Locale.setDefault(locale)
        return base.createConfigurationContext(Configuration().apply { setLocales(LocaleList(locale)) })
    }
}
