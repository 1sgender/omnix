package com.omnix.assistant.agent.translator

import android.util.Log
import com.omnix.assistant.core.license.ClientPlanGate
import com.omnix.assistant.core.license.ClientQuotaFeature
import com.omnix.assistant.core.network.NetworkMonitor
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.repository.AIRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

enum class InterpreterMode {
    EAR_ONLY,     // Собеседник говорит на иностранном ➔ перевод идёт мне в наушник
    TWO_WAY       // Двусторонний диалог
}

/**
 * Провайдер перевода поверх основной LLM проекта.
 *
 * Это единственный реально работающий бэкенд перевода в v0.2 — и он честно
 * помечен как онлайновый. Офлайн-модели перевода в проекте нет, поэтому
 * офлайн-провайдер не объявляется «на всякий случай»: движок вернёт
 * NETWORK_REQUIRED вместо тихой подмены результата.
 */
@Singleton
class LlmTranslationProvider @Inject constructor(
    private val aiRepository: AIRepository,
    private val networkMonitor: NetworkMonitor,
    /** V012: облачный переводчик — только с подключённой парой OMNIX. */
    private val pairAccess: com.omnix.assistant.agent.decision.CloudPairAccess =
        com.omnix.assistant.agent.decision.CloudPairAccess.OPEN
) : TranslationProvider {

    override val providerId: String = "llm"
    override val isOffline: Boolean = false

    override fun supports(sourceLang: String, targetLang: String): Boolean =
        TranslationLanguages.isSupported(targetLang) &&
            (sourceLang == "auto" || TranslationLanguages.isSupported(sourceLang))

    override suspend fun isAvailable(): Boolean =
        networkMonitor.isCurrentlyOnline() && pairBlocked() == null

    private fun pairBlocked(): String? =
        pairAccess.blockedMessage(com.omnix.assistant.agent.decision.CloudUse.FULL)

    /**
     * Сеть есть, а облако закрыто (нет наушников OMNIX) — это не «нужен интернет»:
     * пользователь видит настоящую причину из [pairAccess].
     */
    override suspend fun unavailableResult(): TranslationResult {
        if (!networkMonitor.isCurrentlyOnline()) return TranslationResult.NetworkRequired(NO_NETWORK)
        return pairBlocked()?.let { TranslationResult.Error(it) } ?: TranslationResult.NetworkRequired(NO_NETWORK)
    }

    override suspend fun translate(
        text: String,
        sourceLang: String,
        targetLang: String
    ): TranslationResult = withContext(Dispatchers.IO) {
        if (!supports(sourceLang, targetLang)) {
            return@withContext TranslationResult.Unsupported(sourceLang, targetLang)
        }
        if (!networkMonitor.isCurrentlyOnline()) {
            return@withContext TranslationResult.NetworkRequired(NO_NETWORK)
        }
        pairBlocked()?.let { return@withContext TranslationResult.Error(it) }

        val targetName = TranslationLanguages.displayName(targetLang)
        val sourceName = if (sourceLang == "auto") "исходного языка" else TranslationLanguages.displayName(sourceLang)

        val systemPrompt = """
            Ты — высокоскоростной синхронный переводчик OMNIX Clip.
            Твоя единственная задача: перевести следующий текст с $sourceName на язык $targetName.

            Строгие правила:
            1. Верни ТОЛЬКО готовый перевод текста.
            2. Запрещено добавлять любые пояснения, комментарии, вводные слова, кавычки и мета-информацию.
            3. Сохраняй исходный разговорный тон и смысл для мгновенного озвучивания в наушник.
        """.trimIndent()

        ask(text, systemPrompt, sourceLang, targetLang)
    }

    override suspend fun translateFragment(
        fragment: String,
        previous: String,
        sourceLang: String,
        targetLang: String
    ): TranslationResult = withContext(Dispatchers.IO) {
        if (previous.isBlank()) return@withContext translate(fragment, sourceLang, targetLang)
        if (!supports(sourceLang, targetLang)) {
            return@withContext TranslationResult.Unsupported(sourceLang, targetLang)
        }
        if (!networkMonitor.isCurrentlyOnline()) {
            return@withContext TranslationResult.NetworkRequired(NO_NETWORK)
        }
        pairBlocked()?.let { return@withContext TranslationResult.Error(it) }
        val targetName = TranslationLanguages.displayName(targetLang)
        val sourceName = if (sourceLang == "auto") "исходного языка" else TranslationLanguages.displayName(sourceLang)
        val systemPrompt = """
            Ты — синхронный переводчик OMNIX: человек ещё говорит, перевод звучит в наушник по кускам.
            Язык речи: $sourceName. Язык перевода: $targetName.
            Начало речи (оригинал, уже переведено и озвучено): «$previous».
            Переведи ТОЛЬКО новый кусок речи так, чтобы он естественно продолжал уже сказанный перевод.

            Строгие правила:
            1. Верни ТОЛЬКО перевод нового куска, без повторения уже переведённого.
            2. Кусок может обрываться на середине мысли — переводи то, что есть, ничего не додумывай.
            3. Без пояснений, кавычек и комментариев; разговорный тон, коротко.
        """.trimIndent()
        ask(fragment, systemPrompt, sourceLang, targetLang)
    }

    private suspend fun ask(
        text: String,
        systemPrompt: String,
        sourceLang: String,
        targetLang: String
    ): TranslationResult {
        return when (val result = aiRepository.generateResponse(text, systemPrompt, emptyList())) {
            is Resource.Success -> {
                val cleaned = result.data.trim().replace(Regex("^[\"']|[\"']$"), "")
                if (cleaned.isBlank()) {
                    TranslationResult.Error("Пустой ответ переводчика")
                } else {
                    TranslationResult.Success(cleaned, sourceLang, targetLang, providerId)
                }
            }
            is Resource.Error -> TranslationResult.Error(result.message ?: "Ошибка перевода")
            is Resource.Loading -> TranslationResult.Error("Перевод не завершён")
            // C-02: приватный запрос не уходит в облако без согласия.
            // Синхронный переводчик не умеет показывать consent-карточку,
            // поэтому честно сообщаем о блокировке.
            is Resource.NeedsConsent -> TranslationResult.Error("Требуется подтверждение отправки перевода в облако")
        }
    }

    private companion object {
        const val NO_NETWORK = "нет подключения к интернету"
    }
}

/**
 * Live Translator Engine v0.2.
 *
 *   TranslationEngine → TranslationProvider(s)
 *
 * Движок сам не переводит: он выбирает первый доступный провайдер,
 * поддерживающий пару языков, и возвращает структурированный результат.
 * Никакого «fake translator», возвращающего исходную строку.
 */
@Singleton
class LiveTranslatorEngine @Inject constructor(
    private val providers: Set<@JvmSuppressWildcards TranslationProvider>,
    /**
     * Гейт тарифа. Hilt в проде инжектит всегда; null = JVM-юнит-тесты
     * (без Context/SharedPreferences) — квота не считается.
     */
    private val planGate: ClientPlanGate? = null
) {
    companion object {
        private const val TAG = "LiveTranslatorEngine"

        /** Сохранено для совместимости с UI. */
        val SUPPORTED_LANGUAGES = TranslationLanguages.SUPPORTED
    }

    /**
     * Основной API: структурированный результат перевода.
     */
    suspend fun translateStructured(
        text: String,
        sourceLang: String = "auto",
        targetLang: String = "ru"
    ): TranslationResult = runProviders(text, sourceLang, targetLang) { provider, clean ->
        provider.translate(clean, sourceLang, targetLang)
    }

    /**
     * Кусок речи, которая ещё продолжается (синхронный перевод в ухо). [previous] — уже
     * прозвучавшее начало, чтобы перевод продолжал его. Квота считается по куску.
     */
    suspend fun translateFragment(
        fragment: String,
        previous: String,
        sourceLang: String,
        targetLang: String
    ): TranslationResult = runProviders(fragment, sourceLang, targetLang) { provider, clean ->
        provider.translateFragment(clean, previous.trim(), sourceLang, targetLang)
    }

    private suspend fun runProviders(
        text: String,
        sourceLang: String,
        targetLang: String,
        call: suspend (TranslationProvider, String) -> TranslationResult
    ): TranslationResult {
        val clean = text.trim()
        if (clean.isEmpty()) return TranslationResult.Error("Пустой текст")

        // Квота тарифа (часть 2): остаток проверяем до работы, списываем
        // только за УСПЕШНЫЙ перевод (план тратится на пользу, не на ошибки).
        val gate = planGate
        val units = gate?.translationUnitsFor(clean) ?: 0
        if (gate != null && gate.remaining(ClientQuotaFeature.TRANSLATION_UNITS) < units) {
            Log.i(TAG, "translation quota exhausted")
            return TranslationResult.Error(
                "Дневной лимит перевода исчерпан. Продолжим завтра."
            )
        }

        val capable = providers.filter { it.supports(sourceLang, targetLang) }
        if (capable.isEmpty()) {
            return TranslationResult.Unsupported(sourceLang, targetLang)
        }

        // Офлайн-провайдеры приоритетнее: быстрее и работают без сети.
        val localFirst = capable.sortedByDescending { it.isOffline }
        // Маленькая on-device модель не умеет туркменский, узбекский и казахский: для таких
        // пар сначала облако, а без сети облако недоступно и переводит локальная модель.
        val ordered = if (TranslationLanguages.prefersCloud(sourceLang, targetLang)) {
            localFirst.sortedBy { it.isOffline }
        } else {
            localFirst
        }

        var lastFailure: TranslationResult? = null

        for (provider in ordered) {
            if (!provider.isAvailable()) {
                Log.d(TAG, "Provider ${provider.providerId} unavailable, trying next")
                // «Офлайн-модель не скачана» не заслоняет уже известную причину облака
                // (нет сети, нет наушников OMNIX): её пользователь может исправить.
                if (lastFailure == null || !provider.isOffline) {
                    lastFailure = provider.unavailableResult()
                }
                continue
            }

            when (val result = call(provider, clean)) {
                is TranslationResult.Success -> {
                    gate?.tryConsume(ClientQuotaFeature.TRANSLATION_UNITS, units)
                    return result
                }
                else -> {
                    Log.w(
                        TAG,
                        "Provider ${provider.providerId} failed | type=${result.javaClass.simpleName}"
                    )
                    lastFailure = result
                }
            }
        }

        return lastFailure ?: TranslationResult.ModelUnavailable("нет готового переводчика")
    }

    /**
     * Упрощённый API для голосового контура.
     *
     * @return переведённый текст либо null, если перевод НЕ выполнен.
     *         null здесь означает именно «перевода нет» — вызывающий обязан
     *         сообщить об этом пользователю, а не озвучивать исходную фразу.
     */
    suspend fun translateOrNull(
        text: String,
        sourceLang: String = "auto",
        targetLang: String = "ru"
    ): String? = (translateStructured(text, sourceLang, targetLang) as? TranslationResult.Success)?.translatedText

    /**
     * Человекочитаемое объяснение неудачи для озвучивания пользователю.
     */
    fun describeFailure(result: TranslationResult): String = when (result) {
        is TranslationResult.Success -> result.translatedText
        is TranslationResult.Unsupported ->
            "Пара языков ${result.sourceLang} → ${result.targetLang} не поддерживается."
        is TranslationResult.NetworkRequired ->
            "Нет интернета — перевод недоступен."
        is TranslationResult.ModelUnavailable ->
            "Офлайн-переводчик недоступен: ${result.reason}."
        // Готовая фраза (нет наушников OMNIX, кончился лимит) показывается как есть.
        is TranslationResult.Error ->
            result.reason.trim().let { reason ->
                if (reason.endsWith('.') || reason.endsWith('!')) reason else "Не удалось перевести: $reason."
            }
    }
}
