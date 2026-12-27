package com.omnix.assistant.agent.decision

import com.omnix.assistant.agent.planner.ExecutionPlan
import com.omnix.assistant.core.result.Resource

/**
 * Порты Execution Decision Engine.
 *
 * Это НЕ новые подсистемы: каждый порт — тонкий адаптер над УЖЕ существующим
 * механизмом проекта (см. реализации в этом же пакете). Порты нужны ровно для
 * двух вещей:
 *  1. decision engine не должен знать деталей выполнения (пункт 10 ТЗ);
 *  2. пути выполнения можно проверить unit-тестами без Android/сети.
 */

/**
 * Локальный (офлайн) слой обработки.
 *
 * Реализация композитная: on-device Gemma через MediaPipe (если пользователь
 * установил файл модели) и процедурная память
 * ([com.omnix.assistant.agent.memory.procedural.WorkflowExecutor]). Оба пути
 * выполняются офлайн; сама модель в APK не входит.
 *
 * Поэтому [hasWebCapability] == false: при `requiresWeb == true` decision
 * engine обязан пропустить локальный путь, а не позволить ему изобразить успех.
 */
interface LocalAiExecutor {

    /** Способен ли локальный слой получать актуальные данные из сети. */
    val hasWebCapability: Boolean

    suspend fun tryHandle(request: ExecutionRequest): LocalAiOutcome

    /**
     * Исправляет опечатки в короткой команде моделью на телефоне (17.12): без облака быстрые
     * правила узнают только точные слова. null — модели нет или исправлять нечего.
     */
    suspend fun repairSpelling(text: String): String? = null

    /** Человек начал говорить или печатать: модель загружается сейчас, а не вместе с вопросом. */
    suspend fun getReady() = Unit
}

/** Исход попытки локальной обработки. */
sealed class LocalAiOutcome {

    /** Локальный слой уверенно обработал запрос. */
    data class Handled(val text: String) : LocalAiOutcome()

    /** Локальный слой не берётся за запрос — нужен следующий уровень. */
    data object Uncertain : LocalAiOutcome()

    /**
     * Локальный слой не смог СТАРТОВАТЬ: инициализация модели провалилась.
     * Как [Uncertain], запрос уходит дальше (в облако), но причина доезжает
     * до пользователя сообщением в чате (решение владельца 2026-09-21).
     */
    data class Fallback(val reason: String) : LocalAiOutcome()

    /** Локальный слой взялся, но выполнение не удалось (это не исключение). */
    data class Failed(val message: String) : LocalAiOutcome()
}

/**
 * Облачный AI. Адаптер над
 * [com.omnix.assistant.domain.repository.AIRepository] → `OmnixApiAiClient` →
 * серверный AI Router. Android не выбирает провайдера и не хранит его ключи.
 */
interface CloudAiExecutor {

    /**
     * Можно ли идти в облако прямо сейчас: есть сеть и (если сервер требует)
     * подключена привязанная пара OMNIX.
     */
    fun isAvailable(): Boolean

    /**
     * То же для конкретного источника: текстовый чат без подключённых
     * наушников разрешён (если у аккаунта есть пара), голос — нет.
     */
    fun isAvailableFor(source: RequestSource): Boolean = isAvailable()

    /**
     * Почему облако недоступно, если причина не «нет сети»: например
     * «Подключите наушники OMNIX». null — обычное офлайн-сообщение.
     */
    fun unavailableMessage(source: RequestSource): String? = null

    /**
     * Можно ли исполнять инструменты, предложенные облаком (агент): null —
     * можно; иначе текст. Без подключённой пары — только чат, без инструментов.
     */
    fun toolsBlockedMessage(): String? = null

    suspend fun complete(request: ExecutionRequest): Resource<String>

    /** Человек начал говорить или печатать: связь с сервером открывается сейчас. Ничего о нём не отправляет. */
    fun warmUp() = Unit

    /** Ответ, приготовленный заранее под номером [preparedId], достался вопросу [askedId]. */
    fun onPreparedAnswerUsed(preparedId: String, askedId: String) = Unit

    /** Об этом ли действии просит человек; ответ разбирает [CommandVerdict.parse]. */
    suspend fun checkCommand(request: ExecutionRequest, guess: CommandGuess): Resource<String> =
        Resource.Error(UnsupportedOperationException("command check"), "")
}

/**
 * Агент. Адаптер над существующими
 * [com.omnix.assistant.agent.planner.CognitivePlanner] и
 * [com.omnix.assistant.agent.engine.AgentCognitiveLoop].
 *
 * Сам AgentCognitiveLoop не переписан: адаптер только маппит
 * `PlanExecutionSummary` → [ExecutionResult] (пункт 9 ТЗ).
 */
interface AgentExecutor {

    /**
     * @return план, если запрос действительно многошаговый, иначе null.
     * @param llmRawOutput сырой ответ облачной модели с tool_calls (если есть).
     */
    fun planFor(request: ExecutionRequest, llmRawOutput: String? = null): ExecutionPlan?

    /** Только план из ответа модели, без сценариев по словам: ИИ мог уже отклонить такой сценарий. */
    fun planFromModel(request: ExecutionRequest, llmRawOutput: String): ExecutionPlan? = planFor(request, llmRawOutput)

    suspend fun run(plan: ExecutionPlan): ExecutionResult
}
