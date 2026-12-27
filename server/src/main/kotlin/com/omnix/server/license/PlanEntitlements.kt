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
 * - вопросы голосом и в чате с 27.12 штуками не считаются: лимит — деньги по токенам
 *   ([PlanLimits.aiBudgets]), поэтому простой вопрос почти ничего не тратит, а сложный — в десятки
 *   раз больше. Деньги открываются порциями: за один подход весь месяц не потратить;
 * - платным тарифам на простое отвечает Claude Haiku, на сложное — Claude Opus, бесплатному —
 *   Gemini Flash-Lite;
 * - порция кончилась — ещё [PlanLimits.dailyBasicAi] простых ответов в день на бесплатных ключах;
 * - 7 дней Pro бесплатно при первой привязке наушников (пробная лицензия plan=pro);
 * - квоты agent/web/translation/ear/automations и boolean-гейты везёт клиент: он получает
 *   их из validate-ответа (часть 2).
 *
 * Лимиты меняются серверным деплоем, БЕЗ обновления приложения.
 * Неизвестный planId = лимиты FREE (безопасный дефолт, fail-closed).
 */
enum class PlanFeature(val key: String) {
    VOICE_AI("voice_ai"),
    BASE_AI("base_ai"),

    /** Ответы сильной модели (Claude Opus): отдельная корзина, только для учёта. */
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
    /**
     * Ответов сильной модели в день и в месяц. С 27.12 их число ограничивают только деньги, цифры
     * нужны прежним версиям приложения. 0 = сильной модели на тарифе нет.
     */
    val dailyProAi: Int = 0,
    val monthlyProAi: Int = 0,
    /**
     * Бюджет облачного ИИ на человека в месяц, USD ([AiBudgetGate]): каждый ответ списывает
     * свою цену по токенам. Главный лимит тарифа. 0 = без бюджета.
     */
    val monthlyAiBudgetUsd: Double = 0.0,
    /** На сколько порций делится неделя: чем больше, тем ровнее расход. */
    val portionsPerWeek: Int = 7,
    /** Проверок команд в день. Кончились — телефон выполняет команды сам, без проверки. */
    val dailyCommandAi: Int = 15,
    /** Простых ответов в день после того, как кончилась порция: вместо отказа. */
    val dailyBasicAi: Int = 10,
    /**
     * Сколько обычных и сильных ответов в день примерно дают деньги тарифа, если пользоваться им каждый
     * день. Только для экрана тарифов: человеку понятнее ответы, чем доллары.
     */
    val aboutAnswersPerDay: Int = 10,
    val aboutStrongPerDay: Int = 0
) {
    /** На тарифе отвечает Claude, на сложные вопросы — сильная модель. */
    val strongModel: Boolean get() = monthlyProAi > 0

    /** Бюджет ИИ на скользящую неделю: месячный × 7/30 ([AiBudgetGate]). */
    val weeklyAiBudgetUsd: Double get() = monthlyAiBudgetUsd * DAYS_IN_WEEK / DAYS_IN_MONTH

    /** Одна порция: столько открыто за скользящие 5 часов. */
    val fiveHourAiBudgetUsd: Double get() = weeklyAiBudgetUsd / portionsPerWeek

    /** Деньги тарифа по окнам: порция, сутки, неделя, месяц. */
    val aiBudgets: Map<BudgetWindow, Double>
        get() = mapOf(
            BudgetWindow.FIVE_HOURS to fiveHourAiBudgetUsd,
            BudgetWindow.DAY to fiveHourAiBudgetUsd * PORTIONS_PER_DAY,
            BudgetWindow.WEEK to weeklyAiBudgetUsd,
            BudgetWindow.MONTH to monthlyAiBudgetUsd
        )

    /** Дневная квота в штуках, которую считает сервер; null — штуками не считается. */
    fun serverQuota(feature: PlanFeature): Int? =
        when (feature) {
            PlanFeature.VOICE_AI, PlanFeature.BASE_AI -> null
            PlanFeature.PRO_AI -> if (strongModel) null else 0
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
        monthlyAiBudgetUsd = 0.15,
        // Порция крупнее: один поиск стоит $0.005 и занимал бы всю седьмую часть недели.
        portionsPerWeek = 4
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
        dailyBasicAi = 40,
        aboutAnswersPerDay = 40,
        aboutStrongPerDay = 5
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
        dailyBasicAi = 20,
        aboutAnswersPerDay = 20,
        aboutStrongPerDay = 2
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

/** За сутки — две порции: день с длинным разговором можно, неделю за день — нельзя. */
private const val PORTIONS_PER_DAY = 2
