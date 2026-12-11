package com.omnix.server.license

import com.omnix.server.auth.AuthSource
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.ClientTier
import com.omnix.server.config.ProTierConfig
import com.omnix.server.provider.ProviderId
import com.omnix.server.usage.ModelTokens
import com.omnix.server.usage.UsageRepository
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Цены моделей, USD за 1 млн токенов (вход / выход). Используются для месячного бюджета
 * ИИ на человека: запрос «сколько градусов» стоит доли цента, длинный разговор с историей —
 * в десятки раз дороже, и бюджет списывает именно это, а не «один ответ».
 *
 * Claude — из [ProTierConfig] (как у [ProBudgetGuard]); Gemini 3.8 Flash — цена с 01.01.2027,
 * Flash-Lite — отдельная. Неизвестная модель считается дорого: недосчитать хуже, чем пересчитать.
 */
class AiPrices(private val pro: ProTierConfig = ProTierConfig()) {

    data class Price(val inputPerMillion: Double, val outputPerMillion: Double)

    fun of(provider: String, model: String?): Price {
        val m = model.orEmpty().lowercase()
        return when (provider) {
            ProviderId.ANTHROPIC.name -> Price(pro.inputUsdPerMillion, pro.outputUsdPerMillion)
            ProviderId.GEMINI.name -> if ("lite" in m) GEMINI_LITE else GEMINI_FLASH
            ProviderId.GROQ.name -> GROQ
            ProviderId.OPENROUTER.name -> OPENROUTER
            else -> UNKNOWN
        }
    }

    fun costUsd(rows: List<ModelTokens>): Double = rows.sumOf { row ->
        val price = of(row.provider, row.model)
        row.inputTokens * price.inputPerMillion / MILLION + row.outputTokens * price.outputPerMillion / MILLION
    }

    companion object {
        private const val MILLION = 1_000_000.0
        val GEMINI_FLASH = Price(1.5, 7.5)
        val GEMINI_LITE = Price(0.3, 2.5)
        val GROQ = Price(0.15, 0.75)
        val OPENROUTER = Price(0.2, 0.6)
        val UNKNOWN = Price(3.0, 15.0)
    }
}

/**
 * Месячный бюджет ИИ на человека в деньгах ([PlanLimits.monthlyAiBudgetUsd]).
 *
 * Считает успешные ответы облака клиента за календарный месяц UTC по их токенам и ценам
 * [AiPrices]. Бюджет кончился — облачные ответы закрыты до 1-го числа; команды, которые
 * выполняет сам телефон, сюда не доходят и бюджет не тратят. Маржа подписки этим
 * гарантирована: на подписчика нельзя потратить больше, чем заложено в тариф.
 *
 * Как и [PlanQuotaGate]: STATIC ADMIN/INTERNAL — без бюджета; при сбое БД — пропускает
 * (иначе сбой хранилища выключил бы ИИ всем), расход оценит следующий запрос.
 */
class AiBudgetGate(
    private val usage: UsageRepository,
    private val prices: AiPrices = AiPrices(),
    private val clock: Clock = Clock.systemUTC()
) {
    sealed interface Verdict {
        data object Allowed : Verdict
        data class Exhausted(val retryAfterSeconds: Long, val budgetUsd: Double, val spentUsd: Double) : Verdict
    }

    /** Расход клиента за текущий месяц UTC, USD. */
    suspend fun spentUsd(clientId: String): Double =
        prices.costUsd(usage.tokenUsageSince(clientId, monthStart().atStartOfDay(ZoneOffset.UTC).toInstant()))

    suspend fun check(client: AuthenticatedClient): Verdict {
        if (client.authSource == AuthSource.STATIC && client.tier != ClientTier.FREE) return Verdict.Allowed
        val budget = PlanCatalog.forPlanId(client.planId ?: PlanCatalog.FREE).monthlyAiBudgetUsd
        if (budget <= 0.0) return Verdict.Allowed
        val spent = try {
            spentUsd(client.clientId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return Verdict.Allowed
        }
        if (spent < budget) return Verdict.Allowed
        val nextMonth = monthStart().plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant()
        val retryAfter = Duration.between(clock.instant(), nextMonth).seconds.coerceAtLeast(1)
        return Verdict.Exhausted(retryAfter, budget, spent)
    }

    private fun monthStart(): LocalDate = LocalDate.now(clock).withDayOfMonth(1)
}
