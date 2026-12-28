package com.omnix.assistant.agent.decision

import android.util.Log
import com.omnix.assistant.agent.calls.SpokenPeople
import com.omnix.assistant.agent.contacts.NewContactDialog
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.agent.fast.CommandFuzzy
import com.omnix.assistant.agent.fast.CommandText
import com.omnix.assistant.agent.fast.CompoundCommand
import com.omnix.assistant.agent.fast.FastCommandRouter
import com.omnix.assistant.agent.fast.FastRouteResult
import com.omnix.assistant.agent.fast.MEMORY_IS_NOT_DELETED
import com.omnix.assistant.agent.fast.SmsDialogManager
import com.omnix.assistant.agent.fast.SpokenRequest
import com.omnix.assistant.agent.journal.JournalStorage
import com.omnix.assistant.agent.journal.JournalStore
import com.omnix.assistant.agent.journal.JournalVoiceCommand
import com.omnix.assistant.agent.memory.WorkingMemory
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerReplyDialog
import com.omnix.assistant.agent.messages.MessengerReplyPlanner
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import com.omnix.assistant.agent.messages.ReplyTarget
import com.omnix.assistant.agent.messages.sms.SmsInbox
import com.omnix.assistant.agent.messages.sms.SmsInboxSource
import com.omnix.assistant.agent.metrics.ExecutionRouterMetrics
import com.omnix.assistant.agent.messages.autochat.AutoChatCommand
import com.omnix.assistant.agent.messages.autochat.AutoChatRequest
import com.omnix.assistant.agent.messages.autochat.AutoChatState
import com.omnix.assistant.agent.metrics.VoiceLatencyMetrics
import com.omnix.assistant.agent.pc.PcAssistant
import com.omnix.assistant.agent.pc.PcCommand
import com.omnix.assistant.agent.pc.PcCommands
import com.omnix.assistant.agent.pc.PcPowerTool
import com.omnix.assistant.agent.tools.communication.AutoChatTool
import com.omnix.assistant.agent.tools.communication.CallsTool
import com.omnix.assistant.agent.tools.communication.ContactsTool
import com.omnix.assistant.agent.tools.communication.MessengerWriteCheck
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.tools.productivity.ReminderTool
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.voice.bargein.BargeInPhrases
import com.omnix.assistant.agent.localai.LocalReplyGuard
import com.omnix.assistant.data.remote.ApiErrorTexts
import com.omnix.assistant.data.remote.NetworkErrorMessages
import com.omnix.assistant.domain.chat.FollowUp
import com.omnix.assistant.domain.files.ChatAttachmentCodec
import com.omnix.assistant.domain.files.ChatImageCodec
import com.omnix.assistant.domain.models.MessageRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Execution Decision Engine v0.2 — тонкий слой ПРИНЯТИЯ РЕШЕНИЯ поверх уже
 * существующих механизмов выполнения.
 *
 * ```
 * Voice / Chat
 *      ↓
 *     STT
 *      ↓
 * FastCommandRouter
 *      ↓
 * ExecutionDecisionEngine
 *      ├── Device Tool  (ToolExecutor → OmniTool)
 *      ├── Local AI     (on-device Gemma / WorkflowExecutor, офлайн)
 *      ├── Cloud AI     (AIRepository → OmnixApiAiClient → OMNIX API)
 *      └── Agent        (CognitivePlanner → AgentCognitiveLoop)
 *           ↓
 *      ExecutionResult
 *           ↓
 *      Response / TTS
 * ```
 *
 * Приоритеты решения:
 *  1. DEVICE_TOOL — FastCommandRouter уверен (confidence ≥ порога);
 *  2. AGENT       — запрос многошаговый (CognitivePlanner построил план);
 *  3. LOCAL_AI    — офлайн-сценарий пользователя;
 *  4. CLOUD_AI    — всё остальное, если приватность позволяет.
 *
 * Порядок 2 и 3 сохраняет существующее поведение AgentPipeline: динамический
 * план проверялся ДО процедурной памяти.
 *
 * Движок НЕ знает, КАК выполнять действия: он выбирает, ЧТО выполнить,
 * и делегирует существующим executor'ам.
 */
@Singleton
class ExecutionDecisionEngine @Inject constructor(
    private val fastCommandRouter: FastCommandRouter,
    private val toolExecutor: ToolExecutor,
    private val agentExecutor: AgentExecutor,
    private val localAi: LocalAiExecutor,
    private val cloudAi: CloudAiExecutor,
    private val workingMemory: WorkingMemory,
    private val config: ExecutionDecisionConfig = ExecutionDecisionConfig(),
    // Local-first метрики: подсчёт полос маршрутизации (Local %/Cloud %),
    // НЕ политика — на роутинг не влияет (spec: «метрика, а не жёсткое
    // требование»). Дефолт — только для тестов; в DI это @Singleton.
    private val metrics: ExecutionRouterMetrics = ExecutionRouterMetrics(),
    // Voice Latency: сегменты пайплайна (Router→AI→Tool) с разрезом
    // LOCAL/CLOUD; P50/P95/P99 — в snapshot(). Дефолт — только для тестов.
    private val latency: VoiceLatencyMetrics = VoiceLatencyMetrics(),
    // Выбор ИИ-модели пользователем (список моделей в чате). Читается на каждый
    // запрос, поэтому смена выбора действует сразу и для чата, и для голоса.
    // Дефолт «Авто» — прежнее поведение (тесты, сборка без DI).
    private val modelChoice: AiModelChoiceSource = AiModelChoiceSource.fixed(),
    // Диалог «отправь смс …»: недостающий получатель/текст спрашивает сам OMNIX,
    // а не облачная модель (которая отвечала «не могу отправлять SMS»).
    private val smsDialog: SmsDialogManager = SmsDialogManager(),
    // Мессенджеры голосом: входящие из уведомлений и чат для «ответь …».
    private val messageStore: IncomingMessageStore = IncomingMessageStore(),
    // Весь ящик SMS (READ_SMS): «что написал Ахмед», если он писал только в SMS.
    private val smsInbox: SmsInbox = SmsInbox(SmsInboxSource.NONE),
    // Дневник дня: записи голосом, итог дня, обещания → напоминания.
    private val journal: JournalStore = JournalStore(JournalStorage.InMemory()),
    // Тексты ошибок на языке приложения; дефолт — русские (JVM-тесты).
    private val texts: ApiErrorTexts = ApiErrorTexts.Russian,
    private val missLog: RouterMissLog = RouterMissLog.NONE,
    // Переписка вместо пользователя: «стоп» и ответ на «где переписываться?».
    private val autoChat: AutoChatState = AutoChatState(),
    // Компьютер в домашней сети и Claude Code на нём.
    private val pc: PcCommands = PcCommands.NONE,
    // Память на телефоне: облако молчит, а ответ записан.
    private val phoneMemory: PhoneMemory = PhoneMemory.NONE,
    // «Напиши в ватсап …», а мессенджера нет или он закрыт.
    private val messengerCheck: MessengerWriteCheck = MessengerWriteCheck.NONE,
    // «Как записать этот номер?»: следующая фраза — имя для контакта.
    private val newContact: NewContactDialog = NewContactDialog()
) {

    private val commandGate = CommandCheckGate { latency.nowMs() }

    /** Проверка, начатая, пока человек договаривал: команда та же — ответ уже готов или вот-вот придёт. */
    private class EarlyCheck(phrase: String, private val action: String) {
        private val words = wordsOf(phrase)
        val verdict = CompletableDeferred<CommandVerdict?>()

        fun isFor(phrase: String, action: String) = action == this.action && wordsOf(phrase) == words
    }

    private val earlyCheck = AtomicReference<EarlyCheck?>(null)

    /** Ответ, который облако готовит во время паузы после вопроса. */
    private class EarlyAnswer(val request: ExecutionRequest, private val askedAtMs: Long) {
        val reply = CompletableDeferred<Resource<String>?>()

        /** Тот же вопрос с той же историей и памятью: другой ответ облако бы и не дало. */
        fun isFor(other: ExecutionRequest, nowMs: Long) =
            nowMs - askedAtMs < EARLY_ANSWER_TTL_MS &&
                wordsOf(other.text) == wordsOf(request.text) &&
                other.source == request.source &&
                other.requiresWeb == request.requiresWeb &&
                other.effectivePrivacyLevel == request.effectivePrivacyLevel &&
                other.memoryContext == request.memoryContext &&
                other.history.map { it.role to it.text } == request.history.map { it.role to it.text }
    }

    private val earlyAnswer = AtomicReference<EarlyAnswer?>(null)

    /** Человек начал говорить или печатать: то, чем будем отвечать, готовится сейчас. */
    suspend fun getReady(source: RequestSource) {
        val choice = modelChoice.current()
        if (choice != AiModelChoice.ON_DEVICE && cloudAi.isAvailableFor(source)) cloudAi.warmUp()
        else if (!choice.cloudOnly) localAi.getReady()
    }

    /** OMNIX спросил, что написать или кому: следующая фраза — текст человека, торопить его нельзя. */
    fun expectsDictation(): Boolean =
        messageStore.peekReplyDialog() != null || smsDialog.isWaiting() || autoChat.isAsking() || newContact.isWaiting()

    /**
     * Вопрос похож на законченный, но человек ещё может его продолжить: облако отвечает, пока идёт
     * пауза (26.12). Ответ ждёт в [readyAnswer] — здесь ничего не звучит и не выполняется; скажут
     * дальше другое, и он не пригодится. Заранее уходит только то, что и так ушло бы в облако.
     */
    suspend fun prepareAnswer(request: ExecutionRequest) {
        val choice = modelChoice.current()
        val cloudAnswers = choice.cloudOnly || choice == AiModelChoice.AUTO && config.autoPrefersCloud
        if (!cloudAnswers || !request.isCloudAllowed || !cloudAi.isAvailableFor(request.source) || !isTalk(request)) return
        val early = EarlyAnswer(request, latency.nowMs())
        earlyAnswer.set(early)
        try {
            early.reply.complete(cloudAi.complete(request))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "early answer failed: ${e.javaClass.simpleName}")
        } finally {
            // Отменили или не вышло — спросим, когда человек договорит.
            early.reply.complete(null)
        }
    }

    /** Фразу не возьмут ни правила, ни начатый диалог: на неё ответит ИИ. */
    private fun isTalk(request: ExecutionRequest): Boolean {
        val text = CommandText.normalize(request.text)
        if (text.isBlank() || clarificationPrompt(request.text) != null) return false
        if (expectsDictation() || autoChat.active || journal.peekPromise() != null) return false
        val rules = AutoChatCommand.parse(text) != null || JournalVoiceCommand.parse(text) != null ||
            PcCommand.isAboutPc(text) || PcCommand.parse(text) != null ||
            listOf(text, CommandFuzzy.correct(text)).any { MessengerVoiceCommand.parse(it) != null } ||
            fastCommandRouter.route(text) is FastRouteResult.HandledLocally
        return !rules && agentExecutor.planFor(request) == null
    }

    /** Ответ, приготовленный во время паузы, — один раз и только на тот же вопрос. */
    private suspend fun readyAnswer(request: ExecutionRequest): Resource<String>? {
        val early = earlyAnswer.get()?.takeIf { it.isFor(request, latency.nowMs()) } ?: return null
        earlyAnswer.compareAndSet(early, null)
        val reply = early.reply.await() as? Resource.Success
        Log.i(TAG, "route=CLOUD_AI early=${if (reply != null) "USED" else "FAILED"}")
        if (reply != null) cloudAi.onPreparedAnswerUsed(early.request.requestId, request.requestId)
        return reply
    }

    /**
     * Человек ещё может говорить, но фраза уже похожа на законченную команду: спрашиваем ИИ сразу,
     * чтобы к концу паузы ответ был на руках. Здесь ничего не выполняется; скажет дальше другое —
     * этот ответ не пригодится.
     */
    suspend fun checkEarly(request: ExecutionRequest) {
        val command = request.copy(text = CommandText.normalize(request.text))
        val call = (fastCommandRouter.route(command.text) as? FastRouteResult.HandledLocally)?.toolCall ?: return
        val guess = CommandGuess.of(call)
        if (!canCheck(command)) return
        if (earlyCheck.get()?.isFor(command.text, guess.action) == true) return
        val check = EarlyCheck(command.text, guess.action)
        earlyCheck.set(check)
        try {
            check.verdict.complete(askAboutCommand(command, guess))
        } finally {
            // Отменили на полпути — спросим заново, когда человек договорит.
            check.verdict.complete(null)
        }
    }

    /** Ответ, запрошенный заранее, — один раз и только для той же фразы и того же действия. */
    private suspend fun earlyVerdict(request: ExecutionRequest, guess: CommandGuess): CommandVerdict? =
        earlyCheck.getAndSet(null)
            ?.takeIf { it.isFor(request.text, guess.action) }
            ?.verdict?.await()

    private fun recordLaneStage(lane: VoiceLatencyMetrics.VoiceLane, stage: VoiceLatencyMetrics.VoiceStage, fromMs: Long) {
        latency.record(stage, latency.nowMs() - fromMs, lane)
    }

    /** След полос внутри ОДНОГО запроса (локальная переменная — без гонок). */
    private class RouterTrace {
        /** Локальная полоса реально опрашивалась (не skip по requiresWeb). */
        var localTried: Boolean = false
    }
    companion object {
        /** Инструменты, которые меняют или читают сам телефон. */
        private val PHONE_TOOLS = listOf("device.", "system.")
        private const val FORGET_TOOL = "memory.forget"

        /** Столько букв бывает у обрывка фразы: «та», «угу», «ну». */
        private const val SCRAP_LETTERS = 3

        /** Исходы инструментов, о которых OMNIX сообщает обычным ответом, а не ошибкой. */
        val CONVERSATIONAL_TOOL_OUTCOMES = setOf(
            "APP_NOT_INSTALLED", "AMBIGUOUS_APP", "APP_UNKNOWN", "MISSING_PARAM",
            "SYSTEM_SCREEN_UNAVAILABLE", "NO_LAUNCH_INTENT", SpokenPeople.NOBODY, CallsTool.NO_CALL,
            "CONTACT_NOT_SAVED", "NOTIFICATIONS_NOT_READY"
        )

        private const val TAG = "DecisionEngine"
        private val NOT_IN_WORD = Regex("[^\\p{L}\\p{N}%+-]+")

        /** Распознавание под конец меняет заглавные буквы и точки — фраза от этого не другая. */
        private fun wordsOf(phrase: String) = phrase.lowercase().split(NOT_IN_WORD).filter { it.isNotEmpty() }

        /** Дольше пауза не длится: такой ответ приготовлен к другому разговору. */
        private const val EARLY_ANSWER_TTL_MS = 15_000L

        private const val JOURNAL_PREVIEW_CHARS = 60

        private const val DROPPED_RETRY_WINDOW_MS = 6_000L
        private const val DROPPED_RETRY_DELAY_MS = 800L

        /** Точка в конце итога, если её ещё нет: «Почта..» и «нет..» были в чате (16.12). */
        fun withFinalStop(text: String): String {
            val t = text.trimEnd()
            return if (t.isEmpty() || t.last() in ".!?…»\")") t else "$t."
        }

        /** Вид записи в журнале промахов: фраза понялась только после исправления опечаток. */
        const val KIND_TYPO_FIXED = "typo-fixed"
        const val KIND_LOCAL_REPAIR = "local-repair"

        /** Правила приняли фразу за команду, а ИИ её исправил или отклонил. */
        const val KIND_AI_CORRECTED = "ai-corrected"
        const val KIND_AI_REJECTED = "ai-rejected"
        private const val MAX_REPAIR_SHARE = 0.25f
        private const val MIN_REPAIR_EDITS = 2

        /** Исправлять опечатки только в коротких вопросах. */
        private const val MAX_TYPO_FIX_WORDS = 10

        /** Ключ metadata: номер созданного напоминания (см. AgentPipeline). */
        const val REMINDER_ID_KEY = "reminder_id"

    }

    private val offlineMessage get() = texts.local(ApiErrorTexts.Local.OFFLINE)
    private val privacyBlockedMessage get() = texts.local(ApiErrorTexts.Local.PRIVACY_BLOCKED)
    private val genericErrorMessage get() = texts.local(ApiErrorTexts.Local.REQUEST_FAILED)
    private val onDeviceDeclinedMessage get() = texts.local(ApiErrorTexts.Local.ON_DEVICE_DECLINED)
    private val onDeviceUnavailableMessage get() = texts.local(ApiErrorTexts.Local.ON_DEVICE_UNAVAILABLE)
    private val emptyRequestMessage get() = texts.local(ApiErrorTexts.Local.EMPTY_REQUEST)

    /**
     * Единственная точка входа. Исключения наружу не выбрасываются: любая
     * неожиданная ошибка логируется и превращается в [ExecutionResult.Error]
     * без раскрытия stack trace пользователю (пункт 11 ТЗ).
     */
    suspend fun execute(request: ExecutionRequest): ExecutionResult {
        logRequest(request)
        // Метрики: считается КАЖДЫЙ запрос — включая отказы/уточнения
        // (они честно понижают Local %/Cloud %, остаток виден в snapshot).
        metrics.noteTotalRequest()
        val routerEnteredAt = latency.nowMs()
        // Voice Latency «STT → Router»: от финального STT до входа в роутинг
        // (классификация приватности + память происходят ДО движка — этот
        // сегмент честно их включает). Для чат-запросов origin == null.
        request.originTimestampMs?.let { sttFinal ->
            latency.record(
                VoiceLatencyMetrics.VoiceStage.STT_TO_ROUTER,
                routerEnteredAt - sttFinal
            )
        }
        if (request.text.isBlank()) {
            return ExecutionResult.Error(
                message = emptyRequestMessage,
                reason = DecisionReason.INVALID_REQUEST
            )
        }
        clarificationPrompt(request.text)?.let { prompt ->
            return ExecutionResult.ClarificationRequired(prompt)
        }

        return try {
            decideCompound(request) ?: decide(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Unexpected failure while executing request | source=${request.source} | type=${e.javaClass.simpleName}"
            )
            ExecutionResult.Error(
                message = genericErrorMessage,
                reason = DecisionReason.UNEXPECTED_ERROR
            )
        }
    }

    /** «Включи фонарик и поставь громкость на 0»: команды идут по очереди, ответ один на всех. */
    private suspend fun decideCompound(request: ExecutionRequest): ExecutionResult? {
        val text = CommandText.normalize(request.text)
        if (PcCommand.isAboutPc(text) || PcCommand.parse(text) != null) return null
        val parts = CompoundCommand.split(text) { part ->
            (fastCommandRouter.route(part) as? FastRouteResult.HandledLocally)?.toolCall?.toolId
        }
        if (parts.size < 2) return null
        Log.i(TAG, "compound command | parts=${parts.size}")
        val said = mutableListOf<String>()
        val done = mutableListOf<ExecutionResult.Success>()
        var failed: ExecutionResult.Error? = null
        for (part in parts) {
            when (val result = decide(request.copy(text = part))) {
                is ExecutionResult.Success -> {
                    said += withFinalStop(result.text)
                    done += result
                }
                is ExecutionResult.Error -> {
                    said += withFinalStop(result.message)
                    failed = result
                }
                // Вопрос человеку: сделанное до него названо, остальное — после ответа.
                is ExecutionResult.ClarificationRequired ->
                    return result.copy(promptMessage = (said + result.promptMessage).joinToString(" "))
                is ExecutionResult.ConfirmationRequired ->
                    return result.copy(promptMessage = (said + result.promptMessage).joinToString(" "))
            }
        }
        val answer = said.joinToString(" ")
        val last = done.lastOrNull() ?: return failed?.copy(message = answer)
        return last.copy(
            text = answer,
            containsScreenContent = done.any { it.containsScreenContent },
            metadata = done.fold(emptyMap()) { all, one -> all + one.metadata }
        )
    }

    /** Минимальные команды без объекта нельзя безопасно «додумывать». */
    private fun clarificationPrompt(text: String): String? = when (text.lowercase().trim().trimEnd('?', '!', '.')) {
        "открой", "запусти" -> "Что именно открыть?"
        "найди", "найди это" -> "Что именно найти?"
        "что лучше" -> "Какие варианты нужно сравнить?"
        "проверь" -> "Что именно проверить?"
        "переведи" -> "Какой текст и на какой язык перевести?"
        "сделай", "сделай это" -> "Что именно нужно сделать?"
        else -> null
    }

    private suspend fun decide(request: ExecutionRequest): ExecutionResult {
        val trace = RouterTrace()
        val decidedAt = latency.nowMs()
        // ------------------------------------------------ PRIORITY 1: DEVICE TOOL
        // Быстрые команды разбирают подготовленную фразу: без «Омни,» в начале, точки
        // в конце и с числами цифрами («разбуди в семь»). ИИ получает фразу как есть.
        val command = request.copy(text = CommandText.normalize(request.text))
        val routing = FastRouteConfidence.from(fastCommandRouter.route(command.text))
        try {
            tryRules(request, command, routing, decidedAt)?.let { return it }
        } catch (_: CommandRejected) {
            // Не команда: на фразу отвечает ИИ, как на любой вопрос.
            Log.i(TAG, "route=RULES outcome=REJECTED_BY_AI")
        }

        // ------------------------------------------------ PRIORITY 2: LOCAL AI
        // Выбор пользователя: «Flash» и «Pro» — локальный слой пропускаем;
        // «На телефоне» — локальный слой отвечает без ухода в облако.
        val choice = modelChoice.current()
        if (choice.cloudOnly) {
            recordLaneStage(VoiceLatencyMetrics.VoiceLane.CLOUD, VoiceLatencyMetrics.VoiceStage.ROUTER_DISPATCH, decidedAt)
            return runCloud(request, routing, trace)
        }
        val onDeviceOnly = choice == AiModelChoice.ON_DEVICE
        // «Авто» с сетью: разговор отвечает облако, телефон — только сценарии
        // пользователя. Приватный запрос без согласия остаётся на телефоне.
        val preferCloud = choice == AiModelChoice.AUTO &&
            config.autoPrefersCloud &&
            cloudAi.isAvailableFor(request.source) &&
            (request.effectivePrivacyLevel == PrivacyLevel.NORMAL || request.cloudExplicitlyAllowed)
        recordLaneStage(VoiceLatencyMetrics.VoiceLane.LOCAL, VoiceLatencyMetrics.VoiceStage.ROUTER_DISPATCH, decidedAt)
        val localAiStartedAt = latency.nowMs()
        val localOutcome = tryLocalAi(
            when {
                onDeviceOnly -> request.copy(localOnly = true)
                preferCloud -> request.copy(preferCloud = true)
                else -> request
            },
            routing,
            trace
        )
        // AI-фаза локальной полосы (модель не установлена → попытка мгновенна
        // и попадает в перцентили как «local почти нулевой» — честно).
        latency.record(
            VoiceLatencyMetrics.VoiceStage.AI,
            latency.nowMs() - localAiStartedAt,
            VoiceLatencyMetrics.VoiceLane.LOCAL
        )
        // Решение владельца 2026-09-21: провал инициализации локальной модели
        // доезжает до пользователя (metadata → DirectAnswer → сообщение в чате).
        var localFallbackReason: String? = null
        when (localOutcome) {
            is LocalAiOutcome.Handled -> {
                logRoute(ExecutionType.LOCAL_AI, DecisionReason.LOCAL_AI_HANDLED, routing.confidence, request.requestId)
                metrics.noteLocalHandled()
                return ExecutionResult.Success(
                    text = localOutcome.text,
                    executionType = ExecutionType.LOCAL_AI,
                    metadata = mapOf(
                        "reason" to DecisionReason.LOCAL_AI_HANDLED.name,
                        "request_id" to request.requestId
                    )
                )
            }

            is LocalAiOutcome.Failed -> {
                Log.w(TAG, "route=LOCAL_AI outcome=FAILED — не эскалируем в облако")
                metrics.noteLocalFailed()
                return ExecutionResult.Error(
                    message = localOutcome.message,
                    reason = DecisionReason.LOCAL_AI_UNCERTAIN
                )
            }

            is LocalAiOutcome.Fallback -> {
                if (onDeviceOnly) {
                    // Пользователь запретил облако: честная ошибка вместо подмены.
                    metrics.noteLocalFailed()
                    return ExecutionResult.Error(
                        message = "$onDeviceUnavailableMessage: ${localOutcome.reason}",
                        reason = DecisionReason.LOCAL_AI_UNCERTAIN
                    )
                }
                // Не приговор запросу: уходим в облако по обычному privacy-гейту.
                Log.w(TAG, "route=LOCAL_AI outcome=FALLBACK (${localOutcome.reason}) — облачный fallback")
                metrics.noteLocalFailed()
                localFallbackReason = localOutcome.reason
            }

            LocalAiOutcome.Uncertain -> if (onDeviceOnly) {
                return ExecutionResult.Error(
                    message = onDeviceDeclinedMessage,
                    reason = DecisionReason.LOCAL_AI_UNCERTAIN
                )
            } // в «Авто» идём дальше
        }

        // ------------------------------------------------ PRIORITY 3: CLOUD AI
        recordLaneStage(VoiceLatencyMetrics.VoiceLane.CLOUD, VoiceLatencyMetrics.VoiceStage.ROUTER_DISPATCH, decidedAt)
        return runCloud(request, routing, trace, localFallbackReason)
    }

    /** Всё, что разбирают правила без ИИ: переписка, компьютер, команды телефона, сценарии. */
    private suspend fun tryRules(
        request: ExecutionRequest,
        command: ExecutionRequest,
        routing: CommandRoutingResult,
        decidedAt: Long
    ): ExecutionResult? {
        tryNewContact(command, routing)?.let { return it }
        tryAutoChat(command)?.let { return it }
        tryPc(command)?.let { return it }
        tryFastLane(command, routing, decidedAt)?.let { return it }
        // Вторая попытка для вопросов о сообщениях с исправленными опечатками («важрые смс»).
        // Только чтение сообщений: команды телефона по исправленной фразе не выполняются —
        // «установи» в шаге от «останови». Длинный текст — не команда.
        val fixedText = CommandFuzzy.correct(command.text)
        if (fixedText != command.text && command.text.split(' ').size <= MAX_TYPO_FIX_WORDS) {
            tryMessenger(command.copy(text = fixedText), routing)?.let {
                missLog.record(request.text, KIND_TYPO_FIXED, fixedText)
                return it
            }
        }
        // Без облака (нет сети или выбрано «На телефоне») опечатку в команде исправляет модель
        // на телефоне, и команда идёт по исправленной фразе (17.12: «ошибся на букву — команда
        // не выполнилась»). С облаком опечатки понимает облачная модель.
        // В вопросе исправлять нечего: модель читала его дважды, и ответ ждали вдвое дольше (26.12).
        if ((modelChoice.current() == AiModelChoice.ON_DEVICE || !cloudAi.isAvailableFor(request.source)) &&
            SpokenRequest.kindOf(request.text) == null
        ) {
            repairedCommand(command, decidedAt)?.let { return it }
        }

        // ------------------------------------------------ PRIORITY 4*: AGENT
        // Проверяется раньше локального слоя: многошаговый запрос не должен
        // быть «съеден» одиночным офлайн-сценарием (поведение AgentPipeline).
        val plan = agentExecutor.planFor(request)
        if (plan != null) {
            // CR-18: явно различаем три состояния mayDiscloseExternally (Boolean?):
            //  - true  → инструмент отсылает данные пользователя вовне
            //  - false → локальный инструмент (без внешней отправки)
            //  - null  → инструмент не найден в registry (fail-closed:
            //            считаем external, если мы в приватном режиме)
            // Fail-closed семантика сохранена: раньше `!= false` означало
            // "либо true, либо null", что соответствует "block when in doubt".
            val disclosesExternally = plan.steps.any { step ->
                when (toolExecutor.mayDiscloseExternally(step.toolCall.toolId)) {
                    true -> true
                    false -> false
                    null -> true // unknown tool — treat as external (fail-closed)
                }
            }
            if (request.effectivePrivacyLevel != PrivacyLevel.NORMAL && disclosesExternally) {
                return privacyBlocked(DecisionReason.EXTERNAL_TOOL_BLOCKED_BY_PRIVACY)
            }
            supervise(command, CommandGuess.of(plan))
            logRoute(ExecutionType.AGENT, DecisionReason.COMPLEX_MULTI_STEP, routing.confidence, request.requestId)
            metrics.noteAgentExecution()
            recordLaneStage(
                VoiceLatencyMetrics.VoiceLane.LOCAL,
                VoiceLatencyMetrics.VoiceStage.ROUTER_DISPATCH,
                decidedAt
            )
            // AGENT — локальная полоса: план исполняется on-device.
            val agentStartedAt = latency.nowMs()
            val agentResult = agentExecutor.run(plan)
            latency.record(
                VoiceLatencyMetrics.VoiceStage.AI,
                latency.nowMs() - agentStartedAt,
                VoiceLatencyMetrics.VoiceLane.LOCAL
            )
            return agentResult
        }
        return null
    }

    /** ИИ не согласился, что фраза — команда: правила больше ничего не пробуют. */
    private class CommandRejected : RuntimeException(null, null, false, false)

    /**
     * Перед выполнением команды, собранной по правилам, ИИ подтверждает её, исправляет параметры
     * или отклоняет ([CommandRejected]). «Стоп», ответы на вопросы самого OMNIX и работа без
     * облака проверки не ждут; молчит ИИ — команда выполняется, как разобрали правила.
     */
    private suspend fun supervise(request: ExecutionRequest, guess: CommandGuess): com.omnix.assistant.agent.model.ToolCall? {
        val verdict = earlyVerdict(request, guess)
            ?: if (canCheck(request)) askAboutCommand(request, guess) else CommandVerdict.NoAnswer
        return when (verdict) {
            CommandVerdict.Confirmed, CommandVerdict.NoAnswer -> guess.call
            is CommandVerdict.Corrected -> {
                missLog.record(request.text, KIND_AI_CORRECTED, "${guess.action} → ${verdict.call.arguments}")
                verdict.call
            }
            CommandVerdict.NotACommand -> {
                missLog.record(request.text, KIND_AI_REJECTED, guess.action)
                throw CommandRejected()
            }
        }
    }

    private fun canCheck(request: ExecutionRequest): Boolean =
        config.commandCheckTimeoutMs > 0 &&
            request.commandCheck &&
            !BargeInPhrases.isCancel(request.text) &&
            modelChoice.current() != AiModelChoice.ON_DEVICE &&
            request.isCloudAllowed &&
            commandGate.isOpen() &&
            cloudAi.isAvailableFor(request.source)

    private suspend fun askAboutCommand(request: ExecutionRequest, guess: CommandGuess): CommandVerdict {
        val startedAt = latency.nowMs()
        val answer = withTimeoutOrNull(config.commandCheckTimeoutMs) { cloudAi.checkCommand(request, guess) }
        val verdict = if (answer is Resource.Success) {
            commandGate.onAnswer()
            CommandVerdict.parse(answer.data, guess, guess.call?.let { toolExecutor.requiredArguments(it.toolId) }.orEmpty())
        } else {
            commandGate.onSilence()
            CommandVerdict.NoAnswer
        }
        Log.i(TAG, "command check | verdict=${verdict.label} | tool=${guess.call?.toolId} | ms=${latency.nowMs() - startedAt}")
        return verdict
    }

    /** Команда, собранная по правилам: проверка ИИ, затем обычное выполнение. */
    private suspend fun runRuleCommand(
        request: ExecutionRequest,
        call: com.omnix.assistant.agent.model.ToolCall,
        confidence: Float = FastRouteConfidence.TOOL_MATCH,
        guess: CommandGuess = CommandGuess.of(call)
    ): ExecutionResult {
        val checked = supervise(request, guess) ?: call
        logRoute(ExecutionType.DEVICE_TOOL, DecisionReason.FAST_ROUTER_CONFIDENT, confidence, request.requestId)
        metrics.noteToolExecution()
        return executeSingleToolCall(request, checked, confidence)
    }

    /**
     * Дневник дня: «запиши в дневник: …», «итог дня», «удали последнюю запись».
     * После записи с обещанием и временем OMNIX спрашивает «Напомнить завтра в 10:00?» —
     * «да» ставит напоминание; после «запиши в дневник» без текста следующая фраза — запись.
     */
    private suspend fun tryJournal(request: ExecutionRequest, routing: CommandRoutingResult): ExecutionResult? {
        val command = JournalVoiceCommand.parse(request.text)
        val voice = request.source == RequestSource.VOICE
        val otherCommand = command != null || routing is CommandRoutingResult.DeviceCommand

        journal.peekPromise()?.takeIf { voice }?.let { promise ->
            journal.clearPromise()
            when (MessengerReplyDialog.classify(request.text, otherCommand)) {
                MessengerReplyDialog.Kind.AGREE -> {
                    logRoute(ExecutionType.DEVICE_TOOL, DecisionReason.FAST_ROUTER_CONFIDENT, FastRouteConfidence.TOOL_MATCH, request.requestId)
                    metrics.noteToolExecution()
                    return executeSingleToolCall(
                        request,
                        com.omnix.assistant.agent.model.ToolCall(
                            toolId = ReminderTool.TOOL_ID,
                            arguments = buildJsonObject { put("phrase", "напомни ${promise.text}") }
                        ),
                        FastRouteConfidence.TOOL_MATCH
                    )
                }
                MessengerReplyDialog.Kind.CANCEL -> return messengerText(request, "Хорошо, без напоминания.")
                // Другая фраза — обычный запрос: напоминание просто не ставим.
                MessengerReplyDialog.Kind.OTHER_COMMAND, MessengerReplyDialog.Kind.TEXT -> Unit
            }
        }

        if (command == null && voice && journal.isAwaitingEntry()) {
            journal.clearAwaitingEntry()
            if (MessengerReplyDialog.classify(request.text, otherCommand) == MessengerReplyDialog.Kind.TEXT) {
                return runJournalTool(request.copy(commandCheck = false), JournalVoiceCommand.ACTION_ADD, request.text.trim(), null)
            }
            if (MessengerReplyDialog.classify(request.text, otherCommand) == MessengerReplyDialog.Kind.CANCEL) {
                return messengerText(request, "Хорошо, не записываю.")
            }
        }

        val cmd = command ?: return null
        return when (cmd) {
            is JournalVoiceCommand.Command.Add -> {
                val text = cmd.text
                if (text.isBlank()) {
                    journal.awaitEntry()
                    ExecutionResult.ClarificationRequired("Что записать в дневник?")
                } else {
                    runJournalTool(request, JournalVoiceCommand.ACTION_ADD, text, null)
                }
            }
            is JournalVoiceCommand.Command.Read -> runJournalTool(
                request,
                JournalVoiceCommand.ACTION_READ,
                null,
                if (cmd.yesterday) JournalVoiceCommand.DAY_YESTERDAY else JournalVoiceCommand.DAY_TODAY
            )
            JournalVoiceCommand.Command.DeleteLast -> runRuleCommand(
                request,
                com.omnix.assistant.agent.model.ToolCall(
                    toolId = JournalVoiceCommand.DELETE_TOOL_ID,
                    arguments = buildJsonObject {
                        // Подтверждение называет саму запись.
                        journal.lastEntryText()?.let { put("target", it.take(JOURNAL_PREVIEW_CHARS)) }
                    }
                ),
                // Текст самой записи ИИ не нужен и не уходит.
                guess = CommandGuess("удалить последнюю запись в дневнике")
            )
        }
    }

    private suspend fun runJournalTool(request: ExecutionRequest, action: String, text: String?, day: String?): ExecutionResult =
        runRuleCommand(
            request,
            com.omnix.assistant.agent.model.ToolCall(
                toolId = JournalVoiceCommand.TOOL_ID,
                arguments = buildJsonObject {
                    put(JournalVoiceCommand.ARG_ACTION, action)
                    text?.let { put(JournalVoiceCommand.ARG_TEXT, it) }
                    day?.let { put(JournalVoiceCommand.ARG_DAY, it) }
                }
            )
        )

    /**
     * Мессенджеры: «прочитай сообщения», «что написала мама», «ответь маме: скоро буду».
     * После озвучки «…Ответить?» следующая фраза — текст ответа в тот чат.
     *
     * Фраза, похожая на команду, но без такого чата («что Пушкин написал о любви»,
     * «ответь на вопрос»), идёт дальше обычным путём — к ИИ.
     */
    /**
     * «Пообщайся с … в тг, пока не скажу стоп» и «стоп» во время такой переписки. Стоит первым:
     * иначе «стоп» останавливает музыку, а просьба уходит модели, которая отвечает словами.
     */
    private suspend fun tryAutoChat(request: ExecutionRequest): ExecutionResult? {
        if (autoChat.active && AutoChatCommand.isStop(request.text)) {
            return autoChatCall(request.copy(commandCheck = false), AutoChatCommand.STOP_TOOL_ID, null)
        }
        val asked = autoChat.takeQuestion()
        val answered = asked?.let { AutoChatCommand.answerWhere(it, request.text) }
        val command = answered ?: AutoChatCommand.parse(request.text) ?: return null
        val knowsWhere = command.app != null || messageStore.findTarget(command.contact) != null
        if (!knowsWhere && !command.writesFirst) {
            autoChat.askWhere(command)
            return ExecutionResult.ClarificationRequired(AutoChatTool.whereQuestion(command.contact))
        }
        // «Напиши Давуту и веди диалог сам» — просьба ясна и без мессенджера: пишем в Telegram, вопрос его назовёт.
        val chosen = if (knowsWhere) command else command.copy(app = MessengerApp.TELEGRAM)
        return autoChatCall(request.copy(commandCheck = answered == null), AutoChatCommand.START_TOOL_ID, chosen)
    }

    /** Ответ на «Как записать этот номер?»: имя, «не надо» или уже другая просьба. */
    private suspend fun tryNewContact(request: ExecutionRequest, routing: CommandRoutingResult): ExecutionResult? {
        if (!newContact.isWaiting()) return null
        val otherCommand = routing is CommandRoutingResult.DeviceCommand || AutoChatCommand.parse(request.text) != null ||
            MessengerVoiceCommand.parse(request.text) != null || JournalVoiceCommand.parse(request.text) != null
        return when (val answer = newContact.take(request.text, otherCommand)) {
            null -> null
            NewContactDialog.Answer.Cancelled -> messengerText(request, "Хорошо, не записываю.")
            is NewContactDialog.Answer.Name -> executeSingleToolCall(
                request,
                com.omnix.assistant.agent.model.ToolCall(
                    toolId = ContactsTool.TOOL_ID,
                    arguments = buildJsonObject {
                        put(ContactsTool.ARG_ACTION, ContactsTool.ACTION_ADD)
                        put(ContactsTool.ARG_NUMBER, answer.number)
                        put(ContactsTool.ARG_NAME, answer.name)
                    }
                ),
                FastRouteConfidence.TOOL_MATCH
            )
        }
    }

    /** «Открой хром на компьютере», «скажи Клоду, чтобы…»: до быстрых команд, иначе хром откроется на телефоне. */
    private suspend fun tryPc(request: ExecutionRequest): ExecutionResult? {
        val command = PcCommand.parse(request.text) ?: return null
        supervise(request, CommandGuess.of(command))
        logRoute(ExecutionType.DEVICE_TOOL, DecisionReason.FAST_ROUTER_CONFIDENT, FastRouteConfidence.TOOL_MATCH, request.requestId)
        metrics.noteToolExecution()
        if (command is PcCommand.Power && (command.action == PcCommand.SHUTDOWN || command.action == PcCommand.RESTART)) {
            val call = com.omnix.assistant.agent.model.ToolCall(
                toolId = PcPowerTool.TOOL_ID,
                arguments = buildJsonObject { put(PcPowerTool.ARG_ACTION, command.action) }
            )
            return executeSingleToolCall(request, call, FastRouteConfidence.TOOL_MATCH)
        }
        return messengerText(request, pc.run(command))
    }

    private suspend fun autoChatCall(request: ExecutionRequest, toolId: String, command: AutoChatRequest?): ExecutionResult =
        runRuleCommand(
            request,
            com.omnix.assistant.agent.model.ToolCall(
                toolId = toolId,
                arguments = buildJsonObject {
                    command?.let {
                        put(MessengerVoiceCommand.ARG_RECIPIENT, it.contact)
                        it.app?.let { app -> put(MessengerVoiceCommand.ARG_APP, app.name) }
                        it.topic?.let { topic -> put(AutoChatCommand.ARG_TOPIC, topic) }
                        it.firstText?.let { text -> put(MessengerVoiceCommand.ARG_MESSAGE, text) }
                    }
                }
            )
        )

    private suspend fun tryMessenger(request: ExecutionRequest, routing: CommandRoutingResult): ExecutionResult? {
        val command = MessengerVoiceCommand.parse(request.text)
        // Ответ после озвучки — только голосом: напечатанное в чат туда не уходит.
        messageStore.peekReplyDialog()?.takeIf { request.source == RequestSource.VOICE }?.let { target ->
            val dialog = MessengerReplyDialog.classify(request.text, isOtherCommand = command != null || routing is CommandRoutingResult.DeviceCommand)
            when (dialog) {
                MessengerReplyDialog.Kind.OTHER_COMMAND -> messageStore.clearReplyDialog()
                MessengerReplyDialog.Kind.CANCEL -> {
                    messageStore.clearReplyDialog()
                    return messengerText(request, "Хорошо, не отвечаю.")
                }
                MessengerReplyDialog.Kind.AGREE -> {
                    messageStore.armReplyDialog(target)
                    return ExecutionResult.ClarificationRequired("Что ответить в чат «${target.label}»?")
                }
                MessengerReplyDialog.Kind.TEXT -> {
                    messageStore.clearReplyDialog()
                    return sendMessengerReply(request.copy(commandCheck = false), target, MessengerReplyPlanner.cleanMessage(request.text))
                }
            }
        }
        command ?: return null
        val knownStore = messageStore.listening
        return when (command) {
            is MessengerVoiceCommand.Command.Read -> {
                // «Что Пушкин написал о любви» — не про сообщения: такого отправителя нет.
                // Без доступа к уведомлениям имя проверить нельзя — такая фраза тоже идёт к ИИ.
                if (command.sender != null && command.app == null &&
                    (!knownStore || !messageStore.knowsSender(command.sender)) &&
                    !withContext(Dispatchers.IO) { smsInbox.knowsSender(command.sender) }
                ) return null
                runRuleCommand(
                    request,
                    com.omnix.assistant.agent.model.ToolCall(
                        toolId = MessengerVoiceCommand.READ_TOOL_ID,
                        arguments = buildJsonObject {
                            command.app?.let { put(MessengerVoiceCommand.ARG_APP, it.name) }
                            command.sender?.let { put(MessengerVoiceCommand.ARG_SENDER, it) }
                            put(MessengerVoiceCommand.ARG_ALL, command.includeHeard)
                            if (MessengerVoiceCommand.isImportant(request.text)) put(MessengerVoiceCommand.ARG_IMPORTANT, true)
                        }
                    )
                )
            }
            is MessengerVoiceCommand.Command.Reply -> {
                if (!knownStore) {
                    // Доступа к уведомлениям нет: инструмент объяснит, как его включить.
                    if (command.app == null) return null
                    return runRuleCommand(
                        request,
                        com.omnix.assistant.agent.model.ToolCall(
                            toolId = MessengerVoiceCommand.REPLY_TOOL_ID,
                            arguments = buildJsonObject { put(MessengerVoiceCommand.ARG_MESSAGE, command.phrase) }
                        )
                    )
                }
                when (val plan = MessengerReplyPlanner(messageStore).plan(command.phrase, command.app)) {
                    // «Ответь, сколько будет 2+2»: чата нет — это вопрос к ИИ.
                    MessengerReplyPlanner.Plan.NoTarget ->
                        if (command.app != null) messengerText(request, "Не вижу новых сообщений в ${command.app.label}, на которые можно ответить.") else null
                    is MessengerReplyPlanner.Plan.AskText -> {
                        messageStore.armReplyDialog(plan.target)
                        ExecutionResult.ClarificationRequired("Что ответить в чат «${plan.target.label}»?")
                    }
                    is MessengerReplyPlanner.Plan.Send -> sendMessengerReply(request, plan.target, plan.message)
                }
            }
        }
    }

    private suspend fun sendMessengerReply(request: ExecutionRequest, target: ReplyTarget, message: String): ExecutionResult {
        if (message.isBlank()) {
            messageStore.armReplyDialog(target)
            return ExecutionResult.ClarificationRequired("Что ответить в чат «${target.label}»?")
        }
        return runRuleCommand(
            request,
            com.omnix.assistant.agent.model.ToolCall(
                toolId = MessengerVoiceCommand.REPLY_TOOL_ID,
                arguments = buildJsonObject {
                    put(MessengerVoiceCommand.ARG_RECIPIENT, target.label)
                    put(MessengerVoiceCommand.ARG_MESSAGE, message)
                    put(MessengerVoiceCommand.ARG_APP, target.app.name)
                    put(MessengerVoiceCommand.ARG_APP_LABEL, target.app.label)
                    put(MessengerVoiceCommand.ARG_TARGET_KEY, target.notificationKey)
                }
            ),
            // Имя чата взято из уведомления, а не из фразы: в облако оно не уходит.
            guess = CommandGuess("ответить в чат ${target.app.label}, откуда пришло последнее сообщение. Текст ответа: $message")
        )
    }

    private fun messengerText(request: ExecutionRequest, text: String): ExecutionResult = ExecutionResult.Success(
        text = text,
        executionType = ExecutionType.DEVICE_TOOL,
        metadata = mapOf("request_id" to request.requestId)
    )

    /**
     * SMS: «отправь смс Осману привет» → `communication.sms` (с подтверждением);
     * без текста или получателя — вопрос пользователю, следующая реплика — ответ.
     */
    private suspend fun trySmsDialog(request: ExecutionRequest, routing: CommandRoutingResult): ExecutionResult? {
        val otherCommand = routing is CommandRoutingResult.DeviceCommand
        return when (val step = smsDialog.handle(request.text, isOtherCommand = otherCommand)) {
            SmsDialogManager.Step.NotHandled -> null
            is SmsDialogManager.Step.Ask -> ExecutionResult.ClarificationRequired(step.prompt)
            is SmsDialogManager.Step.Cancelled -> ExecutionResult.Success(
                text = step.text,
                executionType = ExecutionType.DEVICE_TOOL,
                metadata = mapOf("request_id" to request.requestId)
            )
            is SmsDialogManager.Step.Send -> {
                runRuleCommand(
                    request.copy(commandCheck = !step.answered),
                    com.omnix.assistant.agent.model.ToolCall(
                        toolId = "communication.sms",
                        arguments = buildJsonObject {
                            put("recipient", step.recipient)
                            put("message", step.message)
                        }
                    )
                )
            }
        }
    }

    // =====================================================================
    // PRIORITY 1 — Device Tool через существующий ToolExecutor / OmniTool
    // =====================================================================
    private suspend fun tryDeviceTool(
        request: ExecutionRequest,
        routing: CommandRoutingResult,
        decidedAt: Long
    ): ExecutionResult? {
        // requiresDeviceControl — подсказка вызывающего слоя: если роутер уже
        // собрал вызов инструмента, порог не должен мешать device-пути.
        val threshold = if (request.requiresDeviceControl) {
            minOf(config.deviceConfidenceThreshold, FastRouteConfidence.DIRECT_RESPONSE)
        } else {
            config.deviceConfidenceThreshold
        }
        if (routing.confidence < threshold) return null

        return when (routing) {
            is CommandRoutingResult.DeviceCommand -> {
                val call = supervise(request, CommandGuess.of(routing.toolCall)) ?: routing.toolCall
                logRoute(ExecutionType.DEVICE_TOOL, DecisionReason.FAST_ROUTER_CONFIDENT, routing.confidence, request.requestId)
                metrics.noteToolExecution()
                recordLaneStage(
                    VoiceLatencyMetrics.VoiceLane.LOCAL,
                    VoiceLatencyMetrics.VoiceStage.ROUTER_DISPATCH,
                    decidedAt
                )
                val toolStartedAt = latency.nowMs()
                val result = executeSingleToolCall(request, call, routing.confidence)
                // «AI → Tool»: у DEVICE_TOOL-полосы AI-фазы нет — Tool-сегмент
                // показывает чистую стоимость исполнения команды устройства.
                latency.record(
                    VoiceLatencyMetrics.VoiceStage.TOOL,
                    latency.nowMs() - toolStartedAt,
                    VoiceLatencyMetrics.VoiceLane.LOCAL
                )
                result
            }

            // Готовая локальная реплика («привет») — тоже устройство-локальный
            // путь, просто без вызова инструмента.
            is CommandRoutingResult.DirectResponse -> {
                logRoute(ExecutionType.DEVICE_TOOL, DecisionReason.FAST_ROUTER_CONFIDENT, routing.confidence, request.requestId)
                metrics.noteDirectResponse()
                ExecutionResult.Success(
                    text = routing.text,
                    executionType = ExecutionType.DEVICE_TOOL,
                    metadata = mapOf(
                        "reason" to DecisionReason.FAST_ROUTER_CONFIDENT.name,
                        "request_id" to request.requestId
                    )
                )
            }

            is CommandRoutingResult.Unknown -> null
        }
    }

    /**
     * AGENT-CORE: единый прямой путь ОДНОГО tool-вызова (без cognitive loop).
     * Используется и командами FastCommandRouter («открой Telegram»), и
     * одиночным tool_call из ответа облачной модели — принцип «не использовать
     * агента там, где достаточно Tool». Внутри: privacy-гейт (fail-closed),
     * policy ToolExecutor'а (подтверждения), честный итог вместо оптимистичной
     * реплики.
     */
    /** Все быстрые команды по одной фразе: журнал, мессенджеры, SMS-диалог, команды телефона. */
    private suspend fun tryFastLane(
        command: ExecutionRequest,
        routing: CommandRoutingResult,
        decidedAt: Long
    ): ExecutionResult? {
        tryJournal(command, routing)?.let { return it }
        tryMessenger(command, routing)?.let { return it }
        trySmsDialog(command, routing)?.let { return it }
        return tryDeviceTool(command, routing, decidedAt)
    }

    /**
     * Смысл, который не зависит от того, кто собрал вызов (быстрый разбор или облачный ИИ):
     * «какие важные…» всегда читает только важное.
     */
    private fun withMeaningFromText(
        request: ExecutionRequest,
        call: com.omnix.assistant.agent.model.ToolCall
    ): com.omnix.assistant.agent.model.ToolCall {
        if (call.toolId != MessengerVoiceCommand.READ_TOOL_ID) return call
        if (call.arguments.containsKey(MessengerVoiceCommand.ARG_IMPORTANT)) return call
        if (!MessengerVoiceCommand.isImportant(request.text)) return call
        return call.copy(arguments = kotlinx.serialization.json.JsonObject(
            call.arguments + (MessengerVoiceCommand.ARG_IMPORTANT to kotlinx.serialization.json.JsonPrimitive(true))
        ))
    }

    private suspend fun executeSingleToolCall(
        request: ExecutionRequest,
        rawCall: com.omnix.assistant.agent.model.ToolCall,
        confidence: Float
    ): ExecutionResult {
        val call = withMeaningFromText(request, rawCall)
        // CR-18: явное разрешение Boolean? — fail-closed на null.
        val disclosesExternally = when (toolExecutor.mayDiscloseExternally(call.toolId)) {
            true -> true
            false -> false
            null -> true
        }
        if (request.effectivePrivacyLevel != PrivacyLevel.NORMAL && disclosesExternally) {
            return privacyBlocked(DecisionReason.EXTERNAL_TOOL_BLOCKED_BY_PRIVACY)
        }

        val result = try {
            toolExecutor.execute(call)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // ToolExecutor уже конвертирует исключения инструментов в failure,
            // но контракт защищаем и здесь: наружу исключение не уходит.
            Log.e(TAG, "ToolExecutor threw | tool=${call.toolId} | type=${e.javaClass.simpleName}")
            return ExecutionResult.Error(
                message = "Не удалось выполнить команду устройства.",
                reason = DecisionReason.DEVICE_TOOL_FAILED
            )
        }

        if (result.status == ToolExecutionStatus.REQUIRES_USER_CONFIRMATION) {
            return ExecutionResult.ConfirmationRequired(
                // Телефон мог дополнить вызов найденным номером: подтверждают уже его.
                toolCall = result.pendingCall ?: call,
                promptMessage = result.summary
            )
        }

        workingMemory.setLastAction(call.toolId)

        // Никакого fake success: оптимистичная фраза роутера заменяется реальным
        // итогом (существующее правило проекта).
        return when {
            result.isSuccess -> ExecutionResult.Success(
                text = withFinalStop(result.summary),
                executionType = ExecutionType.DEVICE_TOOL,
                // Accessibility Lockdown: summary screen_reader — экральный
                // контент, в историю чата пойдёт placeholder.
                containsScreenContent = com.omnix.assistant.agent.tools.accessibility.ScreenContentPrivacy.isScreenReaderCall(call.toolId),
                metadata = mapOf(
                    "tool_id" to call.toolId,
                    "confidence" to confidence.toString(),
                    "request_id" to request.requestId
                ) + reminderIdMetadata(call, result)
            )

            // Разрешение / системный UI / неподдерживаемая возможность —
            // это честное объяснение, а не техническая ошибка.
            result.isBlockedByAndroid -> ExecutionResult.Success(
                text = result.summary,
                executionType = ExecutionType.DEVICE_TOOL,
                metadata = mapOf(
                    "tool_id" to call.toolId,
                    "blocked_by_android" to "true",
                    "status" to result.status.name
                )
            )

            // Номер нашёлся, имени нет: спрашиваем и ждём ответа.
            result.error == ContactsTool.NEED_NAME -> ExecutionResult.ClarificationRequired(result.summary)

            // Ожидаемый исход («такого приложения нет», «уточните какое») —
            // обычная реплика разговора, а не авария: красный пузырь ошибки
            // пугал и (до серверной правки) ломал историю разговора.
            result.error in CONVERSATIONAL_TOOL_OUTCOMES -> ExecutionResult.Success(
                text = result.summary,
                executionType = ExecutionType.DEVICE_TOOL,
                metadata = mapOf(
                    "tool_id" to call.toolId,
                    "tool_failed" to "true",
                    "error" to result.error.orEmpty()
                )
            )

            else -> {
                Log.w(TAG, "route=DEVICE_TOOL tool=${call.toolId} status=${result.status}")
                ExecutionResult.Error(
                    message = result.summary,
                    reason = DecisionReason.DEVICE_TOOL_FAILED
                )
            }
        }
    }

    // =====================================================================
    // PRIORITY 2 — Local AI (офлайн)
    // =====================================================================
    private suspend fun tryLocalAi(
        request: ExecutionRequest,
        routing: CommandRoutingResult,
        trace: RouterTrace
    ): LocalAiOutcome {
        // Пункт 8 ТЗ: локальный слой без web-возможности не имеет права
        // притворяться, что выполнил web-запрос. SKIP — это НЕ попытка:
        // уход в облако после skip не считается эскалацией.
        if (request.requiresWeb && !localAi.hasWebCapability) {
            Log.d(
                TAG,
                "route=SKIP_LOCAL_AI reason=${DecisionReason.LOCAL_AI_NO_WEB_CAPABILITY} requiresWeb=true"
            )
            return LocalAiOutcome.Uncertain
        }

        logRoute(ExecutionType.LOCAL_AI, DecisionReason.FAST_ROUTER_UNCERTAIN, routing.confidence, request.requestId)
        trace.localTried = true
        return localAi.tryHandle(request)
    }

    // =====================================================================
    // PRIORITY 3 — Cloud AI (+ privacy gate)
    // =====================================================================
    /**
     * Из сказанного вслух расслышан один обрывок. ИИ угадывает по нему действие: «та» он принял
     * за «включи музыку» (26.12). Известные короткие команды до ИИ не доходят, а короткий ответ
     * на вопрос самого OMNIX («Включить?» — «да») обрывком не считается.
     */
    private fun isScrap(request: ExecutionRequest): Boolean {
        if (request.source != RequestSource.VOICE || request.text.any(Char::isDigit)) return false
        if (request.text.count(Char::isLetter) > SCRAP_LETTERS) return false
        val asked = request.history.lastOrNull { it.role == MessageRole.ASSISTANT }?.text ?: return true
        return '?' !in asked || asked == texts.local(ApiErrorTexts.Local.HEARD_ONLY_A_SCRAP)
    }

    private suspend fun runCloud(
        request: ExecutionRequest,
        routing: CommandRoutingResult,
        trace: RouterTrace,
        localFallbackReason: String? = null
    ): ExecutionResult {
        // Privacy gate: приватный/чувствительный запрос НИКОГДА не уходит
        // в облако без явного разрешения (пункт 7 ТЗ).
        if (!request.isCloudAllowed) {
            Log.i(
                TAG,
                "route=BLOCKED reason=${DecisionReason.CLOUD_BLOCKED_BY_PRIVACY} " +
                    "privacy=${request.effectivePrivacyLevel}"
            )
            return privacyBlocked(DecisionReason.CLOUD_BLOCKED_BY_PRIVACY)
        }

        if (!cloudAi.isAvailableFor(request.source)) {
            // Сеть есть, но нет подключённой пары OMNIX — своё сообщение.
            val blocked = cloudAi.unavailableMessage(request.source)
            if (blocked == null) {
                memoryAnswer(request)?.let { return it }
                phoneAnswer(request)?.let {
                    Log.i(TAG, "route=LOCAL_AI reason=OFFLINE")
                    return phoneAnswerResult(request, it)
                }
            }
            Log.i(TAG, "route=BLOCKED reason=${if (blocked == null) "OFFLINE" else "NO_OMNIX_PAIR"}")
            return ExecutionResult.Error(
                message = blocked ?: cloudNeededMessage(request) ?: offlineMessage,
                reason = DecisionReason.CLOUD_FAILED
            )
        }

        val reason = if (request.requiresWeb) {
            DecisionReason.LOCAL_AI_NO_WEB_CAPABILITY
        } else {
            DecisionReason.LOCAL_AI_UNCERTAIN
        }
        logRoute(ExecutionType.CLOUD_AI, reason, routing.confidence, request.requestId)

        // Метрики: cloud_requests — реально отправленные запросы (attempt);
        // эскалация — только когда локальная полоса БЫЛА опрошена и не взяла
        // (skip по requiresWeb эскалацией не считается).
        metrics.noteCloudExecution(escalated = trace.localTried)
        val cloudStartedAt = latency.nowMs()
        val cloudOutcome = when (val answer = cloudOrLocalOnSilence(request)) {
            is SilenceOutcome.Cloud -> answer.result
            is SilenceOutcome.Local -> {
                latency.record(
                    VoiceLatencyMetrics.VoiceStage.AI,
                    latency.nowMs() - cloudStartedAt,
                    VoiceLatencyMetrics.VoiceLane.LOCAL
                )
                return phoneAnswerResult(request, answer.text)
            }
            is SilenceOutcome.Ready -> return answer.result
        }
        latency.record(
            VoiceLatencyMetrics.VoiceStage.AI,
            latency.nowMs() - cloudStartedAt,
            VoiceLatencyMetrics.VoiceLane.CLOUD
        )
        return when (val cloudResult = cloudOutcome) {
            is Resource.Success -> {
                val rawOutput = cloudResult.data.trim()

                // Ответ модели может содержать tool_calls — тогда исполняет агент
                // (существующее поведение AgentPipeline).
                val llmPlan = agentExecutor.planFromModel(request, rawOutput)
                // Без подключённой пары OMNIX облако — только чат: инструменты,
                // предложенные моделью, не исполняются.
                val toolsBlocked = llmPlan?.let { cloudAi.toolsBlockedMessage() }
                if (toolsBlocked != null) {
                    Log.i(TAG, "route=BLOCKED reason=NO_OMNIX_PAIR_FOR_TOOLS")
                    return ExecutionResult.Error(message = toolsBlocked, reason = DecisionReason.CLOUD_FAILED)
                }
                // Такого инструмента больше нет, но модель может вспомнить его из истории чата.
                if (llmPlan != null && llmPlan.steps.any { it.toolCall.toolId == FORGET_TOOL }) {
                    Log.i(TAG, "route=BLOCKED reason=MEMORY_IS_NOT_DELETED")
                    return messengerText(request, MEMORY_IS_NOT_DELETED)
                }
                llmPlan?.let { plan -> messengerCheck.refusal(request.text, plan.steps.map { it.toolCall.toolId }) }?.let { why ->
                    Log.i(TAG, "route=BLOCKED reason=MESSENGER_CANNOT_WRITE")
                    return messengerText(request, why)
                }
                if (llmPlan != null && isScrap(request)) {
                    Log.i(TAG, "route=BLOCKED reason=ONLY_A_SCRAP_WAS_HEARD")
                    return ExecutionResult.ClarificationRequired(texts.local(ApiErrorTexts.Local.HEARD_ONLY_A_SCRAP))
                }
                // «Сделай ярче экран на компьютере»: ИИ знает только инструменты телефона (23.12).
                if (llmPlan != null && PcCommand.isAboutPc(request.text) &&
                    llmPlan.steps.any { step -> PHONE_TOOLS.any { step.toolCall.toolId.startsWith(it) } }
                ) {
                    Log.i(TAG, "route=BLOCKED reason=PHONE_TOOL_FOR_COMPUTER")
                    return messengerText(request, PcAssistant.CANNOT_YET)
                }
                if (llmPlan != null) {
                    // AGENT-CORE принцип: «не использовать агента там, где
                    // достаточно Tool». Ровно ОДИН tool_call из ответа модели —
                    // это команда инструмента, а не многошаговая задача: идёт
                    // прямым путём (privacy gate + policy + честный итог), без
                    // запуска cognitive loop.
                    if (llmPlan.steps.size == 1) {
                        logRoute(
                            ExecutionType.DEVICE_TOOL,
                            DecisionReason.CLOUD_PLAN_SINGLE_TOOL,
                            routing.confidence,
                            request.requestId
                        )
                        metrics.noteToolExecution()
                        val singleStartedAt = latency.nowMs()
                        // Быстрый разбор эту фразу не понял, а ИИ понял как команду телефона —
                        // в журнал промахов, чтобы научить быстрый разбор всей группе таких фраз.
                        llmPlan.steps.first().toolCall.let { missLog.record(request.text, it.toolId, it.arguments.toString()) }
                        val singleResult = executeSingleToolCall(
                            request,
                            llmPlan.steps.first().toolCall,
                            routing.confidence
                        )
                        latency.record(
                            VoiceLatencyMetrics.VoiceStage.TOOL,
                            latency.nowMs() - singleStartedAt,
                            VoiceLatencyMetrics.VoiceLane.LOCAL
                        )
                        return singleResult
                    }

                    // AGENT-CORE: LLM предлагает — policy решает. Раньше гейт
                    // внешнего раскрытия был только у детерминированного плана;
                    // tool_calls из ответа модели исполнялись БЕЗ него. Теперь
                    // тот же fail-closed чек: план с внешними инструментами при
                    // не-NORMAL приватности блокируется целиком.
                    val planDisclosesExternally = llmPlan.steps.any { step ->
                        when (toolExecutor.mayDiscloseExternally(step.toolCall.toolId)) {
                            true -> true
                            false -> false
                            null -> true // unknown tool — fail-closed
                        }
                    }
                    if (request.effectivePrivacyLevel != PrivacyLevel.NORMAL && planDisclosesExternally) {
                        return privacyBlocked(DecisionReason.EXTERNAL_TOOL_BLOCKED_BY_PRIVACY)
                    }

                    logRoute(ExecutionType.AGENT, DecisionReason.CLOUD_PLAN_DETECTED, routing.confidence, request.requestId)
                    metrics.noteAgentExecution()
                    return agentExecutor.run(llmPlan)
                }

                ExecutionResult.Success(
                    text = rawOutput,
                    executionType = ExecutionType.CLOUD_AI,
                    metadata = buildMap {
                        put("reason", reason.name)
                        put("request_id", request.requestId)
                        // Причина офлайн-fallback доезжает до UI
                        // (→ DirectAnswer.localFallbackReason → сообщение в чате).
                        localFallbackReason?.let { put("local_fallback_reason", it) }
                    }
                )
            }

            is Resource.Error -> {
                Log.w(TAG, "route=CLOUD_AI outcome=FAILED reason=${DecisionReason.CLOUD_FAILED}")
                val needed = if (NetworkErrorMessages.isUnreachable(cloudResult.exception)) cloudNeededMessage(request) else null
                ExecutionResult.Error(
                    message = needed ?: cloudResult.message
                        ?: "Не удалось связаться с сервером AI. Проверьте ключ в настройках.",
                    reason = DecisionReason.CLOUD_FAILED
                )
            }

            Resource.Loading -> ExecutionResult.Error(
                message = genericErrorMessage,
                reason = DecisionReason.CLOUD_FAILED
            )

            // C-02: executor отказался отправлять приватный запрос без
            // согласия. Decision engine сам не показывает consent-карточку —
            // это ответственность уровня use case / UI; здесь честно
            // останавливаемся как privacy-blocked.
            is Resource.NeedsConsent -> privacyBlocked(DecisionReason.CLOUD_BLOCKED_BY_PRIVACY)
        }
    }

    private sealed interface SilenceOutcome {
        data class Cloud(val result: Resource<String>) : SilenceOutcome
        data class Local(val text: String) : SilenceOutcome
        /** Обошлись без облака: ответила память или выполнена команда с исправленной опечаткой. */
        data class Ready(val result: ExecutionResult) : SilenceOutcome
    }

    /**
     * Опечатка в команде, облака нет: модель на телефоне исправляет фразу, быстрые правила
     * разбирают исправленную. Принимается только исправление, а не пересказ: фраза должна
     * остаться почти той же (не больше четверти букв).
     */
    private suspend fun repairedCommand(command: ExecutionRequest, decidedAt: Long): ExecutionResult? {
        val original = command.text
        if (original.isBlank() || original.split(' ').size > MAX_TYPO_FIX_WORDS) return null
        val fixed = localAi.repairSpelling(original)?.let { CommandText.normalize(it) }
            ?.takeIf { it.isNotBlank() && !it.equals(original, ignoreCase = true) }
            ?: return null
        val limit = (original.length * MAX_REPAIR_SHARE).toInt().coerceAtLeast(MIN_REPAIR_EDITS)
        if (CommandFuzzy.distance(original.lowercase(), fixed.lowercase(), limit) > limit) {
            Log.i(TAG, "spelling repair rejected: rewritten, not corrected")
            return null
        }
        val routing = FastRouteConfidence.from(fastCommandRouter.route(fixed))
        val result = tryFastLane(command.copy(text = fixed, commandCheck = false), routing, decidedAt) ?: return null
        Log.i(TAG, "route=FAST reason=LOCAL_SPELLING_REPAIR")
        missLog.record(original, KIND_LOCAL_REPAIR, fixed)
        return result
    }

    /**
     * Облако молчит дольше [ExecutionDecisionConfig.cloudSilenceFallbackMs] —
     * спрашиваем модель на телефоне. Ответила — облачный запрос отменяем; не
     * смогла (модели нет, не уверена) — ждём облако дальше, как раньше.
     * Веб-запросы (погода, новости) не подменяем: локальная модель их выдумает.
     * Только в «Авто» (17.12, владелец): выбран Flash или Pro — отвечает только облако.
     */
    private suspend fun cloudOrLocalOnSilence(request: ExecutionRequest): SilenceOutcome = coroutineScope {
        val silenceMs = config.cloudSilenceFallbackMs
        if (silenceMs <= 0 || request.requiresWeb || modelChoice.current().cloudOnly) {
            return@coroutineScope localIfUnreachable(request, askCloud(request))
        }
        val cloud = async { askCloud(request) }
        val early = withTimeoutOrNull(silenceMs) { cloud.await() }
        if (early != null) return@coroutineScope localIfUnreachable(request, early)
        Log.w(TAG, "route=CLOUD_AI silent > ${silenceMs}ms — пробую память и модель на телефоне")
        val ready = memoryAnswer(request)
            ?: repairedCommand(request.copy(text = CommandText.normalize(request.text)), latency.nowMs())
        if (ready != null) {
            cloud.cancel()
            return@coroutineScope SilenceOutcome.Ready(ready)
        }
        val local = phoneAnswer(request)
        if (local != null) {
            cloud.cancel()
            Log.i(TAG, "route=LOCAL_AI reason=CLOUD_SILENT")
            SilenceOutcome.Local(local)
        } else {
            SilenceOutcome.Cloud(cloud.await())
        }
    }

    /**
     * Запрос в облако с одним повтором, если соединение оборвалось сразу: VPN переключил
     * сервер, телефон сменил сеть. Ответ, который уже звучит, не повторяется.
     */
    private suspend fun askCloud(request: ExecutionRequest): Resource<String> {
        readyAnswer(request)?.let { return it }
        val startedAt = latency.nowMs()
        val first = cloudAi.complete(request)
        val dropped = first is Resource.Error && NetworkErrorMessages.isDropped(first.exception)
        if (!dropped || request.source == RequestSource.VOICE || latency.nowMs() - startedAt > DROPPED_RETRY_WINDOW_MS) return first
        Log.w(TAG, "route=CLOUD_AI connection dropped, one retry")
        delay(DROPPED_RETRY_DELAY_MS)
        return cloudAi.complete(request)
    }

    /**
     * Сервер OMNIX недоступен: сеть у телефона есть, а соединения нет
     * (адрес заблокирован, сервер перезапускается). Вместо «ошибки сети»
     * отвечает модель на телефоне (скриншот владельца 15.12: «Как называется
     * фильм про Стива Джобса?» → «нет соединения с сервером»).
     */
    private suspend fun localIfUnreachable(request: ExecutionRequest, result: Resource<String>): SilenceOutcome {
        if (result !is Resource.Error || !NetworkErrorMessages.isUnreachable(result.exception)) return SilenceOutcome.Cloud(result)
        Log.w(TAG, "route=CLOUD_AI unreachable (${result.exception.javaClass.simpleName}) — пробую модель на телефоне")
        val ready = memoryAnswer(request)
            ?: repairedCommand(request.copy(text = CommandText.normalize(request.text)), latency.nowMs())
        if (ready != null) return SilenceOutcome.Ready(ready)
        // Flash и Pro — только облако: без связи честная ошибка, а не ответ модели на телефоне.
        if (modelChoice.current().cloudOnly) return SilenceOutcome.Cloud(result)
        val local = phoneAnswer(request) ?: return SilenceOutcome.Cloud(result)
        Log.i(TAG, "route=LOCAL_AI reason=CLOUD_UNREACHABLE")
        return SilenceOutcome.Local(local)
    }

    /**
     * Своё записанное человек получает и без облака, при любой выбранной модели: это не догадка
     * модели на телефоне, а его же слова (аудит 24.12: VPN завис, «где живёт мой брат» → ошибка через 34 с).
     */
    private suspend fun memoryAnswer(request: ExecutionRequest): ExecutionResult.Success? {
        if (cloudOnlyTask(request) != null) return null
        val text = try {
            phoneMemory.answer(request.text, FollowUp.searchText(request.text, request.history))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "phone memory failed: ${e.javaClass.simpleName}")
            null
        } ?: return null
        Log.i(TAG, "route=LOCAL_AI reason=PHONE_MEMORY")
        metrics.noteLocalHandled()
        return ExecutionResult.Success(
            text = text,
            executionType = ExecutionType.LOCAL_AI,
            metadata = mapOf("reason" to DecisionReason.LOCAL_AI_HANDLED.name, "request_id" to request.requestId)
        )
    }

    /**
     * Принудительный ответ модели на телефоне, когда облако ответить не может;
     * null — модель не взялась. Вопрос «из интернета» (requiresWeb) модель
     * сама не берёт — здесь лучше ответ по её знаниям, чем ошибка.
     */
    private suspend fun phoneAnswer(request: ExecutionRequest): String? {
        // Файл или просьба что-то сделать: модель на телефоне не справится, ждём облако.
        if (cloudOnlyTask(request) != null) return null
        val forced = request.copy(
            localOnly = true,
            preferCloud = false,
            requiresWeb = false,
            // Отказ «без интернета гадать не буду» звучал сразу, и пришедший следом ответ облака молчал (26.12).
            onSentence = request.onSentence?.takeUnless { LocalReplyGuard.isFactQuestion(request.text) }
        )
        val local = try {
            localAi.tryHandle(forced)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "phone model failed: ${e.javaClass.simpleName}")
            null
        }
        // «Без интернета гадать не буду» — не ответ: медленное облако ответит точно.
        val refusal = texts.local(ApiErrorTexts.Local.LOCAL_FACTS_NEED_CLOUD)
        return (local as? LocalAiOutcome.Handled)?.text?.takeIf { it.isNotBlank() && it != refusal }
    }

    /** Что умеет только облако: разобрать файл, выполнить непонятую телефоном просьбу. */
    private fun cloudOnlyTask(request: ExecutionRequest): ApiErrorTexts.Local? = when {
        ChatAttachmentCodec.hasFile(request.text) || ChatImageCodec.hasImage(request.text) -> ApiErrorTexts.Local.CLOUD_NEEDED_FILE
        LocalReplyGuard.isActionRequest(request.text) -> ApiErrorTexts.Local.CLOUD_NEEDED_ACTION
        else -> null
    }

    /**
     * Связи с облаком нет, а без него никак: что именно не вышло и что сделать. null — обычный
     * текст ошибки сети.
     */
    private fun cloudNeededMessage(request: ExecutionRequest): String? {
        val task = cloudOnlyTask(request)
            ?: ApiErrorTexts.Local.CLOUD_NEEDED_FACTS.takeIf { LocalReplyGuard.isFactQuestion(request.text) }
        return task?.let { texts.local(it) }
    }

    private fun phoneAnswerResult(request: ExecutionRequest, text: String): ExecutionResult.Success {
        metrics.noteLocalHandled()
        return ExecutionResult.Success(
            text = "${texts.local(ApiErrorTexts.Local.CLOUD_SILENT_LOCAL_ANSWER)} $text",
            executionType = ExecutionType.LOCAL_AI,
            metadata = mapOf(
                "reason" to DecisionReason.LOCAL_AI_HANDLED.name,
                "request_id" to request.requestId,
                "cloud_silent" to "true"
            )
        )
    }

    /** Номер созданного напоминания: по нему чат рисует карточку вместо обычного ответа. */
    private fun reminderIdMetadata(
        call: com.omnix.assistant.agent.model.ToolCall,
        result: com.omnix.assistant.agent.model.ToolExecutionResult
    ): Map<String, String> {
        if (call.toolId != com.omnix.assistant.agent.tools.productivity.ReminderTool.TOOL_ID) return emptyMap()
        val id = (result.data?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content
        return if (id == null) emptyMap() else mapOf(REMINDER_ID_KEY to id)
    }

    private fun privacyBlocked(reason: DecisionReason): ExecutionResult.Error =
        ExecutionResult.Error(message = privacyBlockedMessage, reason = reason)

    // =====================================================================
    // Structured logging (prompt plaintext не логируется ни для одной категории)
    // =====================================================================
    private fun logRequest(request: ExecutionRequest) {
        Log.d(
            TAG,
            "request received | requestId=${request.requestId.ifBlank { "-" }} | source=${request.source} | " +
                "privacy=${request.effectivePrivacyLevel} | " +
                "requiresWeb=${request.requiresWeb} | requiresDeviceControl=${request.requiresDeviceControl} | " +
                "text=${request.loggableText}"
        )
    }

    private fun logRoute(
        type: ExecutionType,
        reason: DecisionReason,
        confidence: Float,
        requestId: String = ""
    ) {
        Log.d(TAG, "route=$type | reason=$reason | confidence=$confidence | requestId=${requestId.ifBlank { "-" }}")
    }
}
