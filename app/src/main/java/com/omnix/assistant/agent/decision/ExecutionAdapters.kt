package com.omnix.assistant.agent.decision

import android.util.Log
import com.omnix.assistant.agent.engine.AgentCognitiveLoop
import com.omnix.assistant.agent.memory.manager.MemoryLimit
import com.omnix.assistant.agent.planner.CognitivePlanner
import com.omnix.assistant.agent.planner.ExecutionPlan
import com.omnix.assistant.agent.registry.ToolRegistry
import com.omnix.assistant.core.license.AiTierLedger
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.core.network.NetworkMonitor
import com.omnix.assistant.core.request.RequestIds
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.data.remote.OmnixApiClient
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.domain.repository.AIRepository
import com.omnix.assistant.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Адаптеры путей выполнения над существующими компонентами.
 *
 * Ни один из адаптеров не содержит новой бизнес-логики: они дословно повторяют
 * то, что раньше делал [com.omnix.assistant.agent.pipeline.AgentPipeline],
 * но за единым контрактом [ExecutionRequest] / [ExecutionResult].
 */

/**
 * CLOUD AI = OMNIX API (Этап 3).
 *
 * ```
 * CloudAiExecutor → AIRepository → OmnixApiAiClient → OMNIX API
 *                                        → AI Router → Provider Manager
 * ```
 *
 * Клиент НЕ знает, какой провайдер выполнит запрос, и не хранит их ключи.
 * Выбор провайдера, fallback между ними, retry и rate limiting — на сервере.
 *
 * Локальный повтор здесь СНЯТ: сервер уже делает controlled retry и fallback
 * по нескольким провайдерам, поэтому клиентский повтор только удваивал бы
 * нагрузку и расходовал лимит пользователя.
 */
@Singleton
class RepositoryCloudAiExecutor @Inject constructor(
    private val aiRepository: AIRepository,
    private val settingsRepository: SettingsRepository,
    private val toolRegistry: ToolRegistry,
    private val networkMonitor: NetworkMonitor,
    /** Гейт пары OMNIX (V012); в тестах — всегда открыт. */
    private val pairAccess: CloudPairAccess = CloudPairAccess.OPEN,
    private val tierLedger: AiTierLedger = AiTierLedger()
) : CloudAiExecutor {

    private companion object {
        const val TAG = "CloudAiExecutor"
        const val FOLLOW_UP_MAX_WORDS = 6
        const val FOLLOW_UP_CONTEXT_MESSAGES = 2
        const val FOLLOW_UP_CONTEXT_CHARS = 300

        /** Обычный запрос: больше символов — дороже и медленнее. */
        const val MAX_SYSTEM_CONTEXT_CHARS = 7_800

        /**
         * Память сверх [USUAL_MEMORY_CHARS] занимает своё место, а не место команд: иначе с большой памятью
         * список инструментов выпадал в каждой второй просьбе (24.12). Сумма — меньше предела сервера
         * (ValidationConfig.maxSystemContextLength).
         */
        const val USUAL_MEMORY_CHARS = 800
        const val EXTRA_MEMORY_CHARS = 800
        const val SEPARATORS_CHARS = 8
        const val MIN_TOOLS_BUDGET = 2_500
        val CHECK_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm, EEEE", Locale.forLanguageTag("ru"))
    }

    override fun isAvailable(): Boolean = isAvailableFor(RequestSource.VOICE)

    override fun isAvailableFor(source: RequestSource): Boolean =
        networkMonitor.isCurrentlyOnline() && pairAccess.blockedMessage(source.cloudUse()) == null

    override fun unavailableMessage(source: RequestSource): String? =
        if (networkMonitor.isCurrentlyOnline()) pairAccess.blockedMessage(source.cloudUse()) else null

    override fun toolsBlockedMessage(): String? = pairAccess.blockedMessage(CloudUse.FULL)

    override fun warmUp() = aiRepository.warmUp()

    override fun onPreparedAnswerUsed(preparedId: String, askedId: String) = tierLedger.move(from = preparedId, to = askedId)

    /** Текстовый чат — CHAT; голос — FULL (нужна подключённая пара). */
    private fun RequestSource.cloudUse(): CloudUse = when (this) {
        RequestSource.CHAT -> CloudUse.CHAT
        RequestSource.VOICE -> CloudUse.FULL
    }

    private fun discoveryQuery(request: ExecutionRequest): String {
        val words = request.text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        if (words > FOLLOW_UP_MAX_WORDS) return request.text
        val recent = request.history
            .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
            .takeLast(FOLLOW_UP_CONTEXT_MESSAGES)
            .joinToString(" ") { it.text.take(FOLLOW_UP_CONTEXT_CHARS) }
        return if (recent.isBlank()) request.text else "${request.text} $recent"
    }

    override suspend fun complete(request: ExecutionRequest): Resource<String> {
        val baseSystemPrompt = settingsRepository.systemPromptFlow.first()

        // Tool Discovery остаётся на клиенте: сервер не знает, какие
        // инструменты доступны на КОНКРЕТНОМ устройстве.
        // Короткий ответ («да», «отправь», «ему») продолжает прошлую реплику: инструменты
        // подбираем и по ней. Иначе на «да» после «Отправить в Telegram?» модель не
        // получала ни одного инструмента и отвечала «не могу отправить» (13.12).
        val head = buildString {
            append(AppConstants.IDENTITY_PROMPT)
            append("\n")
            append(com.omnix.assistant.core.locale.SpeechLanguage.answerHint())
            append("\n\n")
            append(baseSystemPrompt)
        }
        // MEMORY: только retrieval-релевантные воспоминания (≤1600 симв.,
        // уже прошедшие privacy-классификацию вместе с запросом). Никакой
        // выгрузки всей памяти в промпт.
        val memoryBlock = request.memoryContext.trim()
        val limit = MAX_SYSTEM_CONTEXT_CHARS + (memoryBlock.length - USUAL_MEMORY_CHARS).coerceIn(0, EXTRA_MEMORY_CHARS)
        // Инструменты получают остаток. Список инструментов не выпадает никогда (17.12): иначе на
        // опечатку модель отвечает текстом вместо действия. Не хватает места — укорачивается память.
        val toolsBudget = (limit - head.length - memoryBlock.length - SEPARATORS_CHARS)
            .coerceAtLeast(MIN_TOOLS_BUDGET)
        val targetedToolsPrompt = toolRegistry.buildTargetedSystemPrompt(discoveryQuery(request), toolsBudget)

        val fullSystemPrompt = buildString {
            append(head)
            if (targetedToolsPrompt.isNotBlank()) {
                append("\n\n")
                append(targetedToolsPrompt)
            }
            // Строки памяти не обрываются посередине: половина сведения хуже, чем ничего.
            val memory = MemoryLimit((limit - length - 2).coerceAtLeast(0)).facts(memoryBlock, asked = false)
            if (memory.isNotBlank()) {
                append("\n\n")
                append(memory)
            }
        }.take(limit)

        Log.d(TAG, "cloud request → OMNIX API | source=${request.source} | privacy=${request.effectivePrivacyLevel}")

        // Передаём контекст решения: сервер применит privacy-политику как
        // вторую линию защиты, даже если клиент ошибётся.
        // CR-03: прокидываем request.history (последние N сообщений) до
        // сервера, который уже положит их в messages[] провайдера.
        // OBSERVABILITY: request id протаскивается до сервера — он ляжет в
        // ai_usage_records.request_id и вернётся эхом, связывая клиентский
        // путь (Router/Tool логи) с серверным (usage/провайдер).
        return aiRepository.generateResponse(
            prompt = request.text,
            systemPrompt = fullSystemPrompt,
            source = request.source.name,
            privacyLevel = request.effectivePrivacyLevel.name,
            requiresWeb = request.requiresWeb,
            cloudExplicitlyAllowed = request.cloudExplicitlyAllowed,
            history = request.history,
            requestId = request.requestId
        )
    }

    /** Короткий запрос: только фраза, предложенное действие и схема его параметров — без памяти и истории. */
    override suspend fun checkCommand(request: ExecutionRequest, guess: CommandGuess): Resource<String> {
        val tool = guess.call?.let { toolRegistry.getTool(it.toolId) }
        val context = buildString {
            append("Предложенное действие: ").append(guess.action)
            if (tool == null) {
                append("\nПараметры менять нельзя: ответь только {\"ok\":true} или {\"ok\":false}.")
            } else {
                append("\nИнструмент: ").append(tool.description)
                append("\nСхема параметров: ").append(tool.parametersSchema.toString())
                append("\nСейчас: ").append(LocalDateTime.now().format(CHECK_TIME))
            }
        }
        return aiRepository.generateResponse(
            prompt = request.text,
            systemPrompt = context.take(MAX_SYSTEM_CONTEXT_CHARS),
            source = OmnixApiClient.SOURCE_COMMAND,
            privacyLevel = request.effectivePrivacyLevel.name,
            requiresWeb = false,
            cloudExplicitlyAllowed = request.cloudExplicitlyAllowed,
            // Свой id: под id самого запроса придёт ответ, если это окажется не команда.
            requestId = RequestIds.newId()
        )
    }
}

/**
 * AGENT = существующие [CognitivePlanner] + [AgentCognitiveLoop].
 *
 * Адаптер (пункт 9 ТЗ): маппит `PlanExecutionSummary` → [ExecutionResult],
 * не изменяя сам cognitive loop и его существующих consumers.
 */
@Singleton
class CognitiveAgentExecutor @Inject constructor(
    private val cognitivePlanner: CognitivePlanner,
    private val agentCognitiveLoop: AgentCognitiveLoop
) : AgentExecutor {

    override fun planFor(request: ExecutionRequest, llmRawOutput: String?): ExecutionPlan? =
        cognitivePlanner.planForGoal(request.text, llmRawOutput)?.takeIf { it.steps.isNotEmpty() }

    override fun planFromModel(request: ExecutionRequest, llmRawOutput: String): ExecutionPlan? =
        cognitivePlanner.planFromModel(request.text, llmRawOutput)?.takeIf { it.steps.isNotEmpty() }

    override suspend fun run(plan: ExecutionPlan): ExecutionResult {
        val summary = agentCognitiveLoop.runPlan(plan)

        summary.pendingConfirmation?.let { (call, prompt) ->
            return ExecutionResult.ConfirmationRequired(toolCall = call, promptMessage = prompt)
        }

        return ExecutionResult.Success(
            text = summary.finalVoiceSummary,
            executionType = ExecutionType.AGENT,
            containsScreenContent = summary.containsScreenContent,
            metadata = mapOf(
                "plan_goal" to plan.goal,
                "steps" to plan.steps.size.toString(),
                "all_successful" to summary.isAllSuccessful.toString()
            )
        )
    }
}
