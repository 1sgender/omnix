package com.omnix.assistant.domain.usecases

import android.content.Context
import android.util.Log
import com.omnix.assistant.R
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.memory.manager.TalkContext
import com.omnix.assistant.agent.memory.manager.TalkMemory
import com.omnix.assistant.agent.memory.v2.recall.HandledRequest
import com.omnix.assistant.agent.memory.v2.recall.HiddenWords
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import com.omnix.assistant.agent.reminder.ReminderMessage
import com.omnix.assistant.agent.decision.AiTierPreference
import com.omnix.assistant.agent.decision.ExecutionRequest
import com.omnix.assistant.core.license.AiQuotaBucket
import com.omnix.assistant.core.license.AiTierLedger
import com.omnix.assistant.core.license.QuotaNotice
import com.omnix.assistant.core.license.QuotaResetUnit
import com.omnix.assistant.core.license.ServerBusy
import com.omnix.assistant.agent.decision.PrivacyLevel
import com.omnix.assistant.agent.decision.RequestSource
import com.omnix.assistant.agent.pipeline.AgentPipeline
import com.omnix.assistant.agent.tools.accessibility.ScreenContentPrivacy
import com.omnix.assistant.core.request.RequestIds
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.chat.ChatHistoryWindow
import com.omnix.assistant.domain.chat.FollowUp
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.domain.models.PromptExecutionResult
import com.omnix.assistant.agent.decision.AiTier
import com.omnix.assistant.agent.decision.ExecutionType
import com.omnix.assistant.domain.chat.ChatAnswerOriginStore
import com.omnix.assistant.domain.chat.ChatConversationStore
import com.omnix.assistant.domain.repository.MessageRepository
import com.omnix.assistant.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.random.Random
import javax.inject.Inject

/**
 * SendPromptUseCase — тонкая обвязка над [AgentPipeline].
 *
 * Здесь остаётся «диалоговая» часть: анафора, память, сохранение сообщений.
 * Вся агентская логика (FastCommandRouter → AgentCognitiveLoop →
 * PLAN/REPLAN → ToolDiscovery → ToolExecutor → Observation → VERIFY → SUCCESS)
 * — в едином конвейере [AgentPipeline].
 */
class SendPromptUseCase @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messageRepository: MessageRepository,
    private val settingsRepository: SettingsRepository,
    private val memoryManager: OmniMemoryManager,
    private val agentPipeline: AgentPipeline,
    private val localModelManager: LocalModelManager,
    private val answerOriginStore: ChatAnswerOriginStore,
    /** Кто ответил (Pro/Flash) и отказы по лимиту — пишет облачный клиент по request id. */
    private val tierLedger: AiTierLedger = AiTierLedger(),
    private val tierPreference: AiTierPreference = AiTierPreference.FLASH,
    /** Разговор, в котором задан вопрос: ответ пишется туда же, даже если открыли другой. */
    private val conversationStore: ChatConversationStore = ChatConversationStore(),
    /** Прошлые разговоры и просьбы «забудь …», «не запоминай», «пока не используй». */
    private val talks: TalkMemory = TalkMemory.None
) {
    /**
     * Дедупликация офлайн-fallback-уведомлений: одна и та же причина сбоя
     * инициализации сообщает пользователю один раз за жизнь use case
     * (инстанс живёт в ViewModel), новая причина — новое сообщение.
     */
    private var lastNotifiedLocalFallbackReason: String? = null

    /**
     * @param source откуда пришёл запрос — голос (STT) или текстовый чат.
     *               Участвует в решении [com.omnix.assistant.agent.decision.ExecutionDecisionEngine].
     * @param privacyLevel только hint вызывающего слоя. По умолчанию UNKNOWN;
     *               локальный classifier обязан завершиться до routing.
     * @param cloudExplicitlyAllowed явное согласие пользователя на облачную
     *               обработку PRIVATE/SENSITIVE. ДОЛЖЕН быть true после того,
     *               как пользователь ответил «Да» на consent-карточку;
     *               в противном случае (и при effective != NORMAL) use case
     *               НЕ вызывает агентский конвейер и возвращает [Resource.NeedsConsent].
     */
    suspend operator fun invoke(
        userPrompt: String,
        source: RequestSource = RequestSource.CHAT,
        privacyLevel: PrivacyLevel = PrivacyLevel.UNKNOWN,
        cloudExplicitlyAllowed: Boolean = false,
        originTimestampMs: Long? = null,
        requestId: String = RequestIds.newId(),
        onSentence: ((String) -> Unit)? = null
    ): Resource<PromptExecutionResult> {
        val trimmedPrompt = userPrompt.trim()
        if (trimmedPrompt.isEmpty()) {
            return Resource.Error(IllegalArgumentException(context.getString(R.string.pustoy_zapros)), context.getString(R.string.zapros_ne_mozhet_byt_pustym))
        }

        // OBSERVABILITY: корреляция всего пути одного запроса. Текст НЕ
        // логируется (пункт 20 ТЗ) — только id и форма маршрута.
        Log.i("SendPrompt", "request started | requestId=$requestId | source=$source")

        // Разговор фиксируется в момент вопроса: пока конвейер думает, можно
        // нажать «Новый чат» или открыть старый — ответ не должен уйти туда.
        val conversationId = conversationStore.currentId.value

        // 1. Фиксируем реплику. Имя вместо «ему» подставляется только в команду «напиши ему» сразу
        //    после звонка: всё остальное уходит к ИИ и в память дословно.
        memoryManager.workingMemory.enterConversation(conversationId)
        memoryManager.workingMemory.setLastMessage(trimmedPrompt)
        val resolvedPrompt = memoryManager.workingMemory.resolveContextualQuery(trimmedPrompt)

        // 2. Сохраняем сообщение пользователя и обновляем память. Сообщение
        //    пользователя появляется в чате ДО consent-gate — пользователь
        //    видит, что его запрос услышан, и потом решает про облако.
        val asked = Message(
            role = MessageRole.USER,
            text = trimmedPrompt,
            timestamp = System.currentTimeMillis(),
            conversationId = conversationId
        ).let { it.copy(id = messageRepository.insertMessage(it)) }
        // Просьба к памяти выполняется до ответа: сам ответ уже не должен опираться на скрытое.
        val memoryRequest = talks.onUserTurn(asked)
        if (memoryRequest?.complete == true) return answerOnPhone(memoryRequestText(memoryRequest), requestId, conversationId)
        // Прошлые реплики пользователя — для «я же говорил…»: проверить, звучало ли это раньше.
        val earlierUserTexts = talks.visible(messageRepository.getRecentMessages(limit = 11))
            .filter { it.role == MessageRole.USER && it.text != trimmedPrompt }
            .map { it.text }
        val toRemember = if (memoryRequest == null) trimmedPrompt else talks.toRemember(asked)?.replace(HiddenWords.GAP, " ")
        if (!toRemember.isNullOrBlank()) memoryManager.processTurnGovernance(toRemember, earlierUserTexts)

        // H-02 / Refactor #3: ЕДИНСТВЕННОЕ место на запросе, где вызывается
        // PrivacyClassifier.classifySafely с полным контекстом (текст +
        // systemPrompt + история). Результат кладётся в ExecutionRequest и
        // дальше используется ВСЕМИ downstream-слоями — никаких повторных
        // вызовов classifySafely в AIRepository / OmnixApiAiClient /
        // ChatViewModel / VoiceInteractionOrchestrator на том же payload.
        // Серверный AiRouter всё равно переклассифицирует запрос
        // (defense-in-depth — ему нельзя доверять клиенту); это оправдано.
        // Реплика пользователя уже сохранена выше: последняя запись истории —
        // она же, а prompt уходит модели отдельно. Без отсечения модель видела
        // текущий вопрос дважды.
        val (history, systemPrompt, talk) = surroundings(trimmedPrompt, resolvedPrompt, askedId = asked.id)
        // Деньги, здоровье, документы в облако не уходят: телефон отвечает сам словами человека.
        talk.quote?.let { said ->
            return answerOnPhone(context.getString(R.string.omnix_memory_quote, quoteDate(said.atMs), said.text), requestId, conversationId)
        }
        val memoryContext = listOf(memoryRequest?.let(::memoryRequestNote).orEmpty(), talk.cloud).filter { it.isNotBlank() }.joinToString("\n")
        val localOnlyMemoryContext = talk.localOnly

        // Строим ExecutionRequest с единой контекстной классификацией:
        // текст + systemPrompt + тексты истории + память → один вызов classifySafely.
        val effectiveRequest = ExecutionRequest.withContextualClassification(
            text = resolvedPrompt,
            source = source,
            declaredLevel = privacyLevel,
            systemPrompt = systemPrompt,
            relatedContent = history.map(Message::text),
            history = history,
            cloudExplicitlyAllowed = cloudExplicitlyAllowed,
            originTimestampMs = originTimestampMs,
            memoryContext = memoryContext,
            localOnlyMemoryContext = localOnlyMemoryContext,
            requestId = requestId,
            onSentence = onSentence
        )

        val effective = effectiveRequest.effectivePrivacyLevel

        // C-02: PRIVATE/SENSITIVE без явного согласия — не ходим в агентский
        // конвейер (который полезет в сеть), а возвращаем NeedsConsent.
        // UI/voice показывают карточку/TTS-вопрос и вызывают use case повторно
        // с cloudExplicitlyAllowed=true.
        //
        // NORMAL идёт в pipeline; UNKNOWN после классификации — fail-closed
        // (isCloudRestricted == true), тоже потребует согласия.
        if (effective.isCloudRestricted && !cloudExplicitlyAllowed) {
            val promptResId = when (effective) {
                PrivacyLevel.SENSITIVE -> R.string.cloud_consent_sensitive_prompt
                else -> R.string.cloud_consent_private_prompt
            }
            return Resource.NeedsConsent(
                privacyLevel = effective,
                prompt = context.getString(promptResId),
                retryOnConsentArgs = Resource.NeedsConsent.RetryArgs(
                    userPrompt = trimmedPrompt,
                    source = source,
                    privacyLevel = privacyLevel
                )
            )
        }

        // 4. Единый агентский конвейер — вызывается только после privacy gate
        //    и получает запрос с УЖЕ заполненной privacyClassification.
        val result = processWithBusyRetry(effectiveRequest, requestId, source)

        // 4. Сохраняем ответ ассистента.
        if (result is Resource.Success) {
            talks.onCloudAnswered()
            when (val exec = result.data) {
                is PromptExecutionResult.DirectAnswer -> {
                    // Accessibility Lockdown: экральный контент показывается
                    // и озвучивается, но НЕ сохраняется в историю — иначе
                    // getRecentMessages() вернёт его в следующий облачный
                    // запрос (relatedContent/history). См. ScreenContentPrivacy.
                    val persistedText = if (exec.containsScreenContent) {
                        ScreenContentPrivacy.PLACEHOLDER
                    } else {
                        exec.text
                    }
                    // Решение владельца 2026-09-21: локальная модель не
                    // стартовала и ответ пришёл из облака — один раз на причину
                    // сообщаем пользователю про офлайн-версию. SYSTEM-строка
                    // попадает ТОЛЬКО в историю чата (не озвучивается: голос
                    // и так занят основным ответом; SMS-канал не затрагивается).
                    exec.localFallbackReason?.let { reason ->
                        if (reason != lastNotifiedLocalFallbackReason) {
                            lastNotifiedLocalFallbackReason = reason
                            messageRepository.insertMessage(
                                Message(
                                    role = MessageRole.SYSTEM,
                                    text = context.getString(
                                        R.string.omnix_local_fallback_notice,
                                        reason
                                    ),
                                    timestamp = System.currentTimeMillis(),
                                    conversationId = conversationId
                                )
                            )
                        }
                    }
                    if (exec.reminderId != null) {
                        messageRepository.insertMessage(
                            Message(
                                role = MessageRole.REMINDER,
                                text = ReminderMessage.encode(exec.reminderId),
                                timestamp = System.currentTimeMillis(),
                                conversationId = conversationId
                            )
                        )
                    } else {
                        saveAssistantMessage(persistedText, exec.executionType, requestId, conversationId)
                    }
                }
                is PromptExecutionResult.ConfirmationRequired -> {
                    saveAssistantMessage(exec.promptMessage, null, requestId, conversationId)
                }
            }
        } else if (result is Resource.Error) {
            // Лимит тарифа: понятное сообщение «обновится через N ч» и, для Pro,
            // кнопка «Переключиться на Flash» под ним. Тот же текст уходит в голос.
            tierLedger.takeQuotaExceeded(requestId)?.let { exceeded ->
                val text = quotaText(QuotaNotice.of(exceeded, proInPlan = tierPreference.proInPlan()))
                val messageId = saveErrorMessage(text, conversationId)
                if (exceeded.bucket == AiQuotaBucket.PRO) answerOriginStore.markProQuota(messageId)
                return result.copy(message = text)
            }
            // Перегрузка сервера / ИИ: человеческая фраза вместо «ошибки». В голос уходит та же короткая фраза.
            tierLedger.takeServerBusy(requestId)?.let { busy ->
                val text = busyText(busy)
                saveErrorMessage(text, conversationId)
                return result.copy(message = text)
            }
            // Авария сохраняется СОБСТВЕННОЙ ролью (mock 2026-09-26), чтобы чат
            // отрисовал её ошибочным пузырём, а не обычным ответом OMNIX.
            saveErrorMessage(errorTextFor(result.message, result.exception), conversationId)
        }

        return result
    }

    /**
     * Команда уже понятна, а человек ещё может договорить: ИИ проверяет её заранее. Уходит только
     * сама фраза, как и при обычной проверке; в чат и память ничего не пишется.
     */
    suspend fun checkEarly(phrase: String) =
        agentPipeline.checkEarly(ExecutionRequest(text = phrase.trim(), source = RequestSource.VOICE))

    /**
     * Вопрос похож на законченный: облако начинает отвечать, пока идёт пауза. В чат и память ничего не
     * пишется. Просьбы к памяти и то, на что телефон ответит словами человека (деньги, здоровье,
     * документы), заранее никуда не уходят — как и без спешки.
     */
    suspend fun prepareAnswer(phrase: String) {
        val said = phrase.trim()
        if (said.isEmpty() || talks.hasMemoryRequest(said)) return
        val question = memoryManager.workingMemory.resolveContextualQuery(said)
        val (history, systemPrompt, talk) = surroundings(said, question, askedId = null)
        if (talk.quote != null) return
        val request = ExecutionRequest.withContextualClassification(
            text = question,
            source = RequestSource.VOICE,
            systemPrompt = systemPrompt,
            relatedContent = history.map(Message::text),
            history = history,
            memoryContext = talk.cloud,
            localOnlyMemoryContext = talk.localOnly
        )
        if (request.effectivePrivacyLevel.isCloudRestricted) return
        agentPipeline.prepareAnswer(request)
    }

    /** Человек начал говорить или печатать: связь или модель на телефоне готовятся, не дожидаясь вопроса. */
    suspend fun getReady(source: RequestSource) = agentPipeline.getReady(source)

    /** OMNIX ждёт текст сообщения или имя: это не вопрос, и договаривают его дольше. */
    fun expectsDictation(): Boolean = agentPipeline.expectsDictation()

    /** Что ИИ видит вместе с вопросом. */
    private data class Surroundings(val history: List<Message>, val systemPrompt: String, val talk: TalkContext)

    /** @param askedId сам вопрос, если он уже в истории: вспоминать его незачем. */
    private suspend fun surroundings(said: String, question: String, askedId: Long?): Surroundings {
        val recent = ChatHistoryWindow.select(messageRepository.getRecentMessages(limit = ChatHistoryWindow.FETCH), said)
        val history = talks.visible(recent)
        // MEMORY: Query → Memory retrieval → Relevant memories only → AI.
        // В LLM уходит НЕ вся память и не «ничего»: OmniMemoryManager
        // выбирает top-K воспоминаний под ЭТОТ запрос (hybrid retrieval,
        // бюджет ~800 символов). Retrieval локальный (Room + featurize) —
        // дешевле и быстрее, чем отправка всего контекста в облако, и
        // убирает round-trip «LLM просит RecallMemoryTool → второй вызов».
        // Memory 2.0: объём — по намерению вопроса; чувствительное — только модели на телефоне.
        // К фактам добавляется сказанное в прошлых разговорах: не то, что и так видно в истории.
        val about = FollowUp.searchText(question, history)
        val facts = memoryManager.buildMemoryContexts(about)
        val skip = recent.mapTo(hashSetOf<Long>()) { it.id }.also { ids -> askedId?.let(ids::add) }
        return Surroundings(
            history = history,
            systemPrompt = settingsRepository.systemPromptFlow.first(),
            talk = talks.context(question, facts, skip = skip, about = about)
        )
    }

    /** Ответ без ИИ: его знает сам телефон. */
    private suspend fun answerOnPhone(text: String, requestId: String, conversationId: Long): Resource<PromptExecutionResult> {
        saveAssistantMessage(text, ExecutionType.DEVICE_TOOL, requestId, conversationId)
        return Resource.Success(PromptExecutionResult.DirectAnswer(text = text, executionType = ExecutionType.DEVICE_TOOL))
    }

    private fun memoryRequestText(request: HandledRequest): String = context.getString(
        when (request.kind) {
            RequestKind.DO_NOT_KEEP -> R.string.omnix_memory_not_kept
            RequestKind.FORGET -> if (request.found) R.string.omnix_memory_forgotten else R.string.omnix_memory_nothing_found
            RequestKind.HOLD -> if (request.found) R.string.omnix_memory_on_hold else R.string.omnix_memory_nothing_found
            RequestKind.RELEASE -> if (request.found) R.string.omnix_memory_released else R.string.omnix_memory_nothing_on_hold
        }
    )

    /** Модель видит просьбу в самом вопросе: без пояснения она обещала бы «удалила», хотя запись цела. */
    private fun memoryRequestNote(request: HandledRequest): String = when (request.kind) {
        RequestKind.DO_NOT_KEEP -> "Просьба не запоминать уже выполнена телефоном: ответь на вопрос, про память хватит пары слов."
        RequestKind.RELEASE -> "Просьба снова использовать отложенное уже выполнена телефоном."
        RequestKind.FORGET, RequestKind.HOLD ->
            "Просьба не вспоминать это уже выполнена телефоном: подтверди одной фразой и не говори «удалено» — запись остаётся на телефоне."
    }

    private fun quoteDate(atMs: Long): String = DateFormat.getDateInstance(DateFormat.LONG).format(Date(atMs))

    /**
     * Вызов конвейера с ОДНИМ автоповтором для текстового чата, если сервер сказал «перегружен»
     * и просит подождать недолго. Задержка с jitter; голос не повторяем (не тянем с ответом),
     * бесконечных повторов нет — не усугубляем нагрузку.
     */
    private suspend fun processWithBusyRetry(
        request: ExecutionRequest,
        requestId: String,
        source: RequestSource
    ): Resource<PromptExecutionResult> {
        val first = agentPipeline.process(request)
        if (first !is Resource.Error || source != RequestSource.CHAT) return first
        val busy = tierLedger.takeServerBusy(requestId) ?: return first
        val waitSeconds = busy.waitSeconds()
        if (waitSeconds > MAX_AUTO_RETRY_WAIT_SECONDS) {
            tierLedger.onServerBusy(requestId, busy)
            return first
        }
        delay(waitSeconds * 1_000L + Random.nextLong(MAX_RETRY_JITTER_MS))
        return agentPipeline.process(request)
    }

    /** «Сейчас много желающих — через N сек» или «ИИ перегружен — через минуту». */
    private fun busyText(busy: ServerBusy): String =
        if (busy.aiOverloaded) {
            context.getString(R.string.omnix_overload_ai)
        } else {
            context.getString(R.string.omnix_overload_busy, busy.waitSeconds())
        }

    /** «Лимит на сегодня исчерпан, обновится через N ч» (+ подсказка тарифа для Free). */
    private fun quotaText(notice: QuotaNotice): String {
        val base = when {
            notice.budget && notice.unit == QuotaResetUnit.DAYS ->
                context.getString(R.string.omnix_tier_quota_budget, notice.amount)
            notice.budget -> context.getString(R.string.omnix_tier_quota_budget_hours, notice.amount)
            notice.unit == QuotaResetUnit.HOURS -> context.getString(R.string.omnix_tier_quota_hours, notice.amount)
            else -> context.getString(R.string.omnix_tier_quota_days, notice.amount)
        }
        return if (notice.offerUpgrade) base + " " + context.getString(R.string.omnix_tier_quota_upgrade) else base
    }

    /**
     * Текст сообщения об ошибке. Сетевой сбой получает спокойную
     * формулировку из утверждённого мока — раньше в чат уходил «сырой»
     * текст исключения. При НЕскачанной офлайн-модели подсказка с местом
     * скачивания остаётся: это диагностическая часть, по ней пользователь
     * понимает, что именно не так и что делать.
     */
    private fun errorTextFor(message: String?, exception: Throwable?): String {
        val networkFailure = exception is IOException
        val offlineModelMissing = localModelManager.state.let {
            it is LocalModelState.NotInstalled || it is LocalModelState.DownloadFailed
        }
        val base = if (networkFailure) {
            context.getString(R.string.omnix_chat_network_error)
        } else {
            message ?: context.getString(R.string.oshibka_vypolneniya_zaprosa)
        }
        if (!networkFailure || !offlineModelMissing) return base
        return base + " " + context.getString(R.string.oflayn_model_ne_skachana)
    }

    /**
     * Сохраняет ответ ассистента и, если он получен из облачной модели
     * (CLOUD_AI), помечает id строки для подписи «Ответ из облака» в чате
     * (design v2).
     */
    private suspend fun saveAssistantMessage(
        text: String,
        executionType: ExecutionType?,
        requestId: String,
        conversationId: Long
    ) {
        val messageId = messageRepository.insertMessage(
            Message(
                role = MessageRole.ASSISTANT,
                text = text,
                timestamp = System.currentTimeMillis(),
                conversationId = conversationId
            )
        )
        if (executionType == ExecutionType.CLOUD_AI) {
            answerOriginStore.markCloud(messageId)
            tierLedger.takeReserveNote()?.let { answerOriginStore.markReserve(messageId, it) }
        }
        // Кто ответил на самом деле (по полю tier ответа сервера) — моно-метка под ответом.
        tierLedger.takeServedPro(requestId)?.let { servedPro ->
            if (executionType == ExecutionType.CLOUD_AI) {
                answerOriginStore.markTier(messageId, if (servedPro) AiTier.PRO else AiTier.FLASH)
            }
        }
        // Выбран Pro, а сервер ответил Flash — ненавязчивая пометка под ответом.
        if (tierLedger.takeDowngrade(requestId)) {
            answerOriginStore.markFlashFallback(messageId)
        }
        answerOriginStore.markAdminLabel(messageId, executionType)
    }

    private suspend fun saveErrorMessage(text: String, conversationId: Long): Long =
        messageRepository.insertMessage(
            Message(
                role = MessageRole.ERROR,
                text = text,
                timestamp = System.currentTimeMillis(),
                conversationId = conversationId
            )
        )
}

/** Автоповтор чата при «перегружено» только если сервер просит подождать не дольше этого. */
private const val MAX_AUTO_RETRY_WAIT_SECONDS = 10

/** Случайная добавка к задержке автоповтора, чтобы клиенты не пришли одновременно. */
private const val MAX_RETRY_JITTER_MS = 1_500L
