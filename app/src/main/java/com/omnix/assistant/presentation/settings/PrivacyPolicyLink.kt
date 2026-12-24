package com.omnix.assistant.presentation.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixDetails
import com.omnix.assistant.presentation.components.OmnixHintRow
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixSparkLineIcon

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

/**
 * «Карточка приватности» в разделе модели: что уходит в облако при Flash/Pro и что
 * остаётся при «Локально». Формулировки совпадают с docs/PRIVACY_POLICY.md; ссылка
 * ведёт на полную политику.
 */
@Composable
internal fun PrivacyCloudCard(modifier: Modifier = Modifier) {
    val openPolicy = rememberOpenPrivacyPolicy()
    OmnixDetails(title = stringResource(R.string.omnix_privacy_card_title), icon = OmnixCloudLineIcon, modifier = modifier) {
        listOf(
            OmnixOnDeviceLineIcon to R.string.omnix_privacy_card_local,
            OmnixBoltLineIcon to R.string.omnix_privacy_card_flash,
            OmnixSparkLineIcon to R.string.omnix_privacy_card_pro,
            OmnixMemoryLineIcon to R.string.omnix_privacy_card_memory,
            OmnixMicLineIcon to R.string.omnix_privacy_card_speech
        ).forEach { (icon, line) -> OmnixHintRow(icon, stringResource(line), Modifier.padding(vertical = 4.dp)) }
        OmnixPill(text = stringResource(R.string.omnix_privacy_policy_link), onClick = openPolicy)
    }
}
