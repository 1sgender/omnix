package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.omnix.assistant.R
import com.omnix.assistant.agent.localai.LocalModelSpec
import com.omnix.assistant.core.admin.AdminModelPin
import com.omnix.assistant.core.admin.AdminModelState
import com.omnix.assistant.core.admin.cloudModelLabel
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.localmodel.rememberLocalModelSpec
import com.omnix.assistant.voice.wakeword.phrase.WakeEngineKind
import com.omnix.assistant.voice.wakeword.phrase.WakePhrase

/**
 * Тест моделей (только админ): любая модель телефона или облака отвечает на
 * все запросы, под ответом подписано, кто ответил. Модель телефона меняется
 * после перезапуска: она выбирается при старте приложения.
 */
@Composable
fun AdminModelSection(
    state: AdminModelState,
    onPin: (AdminModelPin) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeSpec = rememberLocalModelSpec()
    val options = buildList {
        add(AdminModelPin.None to stringResource(R.string.omnix_admin_models_default))
        LocalModelSpec.ALL.forEach { spec ->
            add(AdminModelPin.Phone(spec.modelId) to stringResource(R.string.omnix_admin_answer_phone, spec.displayName))
        }
        state.cloudModels.forEach { model ->
            add(AdminModelPin.Cloud(model.provider) to cloudModelLabel(model.provider, model.model))
        }
    }
    val pin = state.pin
    val restartNeeded = pin is AdminModelPin.Phone && pin.specId != activeSpec.modelId

    Column(modifier) {
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_admin_models_title))
        AdminChoices(options, selected = pin, onSelect = onPin)
        OmnixHint(stringResource(R.string.omnix_admin_models_body))
        if (restartNeeded) {
            OmnixHint(stringResource(R.string.omnix_admin_models_restart), color = OmnixTheme.colors.stateWarning)
        }
    }
}

/**
 * Тест фразы вызова (только админ): новая фраза «Окей, Омни», одно «Омни» на
 * том же движке и прежняя модель «Omni» — чтобы сравнить на своём телефоне.
 * Действует со следующего запуска прослушивания.
 */
@Composable
fun AdminWakeSection(
    current: Pair<WakeEngineKind, WakePhrase>,
    onSelect: (WakeEngineKind, WakePhrase) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = listOf(
        Triple(WakeEngineKind.PHRASE, WakePhrase.ALL, stringResource(R.string.omnix_admin_wake_all)),
        Triple(WakeEngineKind.PHRASE, WakePhrase.OKAY_OMNI, stringResource(R.string.omnix_admin_wake_okay_omni)),
        Triple(WakeEngineKind.PHRASE, WakePhrase.OMNI, stringResource(R.string.omnix_admin_wake_omni)),
        Triple(WakeEngineKind.OWNER, WakePhrase.ALL, stringResource(R.string.omnix_admin_wake_owner)),
        Triple(WakeEngineKind.TWO_STAGE, WakePhrase.ALL, stringResource(R.string.omnix_admin_wake_two_stage)),
        Triple(WakeEngineKind.LEGACY_OMNI, WakePhrase.ALL, stringResource(R.string.omnix_admin_wake_legacy)),
    )
    // Прежняя модель не зависит от фразы: отмечаем её по движку.
    val selected = options.firstOrNull { (engine, phrase, _) ->
        engine == current.first && (engine.usesOww || phrase == current.second)
    }
    Column(modifier) {
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_admin_wake_title))
        AdminChoices(options.map { it to it.third }, selected) { (engine, phrase, _) -> onSelect(engine, phrase) }
        OmnixHint(stringResource(R.string.omnix_admin_wake_body))
    }
}

/** Чувствительность фразы вызова: число понятно только тому, кто её подбирает, поэтому подпись словом. */
@Composable
internal fun WakeSensitivity(value: Float, onChange: (Float) -> Unit) {
    OmnixSettingsGroup {
        OmnixSliderRow(
            title = stringResource(R.string.omnix_voice_sensitivity),
            value = value,
            valueLabel = stringResource(
                when {
                    value < 0.2f -> R.string.omnix_sensitivity_lowest
                    value < 0.4f -> R.string.omnix_sensitivity_low
                    value < 0.6f -> R.string.omnix_sensitivity_normal
                    value < 0.8f -> R.string.omnix_sensitivity_high
                    else -> R.string.omnix_sensitivity_highest
                }
            ),
            valueRange = 0f..1f,
            onValueChange = onChange,
            icon = OmnixTuneLineIcon,
            ends = stringResource(R.string.omnix_sensitivity_end_low) to stringResource(R.string.omnix_sensitivity_end_high)
        )
    }
}

@Composable
private fun <T> AdminChoices(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit) {
    OmnixSettingsGroup {
        Column(Modifier.selectableGroup()) {
            options.forEachIndexed { index, (option, label) ->
                if (index > 0) OmnixGroupDivider()
                OmnixChoiceRow(title = label, selected = option == selected, onSelect = { onSelect(option) })
            }
        }
    }
}
