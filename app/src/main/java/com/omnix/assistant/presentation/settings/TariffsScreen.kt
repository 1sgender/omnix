package com.omnix.assistant.presentation.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.core.license.PlanEntitlements
import com.omnix.assistant.core.payments.ContactKind
import com.omnix.assistant.core.payments.ManualOrder
import com.omnix.assistant.core.payments.ManualOrderStatus
import com.omnix.assistant.core.payments.PaymentContact
import com.omnix.assistant.core.payments.TariffPlan
import com.omnix.assistant.core.payments.TariffsCatalog
import com.omnix.assistant.core.payments.formatPrice
import com.omnix.assistant.core.payments.orderForPlan
import com.omnix.assistant.core.payments.planRank
import com.omnix.assistant.presentation.components.OmnixCallLineIcon
import com.omnix.assistant.presentation.components.OmnixCardLineIcon
import com.omnix.assistant.presentation.components.OmnixChatBubbleLineIcon
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixMorph
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlinx.coroutines.delay

/**
 * «Тарифы»: сверху переключатель Free / Pro / Max, под ним один тариф — цена, что входит обычными
 * словами и одна кнопка. Цены и числа приходят с сервера, в приложении они не зашиты.
 *
 * «Оформить» создаёт заявку на ручную оплату; пока она ждёт, над тарифами видно, сколько и кому
 * заплатить. Оплату приложение замечает само.
 */
@Composable
fun TariffsScreen(
    state: TariffsUiState,
    onRequest: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    val catalog = state.catalog
    val waiting = catalog?.orders?.firstOrNull { it.status == ManualOrderStatus.PENDING }
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    WatchPayment(waiting, onRefresh)

    SectionScaffold(stringResource(R.string.pay_title), modifier, onBack) {
        val spacing = OmnixTheme.spacing
        // Ошибка заявки рисуется в карточке тарифа, у кнопки; здесь — только ошибка каталога.
        OmnixPresence(state.failure?.takeIf { state.failedPlanId == null }) { failure ->
            OmnixStatusCard(
                icon = OmnixInfoLineIcon,
                title = stringResource(failureText(failure)),
                modifier = Modifier.padding(bottom = spacing.md),
                tone = OmnixTone.PROBLEM
            ) {
                OmnixPrimaryButton(
                    text = stringResource(R.string.pay_retry),
                    onClick = onRefresh,
                    enabled = !state.loading,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (catalog == null) {
            if (state.loading) OmnixStatusCard(icon = OmnixCardLineIcon, title = stringResource(R.string.pay_loading))
            return@SectionScaffold
        }
        OmnixPresence(waiting) { order ->
            PaymentCard(order, catalog.contacts, Modifier.padding(bottom = spacing.md))
        }
        val shown = shownPlan(catalog, state.currentPlanId, chosenId) ?: return@SectionScaffold
        OmnixSegments(
            options = catalog.plans.map { it.id to planDisplayName(it.id) },
            selected = shown.id,
            onSelect = { chosenId = it }
        )
        Spacer(Modifier.height(spacing.md))
        OmnixMorph(shown, Modifier.omnixCard(), key = { it.id }) { plan ->
            PlanCard(
                plan = plan,
                isCurrent = planRank(plan.id) == planRank(state.currentPlanId),
                order = orderForPlan(catalog.orders, plan.id),
                creating = state.creatingPlanId == plan.id,
                failure = state.failure?.takeIf { state.failedPlanId == plan.id },
                canRequest = state.creatingPlanId == null,
                onRequest = { onRequest(plan.id) }
            )
        }
    }
}

/** Что показать сразу: выбранный человеком тариф, иначе ожидающий оплаты, свой платный или первый платный. */
internal fun shownPlan(catalog: TariffsCatalog, currentPlanId: String, chosenId: String?): TariffPlan? {
    val waitingId = catalog.orders.firstOrNull { it.status == ManualOrderStatus.PENDING }?.planId
    val plans = catalog.plans
    return plans.firstOrNull { it.id == chosenId }
        ?: plans.firstOrNull { it.id == waitingId }
        ?: plans.firstOrNull { !it.isFree && planRank(it.id) == planRank(currentPlanId) }
        ?: plans.firstOrNull { !it.isFree }
        ?: plans.firstOrNull()
}

/** Заявка ждёт оплаты: статус спрашиваем сами, пока экран открыт. */
@Composable
private fun WatchPayment(order: ManualOrder?, onRefresh: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val refresh by rememberUpdatedState(onRefresh)
    LaunchedEffect(order?.orderId, lifecycle) {
        if (order == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(PAYMENT_CHECK_MS)
                refresh()
            }
        }
    }
}

private const val PAYMENT_CHECK_MS = 15_000L

/** Сколько заплатить, что при этом сказать и как связаться. */
@Composable
private fun PaymentCard(order: ManualOrder, contacts: List<PaymentContact>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.sm)) {
        OmnixStatusCard(
            icon = OmnixCardLineIcon,
            title = stringResource(R.string.pay_due_title, formatPrice(order.amountMinor, order.currency)),
            body = stringResource(R.string.pay_due_body, order.number)
        )
        if (contacts.isEmpty()) {
            OmnixSettingsGroup { OmnixSettingRow(title = stringResource(R.string.pay_contacts_later), icon = OmnixCallLineIcon) }
        } else {
            OmnixSettingsGroup {
                contacts.forEachIndexed { index, contact ->
                    if (index > 0) OmnixGroupDivider(afterIcon = true)
                    val link = contactLink(contact)
                    OmnixSettingRow(
                        title = contact.value,
                        subtitle = listOf(stringResource(contactKindText(contact.kind)), contact.label).filter { it.isNotBlank() }.joinToString(" · "),
                        icon = if (contact.kind == ContactKind.PHONE) OmnixCallLineIcon else OmnixChatBubbleLineIcon,
                        chevron = true,
                        onClick = link?.let { { context.openContact(it) } }
                    )
                }
            }
        }
    }
}

/** Нажали на контакт: набор номера или чат с владельцем; null — открыть нечем, остаётся текст. */
internal fun contactLink(contact: PaymentContact): String? {
    val value = contact.value.trim()
    val digits = value.filter { it.isDigit() }
    return when (contact.kind) {
        ContactKind.PHONE -> digits.takeIf { it.isNotEmpty() }?.let { "tel:" + (if (value.startsWith("+")) "+" else "") + it }
        ContactKind.WHATSAPP -> digits.takeIf { it.isNotEmpty() }?.let { "https://wa.me/$it" }
        ContactKind.TELEGRAM -> TELEGRAM_NAME.matchEntire(value)?.let { "https://t.me/" + it.groupValues[1] }
        ContactKind.IMO, ContactKind.OTHER -> null
    }
}

private val TELEGRAM_NAME = Regex("(?:https?://t\\.me/|t\\.me/|@)?([A-Za-z][A-Za-z0-9_]{3,})")

private fun Context.openContact(link: String) {
    val uri = Uri.parse(link)
    val action = if (uri.scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW
    // Нет ни телефона, ни мессенджера — номер всё равно на экране.
    runCatching { startActivity(Intent(action, uri)) }
}

@Composable
private fun PlanCard(
    plan: TariffPlan,
    isCurrent: Boolean,
    order: ManualOrder?,
    creating: Boolean,
    failure: TariffsFailure?,
    canRequest: Boolean,
    onRequest: () -> Unit
) {
    val colors = OmnixTheme.colors
    val typography = OmnixTheme.typography
    val name = planDisplayName(plan.id)
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = if (plan.isFree) {
                    stringResource(R.string.pay_price_free)
                } else {
                    stringResource(R.string.pay_price_period, formatPrice(plan.priceMinor, plan.currency), plan.durationDays.toString())
                },
                style = typography.heading,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f)
            )
            if (isCurrent) CurrentBadge()
        }
        if (plan.isFree) Text(stringResource(R.string.pay_free_note), style = typography.subheadline, color = colors.textSecondary)
        entitlementLines(plan.entitlements).forEach { (included, line) -> FeatureLine(included, line) }
        if (failure != null) {
            Text(text = stringResource(failureText(failure)), style = typography.subheadline, color = colors.stateError)
        }
        // Ждущая заявка — на карточке выше; о закрытой скажем, если тариф из-за неё не включился.
        if (order != null && order.status.isFinal && !isCurrent) {
            Text(
                text = stringResource(R.string.pay_order_number, order.number) + " · " + stringResource(statusText(order.status)),
                style = typography.caption,
                color = colors.textSecondary
            )
        }
        // Свой действующий тариф тоже можно продлить заранее: сервер продлевает от даты окончания.
        if (!plan.isFree && (order == null || order.status.isFinal)) {
            OmnixPrimaryButton(
                text = when {
                    creating -> stringResource(R.string.pay_creating)
                    isCurrent -> stringResource(R.string.pay_renew, name)
                    else -> stringResource(R.string.pay_subscribe, name)
                },
                onClick = onRequest,
                enabled = canRequest,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            )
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
private fun entitlementLines(e: PlanEntitlements): List<Pair<Boolean, String>> = answerLines(e) + listOf(
    // Нажимать и печатать в чужих приложениях разрешает тариф (ClientPlanGate).
    e.uiControl to stringResource(R.string.pay_line_control),
    true to stringResource(R.string.pay_line_agent, e.dailyAgentActions),
    true to stringResource(R.string.pay_line_search, e.dailyWebSearch),
    true to stringResource(R.string.pay_line_translation, e.dailyTranslationUnits),
    true to stringResource(R.string.pay_line_briefing, e.dailyEarMinutes),
    true to stringResource(
        R.string.pay_line_automations,
        if (e.maxAutomations >= UNLIMITED_AUTOMATIONS) stringResource(R.string.pay_unlimited) else e.maxAutomations.toString()
    )
)

/** Ответы ИИ: сервер списывает их с запаса по сложности, поэтому в день их «примерно». Старый считает штуками. */
@Composable
private fun answerLines(e: PlanEntitlements): List<Pair<Boolean, String>> {
    val byReserve = e.aboutAnswersPerDay > 0
    val smart = when {
        e.dailyProAi <= 0 -> false to stringResource(R.string.pay_line_smart_none)
        byReserve -> true to stringResource(R.string.pay_line_smart_about, e.aboutStrongPerDay)
        else -> true to stringResource(R.string.pay_line_smart, e.dailyProAi, e.monthlyProAi)
    }
    if (!byReserve) return listOf(true to stringResource(R.string.pay_line_questions, e.dailyBaseAi, e.dailyVoiceAi), smart)
    return listOf(
        true to stringResource(R.string.pay_line_answers_about, e.aboutAnswersPerDay),
        smart,
        true to stringResource(R.string.pay_line_refill)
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
