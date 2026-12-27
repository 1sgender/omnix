package com.omnix.server.api

import com.omnix.server.license.PlanLimits
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class LicenseIssueRequest(
    @SerialName("plan_id") val planId: String,
    @SerialName("account_ref") val accountRef: String? = null,
    @SerialName("starts_at") val startsAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("one_time") val oneTime: Boolean = true,
    @SerialName("metadata") val metadata: JsonObject = JsonObject(emptyMap()),
    @SerialName("request_id") val requestId: String? = null
)

@Serializable
data class LicenseIssueResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("license_id") val licenseId: String,
    /** Shown once and never persisted in plaintext. */
    @SerialName("code") val code: String,
    @SerialName("status") val status: String,
    @SerialName("plan_id") val planId: String,
    @SerialName("issued_at") val issuedAt: String,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("request_id") val requestId: String
)

@Serializable
data class LicenseRedeemRequest(
    @SerialName("code") val code: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("request_id") val requestId: String? = null
)

@Serializable
data class LicenseRedeemResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("plan_id") val planId: String,
    @SerialName("product_id") val productId: String,
    @SerialName("starts_at") val startsAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("billing_status") val billingStatus: String,
    @SerialName("request_id") val requestId: String
)

@Serializable
data class LicenseValidateRequest(
    @SerialName("device_id") val deviceId: String,
    @SerialName("request_id") val requestId: String? = null
)

@Serializable
data class LicenseValidateResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("valid") val valid: Boolean = true,
    @SerialName("plan_id") val planId: String,
    @SerialName("product_id") val productId: String,
    @SerialName("starts_at") val startsAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("billing_status") val billingStatus: String,
    @SerialName("request_id") val requestId: String,
    /**
     * Квоты и гейты тарифа для КЛИЕНТСКОГО enforcement (часть 2).
     * Сервер считает только voice/base (AiRouter); остальное считает клиент.
     * Старые клиенты игнорируют поле (ignoreUnknownKeys).
     */
    @SerialName("entitlements") val entitlements: PlanEntitlementsDto,
    /**
     * Soft-привязка Clip: информативно, AI НЕ блокируется без клипа.
     * null = сервер не смог проверить (repo не подключён, только тесты).
     */
    @SerialName("clip") val clip: ClipBindingDto? = null,
    /**
     * Аккаунт — админ (ADMIN_ACCOUNT_IDS): клиент показывает выбор модели для
     * тестов. Решает только сервер; запросы с выбором провайдера от не-админа
     * сервер всё равно игнорирует.
     */
    @SerialName("admin") val admin: Boolean = false,
    /** Облачные модели для теста; только админу, иначе null. */
    @SerialName("admin_models") val adminModels: List<AdminCloudModelDto>? = null,
    /**
     * Сколько ответов ИИ уже засчитано (экран «Сегодня осталось» в приложении).
     * Считается тем же UsageRepository.countSince, что и PlanQuotaGate, поэтому
     * остаток на экране совпадает с тем, что пропустит сервер.
     * null = счётчик не подключён (юнит-тесты) — клиент тогда не показывает остаток.
     */
    @SerialName("usage") val usage: PlanUsageDto? = null
)

/** Использованные ответы ИИ: сутки UTC по корзинам и календарный месяц UTC для Pro. */
@Serializable
data class PlanUsageDto(
    @SerialName("used_today") val usedToday: UsedTodayDto,
    @SerialName("used_month") val usedMonth: UsedMonthDto,
    /** Потрачено облачным ИИ за месяц UTC, USD (см. AiBudgetGate); null — не посчитано. */
    @SerialName("ai_spent_month_usd") val aiSpentMonthUsd: Double? = null,
    /** Потрачено за скользящие 5 часов, USD. */
    @SerialName("ai_spent_5h_usd") val aiSpent5hUsd: Double? = null,
    /** Потрачено за скользящие 7 дней, USD. */
    @SerialName("ai_spent_week_usd") val aiSpentWeekUsd: Double? = null,
    /** Остаток порции: его и показывает приложение. */
    @SerialName("ai_left") val aiLeft: AiLeftDto? = null
)

/** Остаток порции ИИ. Приходит и с проверкой лицензии, и с каждым ответом. */
@Serializable
data class AiLeftDto(
    @SerialName("percent") val percent: Int,
    /** Через сколько секунд порция восстановится (не меньше четырёх пятых); 0 — уже так. */
    @SerialName("refill_seconds") val refillSeconds: Long,
    /** Хватит ли остатка на ответ сильной модели. */
    @SerialName("strong") val strong: Boolean
) {
    constructor(left: com.omnix.server.license.AiLeft) : this(left.percent, left.refillSeconds, left.strong)
}

@Serializable
data class UsedTodayDto(
    @SerialName("voice_ai") val voiceAi: Long,
    @SerialName("base_ai") val baseAi: Long,
    @SerialName("pro_ai") val proAi: Long
)

@Serializable
data class UsedMonthDto(
    @SerialName("pro_ai") val proAi: Long
)

/** Зеркало PlanLimits для validate-ответа (см. PlanCatalog). */
@Serializable
data class PlanEntitlementsDto(
    @SerialName("daily_voice_ai") val dailyVoiceAi: Int,
    @SerialName("daily_base_ai") val dailyBaseAi: Int,
    @SerialName("daily_agent_actions") val dailyAgentActions: Int,
    @SerialName("daily_web_search") val dailyWebSearch: Int,
    @SerialName("daily_translation_units") val dailyTranslationUnits: Int,
    @SerialName("daily_ear_minutes") val dailyEarMinutes: Int,
    @SerialName("max_automations") val maxAutomations: Int,
    @SerialName("screen_reading") val screenReading: Boolean,
    @SerialName("ui_control") val uiControl: Boolean,
    @SerialName("priority_routing") val priorityRouting: Boolean,
    @SerialName("premium_models") val premiumModels: Boolean,
    @SerialName("max_clips") val maxClips: Int,
    /** Pro-ответов (Claude) в день; 0 = Pro на тарифе недоступен. */
    @SerialName("daily_pro_ai") val dailyProAi: Int = 0,
    /** Pro-ответов в месяц; 0 = Pro на тарифе недоступен. */
    @SerialName("monthly_pro_ai") val monthlyProAi: Int = 0,
    /** Бюджет облачного ИИ на человека в месяц, USD; 0 = без бюджета. */
    @SerialName("monthly_ai_budget_usd") val monthlyAiBudgetUsd: Double = 0.0,
    /** Бюджет на скользящую неделю, USD. */
    @SerialName("weekly_ai_budget_usd") val weeklyAiBudgetUsd: Double = 0.0,
    /** Бюджет на скользящие 5 часов, USD. */
    @SerialName("five_hour_ai_budget_usd") val fiveHourAiBudgetUsd: Double = 0.0,
    /** Примерно столько обычных ответов в день: строка на экране тарифов. */
    @SerialName("about_answers_per_day") val aboutAnswersPerDay: Int = 0,
    /** Примерно столько ответов сильной модели в день; 0 = её на тарифе нет. */
    @SerialName("about_strong_per_day") val aboutStrongPerDay: Int = 0
)

/** Маппинг PlanLimits → DTO (api зависит от license, не наоборот). */
fun PlanLimits.toDto(): PlanEntitlementsDto = PlanEntitlementsDto(
    dailyVoiceAi = dailyVoiceAi,
    dailyBaseAi = dailyBaseAi,
    dailyWebSearch = dailyWebSearch,
    dailyAgentActions = dailyAgentActions,
    dailyTranslationUnits = dailyTranslationUnits,
    dailyEarMinutes = dailyEarMinutes,
    maxAutomations = maxAutomations,
    screenReading = screenReading,
    uiControl = uiControl,
    priorityRouting = priorityRouting,
    premiumModels = premiumModels,
    maxClips = maxClips,
    dailyProAi = dailyProAi,
    monthlyProAi = monthlyProAi,
    monthlyAiBudgetUsd = monthlyAiBudgetUsd,
    weeklyAiBudgetUsd = weeklyAiBudgetUsd,
    fiveHourAiBudgetUsd = fiveHourAiBudgetUsd,
    aboutAnswersPerDay = aboutAnswersPerDay,
    aboutStrongPerDay = aboutStrongPerDay
)

@Serializable
data class ClipBindingDto(
    @SerialName("has_bound_clip") val hasBoundClip: Boolean,
    @SerialName("bound_clip_count") val boundClipCount: Int,
    /**
     * V012: клиент закрывает облачный ИИ, пока не подключена одна из [pairs]
     * (CLIP_PAIR_REQUIRED). Старый сервер поля не шлёт → клиент не гейтит.
     */
    @SerialName("pair_required") val pairRequired: Boolean = false,
    /** Собственные ACTIVE-пары аккаунта (адреса — только свои). */
    @SerialName("pairs") val pairs: List<ClipPairDto> = emptyList(),
    @SerialName("max_pairs") val maxPairs: Int? = null
)

/** Публичные поля модели наушников из серверного каталога. */
@Serializable
data class ClipModelDto(
    @SerialName("id") val id: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("color_name") val colorName: String,
    @SerialName("color_hex") val colorHex: String,
    @SerialName("image_url") val imageUrl: String? = null
)

@Serializable
data class ClipPairDto(
    @SerialName("clip_serial") val clipSerial: String,
    @SerialName("bt_address") val btAddress: String,
    @SerialName("model") val model: ClipModelDto? = null,
    @SerialName("bound_at") val boundAt: String? = null,
    @SerialName("last_seen_at") val lastSeenAt: String? = null
)

@Serializable
data class LicenseRevokeRequest(
    @SerialName("license_id") val licenseId: String,
    @SerialName("reason") val reason: String,
    @SerialName("request_id") val requestId: String? = null
)

@Serializable
data class BillingCheckoutRequest(
    @SerialName("plan_id") val planId: String,
    @SerialName("provider") val provider: String,
    @SerialName("idempotency_key") val idempotencyKey: String,
    @SerialName("request_id") val requestId: String? = null
)

@Serializable
data class BillingCheckoutResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("order_id") val orderId: String,
    @SerialName("status") val status: String,
    @SerialName("provider") val provider: String,
    @SerialName("checkout_url") val checkoutUrl: String? = null,
    @SerialName("request_id") val requestId: String
)

@Serializable
data class BillingWebhookResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("result") val result: String
)
