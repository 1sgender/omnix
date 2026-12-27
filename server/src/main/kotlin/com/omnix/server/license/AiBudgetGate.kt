package com.omnix.server.license

import com.omnix.server.auth.AuthSource
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.ClientTier
import com.omnix.server.config.ProTierConfig
import com.omnix.server.cost.AnswerCostEstimator
import com.omnix.server.provider.ProviderId
import com.omnix.server.usage.ModelTokens
import com.omnix.server.usage.TimedTokens
import com.omnix.server.usage.UsageRepository
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Цены моделей, USD за 1 млн токенов (вход / выход). Используются для месячного бюджета
 * ИИ на человека: запрос «сколько градусов» стоит доли цента, длинный разговор с историей —
 * в десятки раз дороже, и бюджет списывает именно это, а не «один ответ».
 *
 * Цены со страниц поставщиков на 27.12.2026. Сильная модель Claude — из [ProTierConfig]; Gemini
 * 3.8 Flash — цена с 01.01.2027. Неизвестная модель считается дорого: недосчитать хуже, чем пересчитать.
 *
 * [freeKeys] — поставщики, чьи ключи на бесплатном тарифе (`AI_FREE_KEYS`): их ответы нам не стоят
 * ничего.
 */
class AiPrices(
    private val pro: ProTierConfig = ProTierConfig(),
    private val freeKeys: Set<ProviderId> = emptySet()
) {

    data class Price(val inputPerMillion: Double, val outputPerMillion: Double) {
        fun usd(inputTokens: Long, outputTokens: Long): Double =
            inputTokens * inputPerMillion / MILLION + outputTokens * outputPerMillion / MILLION
    }

    /** Сильная модель платных тарифов (Claude Opus). */
    val strong: Price = Price(pro.inputUsdPerMillion, pro.outputUsdPerMillion)

    /** [longPrompt] — в запросе больше [LONG_PROMPT_TOKENS] токенов: Haiku 5.5 тогда впятеро дороже. */
    fun of(provider: String, model: String?, longPrompt: Boolean = false): Price {
        if (isFree(provider)) return FREE
        val m = model.orEmpty().lowercase()
        return when (provider) {
            ProviderId.ANTHROPIC.name -> claude(m, longPrompt)
            ProviderId.GEMINI.name -> if ("lite" in m) GEMINI_LITE else GEMINI_FLASH
            ProviderId.GROQ.name -> groq(m)
            ProviderId.OPENROUTER.name -> OPENROUTER
            else -> UNKNOWN
        }
    }

    private fun claude(model: String, longPrompt: Boolean): Price = when {
        "haiku-4" in model -> HAIKU_4
        "haiku" in model -> if (longPrompt) HAIKU_LONG else HAIKU
        "sonnet" in model -> SONNET
        else -> strong
    }

    private fun isFree(provider: String): Boolean = freeKeys.any { it.name == provider }

    private fun groq(model: String): Price = when {
        model == SPEECH_MODEL -> SPEECH
        "gpt-oss-120b" in model -> GROQ_120B
        "gpt-oss-20b" in model -> GROQ_20B
        else -> GROQ_QWEN
    }

    /** [freeAnswer] — сколько списать за ответ, который нам ничего не стоил (бесплатный ключ). */
    fun costUsd(row: TimedTokens, freeAnswer: Price = FREE): Double {
        if (row.provider == SEARCH_PROVIDER) return searchFeeUsd(row.model)
        val grounded = row.model?.endsWith(SEARCH_SUFFIX) == true
        val price = if (isFree(row.provider) && row.model != SPEECH_MODEL) {
            freeAnswer
        } else {
            of(row.provider, row.model?.removeSuffix(SEARCH_SUFFIX), row.inputTokens > LONG_PROMPT_TOKENS)
        }
        val tokens = price.usd(row.inputTokens, row.outputTokens)
        return if (grounded) tokens + GROUNDING_FEE else tokens
    }

    /** Цена одного веб-поиска по тому, кто ответил; неизвестный — как самый дорогой (Gemini с Google). */
    fun searchFeeUsd(servedBy: String?): Double = when (servedBy?.lowercase()) {
        "serper" -> SERPER_FEE
        com.omnix.server.search.SearchOutcome.SERVED_FROM_CACHE -> 0.0
        "brave" -> BRAVE_FEE
        else -> GEMINI_SEARCH_FEE
    }

    fun costUsd(rows: List<ModelTokens>): Double = rows.sumOf { row ->
        of(row.provider, row.model, row.longPrompt).usd(row.inputTokens, row.outputTokens)
    }

    companion object {
        private const val MILLION = 1_000_000.0
        val GEMINI_FLASH = Price(1.5, 7.5)
        val GEMINI_LITE = Price(0.3, 2.5)
        val GROQ_120B = Price(0.33, 0.71)
        val GROQ_20B = Price(0.17, 0.36)
        val GROQ_QWEN = Price(0.8, 4.0)
        val HAIKU = Price(0.1, 0.5)
        val HAIKU_LONG = Price(0.5, 2.5)
        val HAIKU_4 = Price(1.0, 5.0)
        val SONNET = Price(2.0, 10.0)
        val OPENROUTER = Price(0.2, 0.6)
        val UNKNOWN = Price(3.0, 15.0)
        val FREE = Price(0.0, 0.0)

        /** Цена простого ответа для оценки до вопроса к модели. */
        fun ordinary(inputTokens: Long): Price = if (inputTokens > LONG_PROMPT_TOKENS) HAIKU_LONG else HAIKU

        /** Длиннее этого запрос к Haiku 5.5 тарифицируется дороже. */
        const val LONG_PROMPT_TOKENS = 100_000L

        /**
         * Распознавание речи в учёте: Whisper large-v3 на Groq, $0.111 за час, и фраза короче
         * [SPEECH_MIN_SECONDS] стоит как [SPEECH_MIN_SECONDS]. Секунда записывается как
         * [SPEECH_UNITS_PER_SECOND] «токена». Запасной Gemini Lite дешевле.
         */
        const val SPEECH_MODEL = "stt-audio"
        const val SPEECH_UNITS_PER_SECOND = 32
        const val SPEECH_MIN_SECONDS = 10.0
        private const val SPEECH_USD_PER_HOUR = 0.111
        private const val SECONDS_PER_HOUR = 3_600
        val SPEECH = Price(SPEECH_USD_PER_HOUR / SECONDS_PER_HOUR / SPEECH_UNITS_PER_SECOND * MILLION, 0.0)

        /** Запись в ai_usage_records для веб-поиска (/v1/search): токенов нет, есть цена запроса. */
        const val SEARCH_PROVIDER = "SEARCH"
        /** Метка модели у ответа Gemini, который искал в Google (grounding). */
        const val SEARCH_SUFFIX = "+search"
        /** Цена одного grounding-запроса: $14 за 1 000 сверх бесплатных 5 000 в месяц. */
        const val GROUNDING_FEE = 0.014

        fun withSearch(model: String?): String = (model ?: "gemini") + SEARCH_SUFFIX
        /** Serper: ~$1 за 1 000 запросов. */
        const val SERPER_FEE = 0.001
        /** Brave: $5 за 1 000 запросов; бесплатные $5 в месяц не вычитаются. */
        const val BRAVE_FEE = 0.005
        /** Gemini с поиском Google: $14 за 1 000 сверх бесплатных + короткий ответ модели. */
        const val GEMINI_SEARCH_FEE = 0.016
    }
}

/** Остаток порции для приложения. */
data class AiLeft(
    val percent: Int,
    /** Через сколько секунд порция восстановится (не меньше четырёх пятых); 0 — уже так. */
    val refillSeconds: Long,
    /** Хватит ли остатка на ответ сильной модели; на бесплатном тарифе её нет. */
    val strong: Boolean
)

/**
 * Бюджет ИИ на человека в деньгах ([PlanLimits.aiBudgets]). Каждый облачный ответ списывает свою цену
 * по токенам ([AiPrices]), поэтому лимит следует за сложностью вопроса, а не за числом вопросов.
 *
 * Деньги месяца открываются порциями ([PersonalAllowance]): за 5 часов — одна, за сутки — две, за
 * неделю — 7/30 месяца. Больше месячной суммы на человека не потратить, поэтому маржа подписки
 * гарантирована.
 *
 * Ответы бесплатного тарифа идут на бесплатных ключах и нам ничего не стоят, но списываются по цене
 * Claude Haiku: иначе лимита не было бы совсем. Проверки команд и простые ответы сверх порции
 * считаются штуками ([PlanQuotaGate]), порцию они тратят, только если ключ платный.
 *
 * Как и [PlanQuotaGate]: STATIC ADMIN/INTERNAL — без бюджета; при сбое БД — пропускает
 * (иначе сбой хранилища выключил бы ИИ всем).
 */
class AiBudgetGate(
    private val usage: UsageRepository,
    val prices: AiPrices = AiPrices(),
    private val clock: Clock = Clock.systemUTC()
) {
    sealed interface Verdict {
        data object Allowed : Verdict
        data class Exhausted(
            val window: BudgetWindow,
            val retryAfterSeconds: Long,
            val budgetUsd: Double,
            val spentUsd: Double
        ) : Verdict
    }

    /** Деньги, отложенные на ответы, которые ещё готовятся: clientId → USD. */
    private val heldUsd = ConcurrentHashMap<String, Double>()

    /**
     * Деньги под один ответ. Откладываются до вопроса к модели: иначе пачка одновременных запросов
     * видела бы один и тот же остаток и тратила его несколько раз.
     */
    inner class Hold internal constructor(private val client: AuthenticatedClient) {
        private var ownUsd = 0.0

        /** Отложить [usd] вместо прежней суммы. */
        fun keep(usd: Double) {
            val change = usd - ownUsd
            ownUsd = usd
            heldUsd.compute(client.clientId) { _, held -> ((held ?: 0.0) + change).takeIf { it > NOTHING_USD } }
        }

        fun release() = keep(0.0)

        /** Остаток без денег, отложенных на другие ответы; null — у клиента нет бюджета. */
        suspend fun allowance(): PersonalAllowance? {
            val othersUsd = (heldUsd[client.clientId] ?: 0.0) - ownUsd
            return allowanceOf(client, othersUsd.coerceAtLeast(0.0))
        }
    }

    fun hold(client: AuthenticatedClient): Hold = Hold(client)

    /** Открыты ли [windows] человека. */
    suspend fun check(
        client: AuthenticatedClient,
        windows: Set<BudgetWindow> = BudgetWindow.entries.toSet()
    ): Verdict = allowanceOf(client, pendingUsd = 0.0)?.let { verdict(it, client.planId, windows) } ?: Verdict.Allowed

    fun verdict(
        allowance: PersonalAllowance,
        planId: String?,
        windows: Set<BudgetWindow> = BudgetWindow.entries.toSet()
    ): Verdict {
        val closed = allowance.closedWindow(windows) ?: return Verdict.Allowed
        return Verdict.Exhausted(
            window = closed,
            retryAfterSeconds = allowance.reopensInSeconds(windows),
            budgetUsd = limits(planId).aiBudgets.getValue(closed),
            spentUsd = allowance.spentUsd(closed)
        )
    }

    /** Траты и бюджеты человека; null — на тарифе нет бюджета. Сбой хранилища — исключение. */
    suspend fun allowance(clientId: String, planId: String?, pendingUsd: Double = 0.0): PersonalAllowance? {
        val limits = limits(planId)
        if (limits.monthlyAiBudgetUsd <= 0.0) return null
        val now = clock.instant()
        return PersonalAllowance(
            spendings = usage.tokenRecordsSince(clientId, PersonalAllowance.earliestNeeded(now))
                .map { Spending(it.at, costUsd(it, limits)) },
            budgets = limits.aiBudgets,
            now = now,
            pendingUsd = pendingUsd
        )
    }

    /** Сколько [answer] спишет с человека на тарифе [planId]. */
    fun costUsd(answer: TimedTokens, planId: String?): Double = costUsd(answer, limits(planId))

    /** [strongAvailable] — сильная модель сейчас вообще отвечает (общий бюджет на Claude не кончился). */
    fun left(allowance: PersonalAllowance, planId: String?, strongAvailable: Boolean): AiLeft = AiLeft(
        percent = allowance.percentLeft,
        refillSeconds = allowance.refillSeconds,
        strong = strongAvailable && limits(planId).strongModel &&
            allowance.fitsStrong(AnswerCostEstimator.typicalStrongUsd(prices.strong))
    )

    private suspend fun allowanceOf(client: AuthenticatedClient, pendingUsd: Double): PersonalAllowance? {
        if (client.authSource == AuthSource.STATIC && client.tier != ClientTier.FREE) return null
        return try {
            allowance(client.clientId, client.planId, pendingUsd)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun costUsd(row: TimedTokens, limits: PlanLimits): Double = when (row.feature) {
        PlanFeature.COMMAND_AI.key, PlanFeature.BASIC_AI.key -> prices.costUsd(row)
        else -> prices.costUsd(row, freeAnswer = if (limits.strongModel) AiPrices.FREE else AiPrices.HAIKU)
    }

    private fun limits(planId: String?): PlanLimits = PlanCatalog.forPlanId(planId ?: PlanCatalog.FREE)

    private companion object {
        /** Остаток от сложения дробей, а не отложенные деньги. */
        const val NOTHING_USD = 1e-9
    }
}
