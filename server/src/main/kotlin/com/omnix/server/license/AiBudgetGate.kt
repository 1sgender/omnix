package com.omnix.server.license

import com.omnix.server.auth.AuthSource
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.ClientTier
import com.omnix.server.config.ProTierConfig
import com.omnix.server.provider.ProviderId
import com.omnix.server.usage.ModelTokens
import com.omnix.server.usage.TimedTokens
import com.omnix.server.usage.UsageRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Цены моделей, USD за 1 млн токенов (вход / выход). Используются для месячного бюджета
 * ИИ на человека: запрос «сколько градусов» стоит доли цента, длинный разговор с историей —
 * в десятки раз дороже, и бюджет списывает именно это, а не «один ответ».
 *
 * Цены со страниц поставщиков на 26.12.2026. Claude Sonnet — из [ProTierConfig]; Gemini 3.8 Flash —
 * цена с 01.01.2027. Неизвестная модель считается дорого: недосчитать хуже, чем пересчитать.
 *
 * [freeKeys] — поставщики, чьи ключи на бесплатном тарифе (`AI_FREE_KEYS`): их ответы не стоят
 * ничего. Без этого бесплатный тариф закрывался после пяти вопросов, за которые мы не платим.
 */
class AiPrices(
    private val pro: ProTierConfig = ProTierConfig(),
    private val freeKeys: Set<ProviderId> = emptySet()
) {

    data class Price(val inputPerMillion: Double, val outputPerMillion: Double)

    /** [longPrompt] — в запросе больше [LONG_PROMPT_TOKENS] токенов: Haiku 5.5 тогда впятеро дороже. */
    fun of(provider: String, model: String?, longPrompt: Boolean = false): Price {
        if (freeKeys.any { it.name == provider }) return FREE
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
        "opus" in model -> OPUS
        else -> Price(pro.inputUsdPerMillion, pro.outputUsdPerMillion)
    }

    private fun groq(model: String): Price = when {
        model == SPEECH_MODEL -> SPEECH
        "gpt-oss-120b" in model -> GROQ_120B
        "gpt-oss-20b" in model -> GROQ_20B
        else -> GROQ_QWEN
    }

    fun costUsd(row: TimedTokens): Double {
        if (row.provider == SEARCH_PROVIDER) return searchFeeUsd(row.model)
        val grounded = row.model?.endsWith(SEARCH_SUFFIX) == true
        val price = of(row.provider, row.model?.removeSuffix(SEARCH_SUFFIX), row.inputTokens > LONG_PROMPT_TOKENS)
        val tokens = row.inputTokens * price.inputPerMillion / MILLION + row.outputTokens * price.outputPerMillion / MILLION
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
        val price = of(row.provider, row.model, row.longPrompt)
        row.inputTokens * price.inputPerMillion / MILLION + row.outputTokens * price.outputPerMillion / MILLION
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
        val OPUS = Price(5.0, 25.0)
        val OPENROUTER = Price(0.2, 0.6)
        val UNKNOWN = Price(3.0, 15.0)
        val FREE = Price(0.0, 0.0)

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

/** Окно бюджета ИИ: как у Claude — короткое (5 часов) и недельное; месяц — страховка маржи. */
enum class BudgetWindow(val key: String) { FIVE_HOURS("5h"), WEEK("week"), MONTH("month") }

/**
 * Бюджет ИИ на человека в деньгах ([PlanLimits.monthlyAiBudgetUsd]) по окнам, как у Claude:
 *
 * - **5 часов** (скользящее окно) — четверть недельного: за один вечер нельзя потратить всю неделю,
 *   а исчерпав лимит, человек ждёт часы, а не месяц;
 * - **неделя** (скользящие 7 дней) — месячный × 7/30;
 * - **месяц** (календарный UTC) — внешняя страховка: на подписчика нельзя потратить больше,
 *   чем заложено в тариф, поэтому маржа подписки гарантирована.
 *
 * Каждый успешный облачный ответ списывает свою цену по токенам ([AiPrices]); команды, которые
 * выполняет сам телефон, сюда не доходят. Окно кончилось — `Retry-After` до момента, когда
 * старые ответы выйдут из окна и бюджета снова хватит.
 *
 * Как и [PlanQuotaGate]: STATIC ADMIN/INTERNAL — без бюджета; при сбое БД — пропускает
 * (иначе сбой хранилища выключил бы ИИ всем).
 */
class AiBudgetGate(
    private val usage: UsageRepository,
    private val prices: AiPrices = AiPrices(),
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

    /** Потрачено по окнам, USD. */
    data class Spent(val fiveHoursUsd: Double, val weekUsd: Double, val monthUsd: Double)

    suspend fun spent(clientId: String): Spent {
        val now = clock.instant()
        val rows = usage.tokenRecordsSince(clientId, earliestStart(now))
        return Spent(
            fiveHoursUsd = sumSince(rows, now.minus(FIVE_HOURS)),
            weekUsd = sumSince(rows, now.minus(WEEK)),
            monthUsd = sumSince(rows, monthStart(now))
        )
    }

    suspend fun check(client: AuthenticatedClient): Verdict {
        if (client.authSource == AuthSource.STATIC && client.tier != ClientTier.FREE) return Verdict.Allowed
        val limits = PlanCatalog.forPlanId(client.planId ?: PlanCatalog.FREE)
        if (limits.monthlyAiBudgetUsd <= 0.0) return Verdict.Allowed
        val now = clock.instant()
        val rows = try {
            usage.tokenRecordsSince(client.clientId, earliestStart(now))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return Verdict.Allowed
        }
        val verdicts = listOfNotNull(
            rolling(rows, now, FIVE_HOURS, limits.fiveHourAiBudgetUsd, BudgetWindow.FIVE_HOURS),
            rolling(rows, now, WEEK, limits.weeklyAiBudgetUsd, BudgetWindow.WEEK),
            monthly(rows, now, limits.monthlyAiBudgetUsd)
        )
        // Закрыто несколькими окнами — ждать до того, что откроется последним.
        return verdicts.maxByOrNull { it.retryAfterSeconds } ?: Verdict.Allowed
    }

    /** Скользящее окно: ждать, пока старые ответы выйдут из окна и потраченное станет меньше бюджета. */
    private fun rolling(
        rows: List<TimedTokens>,
        now: Instant,
        length: Duration,
        budget: Double,
        window: BudgetWindow
    ): Verdict.Exhausted? {
        val inWindow = rows.filter { !it.at.isBefore(now.minus(length)) }.sortedBy { it.at }
        val spent = inWindow.sumOf { prices.costUsd(it) }
        if (spent < budget) return null
        var left = spent
        for (row in inWindow) {
            left -= prices.costUsd(row)
            if (left < budget) {
                val retry = Duration.between(now, row.at.plus(length)).seconds.coerceAtLeast(1)
                return Verdict.Exhausted(window, retry, budget, spent)
            }
        }
        return Verdict.Exhausted(window, length.seconds, budget, spent)
    }

    private fun monthly(rows: List<TimedTokens>, now: Instant, budget: Double): Verdict.Exhausted? {
        val start = monthStart(now)
        val spent = sumSince(rows, start)
        if (spent < budget) return null
        val next = LocalDate.ofInstant(now, ZoneOffset.UTC).withDayOfMonth(1).plusMonths(1)
            .atStartOfDay(ZoneOffset.UTC).toInstant()
        return Verdict.Exhausted(BudgetWindow.MONTH, Duration.between(now, next).seconds.coerceAtLeast(1), budget, spent)
    }

    private fun sumSince(rows: List<TimedTokens>, since: Instant): Double =
        rows.filter { !it.at.isBefore(since) }.sumOf { prices.costUsd(it) }

    private fun monthStart(now: Instant): Instant =
        LocalDate.ofInstant(now, ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant()

    private fun earliestStart(now: Instant): Instant = minOf(monthStart(now), now.minus(WEEK))

    companion object {
        val FIVE_HOURS: Duration = Duration.ofHours(5)
        val WEEK: Duration = Duration.ofDays(7)
    }
}
