package com.omnix.assistant.presentation.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.omnix.assistant.R
import com.omnix.assistant.core.constants.AppConstants

/**
 * Адрес публичной политики конфиденциальности: `<адрес сервера>/privacy?lang=…`.
 * Адрес сервера берётся из сборки (flavor), а не зашит в код. Тексты политики
 * есть на русском и английском: русский — для ru/tk/kk/uz (русскоязычная
 * аудитория региона), английский — для остальных.
 */
internal fun privacyPolicyUrl(baseUrl: String, languageTag: String): String {
    val lang = if (languageTag.lowercase().substringBefore('-') in RUSSIAN_READING) "ru" else "en"
    return baseUrl.trimEnd('/') + "/privacy?lang=" + lang
}

private val RUSSIAN_READING = setOf("ru", "tk", "kk", "uz")

/** Открывает политику в браузере; false — подходящего приложения нет. */
internal fun openPrivacyPolicy(context: Context): Boolean {
    val languageTag = context.resources.configuration.locales[0].toLanguageTag()
    val url = privacyPolicyUrl(AppConstants.OMNIX_API_BASE_URL, languageTag)
    return try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** Обработчик нажатия «Политика конфиденциальности»: открыть или сказать, что браузера нет. */
@Composable
internal fun rememberOpenPrivacyPolicy(): () -> Unit {
    val context = LocalContext.current
    return remember(context) {
        {
            if (!openPrivacyPolicy(context)) {
                Toast.makeText(context, R.string.omnix_privacy_policy_open_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
}
