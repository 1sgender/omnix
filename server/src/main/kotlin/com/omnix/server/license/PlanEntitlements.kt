package com.omnix.server.license

/**
 * Тарифы OMNIX: FREE / PRO / OMNIX (в продукте «Max»; id `omnix` сохранён,
 * на нём уже выданы лицензии).
 *
 * Утверждено владельцем 2026-11-13 (цены в BILLING_PLANS: 0 / 149 / 299 TMT в мес.);
 * лимиты Flash, поиска, перевода и «уха» пересмотрены 2026-11-17 по модели себестоимости
 * (курс 19,5 TMT/USD): при выборке ВСЕХ лимитов сразу тариф не должен уходить в минус.
 * Ниже в списке стоят прежние утверждённые цифры, действуют значения из PlanCatalog:
 * - Free идёт с наушниками навсегда и должен стоить нам ~0 (бесплатные ключи Gemini);
 * - голосовой AI (Flash): 10 / 300 / 1000 в день;
 * - базовый AI (Flash, чат): 10 / 300 / 1000 в день;
 * - Pro (Claude Sonnet): 0 / 15 в день и 150 в мес. / 40 в день и 400 в мес. Пересчитано 26.12:
 *   ответ стоит около $0.012, и прежние 250 и 600 не помещались в бюджет тарифа ($2.5 и $6);
 * - остальные вопросы платных тарифов — Claude Haiku, бесплатного — Gemini Flash-Lite;
 * - деньги человека кончились — ещё [PlanLimits.dailyBasicAi] простых ответов в день на бесплатных ключах;
 * - 7 дней Pro бесплатно при первой привязке наушников (пробная лицензия plan=pro);
 * - сервер считает ТОЛЬКО voice/base (они идут через AiRouter);
 *   остальные квоты (agent/web/translation/ear/automations) и boolean-гейты
 *   везёт клиент: он получает их из validate-ответа (часть 2).
 *
 * Лимиты меняются серверным деплоем, БЕЗ обновления приложения.
 * Неизвестный planId = лимиты FREE (безопасный дефолт, fail-closed).
 */
enum class PlanFeature(val key: String) {
    VOICE_AI("voice_ai"),
    BASE_AI("base_ai"),

    /** Ответы уровня Pro (Claude): отдельная корзина, считается только когда ответил Claude. */
    PRO_AI("pro_ai"),

    /**
     * Проверка команд телефона («включи фонарик»). Отдельная корзина: иначе десять команд
     * съедали бы все голосовые вопросы бесплатного тарифа на день. Сюда же идут просьбы к памяти.
     */
    COMMAND_AI("command_ai"),

    /** Простые ответы на бесплатных ключах, когда бюджет человека в деньгах кончился. */
    BASIC_AI("basic_ai")
}

data class PlanLimits(
    val dailyVoiceAi: Int,
    val dailyBaseAi: Int,
    val dailyAgentActions: Int,
    val dailyWebSearch: Int,
    val dailyTranslationUnits: Int,
    val dailyEarMinutes: Int,
    val maxAutomations: Int,
    val screenReading: Boolean,
    val uiControl: Boolean,
    val priorityRouting: Boolean,
    val premiumModels: Boolean,
    val maxClips: Int,
    /** Pro-ответов в день (Claude); 0 = Pro недоступен на тарифе. */
    val dailyProAi: Int = 0,
    /** Pro-ответов в календарный месяц UTC; 0 = Pro недоступен. */
    val monthlyProAi: Int = 0,
    /**
     * Бюджет облачного ИИ на человека в месяц, USD ([AiBudgetGate]): каждый ответ списывает
     * свою цену по токенам. Главный лимит тарифа; счётчики выше — страховка от злоупотреблений.
     * 0 = без бюджета.
     */
    val monthlyAiBudgetUsd: Double = 0.0,
    /** Проверок команд в день. Кончились — телефон выполняет команды сам, без проверки. */
    val dailyCommandAi: Int = 15,
    /** Простых ответов в день после того, как кончился [monthlyAiBudgetUsd]: вместо отказа. */
    val dailyBasicAi: Int = 10
) {
    /** Бюджет ИИ на скользящую неделю: месячный × 7/30 ([AiBudgetGate]). */
    val weeklyAiBudgetUsd: Double get() = monthlyAiBudgetUsd * DAYS_IN_WEEK / DAYS_IN_MONTH

    /** Бюджет ИИ на скользящие 5 часов: четверть недельного — неделю не потратить за вечер. */
    val fiveHourAiBudgetUsd: Double get() = weeklyAiBudgetUsd / FIVE_HOUR_SHARES_PER_WEEK

    /** Дневная квота, которую считает сервер (null = сервером не считается). */
    fun serverQuota(feature: PlanFeature): Int? =
        when (feature) {
            PlanFeature.VOICE_AI -> dailyVoiceAi
            PlanFeature.BASE_AI -> dailyBaseAi
            PlanFeature.PRO_AI -> dailyProAi
            PlanFeature.COMMAND_AI -> dailyCommandAi
            PlanFeature.BASIC_AI -> dailyBasicAi
        }
}

object PlanCatalog {
    const val FREE = "free"
    const val OMNIX = "omnix"
    const val PRO = "pro"

    private val free = PlanLimits(
        dailyVoiceAi = 10,
        dailyBaseAi = 10,
        dailyAgentActions = 5,
        dailyWebSearch = 5,
        dailyTranslationUnits = 15,
        dailyEarMinutes = 10,
        maxAutomations = 3,
        screenReading = false,
        uiControl = false,
        priorityRouting = false,
        premiumModels = false,
        maxClips = 1,
        dailyProAi = 0,
        monthlyProAi = 0,
        monthlyAiBudgetUsd = 0.15
    )

    private val omnix = PlanLimits(
        dailyVoiceAi = 300,
        dailyBaseAi = 300,
        dailyAgentActions = 500,
        dailyWebSearch = 60,
        dailyTranslationUnits = 300,
        // Fair-use cap против абуза; в UI подаётся как «безлимит».
        dailyEarMinutes = 120,
        maxAutomations = Int.MAX_VALUE,
        screenReading = true,
        uiControl = true,
        priorityRouting = true,
        premiumModels = true,
        maxClips = 2,
        dailyProAi = 40,
        monthlyProAi = 400,
        monthlyAiBudgetUsd = 6.0,
        dailyCommandAi = 600,
        dailyBasicAi = 40
    )

    private val pro = PlanLimits(
        dailyVoiceAi = 150,
        dailyBaseAi = 150,
        dailyAgentActions = 100,
        dailyWebSearch = 30,
        dailyTranslationUnits = 100,
        dailyEarMinutes = 45,
        maxAutomations = Int.MAX_VALUE,
        screenReading = true,
        uiControl = true,
        priorityRouting = false,
        premiumModels = false,
        maxClips = 1,
        dailyProAi = 15,
        monthlyProAi = 150,
        monthlyAiBudgetUsd = 2.5,
        dailyCommandAi = 250,
        dailyBasicAi = 20
    )

    fun forPlanId(planId: String): PlanLimits =
        when (planId) {
            OMNIX -> omnix
            PRO -> pro
            else -> free
        }
}

private const val DAYS_IN_WEEK = 7.0
private const val DAYS_IN_MONTH = 30.0
private const val FIVE_HOUR_SHARES_PER_WEEK = 4.0
