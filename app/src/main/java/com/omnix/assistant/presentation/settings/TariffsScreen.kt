package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.core.license.PlanEntitlements
import com.omnix.assistant.core.payments.ContactKind
import com.omnix.assistant.core.payments.ManualOrder
import com.omnix.assistant.core.payments.ManualOrderStatus
import com.omnix.assistant.core.payments.PaymentContact
import com.omnix.assistant.core.payments.TariffPlan
import com.omnix.assistant.core.payments.formatPrice
import com.omnix.assistant.core.payments.orderForPlan
import com.omnix.assistant.core.payments.planRank
import com.omnix.assistant.presentation.components.OmnixCardLineIcon
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * «Тарифы»: Free, Pro и Max с ценой и лимитами из каталога сервера.
 * «Получить» создаёт заявку на ручную оплату: номер, сумма и контакты владельца.
 */
@Composable
fun TariffsScreen(
    state: TariffsUiState,
    onRequest: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    SectionScaffold(stringResource(R.string.pay_title), modifier, onBack) {
        val catalog = state.catalog
        // Ошибка заявки рисуется в карточке плана (она внизу экрана), здесь — только ошибка каталога.
        OmnixPresence(state.failure?.takeIf { state.failedPlanId == null }) { failure ->
            OmnixStatusCard(
                icon = OmnixInfoLineIcon,
                title = stringResource(failureText(failure)),
                tone = OmnixTone.PROBLEM
            ) {
                OmnixPrimaryButton(
                    text = stringResource(R.string.pay_retry),
                    onClick = onRefresh,
                    enabled = !state.loading,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(OmnixTheme.spacing.md))
        }
        if (catalog == null) {
            if (state.loading) OmnixStatusCard(icon = OmnixCardLineIcon, title = stringResource(R.string.pay_loading))
            return@SectionScaffold
        }
        val currentRank = planRank(state.currentPlanId)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            PlanComparison(catalog.plans, currentRank)
            catalog.plans.forEach { plan ->
                PlanCard(
                    plan = plan,
                    isCurrent = planRank(plan.id) == currentRank,
                    order = orderForPlan(catalog.orders, plan.id),
                    contacts = catalog.contacts,
                    creating = state.creatingPlanId == plan.id,
                    failure = state.failure?.takeIf { state.failedPlanId == plan.id },
                    canRequest = !plan.isFree && state.creatingPlanId == null,
                    onRequest = { onRequest(plan.id) }
                )
            }
            // Каталог уже на экране: без этого «Обновить статус» после оплаты ничем не отвечал.
            OmnixSecondaryButton(
                text = stringResource(if (state.loading) R.string.pay_loading else R.string.pay_refresh),
                onClick = onRefresh,
                enabled = !state.loading,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Сравнение тарифов одной таблицей: колонки Free / Pro / Max, строки — дневные лимиты.
 * Числа берутся из entitlements каталога сервера, в приложении они не зашиты.
 */
@Composable
private fun PlanComparison(plans: List<TariffPlan>, currentRank: Int) {
    if (plans.isEmpty()) return
    val colors = OmnixTheme.colors
    val rows = listOf(
        R.string.plan_meter_flash to { e: PlanEntitlements -> e.dailyBaseAi },
        R.string.plan_meter_search to { e: PlanEntitlements -> e.dailyWebSearch },
        R.string.plan_meter_translation to { e: PlanEntitlements -> e.dailyTranslationUnits },
        R.string.plan_meter_ear to { e: PlanEntitlements -> e.dailyEarMinutes }
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .omnixCard()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.pay_compare_title),
            style = OmnixTheme.typography.headline,
            color = colors.textPrimary
        )
        Text(
            text = stringResource(R.string.pay_compare_note),
            style = OmnixTheme.typography.caption,
            color = colors.textSecondary
        )
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Spacer(Modifier.weight(1.3f))
            plans.forEach { plan ->
                val current = planRank(plan.id) == currentRank
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Text(
                        // Короткое имя на языке приложения (Free/Pro/Max): серверное «OMNIX Free»
                        // в узкой колонке обрезалось и не переводилось (аудит 13.12).
                        text = planDisplayName(plan.id),
                        style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                        color = if (current) colors.accentBrand else colors.textPrimary,
                        maxLines = 1
                    )
                    Text(
                        text = if (plan.isFree) {
                            stringResource(R.string.pay_price_free)
                        } else {
                            formatPrice(plan.priceMinor, plan.currency)
                        },
                        style = OmnixTheme.typography.caption2,
                        color = colors.textSecondary,
                        textAlign = TextAlign.End
                    )
                }
            }
        }
        rows.forEach { (label, value) ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.textPrimary.copy(alpha = 0.06f)))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(label),
                    style = OmnixTheme.typography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1.3f)
                )
                plans.forEach { plan ->
                    Text(
                        text = value(plan.entitlements).toString(),
                        style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.Medium, fontSize = 15.sp),
                        color = colors.textPrimary,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlanCard(
    plan: TariffPlan,
    isCurrent: Boolean,
    order: ManualOrder?,
    contacts: List<PaymentContact>,
    creating: Boolean,
    failure: TariffsFailure?,
    canRequest: Boolean,
    onRequest: () -> Unit
) {
    val colors = OmnixTheme.colors
    val typography = OmnixTheme.typography
    OmnixSettingsGroup {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = plan.name, style = typography.heading, color = colors.textPrimary, modifier = Modifier.weight(1f))
                if (isCurrent) CurrentBadge()
            }
            Text(
                text = if (plan.isFree) {
                    stringResource(R.string.pay_price_free) + " · " + stringResource(R.string.pay_free_note)
                } else {
                    stringResource(R.string.pay_price_period, formatPrice(plan.priceMinor, plan.currency), plan.durationDays.toString())
                },
                style = typography.callout,
                color = if (plan.isFree) colors.textSecondary else colors.textPrimary
            )
            entitlementLines(plan.entitlements).forEach { (included, line) -> FeatureLine(included, line) }
            if (order != null) {
                OrderBlock(order, contacts)
            }
            val canOrderAgain = order == null || order.status.isFinal
            if (failure != null) {
                Text(text = stringResource(failureText(failure)), style = typography.subheadline, color = colors.stateError)
            }
            // Свой действующий план тоже можно продлить заранее: сервер продлевает от даты окончания.
            if (!plan.isFree && canOrderAgain) {
                OmnixPrimaryButton(
                    text = when {
                        creating -> stringResource(R.string.pay_creating)
                        isCurrent -> stringResource(R.string.pay_renew, plan.name)
                        else -> stringResource(R.string.pay_subscribe, plan.name)
                    },
                    onClick = onRequest,
                    enabled = canRequest,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                )
            }
        }
    }
}

/** «Ваш тариф» — заметная метка на карточке, а не строка среди прочего текста. */
@Composable
private fun CurrentBadge() {
    Text(
        text = stringResource(R.string.pay_current),
        style = OmnixTheme.typography.caption,
        color = OmnixTheme.colors.onActionPrimary,
        modifier = Modifier
            .background(OmnixTheme.colors.actionPrimary, CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

/** Что входит: галочка, а чего в тарифе нет — крестик и приглушённый текст. */
@Composable
private fun FeatureLine(included: Boolean, text: String) {
    val colors = OmnixTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (included) OmnixCheckLineIcon else OmnixCloseLineIcon,
            contentDescription = null,
            tint = if (included) colors.textPrimary else colors.textTertiary,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = text,
            style = OmnixTheme.typography.subheadline,
            color = if (included) colors.textPrimary else colors.textTertiary
        )
    }
}

@Composable
private fun OrderBlock(order: ManualOrder, contacts: List<PaymentContact>) {
    val colors = OmnixTheme.colors
    val typography = OmnixTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = stringResource(R.string.pay_order_number, order.number),
            style = typography.headline,
            color = colors.textPrimary
        )
        Text(
            text = stringResource(statusText(order.status)),
            style = typography.body,
            color = colors.textPrimary
        )
        if (order.status == ManualOrderStatus.PENDING) {
            Text(
                text = stringResource(R.string.pay_order_amount, formatPrice(order.amountMinor, order.currency)),
                style = typography.body,
                color = colors.textSecondary
            )
            Text(
                text = stringResource(R.string.pay_instruction, order.number),
                style = typography.body,
                color = colors.textSecondary
            )
            Text(text = stringResource(R.string.pay_contacts_title), style = typography.headline, color = colors.textPrimary)
            if (contacts.isEmpty()) {
                Text(text = stringResource(R.string.pay_contacts_later), style = typography.body, color = colors.textSecondary)
            } else {
                contacts.forEach { contact ->
                    Text(text = contactLine(contact), style = typography.body, color = colors.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun contactLine(contact: PaymentContact): String {
    val kind = stringResource(contactKindText(contact.kind))
    return if (contact.label.isBlank()) "$kind: ${contact.value}" else "$kind: ${contact.value} (${contact.label})"
}

@Composable
private fun entitlementLines(e: PlanEntitlements): List<Pair<Boolean, String>> = buildList {
    // Flash, поиск, перевод и «ухо» уже есть в таблице сравнения над карточками —
    // в карточке только то, чего в таблице нет (аудит 13.12: лимиты повторялись дважды).
    add(true to stringResource(R.string.pay_line_voice, e.dailyVoiceAi))
    if (e.dailyProAi > 0) {
        add(true to stringResource(R.string.pay_line_pro, e.dailyProAi, e.monthlyProAi))
    } else {
        add(false to stringResource(R.string.pay_line_pro_none))
    }
    add(true to stringResource(R.string.pay_line_agent, e.dailyAgentActions))
    add(
        true to stringResource(
            R.string.pay_line_automations,
            if (e.maxAutomations >= UNLIMITED_AUTOMATIONS) {
                stringResource(R.string.pay_unlimited)
            } else {
                e.maxAutomations.toString()
            }
        )
    )
}

private const val UNLIMITED_AUTOMATIONS = 1_000

internal fun statusText(status: ManualOrderStatus): Int = when (status) {
    ManualOrderStatus.PENDING -> R.string.pay_status_pending
    ManualOrderStatus.PAID -> R.string.pay_status_paid
    ManualOrderStatus.CANCELED -> R.string.pay_status_canceled
    ManualOrderStatus.EXPIRED -> R.string.pay_status_expired
    ManualOrderStatus.UNKNOWN -> R.string.pay_status_unknown
}

internal fun failureText(failure: TariffsFailure): Int = when (failure) {
    TariffsFailure.NoConnection -> R.string.pay_error_connection
    TariffsFailure.Server -> R.string.pay_error_server
    TariffsFailure.NoLicense -> R.string.pay_error_no_license
    TariffsFailure.Busy -> R.string.pay_error_busy
}

internal fun contactKindText(kind: ContactKind): Int = when (kind) {
    ContactKind.PHONE -> R.string.pay_contact_phone
    ContactKind.TELEGRAM -> R.string.pay_contact_telegram
    ContactKind.IMO -> R.string.pay_contact_imo
    ContactKind.WHATSAPP -> R.string.pay_contact_whatsapp
    ContactKind.OTHER -> R.string.pay_contact_other
}
