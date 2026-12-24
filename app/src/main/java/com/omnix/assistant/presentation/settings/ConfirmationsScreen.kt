package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.policy.CallConfirmationPolicy
import com.omnix.assistant.agent.policy.MessagingConfirmationPolicy
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPersonLineIcon
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * Подтверждения: когда OMNIX спрашивает, прежде чем позвонить или написать.
 * Перенесено из PrivacyScreen без изменения логики: политики и доверенные
 * контакты пишутся сразу, без общей кнопки «Сохранить».
 */
@Composable
fun ConfirmationsScreen(
    modifier: Modifier = Modifier,
    policyState: PrivacyPolicyUiState = PrivacyPolicyUiState(),
    onBack: (() -> Unit)? = null,
    onCallPolicyChange: (CallConfirmationPolicy) -> Unit = {},
    onMessagingPolicyChange: (MessagingConfirmationPolicy) -> Unit = {},
    onAddTrustedContact: (String) -> Unit = {},
    onRemoveTrustedContact: (String) -> Unit = {}
) {
    SectionScaffold(
        stringResource(R.string.omnix_confirmations_title),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_confirmations_intro)
    ) {
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_privacy_calls), Modifier.padding(top = 0.dp))
        PolicyChoices(
            options = listOf(
                CallConfirmationPolicy.ALWAYS to stringResource(R.string.omnix_privacy_calls_always),
                CallConfirmationPolicy.TRUSTED_ONLY to stringResource(R.string.omnix_privacy_calls_trusted),
                CallConfirmationPolicy.NEVER to stringResource(R.string.omnix_privacy_calls_never)
            ),
            selected = policyState.callPolicy,
            onSelect = onCallPolicyChange
        )

        OmnixSettingsSectionHeader(stringResource(R.string.omnix_privacy_messages))
        PolicyChoices(
            options = listOf(
                MessagingConfirmationPolicy.ALWAYS to stringResource(R.string.omnix_privacy_messages_always),
                MessagingConfirmationPolicy.MONEY_ONLY to stringResource(R.string.omnix_privacy_messages_money),
                MessagingConfirmationPolicy.NEVER to stringResource(R.string.omnix_privacy_messages_never)
            ),
            selected = policyState.messagingPolicy,
            onSelect = onMessagingPolicyChange
        )
        // Обязательные правила названы фактом, а не переключателем.
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_privacy_forced_title),
                subtitle = stringResource(R.string.omnix_privacy_forced_body),
                icon = OmnixShieldLineIcon,
                verticalAlignment = Alignment.Top
            )
        }

        OmnixSettingsSectionHeader(stringResource(R.string.omnix_privacy_contacts_title))
        TrustedContacts(policyState.trustedContacts, onAddTrustedContact, onRemoveTrustedContact)
        OmnixHint(stringResource(R.string.omnix_privacy_contacts_hint))
    }
}

/** Один вариант из трёх: кружок и озвучиваемое «выбрано» — один и тот же факт. */
@Composable
private fun <T> PolicyChoices(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    OmnixSettingsGroup {
        Column(Modifier.selectableGroup()) {
            options.forEachIndexed { index, (policy, label) ->
                if (index > 0) OmnixGroupDivider()
                OmnixChoiceRow(title = label, selected = policy == selected, onSelect = { onSelect(policy) })
            }
        }
    }
}

@Composable
private fun TrustedContacts(contacts: List<String>, onAdd: (String) -> Unit, onRemove: (String) -> Unit) {
    OmnixSettingsGroup {
        contacts.forEach { contact ->
            OmnixSettingRow(
                title = contact,
                icon = OmnixPersonLineIcon,
                trailing = { OmnixPill(text = stringResource(R.string.omnix_privacy_remove), onClick = { onRemove(contact) }) }
            )
            OmnixGroupDivider(afterIcon = true)
        }
        AddRow(
            fieldHint = stringResource(R.string.omnix_privacy_contact_add_hint),
            addLabel = stringResource(R.string.omnix_privacy_add),
            onAdd = onAdd
        )
    }
}
