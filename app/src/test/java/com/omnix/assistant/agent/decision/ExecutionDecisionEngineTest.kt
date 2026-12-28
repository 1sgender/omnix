package com.omnix.assistant.agent.decision

import com.omnix.assistant.data.remote.ApiErrorTexts
import com.omnix.assistant.agent.journal.JournalStorage
import com.omnix.assistant.agent.journal.JournalStore
import com.omnix.assistant.agent.tools.communication.MessengerWriteCheck
import com.omnix.assistant.agent.tools.productivity.JournalTool
import com.omnix.assistant.agent.tools.productivity.ReminderTool
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import com.omnix.assistant.agent.messages.ParsedMessage
import com.omnix.assistant.agent.messages.ReplyChannel
import com.omnix.assistant.agent.messages.ReplyTarget
import com.omnix.assistant.agent.messages.autochat.AutoChatCommand
import com.omnix.assistant.agent.messages.autochat.AutoChatSession
import com.omnix.assistant.agent.messages.autochat.AutoChatState
import com.omnix.assistant.agent.pc.PcCommand
import com.omnix.assistant.agent.pc.PcCommands
import com.omnix.assistant.agent.pc.PcPowerTool
import kotlinx.serialization.json.jsonPrimitive
import com.omnix.assistant.agent.capability.FakeCapabilityRegistry
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.discovery.ToolDiscoveryEngine
import com.omnix.assistant.agent.contacts.NewContactDialog
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.agent.tools.communication.ContactsTool
import com.omnix.assistant.agent.fast.FastCommandRouter
import com.omnix.assistant.agent.memory.WorkingMemory
import com.omnix.assistant.agent.memory.context.ReferenceResolver
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import com.omnix.assistant.agent.metrics.ExecutionRouterMetrics
import com.omnix.assistant.agent.metrics.VoiceLatencyMetrics
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.planner.ExecutionPlan
import com.omnix.assistant.agent.planner.PlanStep
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.registry.ToolRegistry
import com.omnix.assistant.agent.safety.ToolPermissionManager
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Этап 1 — Execution Decision Engine v0.2.
 *
 * Проверяется ТОЛЬКО слой принятия решения: настоящий FastCommandRouter
 * и настоящий ToolExecutor (существующие компоненты), а Local/Cloud/Agent —
 * управляемые тестовые дублёры портов.
 */
class ExecutionDecisionEngineTest {

    // ------------------------------------------------------------------ fakes

    private class ScriptedTool(
        override val toolId: String,
        private val result: ToolExecutionResult? = null,
        private val throwOnExecute: Boolean = false,
        override val isOffline: Boolean = true
    ) : OmniTool {
        var calls = 0
            private set

        override val description: String = "Scripted $toolId"
        override val category: ToolCategory = ToolCategory.DEVICE
        override val riskLevel: ToolRisk = ToolRisk.SAFE
        override val parametersSchema: JsonObject = buildJsonObject { }

        override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
            calls++
            if (throwOnExecute) throw IllegalStateException("boom: hardware failure")
            return result ?: ToolExecutionResult.success("Готово")
        }
    }

    private class FakeLocalAi(
        private val outcome: LocalAiOutcome,
        override val hasWebCapability: Boolean = false
    ) : LocalAiExecutor {
        var calls = 0
            private set

        override suspend fun tryHandle(request: ExecutionRequest): LocalAiOutcome {
            calls++
            return outcome
        }
    }

    private class FakeCloudAi(
        private val response: Resource<String> = Resource.Success("Облачный ответ"),
        private val available: Boolean = true
    ) : CloudAiExecutor {
        var calls = 0
            private set

        override fun isAvailable(): Boolean = available

        override suspend fun complete(request: ExecutionRequest): Resource<String> {
            calls++
            return response
        }
    }

    private class FakeAgent(
        private val plan: ExecutionPlan? = null,
        private val planForLlmOutput: ExecutionPlan? = null,
        private val result: ExecutionResult = ExecutionResult.Success(
            text = "План выполнен.",
            executionType = ExecutionType.AGENT
        )
    ) : AgentExecutor {
        var planCalls = 0
            private set
        var runCalls = 0
            private set

        override fun planFor(request: ExecutionRequest, llmRawOutput: String?): ExecutionPlan? {
            planCalls++
            return if (llmRawOutput == null) plan else planForLlmOutput
        }

        override suspend fun run(plan: ExecutionPlan): ExecutionResult {
            runCalls++
            return result
        }
    }

    /** Облако, которое проверяет команды: [verdict] — его ответ на предложенное действие. */
    private class CheckingCloud(
        private val verdict: Resource<String>,
        private val answer: String = "Облачный ответ",
        private val delayMs: Long = 0,
        private val available: Boolean = true
    ) : CloudAiExecutor {
        val guesses = mutableListOf<CommandGuess>()
        var answers = 0
            private set

        override fun isAvailable(): Boolean = available

        override suspend fun complete(request: ExecutionRequest): Resource<String> {
            answers++
            return Resource.Success(answer)
        }

        override suspend fun checkCommand(request: ExecutionRequest, guess: CommandGuess): Resource<String> {
            guesses += guess
            delay(delayMs)
            return verdict
        }
    }

    private val yes = Resource.Success("{\"ok\":true}")
    private val no = Resource.Success("{\"ok\":false}")

    // ------------------------------------------------------------------ setup

    private fun buildEngine(
        tools: Set<OmniTool> = emptySet(),
        localAi: LocalAiExecutor = FakeLocalAi(LocalAiOutcome.Uncertain),
        cloudAi: CloudAiExecutor = FakeCloudAi(),
        agent: AgentExecutor = FakeAgent(),
        metrics: ExecutionRouterMetrics = ExecutionRouterMetrics(),
        latency: VoiceLatencyMetrics = VoiceLatencyMetrics(),
        choice: AiModelChoice = AiModelChoice.AUTO,
        messageStore: IncomingMessageStore = IncomingMessageStore(),
        journal: JournalStore = JournalStore(JournalStorage.InMemory()),
        config: ExecutionDecisionConfig = ExecutionDecisionConfig(),
        autoChat: AutoChatState = AutoChatState(),
        pc: PcCommands = PcCommands.NONE,
        phoneMemory: PhoneMemory = PhoneMemory.NONE,
        messengerCheck: MessengerWriteCheck = MessengerWriteCheck.NONE,
        newContact: NewContactDialog = NewContactDialog()
    ): ExecutionDecisionEngine {
        val registry = ToolRegistry(tools, ToolDiscoveryEngine(SemanticTextMatcher()))
        val toolExecutor = ToolExecutor(registry, ToolPermissionManager(FakeCapabilityRegistry.create()))
        val workingMemory = WorkingMemory(ReferenceResolver())

        return ExecutionDecisionEngine(
            fastCommandRouter = FastCommandRouter(),
            toolExecutor = toolExecutor,
            agentExecutor = agent,
            localAi = localAi,
            cloudAi = cloudAi,
            workingMemory = workingMemory,
            config = config,
            metrics = metrics,
            latency = latency,
            modelChoice = AiModelChoiceSource.fixed(choice),
            messageStore = messageStore,
            journal = journal,
            autoChat = autoChat,
            pc = pc,
            phoneMemory = phoneMemory,
            messengerCheck = messengerCheck,
            newContact = newContact
        )
    }

    private fun request(
        text: String,
        source: RequestSource = RequestSource.VOICE,
        requiresWeb: Boolean = false,
        privacy: PrivacyLevel = PrivacyLevel.NORMAL,
        cloudAllowed: Boolean = false
    ) = ExecutionRequest(
        text = text,
        source = source,
        requiresWeb = requiresWeb,
        privacyLevel = privacy,
        cloudExplicitlyAllowed = cloudAllowed
    )

    private fun simplePlan() = ExecutionPlan(
        goal = "multi-step",
        steps = listOf(PlanStep(toolCall = ToolCall("device.volume", buildJsonObject { })))
    )

    /** Настоящий многошаговый план (для AGENT-полосы). */
    private fun multiStepPlan() = ExecutionPlan(
        goal = "multi-step",
        steps = listOf(
            PlanStep(toolCall = ToolCall("device.volume", buildJsonObject { })),
            PlanStep(toolCall = ToolCall("system.battery", buildJsonObject { }))
        )
    )

    // ------------------------------------------------------------------ tests

    @Test
    fun `underspecified commands request clarification before any executor`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Handled("must not run"))
        val cloud = FakeCloudAi()
        val agent = FakeAgent(plan = simplePlan())
        val engine = buildEngine(localAi = local, cloudAi = cloud, agent = agent)

        for (query in listOf("Открой", "Найди это", "Что лучше?", "Проверь", "Переведи", "Сделай это")) {
            val result = engine.execute(request(query))
            assertTrue("query=$query result=$result", result is ExecutionResult.ClarificationRequired)
            assertTrue((result as ExecutionResult.ClarificationRequired).promptMessage.endsWith("?"))
        }
        assertEquals(0, local.calls)
        assertEquals(0, cloud.calls)
        assertEquals(0, agent.planCalls)
    }

    @Test
    fun `blank request is rejected before any executor is called`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Handled("must not run"))
        val cloud = FakeCloudAi()
        val agent = FakeAgent(plan = simplePlan())
        val engine = buildEngine(localAi = local, cloudAi = cloud, agent = agent)

        val result = engine.execute(request("   "))

        assertTrue(result is ExecutionResult.Error)
        assertEquals(DecisionReason.INVALID_REQUEST, (result as ExecutionResult.Error).reason)
        assertEquals(0, local.calls)
        assertEquals(0, cloud.calls)
        assertEquals(0, agent.planCalls)
    }

    /** Test 1: device-команда + уверенный роутер → DEVICE_TOOL через ToolExecutor. */
    @Test
    fun `confident router routes to device tool`() = runBlocking {
        val tool = ScriptedTool("device.flashlight", ToolExecutionResult.success("Фонарик включен"))
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi()
        val engine = buildEngine(tools = setOf(tool), localAi = local, cloudAi = cloud)

        val result = engine.execute(request("включи фонарик"))

        assertTrue("Ожидался Success, получено: $result", result is ExecutionResult.Success)
        assertEquals(ExecutionType.DEVICE_TOOL, (result as ExecutionResult.Success).executionType)
        assertTrue(result.text.contains("Фонарик включен"))
        assertEquals(1, tool.calls)
        assertEquals("Local AI не должен вызываться", 0, local.calls)
        assertEquals("Cloud AI не должен вызываться", 0, cloud.calls)
    }

    // ---- команды под присмотром ИИ (24.12)

    @Test
    fun `a command runs after the ai confirms it`() = runBlocking {
        val tool = ScriptedTool("device.flashlight", ToolExecutionResult.success("Фонарик включен"))
        val cloud = CheckingCloud(yes)

        val result = buildEngine(tools = setOf(tool), cloudAi = cloud).execute(request("включи фонарик"))

        assertTrue((result as ExecutionResult.Success).text.contains("Фонарик включен"))
        assertEquals(1, tool.calls)
        assertEquals("device.flashlight", cloud.guesses.single().call?.toolId)
        assertEquals(0, cloud.answers)
    }

    @Test
    fun `the check made while the person was finishing is not repeated`() = runBlocking {
        val tool = ScriptedTool("device.flashlight")
        val cloud = CheckingCloud(yes, delayMs = 100)
        val engine = buildEngine(tools = setOf(tool), cloudAi = cloud)

        val early = launch { engine.checkEarly(request("Включи фонарик")) }
        delay(20)
        engine.execute(request("включи фонарик."))
        early.join()

        assertEquals(1, tool.calls)
        assertEquals("один вопрос на команду", 1, cloud.guesses.size)

        engine.execute(request("включи фонарик"))
        assertEquals("новая команда проверяется заново", 2, cloud.guesses.size)
    }

    @Test
    fun `an early check never answers for another command`() = runBlocking {
        val light = ScriptedTool("device.flashlight")
        val cloud = CheckingCloud(yes)
        val engine = buildEngine(tools = setOf(light), cloudAi = cloud)

        engine.checkEarly(request("включи фонарик"))
        engine.execute(request("выключи фонарик"))
        assertEquals(2, cloud.guesses.size)

        val refused = CheckingCloud(no)
        val other = buildEngine(tools = setOf(light), cloudAi = refused)
        other.checkEarly(request("включи фонарик"))
        other.execute(request("включи фонарик"))
        assertEquals("отказ, полученный заранее, действует", 1, light.calls)
        assertEquals(1, refused.guesses.size)
    }

    @Test
    fun `ordinary talk is not sent for an early check`() = runBlocking {
        val cloud = CheckingCloud(yes)
        buildEngine(cloudAi = cloud).checkEarly(request("какая столица Франции"))
        assertEquals(0, cloud.guesses.size)
    }

    // ------------------------------------------------ ответ, готовый к концу паузы (26.12)

    /** Отвечает по очереди из [replies], последним — сколько угодно раз. */
    private class PausingCloud(private vararg val replies: Resource<String>, private val delayMs: Long = 0) : CloudAiExecutor {
        val asked = mutableListOf<ExecutionRequest>()
        val credited = mutableListOf<Pair<String, String>>()
        var warmUps = 0
            private set

        override fun isAvailable(): Boolean = true
        override fun onPreparedAnswerUsed(preparedId: String, askedId: String) {
            credited += preparedId to askedId
        }
        override fun warmUp() {
            warmUps++
        }

        override suspend fun complete(request: ExecutionRequest): Resource<String> {
            val reply = replies[asked.size.coerceAtMost(replies.lastIndex)]
            asked += request
            delay(delayMs)
            return reply
        }
    }

    private val paris = Resource.Success("Париж")
    private val capital = request("какая столица Франции")

    @Test
    fun `the answer prepared during the pause is used once`() = runBlocking {
        val cloud = PausingCloud(paris, delayMs = 100)
        val engine = buildEngine(cloudAi = cloud)

        val early = launch { engine.prepareAnswer(capital) }
        delay(20)
        val result = engine.execute(request("Какая столица Франции?"))
        early.join()

        assertEquals("Париж", (result as ExecutionResult.Success).text)
        assertEquals(1, cloud.asked.size)
        assertEquals("кто ответил, видно под вопросом", capital.requestId, cloud.credited.single().first)
        engine.execute(capital)
        assertEquals("тот же вопрос позже — новый ответ", 2, cloud.asked.size)
    }

    @Test
    fun `a prepared answer never serves another question`() = runBlocking {
        val said = listOf(Message(role = MessageRole.USER, text = "мы про Европу"))
        for (other in listOf(
            request("какая столица Франции была раньше"),
            capital.copy(history = said),
            capital.copy(memoryContext = "Живёт в Мары"),
            request("какая столица Франции", requiresWeb = true),
            request("какая столица Франции", source = RequestSource.CHAT)
        )) {
            val cloud = PausingCloud(paris)
            val engine = buildEngine(cloudAi = cloud)
            engine.prepareAnswer(capital)
            engine.execute(other)
            assertEquals(other.toString(), 2, cloud.asked.size)
            assertTrue(cloud.credited.isEmpty())
        }
    }

    @Test
    fun `an old prepared answer is not used`() = runBlocking {
        val cloud = PausingCloud(paris)
        val clock = io.mockk.spyk(VoiceLatencyMetrics())
        io.mockk.every { clock.nowMs() } returns 1_000L
        val engine = buildEngine(cloudAi = cloud, latency = clock)
        engine.prepareAnswer(capital)
        io.mockk.every { clock.nowMs() } returns 20_000L
        engine.execute(capital)
        assertEquals(2, cloud.asked.size)
    }

    @Test
    fun `a failed or abandoned early answer is asked for again`() = runBlocking {
        val failing = PausingCloud(Resource.Error(IllegalStateException("busy"), "busy"), paris)
        val engine = buildEngine(cloudAi = failing)
        engine.prepareAnswer(capital)
        assertEquals("Париж", (engine.execute(capital) as ExecutionResult.Success).text)
        assertEquals(2, failing.asked.size)

        val slow = PausingCloud(paris, delayMs = 100)
        val other = buildEngine(cloudAi = slow)
        val early = launch { other.prepareAnswer(capital) }
        delay(20)
        early.cancel()
        early.join()
        assertEquals("Париж", (other.execute(capital) as ExecutionResult.Success).text)
        assertEquals(2, slow.asked.size)
    }

    @Test
    fun `only talk that the cloud would answer anyway leaves early`() = runBlocking {
        fun quiet(vararg requests: ExecutionRequest, build: (CloudAiExecutor) -> ExecutionDecisionEngine) = runBlocking {
            val cloud = PausingCloud(paris)
            val engine = build(cloud)
            requests.forEach { engine.prepareAnswer(it) }
            assertEquals(requests.joinToString { it.text }, emptyList<String>(), cloud.asked.map { it.text })
        }
        quiet(
            request("включи фонарик"), request("что мне написали"), request("громче"),
            request("какая столица Франции", privacy = PrivacyLevel.PRIVATE), request("")
        ) { buildEngine(cloudAi = it) }
        quiet(capital) { buildEngine(cloudAi = it, choice = AiModelChoice.ON_DEVICE) }
        quiet(capital) { buildEngine(cloudAi = it, config = ExecutionDecisionConfig(autoPrefersCloud = false)) }
        quiet(capital) { buildEngine(cloudAi = it, agent = FakeAgent(plan = multiStepPlan())) }
        quiet(capital) {
            buildEngine(cloudAi = it, autoChat = AutoChatState().apply { askWhere(com.omnix.assistant.agent.messages.autochat.AutoChatRequest("Давут", null, "")) })
        }
    }

    @Test
    fun `what will answer gets ready while the person talks`() = runBlocking {
        var loaded = 0
        val phone = object : LocalAiExecutor {
            override val hasWebCapability = false
            override suspend fun tryHandle(request: ExecutionRequest) = LocalAiOutcome.Uncertain
            override suspend fun getReady() {
                loaded++
            }
        }
        val cloud = PausingCloud(paris)
        buildEngine(localAi = phone, cloudAi = cloud).getReady(RequestSource.VOICE)
        assertEquals(1 to 0, cloud.warmUps to loaded)
        buildEngine(localAi = phone, cloudAi = cloud, choice = AiModelChoice.ON_DEVICE).getReady(RequestSource.VOICE)
        assertEquals(1 to 1, cloud.warmUps to loaded)
        buildEngine(localAi = phone, cloudAi = FakeCloudAi(available = false)).getReady(RequestSource.VOICE)
        assertEquals("без сети ответит телефон", 2, loaded)
        assertTrue("слов человека не отправляли", cloud.asked.isEmpty())
    }

    /** Модель читала вопрос дважды: сначала искала опечатки, потом отвечала. */
    @Test
    fun `a question on the phone is not proofread first`() = runBlocking {
        val proofread = mutableListOf<String>()
        val phone = object : LocalAiExecutor {
            override val hasWebCapability = false
            override suspend fun tryHandle(request: ExecutionRequest) = LocalAiOutcome.Uncertain
            override suspend fun repairSpelling(text: String): String? {
                proofread += text
                return null
            }
        }
        val engine = buildEngine(localAi = phone, choice = AiModelChoice.ON_DEVICE)
        engine.execute(request("почему кошки мурлычут"))
        assertEquals(emptyList<String>(), proofread)
        engine.execute(request("аткрой гэллею"))
        assertEquals(1, proofread.size)
    }

    @Test
    fun `a phrase the ai rejects is answered instead of executed`() = runBlocking {
        val tool = ScriptedTool("device.flashlight")
        val cloud = CheckingCloud(no, answer = "Проверьте кнопку на экране блокировки.")

        val result = buildEngine(tools = setOf(tool), cloudAi = cloud).execute(request("включи фонарик"))

        assertEquals("Проверьте кнопку на экране блокировки.", (result as ExecutionResult.Success).text)
        assertEquals(0, tool.calls)
        assertEquals(1, cloud.answers)
    }

    @Test
    fun `a rejected scenario is not started from the answer either`() = runBlocking {
        val agent = FakeAgent(plan = multiStepPlan())
        val cloud = CheckingCloud(no)

        val result = buildEngine(cloudAi = cloud, agent = agent).execute(request("расскажи про сценарий сна"))

        assertEquals("Облачный ответ", (result as ExecutionResult.Success).text)
        assertEquals(0, agent.runCalls)
        assertEquals("сценарий можно только подтвердить", null, cloud.guesses.single().call)
    }

    @Test
    fun `a silent ai does not hold the command and is not asked again for a while`() = runBlocking {
        val tool = ScriptedTool("device.flashlight")
        val cloud = CheckingCloud(yes, delayMs = 5_000)
        val engine = buildEngine(tools = setOf(tool), cloudAi = cloud, config = ExecutionDecisionConfig(commandCheckTimeoutMs = 20))

        repeat(4) { engine.execute(request("включи фонарик")) }

        assertEquals(4, tool.calls)
        assertEquals(2, cloud.guesses.size)
    }

    @Test
    fun `stop and commands without the cloud never wait for the ai`() = runBlocking {
        val tools = setOf<OmniTool>(ScriptedTool("device.flashlight"), ScriptedTool("media.control"), ScriptedTool("device.media"))
        val online = CheckingCloud(no)
        buildEngine(tools = tools, cloudAi = online).execute(request("стоп"))
        assertEquals(0, online.guesses.size)

        val offline = CheckingCloud(no, available = false)
        buildEngine(tools = tools, cloudAi = offline).execute(request("включи фонарик"))
        val onPhone = CheckingCloud(no)
        buildEngine(tools = tools, cloudAi = onPhone, choice = AiModelChoice.ON_DEVICE).execute(request("включи фонарик"))
        val private = CheckingCloud(no)
        buildEngine(tools = tools, cloudAi = private).execute(request("включи фонарик", privacy = PrivacyLevel.PRIVATE))

        assertEquals(0, offline.guesses.size + onPhone.guesses.size + private.guesses.size)
        assertEquals(3, (tools.first() as ScriptedTool).calls)
    }

    /** ИИ может остановить команду компьютеру, но не заменить её. */
    @Test
    fun `a rejected computer command does not reach the computer`() = runBlocking {
        val sent = mutableListOf<PcCommand>()
        val pc = object : PcCommands {
            override suspend fun run(command: PcCommand): String {
                sent += command
                return "Готово"
            }
        }

        buildEngine(cloudAi = CheckingCloud(no), pc = pc).execute(request("открой ютуб на компьютере"))
        assertEquals(0, sent.size)
        buildEngine(cloudAi = CheckingCloud(yes), pc = pc).execute(request("открой ютуб на компьютере"))
        assertEquals(1, sent.size)
    }

    /** Test 2: роутер не уверен → Local AI обрабатывает → LOCAL_AI. */
    @Test
    fun `uncertain router falls back to local ai`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Handled("Сценарий 'сон' выполнен."))
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud)

        val result = engine.execute(request("активируй мой личный ритуал"))

        assertTrue(result is ExecutionResult.Success)
        assertEquals(ExecutionType.LOCAL_AI, (result as ExecutionResult.Success).executionType)
        assertEquals(1, local.calls)
        assertEquals(0, cloud.calls)
    }

    /**
     * Провал ИНИЦИАЛИЗАЦИИ локальной модели (Fallback) — не приговор запросу
     * (решение владельца 2026-09-21): запрос уходит в облако, а причина
     * доезжает до UI через metadata (→ сообщение в чате).
     */
    @Test
    fun `local init failure falls back to cloud and carries reason in metadata`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Fallback("Unable to open zip archive"))
        val cloud = FakeCloudAi(Resource.Success("Облачный ответ вместо локального"))
        val engine = buildEngine(localAi = local, cloudAi = cloud)

        val result = engine.execute(request("расскажи что-нибудь интересное про космос"))

        assertTrue("Ожидался Success, получено: $result", result is ExecutionResult.Success)
        val success = result as ExecutionResult.Success
        assertEquals(ExecutionType.CLOUD_AI, success.executionType)
        assertEquals(1, local.calls)
        assertEquals(1, cloud.calls)
        assertEquals(
            "Unable to open zip archive",
            success.metadata["local_fallback_reason"]
        )
    }

    /** Test 3: Local AI не уверен → Cloud AI → CLOUD_AI. */
    @Test
    fun `local ai uncertain escalates to cloud ai`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi(Resource.Success("Ответ облачной модели"))
        val engine = buildEngine(localAi = local, cloudAi = cloud)

        val result = engine.execute(request("расскажи что-нибудь интересное про космос"))

        assertTrue(result is ExecutionResult.Success)
        val success = result as ExecutionResult.Success
        assertEquals(ExecutionType.CLOUD_AI, success.executionType)
        assertEquals("Ответ облачной модели", success.text)
        assertEquals(1, local.calls)
        assertEquals(1, cloud.calls)
    }

    /** Test 4: многошаговый запрос → AgentCognitiveLoop → AGENT. */
    @Test
    fun `complex multi step request routes to agent`() = runBlocking {
        val agent = FakeAgent(plan = simplePlan())
        val local = FakeLocalAi(LocalAiOutcome.Handled("не должно вызваться"))
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud, agent = agent)

        val result = engine.execute(request("подготовь телефон ко сну и выключи всё лишнее"))

        assertTrue(result is ExecutionResult.Success)
        assertEquals(ExecutionType.AGENT, (result as ExecutionResult.Success).executionType)
        assertEquals(1, agent.runCalls)
        assertEquals(0, local.calls)
        assertEquals(0, cloud.calls)
    }

    /** Test 5: PRIVATE + Local AI не справился → Cloud AI НЕ вызывается. */
    @Test
    fun `private request is never sent to cloud`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud)

        val result = engine.execute(
            request("мой пароль от банковского приложения", privacy = PrivacyLevel.PRIVATE)
        )

        assertTrue("Ожидался Error, получено: $result", result is ExecutionResult.Error)
        assertEquals(DecisionReason.CLOUD_BLOCKED_BY_PRIVACY, (result as ExecutionResult.Error).reason)
        assertEquals("Cloud AI не должен вызываться для PRIVATE", 0, cloud.calls)
    }

    /** Test 6: SENSITIVE — без явного разрешения нет облака, с разрешением — есть. */
    @Test
    fun `sensitive request requires explicit permission for cloud`() = runBlocking {
        val blockedCloud = FakeCloudAi()
        val blockedEngine = buildEngine(cloudAi = blockedCloud)

        val blocked = blockedEngine.execute(
            request("данные моей медицинской карты", privacy = PrivacyLevel.SENSITIVE)
        )

        assertTrue(blocked is ExecutionResult.Error)
        assertEquals(DecisionReason.CLOUD_BLOCKED_BY_PRIVACY, (blocked as ExecutionResult.Error).reason)
        assertEquals(0, blockedCloud.calls)

        val allowedCloud = FakeCloudAi(Resource.Success("Обработано по явному разрешению"))
        val allowedEngine = buildEngine(cloudAi = allowedCloud)

        val allowed = allowedEngine.execute(
            request(
                "данные моей медицинской карты",
                privacy = PrivacyLevel.SENSITIVE,
                cloudAllowed = true
            )
        )

        assertTrue(allowed is ExecutionResult.Success)
        assertEquals(ExecutionType.CLOUD_AI, (allowed as ExecutionResult.Success).executionType)
        assertEquals(1, allowedCloud.calls)
    }

    /** Test 7: requiresWeb — Local AI без web-возможности пропускается. */
    @Test
    fun `web request skips local ai without web capability`() = runBlocking {
        val local = FakeLocalAi(
            outcome = LocalAiOutcome.Handled("Я всё знаю сам"),
            hasWebCapability = false
        )
        val cloud = FakeCloudAi(Resource.Success("Актуальные новости из сети"))
        val engine = buildEngine(localAi = local, cloudAi = cloud)

        val result = engine.execute(request("какие сейчас новости", requiresWeb = true))

        assertTrue(result is ExecutionResult.Success)
        val success = result as ExecutionResult.Success
        assertEquals(ExecutionType.CLOUD_AI, success.executionType)
        assertEquals("Local AI не должен трогаться при requiresWeb", 0, local.calls)
        assertEquals(1, cloud.calls)
    }

    @Test
    fun `AGENT-010 intentionally uses cloud because no executable local comparison plan exists`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Uncertain, hasWebCapability = false)
        val cloud = FakeCloudAi(Resource.Success("Сравнение по актуальному каталогу"))
        val agent = FakeAgent(plan = null)
        val engine = buildEngine(localAi = local, cloudAi = cloud, agent = agent)

        val result = engine.execute(
            request(
                "Сравни десять вариантов ноутбуков и выбери лучший в пределах бюджета",
                requiresWeb = true
            )
        )

        assertTrue(result is ExecutionResult.Success)
        assertEquals(ExecutionType.CLOUD_AI, (result as ExecutionResult.Success).executionType)
        assertEquals(0, agent.runCalls)
        assertEquals(0, local.calls)
        assertEquals(1, cloud.calls)
    }

    /** Test 7b: requiresWeb + PRIVATE → ни локально, ни в облако — честный Error. */
    @Test
    fun `private web request is refused instead of leaking to cloud`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Handled("нельзя"), hasWebCapability = false)
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud)

        val result = engine.execute(
            request("найди в сети мои личные данные", requiresWeb = true, privacy = PrivacyLevel.PRIVATE)
        )

        assertTrue(result is ExecutionResult.Error)
        assertEquals(DecisionReason.CLOUD_BLOCKED_BY_PRIVACY, (result as ExecutionResult.Error).reason)
        assertEquals(0, cloud.calls)
        assertEquals(0, local.calls)
    }

    /** Test 8a: инструмент бросает исключение → ExecutionResult.Error, без утечки stack trace. */
    @Test
    fun `tool execution failure becomes error result`() = runBlocking {
        val tool = ScriptedTool("device.flashlight", throwOnExecute = true)
        val engine = buildEngine(tools = setOf(tool))

        val result = engine.execute(request("включи фонарик"))

        assertTrue("Ожидался Error, получено: $result", result is ExecutionResult.Error)
        val error = result as ExecutionResult.Error
        assertEquals(DecisionReason.DEVICE_TOOL_FAILED, error.reason)
        assertFalse("Stack trace не должен попадать пользователю", error.message.contains("at com.omnix"))
    }

    /** Test 8b: инструмент не зарегистрирован → Error, а не исключение. */
    @Test
    fun `missing tool becomes error result`() = runBlocking {
        val engine = buildEngine(tools = emptySet())

        val result = engine.execute(request("включи фонарик"))

        assertTrue(result is ExecutionResult.Error)
        assertEquals(DecisionReason.DEVICE_TOOL_FAILED, (result as ExecutionResult.Error).reason)
    }

    /** Test 9a: сбой Cloud AI → ExecutionResult.Error. */
    @Test
    fun `cloud failure becomes error result`() = runBlocking {
        val cloud = FakeCloudAi(Resource.Error(java.io.IOException("timeout"), "Сервер AI недоступен"))
        val engine = buildEngine(cloudAi = cloud)

        val result = engine.execute(request("объясни теорию относительности простыми словами"))

        assertTrue(result is ExecutionResult.Error)
        val error = result as ExecutionResult.Error
        assertEquals(DecisionReason.CLOUD_FAILED, error.reason)
        assertEquals("Сервер AI недоступен", error.message)
    }

    /** Test 9b: сети нет → Error без вызова облака. */
    @Test
    fun `offline network yields error without cloud call`() = runBlocking {
        val cloud = FakeCloudAi(available = false)
        val engine = buildEngine(cloudAi = cloud)

        val result = engine.execute(request("расскажи анекдот про программистов"))

        assertTrue(result is ExecutionResult.Error)
        assertEquals(DecisionReason.CLOUD_FAILED, (result as ExecutionResult.Error).reason)
        assertEquals(0, cloud.calls)
    }

    /** Дополнительно: подтверждение опасного действия не превращается в ошибку. */
    @Test
    fun `tool requiring confirmation returns confirmation result`() = runBlocking {
        val confirmTool = object : OmniTool {
            override val toolId: String = "communication.call"
            override val description: String = "Звонок"
            override val category: ToolCategory = ToolCategory.COMMUNICATION
            override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
            override val parametersSchema: JsonObject = buildJsonObject { }
            override suspend fun execute(arguments: JsonObject): ToolExecutionResult =
                ToolExecutionResult.success("Звоню")
        }
        val engine = buildEngine(tools = setOf(confirmTool))

        val result = engine.execute(request("позвони маме"))

        assertTrue("Ожидался ConfirmationRequired, получено: $result",
            result is ExecutionResult.ConfirmationRequired)
        assertEquals(
            "communication.call",
            (result as ExecutionResult.ConfirmationRequired).toolCall.toolId
        )
    }

    /** Владелец 2026-10-21: «привет» отвечает ИИ, а не шаблон роутера «Приветствую». */
    @Test
    fun `greeting is answered by the ai, not by a router template`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud)

        val result = engine.execute(request("привет"))

        assertTrue(result is ExecutionResult.Success)
        assertEquals(ExecutionType.CLOUD_AI, (result as ExecutionResult.Success).executionType)
        assertEquals(1, cloud.calls)
    }

    /** «Авто» с сетью и не приватный запрос: локальный слой просят уступить облаку. */
    @Test
    fun `auto online marks a normal request as cloud preferred`() = runBlocking {
        val local = RecordingLocalAi(LocalAiOutcome.Uncertain)
        val engine = buildEngine(localAi = local, cloudAi = FakeCloudAi(), choice = AiModelChoice.AUTO)

        engine.execute(request("как дела"))

        assertEquals(true, local.lastRequest?.preferCloud)
    }

    @Test
    fun `auto keeps the phone first when offline or private`() = runBlocking {
        val offline = RecordingLocalAi(LocalAiOutcome.Uncertain)
        buildEngine(localAi = offline, cloudAi = FakeCloudAi(available = false), choice = AiModelChoice.AUTO)
            .execute(request("как дела"))
        assertEquals(false, offline.lastRequest?.preferCloud)

        val privateLocal = RecordingLocalAi(LocalAiOutcome.Uncertain)
        buildEngine(localAi = privateLocal, cloudAi = FakeCloudAi(), choice = AiModelChoice.AUTO)
            .execute(request("мой диагноз и анализы", privacy = PrivacyLevel.PRIVATE))
        assertEquals(false, privateLocal.lastRequest?.preferCloud)
    }

    /** Дополнительно: МНОГОшаговый план из tool_calls облачной модели исполняет агент. */
    @Test
    fun `cloud tool calls are executed by agent`() = runBlocking {
        val agent = FakeAgent(plan = null, planForLlmOutput = multiStepPlan())
        val cloud = FakeCloudAi(Resource.Success("""{"tool":"device.volume"}"""))
        val engine = buildEngine(cloudAi = cloud, agent = agent)

        val result = engine.execute(request("сделай как я люблю по вечерам"))

        assertTrue(result is ExecutionResult.Success)
        assertEquals(ExecutionType.AGENT, (result as ExecutionResult.Success).executionType)
        assertEquals(1, agent.runCalls)
    }

    /**
     * AGENT-CORE принцип: «не использовать агента там, где достаточно Tool».
     * Ровно ОДИН tool_call из ответа модели исполняется прямым путём
     * (DEVICE_TOOL), cognitive loop не запускается.
     */
    @Test
    fun `single tool call from cloud runs as Tool not Agent`() = runBlocking {
        val tool = ScriptedTool("device.volume", result = ToolExecutionResult.success("Громкость 50"))
        val agent = FakeAgent(plan = null, planForLlmOutput = simplePlan()) // ровно 1 шаг
        val cloud = FakeCloudAi(Resource.Success("""{"tool":"device.volume"}"""))
        val engine = buildEngine(tools = setOf(tool), cloudAi = cloud, agent = agent)

        val result = engine.execute(request("сделай как я люблю по вечерам"))

        assertTrue(result is ExecutionResult.Success)
        val success = result as ExecutionResult.Success
        assertEquals(ExecutionType.DEVICE_TOOL, success.executionType)
        assertTrue(success.text.contains("Громкость 50"))
        assertEquals(0, agent.runCalls) // loop НЕ запускался
        assertEquals(1, tool.calls)
    }

    /** 26.12: наушник донёс «та», ИИ решил «включи музыку», и владелец услышал отказ плеера. */
    @Test
    fun `a scrap of speech asks again instead of acting`() = runBlocking {
        val again = ApiErrorTexts.Russian.local(ApiErrorTexts.Local.HEARD_ONLY_A_SCRAP)
        suspend fun ask(text: String, source: RequestSource = RequestSource.VOICE, before: String? = null): Pair<ExecutionResult, Int> {
            val tool = ScriptedTool("device.volume", result = ToolExecutionResult.success("Громкость 50"))
            val engine = buildEngine(
                tools = setOf(tool),
                cloudAi = FakeCloudAi(Resource.Success("""{"tool":"device.volume"}""")),
                agent = FakeAgent(plan = null, planForLlmOutput = simplePlan())
            )
            val history = listOfNotNull(before?.let { Message(role = MessageRole.ASSISTANT, text = it) })
            return engine.execute(request(text, source).copy(history = history)) to tool.calls
        }

        for (scrap in listOf("та", "Угу.", "ну")) {
            assertEquals(scrap, ExecutionResult.ClarificationRequired(again) to 0, ask(scrap))
        }
        assertEquals("переспросили — и снова обрывок", 0, ask("та", before = again).second)
        assertEquals("ответ на вопрос OMNIX", 1, ask("ага", before = "Сделать громче?").second)
        assertEquals("в чате человек видит, что пишет", 1, ask("ещё", source = RequestSource.CHAT).second)
        assertEquals("слова уже хватает", 1, ask("погромче").second)
    }

    /** Владелец, 23.12: память не удаляется сама — ИИ не вправе решить это за человека. */
    @Test
    fun `the AI cannot delete memory even when asked`() = runBlocking {
        val tool = ScriptedTool("memory.forget", result = ToolExecutionResult.success("Стёр"))
        val plan = simplePlan().copy(steps = listOf(PlanStep(toolCall = ToolCall("memory.forget", buildJsonObject { put("target", "машина") }))))
        val cloud = FakeCloudAi(Resource.Success("""{"tool":"memory.forget"}"""))
        val engine = buildEngine(tools = setOf(tool), cloudAi = cloud, agent = FakeAgent(plan = null, planForLlmOutput = plan))

        val result = engine.execute(request("машину я уже продал, эта запись больше не нужна"))

        assertEquals(0, tool.calls)
        assertTrue("result=$result", (result as ExecutionResult.Success).text.contains("ничего не удаляю"))
    }

    /** 23.12: просьбу про компьютер ИИ не должен выполнять на телефоне — других инструментов у него нет. */
    @Test
    fun `the AI never changes the phone when asked about the computer`() = runBlocking {
        val tool = ScriptedTool("device.brightness", result = ToolExecutionResult.success("Яркость 80"))
        val plan = simplePlan().copy(steps = listOf(PlanStep(toolCall = ToolCall("device.brightness", buildJsonObject { }))))
        val cloud = FakeCloudAi(Resource.Success("""{"tool":"device.brightness"}"""))
        val engine = buildEngine(tools = setOf(tool), cloudAi = cloud, agent = FakeAgent(plan = null, planForLlmOutput = plan))

        val result = engine.execute(request("сделай ярче экран на компьютере"))

        assertEquals(0, tool.calls)
        assertTrue("result=$result", (result as ExecutionResult.Success).text.contains("На компьютере я так пока не умею"))
    }

    /**
     * AGENT-CORE: LLM предлагает — policy решает. Многошаговый план из ответа
     * модели с внешними инструментами при не-NORMAL приватности блокируется
     * тем же fail-closed гейтом, что и детерминированный план.
     */
    @Test
    fun `external tools in cloud plan are privacy gated`() = runBlocking {
        val externalTool = ScriptedTool("intelligence.web_search", isOffline = false)
        val disclosingPlan = ExecutionPlan(
            goal = "search",
            steps = listOf(
                PlanStep(toolCall = ToolCall("intelligence.web_search", buildJsonObject { put("query", "x") })),
                PlanStep(toolCall = ToolCall("intelligence.web_search", buildJsonObject { put("query", "y") }))
            )
        )
        val agent = FakeAgent(plan = null, planForLlmOutput = disclosingPlan)
        val cloud = FakeCloudAi(Resource.Success("here is my plan"))
        val engine = buildEngine(tools = setOf(externalTool), cloudAi = cloud, agent = agent)

        val result = engine.execute(
            request("сделай как я люблю по вечерам", privacy = PrivacyLevel.PRIVATE, cloudAllowed = true)
        )

        assertTrue(result is ExecutionResult.Error)
        assertEquals(
            DecisionReason.EXTERNAL_TOOL_BLOCKED_BY_PRIVACY,
            (result as ExecutionResult.Error).reason
        )
        assertEquals(0, agent.runCalls)
        assertEquals(0, externalTool.calls)
    }

    /**
     * OBSERVABILITY: единый request id (`omx_…`) сопровождает результат и
     * сохраняется при копиях ExecutionRequest — по нему собирается весь путь
     * Voice → Router → Tool → AI → Server.
     */
    @Test
    fun `request id flows into execution metadata unchanged`() = runBlocking {
        val tool = ScriptedTool("device.flashlight", result = ToolExecutionResult.success("Включил"))
        val engine = buildEngine(tools = setOf(tool))

        val rid = com.omnix.assistant.core.request.RequestIds.newId()
        val req = ExecutionRequest(
            text = "включи фонарик",
            source = RequestSource.VOICE,
            requestId = rid
        )
        val result = engine.execute(req)

        assertTrue(result is ExecutionResult.Success)
        val meta = (result as ExecutionResult.Success).metadata
        assertEquals(rid, meta["request_id"])
        // Тот же запрос через copy() сохраняет id (контракты-«наследники»).
        assertEquals(rid, req.copy(text = "другой текст").requestId)
        assertTrue(com.omnix.assistant.core.request.RequestIds.looksLikeOmnixId(rid))
    }

    @Test
    fun `request id is generated by default and unique per request`() = runBlocking {
        val a = ExecutionRequest(text = "привет", source = RequestSource.VOICE)
        val b = ExecutionRequest(text = "привет", source = RequestSource.VOICE)
        assertTrue(a.requestId != b.requestId)
        assertTrue(a.requestId.startsWith("omx_"))
    }

    @Test
    fun `unknown classifier result never reaches cloud even with consent`() = runBlocking {
        val cloud = FakeCloudAi()
        val engine = buildEngine(cloudAi = cloud)
        val request = ExecutionRequest(
            text = "ordinary question",
            source = RequestSource.CHAT,
            privacyLevel = PrivacyLevel.NORMAL,
            cloudExplicitlyAllowed = true,
            privacyClassification = PrivacyClassification.unknown(PrivacyReason.CLASSIFIER_FAILURE)
        )

        val result = engine.execute(request)

        assertTrue(result is ExecutionResult.Error)
        assertEquals(DecisionReason.CLOUD_BLOCKED_BY_PRIVACY, (result as ExecutionResult.Error).reason)
        assertEquals(0, cloud.calls)
    }

    /** Любой prompt, включая NORMAL, в логах представлен только размером. */
    @Test
    fun `request text is always redacted for logging`() {
        val normal = request("обычный запрос", privacy = PrivacyLevel.NORMAL)
        val private = request("секретный текст", privacy = PrivacyLevel.PRIVATE)

        assertFalse(normal.loggableText.contains("обычный запрос"))
        assertTrue(normal.loggableText.startsWith("<redacted:"))
        assertFalse(private.loggableText.contains("секретный"))
        assertTrue(private.loggableText.startsWith("<redacted:"))
    }
    // ---------------- Local-first метрики ExecutionRouter ----------------

    @Test
    fun `tool lane is counted with local percent and no escalation`() = runBlocking {
        val tool = ScriptedTool("device.flashlight", ToolExecutionResult.success("Фонарик включен"))
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi()
        val metrics = ExecutionRouterMetrics()
        val engine = buildEngine(tools = setOf(tool), localAi = local, cloudAi = cloud, metrics = metrics)

        engine.execute(request("включи фонарик"))

        val snap = metrics.snapshot()
        assertEquals(1L, snap.totalRequests)
        assertEquals(1L, snap.toolRequests)
        assertEquals(0L, snap.cloudRequests)
        assertEquals(0L, snap.cloudEscalations)
        assertEquals(0L, snap.failedLocal)
        assertEquals(100.0, snap.localExecutionPercent, 0.01)
        assertEquals(0.0, snap.cloudExecutionPercent, 0.01)
    }

    @Test
    fun `local handled counts as local execution`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Handled("Сценарий выполнен."))
        val cloud = FakeCloudAi()
        val metrics = ExecutionRouterMetrics()
        val engine = buildEngine(localAi = local, cloudAi = cloud, metrics = metrics)

        engine.execute(request("активируй мой личный ритуал"))

        val snap = metrics.snapshot()
        assertEquals(1L, snap.localRequests)
        assertEquals(0L, snap.cloudRequests)
        assertEquals(100.0, snap.localExecutionPercent, 0.01)
    }

    @Test
    fun `local failure counts failed_local without escalation or cloud`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Failed("локальный сценарий упал"))
        val cloud = FakeCloudAi()
        val metrics = ExecutionRouterMetrics()
        val engine = buildEngine(localAi = local, cloudAi = cloud, metrics = metrics)

        val result = engine.execute(request("активируй мой личный ритуал"))

        assertTrue(result is ExecutionResult.Error)
        val snap = metrics.snapshot()
        assertEquals(1L, snap.failedLocal)
        assertEquals(0L, snap.cloudRequests)
        assertEquals(0L, snap.cloudEscalations)
    }

    @Test
    fun `uncertain local escalates and is counted as escalation`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi(Resource.Success("Ответ облака"))
        val metrics = ExecutionRouterMetrics()
        val engine = buildEngine(localAi = local, cloudAi = cloud, metrics = metrics)

        engine.execute(request("расскажи что-нибудь интересное про космос"))

        val snap = metrics.snapshot()
        assertEquals(1L, snap.cloudRequests)
        assertEquals(1L, snap.cloudEscalations)
        assertEquals(0.0, snap.localExecutionPercent, 0.01)
        assertEquals(100.0, snap.cloudExecutionPercent, 0.01)
    }

    @Test
    fun `requiresWeb skip is not an escalation`() = runBlocking {
        // Локальная полоса не опрашивалась (skip) — облако взяло запрос
        // само, эскалацией это не считается.
        val local = FakeLocalAi(LocalAiOutcome.Uncertain, hasWebCapability = false)
        val cloud = FakeCloudAi(Resource.Success("веб-ответ"))
        val metrics = ExecutionRouterMetrics()
        val engine = buildEngine(localAi = local, cloudAi = cloud, metrics = metrics)

        // (Текст намеренно без «погоды»: «погоду в X» перехватывает
        // fast-ветка intelligence.weather, и запрос не доходит до облака.)
        engine.execute(request("найди в интернете интересные факты про космос", requiresWeb = true))

        val snap = metrics.snapshot()
        assertEquals(1L, snap.cloudRequests)
        assertEquals(0L, snap.cloudEscalations)
    }

    @Test
    fun `clarifications count in total but not in any lane`() = runBlocking {
        val metrics = ExecutionRouterMetrics()
        val engine = buildEngine(metrics = metrics)

        engine.execute(request("   "))
        engine.execute(request("открой"))

        val snap = metrics.snapshot()
        assertEquals(2L, snap.totalRequests)
        assertEquals(0L, snap.toolRequests)
        assertEquals(0L, snap.localRequests)
        assertEquals(0L, snap.cloudRequests)
        assertEquals(2L, snap.notExecuted)
        assertEquals(0.0, snap.localExecutionPercent, 0.01)
    }

    @Test
    fun `mixed lanes produce target-style percentages`() = runBlocking {
        val tool = ScriptedTool("device.flashlight", ToolExecutionResult.success("Фонарик включен"))
        val metrics = ExecutionRouterMetrics()
        // 2 запроса → tool; 1 → облако (локальный Uncertain).
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val engine = buildEngine(
            tools = setOf(tool),
            localAi = local,
            cloudAi = FakeCloudAi(Resource.Success("облако")),
            metrics = metrics
        )

        engine.execute(request("включи фонарик"))
        engine.execute(request("включи фонарик"))
        engine.execute(request("расскажи что-нибудь интересное про космос"))

        val snap = metrics.snapshot()
        assertEquals(3L, snap.totalRequests)
        assertEquals(2L, snap.localExecuted)
        assertEquals(1L, snap.cloudRequests)
        assertEquals(66.6, snap.localExecutionPercent, 0.1)
        assertEquals(33.3, snap.cloudExecutionPercent, 0.1)
        // Ориентир — метрика, не правило: при выборке 20+ он просто читается.
        assertFalse(snap.meetsFirstVersionTarget) // выборка < 20
    }

    // ---------------- Voice Latency: сегменты пайплайна ----------------

    @Test
    fun `voice segments recorded per lane - device tool path`() = runBlocking {
        val tool = ScriptedTool("device.flashlight", ToolExecutionResult.success("Фонарик включен"))
        val latency = VoiceLatencyMetrics()
        val engine = buildEngine(tools = setOf(tool), latency = latency)
        val sttFinal = latency.nowMs()
        Thread.sleep(5) // ощутимый STT→Router интервал

        val result = engine.execute(request("включи фонарик", source = RequestSource.VOICE).copy(originTimestampMs = sttFinal))

        assertTrue(result is ExecutionResult.Success)
        val snap = latency.snapshot()
        // STT→Router зафиксирован (голосовой запрос с origin).
        assertTrue(snap.containsKey(VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.STT_TO_ROUTER, VoiceLatencyMetrics.VoiceLane.UNSPECIFIED)))
        // ROUTER_DISPATCH и TOOL — в LOCAL-разрезе.
        assertTrue(snap.containsKey(VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.ROUTER_DISPATCH, VoiceLatencyMetrics.VoiceLane.LOCAL)))
        assertTrue(snap.containsKey(VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.TOOL, VoiceLatencyMetrics.VoiceLane.LOCAL)))
        // AI-сегмента у device-полосы нет — честно.
        assertFalse(snap.containsKey(VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.AI, VoiceLatencyMetrics.VoiceLane.CLOUD)))
    }

    @Test
    fun `cloud lane latency is recorded separately from local`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi(Resource.Success("Ответ облака"))
        val latency = VoiceLatencyMetrics()
        val engine = buildEngine(localAi = local, cloudAi = cloud, latency = latency)

        engine.execute(request("расскажи что-нибудь интересное про космос"))

        val snap = latency.snapshot()
        assertTrue(snap.containsKey(VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.AI, VoiceLatencyMetrics.VoiceLane.CLOUD)))
        // Локальная AI-фаза тоже записана (попытка была — Uncertain).
        assertTrue(snap.containsKey(VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.AI, VoiceLatencyMetrics.VoiceLane.LOCAL)))
        // ROUTER_DISPATCH в CLOUD-разрезе (полоса выбрана облачная).
        assertTrue(snap.containsKey(VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.ROUTER_DISPATCH, VoiceLatencyMetrics.VoiceLane.CLOUD)))
    }

    @Test
    fun `chat request without origin has no stt segment`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Handled("локально"))
        val latency = VoiceLatencyMetrics()
        val engine = buildEngine(localAi = local, latency = latency)

        engine.execute(request("активируй мой личный ритуал")) // CHAT, origin == null

        assertFalse(
            latency.snapshot().containsKey(
                VoiceLatencyMetrics.SeriesKey(VoiceLatencyMetrics.VoiceStage.STT_TO_ROUTER, VoiceLatencyMetrics.VoiceLane.UNSPECIFIED)
            )
        )
    }

    // ------------------------------------------------- выбор ИИ-модели (Я → ИИ-модель)

    private class RecordingLocalAi(private val outcome: LocalAiOutcome) : LocalAiExecutor {
        override val hasWebCapability: Boolean = false
        var lastRequest: ExecutionRequest? = null
            private set

        override suspend fun tryHandle(request: ExecutionRequest): LocalAiOutcome {
            lastRequest = request
            return outcome
        }
    }

    @Test
    fun `cloud choice skips the local model and answers from the cloud`() = runBlocking {
        val local = FakeLocalAi(LocalAiOutcome.Handled("локальный ответ"))
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud, choice = AiModelChoice.CLOUD)

        val result = engine.execute(request("что такое фотосинтез"))

        assertTrue("result=$result", result is ExecutionResult.Success)
        assertEquals(ExecutionType.CLOUD_AI, (result as ExecutionResult.Success).executionType)
        assertEquals(0, local.calls)
        assertEquals(1, cloud.calls)
    }

    @Test
    fun `on device choice answers locally and marks the request local only`() = runBlocking {
        val local = RecordingLocalAi(LocalAiOutcome.Handled("локальный ответ"))
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud, choice = AiModelChoice.ON_DEVICE)

        val result = engine.execute(request("что такое фотосинтез"))

        assertTrue("result=$result", result is ExecutionResult.Success)
        assertEquals(ExecutionType.LOCAL_AI, (result as ExecutionResult.Success).executionType)
        assertTrue(local.lastRequest?.localOnly == true)
        assertEquals(0, cloud.calls)
    }

    @Test
    fun `on device choice never falls back to the cloud`() = runBlocking {
        val cloud = FakeCloudAi()
        for (outcome in listOf(LocalAiOutcome.Uncertain, LocalAiOutcome.Fallback("init failed"))) {
            val engine = buildEngine(localAi = FakeLocalAi(outcome), cloudAi = cloud, choice = AiModelChoice.ON_DEVICE)

            val result = engine.execute(request("что такое фотосинтез"))

            assertTrue("outcome=$outcome result=$result", result is ExecutionResult.Error)
        }
        assertEquals(0, cloud.calls)
    }

    @Test
    fun `auto choice keeps the local then cloud order`() = runBlocking {
        val local = RecordingLocalAi(LocalAiOutcome.Uncertain)
        val cloud = FakeCloudAi()
        val engine = buildEngine(localAi = local, cloudAi = cloud, choice = AiModelChoice.AUTO)

        val result = engine.execute(request("что такое фотосинтез"))

        assertTrue("result=$result", result is ExecutionResult.Success)
        assertEquals(ExecutionType.CLOUD_AI, (result as ExecutionResult.Success).executionType)
        assertTrue(local.lastRequest?.localOnly == false)
        assertEquals(1, cloud.calls)
    }

    @Test
    fun `phone commands run on the device whatever the model choice`() = runBlocking {
        for (choice in AiModelChoice.entries) {
            val torch = ScriptedTool("device.flashlight")
            val engine = buildEngine(tools = setOf(torch), choice = choice)

            engine.execute(request("включи фонарик"))

            assertEquals("choice=$choice", 1, torch.calls)
        }
    }

    @Test
    fun `unknown stored choice reads as auto`() {
        assertEquals(AiModelChoice.AUTO, AiModelChoice.fromStorageKey("gpt-9"))
        assertEquals(AiModelChoice.AUTO, AiModelChoice.fromStorageKey(null))
        assertEquals(AiModelChoice.CLOUD, AiModelChoice.fromStorageKey("cloud"))
    }

    // ------------------------------------------------------------------ messengers

    private class RecordingTool(override val toolId: String) : OmniTool {
        val received = mutableListOf<JsonObject>()
        override val description: String = "Recording $toolId"
        override val category: ToolCategory = ToolCategory.COMMUNICATION
        override val riskLevel: ToolRisk = ToolRisk.SAFE
        override val parametersSchema: JsonObject = buildJsonObject { }
        override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
            received.add(arguments)
            return ToolExecutionResult.success("Готово")
        }
    }

    private fun storeWithMom(): IncomingMessageStore = IncomingMessageStore().apply {
        listening = true
        onPosted("k1", MessengerApp.TELEGRAM, null, listOf(ParsedMessage("Мама", "Ты где?", 0L)), ReplyChannel { true })
    }

    /** Alcatel, 24.12: «включи фонарик и поставь громкость на 0» → только «Фонарик включён». */
    @Test
    fun `both commands of one phrase run and are named in the answer`() = runBlocking {
        val light = RecordingTool("device.flashlight")
        val volume = RecordingTool("device.volume")
        val cloud = FakeCloudAi()
        val engine = buildEngine(tools = setOf(light, volume), cloudAi = cloud)

        val result = engine.execute(request("Включи фонарик и поставь громкость на 0"))

        assertEquals("Готово. Готово.", (result as ExecutionResult.Success).text)
        assertEquals(1, light.received.size)
        assertEquals(1, volume.received.size)
        assertEquals(0, cloud.calls)
    }

    @Test
    fun `a failed second command does not hide the first`() = runBlocking {
        val light = RecordingTool("device.flashlight")
        val engine = buildEngine(tools = setOf(light), cloudAi = FakeCloudAi(available = false))

        val result = engine.execute(request("включи фонарик и расскажи анекдот"))

        val text = (result as ExecutionResult.Success).text
        assertTrue(text, text.startsWith("Готово. ") && text.length > "Готово. ".length)
    }

    @Test
    fun `read messages goes to the messenger tool without cloud`() = runBlocking {
        val read = RecordingTool(MessengerVoiceCommand.READ_TOOL_ID)
        val cloud = FakeCloudAi()
        val engine = buildEngine(tools = setOf(read), cloudAi = cloud, messageStore = storeWithMom())

        val result = engine.execute(request("прочитай сообщения в телеграме"))

        assertTrue("result=$result", result is ExecutionResult.Success)
        assertEquals(1, read.received.size)
        assertEquals("TELEGRAM", read.received.single()["app"]?.jsonPrimitive?.content)
        assertEquals(0, cloud.calls)
    }

    @Test
    fun `reply names the chat found in the store`() = runBlocking {
        val reply = RecordingTool(MessengerVoiceCommand.REPLY_TOOL_ID)
        val engine = buildEngine(tools = setOf(reply), messageStore = storeWithMom())

        val result = engine.execute(request("ответь маме что скоро буду"))

        val args = reply.received.singleOrNull()
        if (args != null) {
            assertEquals("Мама", args["recipient"]?.jsonPrimitive?.content)
            assertEquals("Скоро буду", args["message"]?.jsonPrimitive?.content)
            assertEquals("k1", args["target_key"]?.jsonPrimitive?.content)
        } else {
            // Политика спросила подтверждение: в нём видно, куда уйдёт ответ.
            assertTrue("result=$result", result is ExecutionResult.ConfirmationRequired)
            val prompt = (result as ExecutionResult.ConfirmationRequired).promptMessage
            assertTrue(prompt, prompt.contains("«Мама»") && prompt.contains("Скоро буду"))
        }
    }

    // ---- переписка вместо пользователя (скриншот 22.12)

    @Test
    fun `chatting with a person starts the auto chat instead of a made up answer`() = runBlocking {
        val start = RecordingTool(AutoChatCommand.START_TOOL_ID)
        val cloud = FakeCloudAi()
        val result = buildEngine(tools = setOf(start), cloudAi = cloud)
            .execute(request("По общайся с zyrokomek в тг пока я не скажу стоп отвечай на вопросы говори о чем угодно"))

        assertEquals(0, cloud.calls)
        val args = start.received.singleOrNull()
        if (args != null) {
            assertEquals("zyrokomek", args["recipient"]?.jsonPrimitive?.content)
            assertEquals("TELEGRAM", args["app"]?.jsonPrimitive?.content)
        } else {
            assertTrue("result=$result", result is ExecutionResult.ConfirmationRequired)
            val prompt = (result as ExecutionResult.ConfirmationRequired).promptMessage
            assertTrue(prompt, prompt.contains("zyrokomek") && prompt.contains("стоп"))
        }
    }

    @Test
    fun `without a messenger OMNIX asks where and understands the short answer`() = runBlocking {
        val start = RecordingTool(AutoChatCommand.START_TOOL_ID)
        val cloud = FakeCloudAi()
        val engine = buildEngine(tools = setOf(start), cloudAi = cloud)

        val asked = engine.execute(request("пообщайся с Ахмедом, пока не скажу стоп"))
        assertTrue("result=$asked", asked is ExecutionResult.ClarificationRequired)

        val answered = engine.execute(request("В телеграм"))
        assertEquals(0, cloud.calls)
        assertTrue("result=$answered", start.received.size == 1 || answered is ExecutionResult.ConfirmationRequired)
    }

    /** 28.12: на «напиши X и если ответит, веди диалог сам» уходило одно сообщение или вопрос «где?». */
    @Test
    fun `write and keep talking starts at once with the words of the person`() = runBlocking {
        val start = RecordingTool(AutoChatCommand.START_TOOL_ID)
        val cloud = FakeCloudAi()
        val result = buildEngine(tools = setOf(start), cloudAi = cloud)
            .execute(request("напиши Давуту привет, ты где и если он ответит самостоятельно веди с ним диалог"))

        assertEquals(0, cloud.calls)
        val args = start.received.singleOrNull() ?: (result as ExecutionResult.ConfirmationRequired).toolCall.arguments
        assertEquals("Давуту", args["recipient"]?.jsonPrimitive?.content)
        assertEquals("TELEGRAM", args["app"]?.jsonPrimitive?.content)
        assertEquals("Привет, ты где", args["message"]?.jsonPrimitive?.content)
        if (result is ExecutionResult.ConfirmationRequired) assertTrue(result.promptMessage, "Привет, ты где" in result.promptMessage)
    }

    @Test
    fun `the phrase after the question about a name saves the contact`() = runBlocking {
        val contacts = RecordingTool(ContactsTool.TOOL_ID)
        val cloud = FakeCloudAi()
        val dialog = NewContactDialog()
        val engine = buildEngine(tools = setOf(contacts), cloudAi = cloud, newContact = dialog)

        dialog.ask("+99365111111")
        assertTrue(engine.expectsDictation())
        engine.execute(request("Давут сантехник"))
        assertEquals(0, cloud.calls)
        val args = contacts.received.single()
        assertEquals("add", args["action"]?.jsonPrimitive?.content)
        assertEquals("+99365111111", args["number"]?.jsonPrimitive?.content)
        assertEquals("Давут Сантехник", args["name"]?.jsonPrimitive?.content)

        dialog.ask("+99365111111")
        assertEquals("Хорошо, не записываю.", (engine.execute(request("не надо")) as ExecutionResult.Success).text)
        dialog.ask("+99365111111")
        engine.execute(request("включи фонарик"))
        assertEquals("другая команда не становится именем", 1, contacts.received.size)
        assertFalse(engine.expectsDictation())
    }

    @Test
    fun `a question of the phone about the name is a question and not an error`() = runBlocking {
        val asks = ScriptedTool(
            ContactsTool.TOOL_ID, ToolExecutionResult.failure("Как записать этот номер?", ContactsTool.NEED_NAME)
        )
        val result = buildEngine(tools = setOf(asks)).execute(request("добавь в контакты последнего позвонившего мне человека"))
        assertEquals(1, asks.calls)
        assertEquals(ExecutionResult.ClarificationRequired("Как записать этот номер?"), result)
    }

    @Test
    fun `commands for the computer go to the computer and never open anything on the phone`() = runBlocking {
        val sent = mutableListOf<PcCommand>()
        val openApp = RecordingTool("device.open_app")
        val engine = buildEngine(tools = setOf(openApp), pc = PcCommands { command -> sent += command; "Готово." })

        val result = engine.execute(request("Омни, открой хром на компьютере"))
        engine.execute(request("скажи Клоду, чтобы проверил тесты"))

        assertEquals("Готово.", (result as ExecutionResult.Success).text)
        assertEquals(listOf(PcCommand.Open("хром"), PcCommand.ClaudeStart("Проверил тесты", fresh = false)), sent)
        assertEquals(0, openApp.received.size)
    }

    @Test
    fun `turning the computer off asks first and locking it does not`() = runBlocking {
        val sent = mutableListOf<PcCommand>()
        val power = RecordingTool(PcPowerTool.TOOL_ID)
        val engine = buildEngine(tools = setOf(power), pc = PcCommands { command -> sent += command; "Готово." })

        engine.execute(request("выключи компьютер"))
        engine.execute(request("заблокируй компьютер"))

        assertEquals(1, power.received.size)
        assertEquals(listOf<PcCommand>(PcCommand.Power("lock")), sent)
    }

    @Test
    fun `stop ends the auto chat and is an ordinary stop otherwise`() = runBlocking {
        val stop = RecordingTool(AutoChatCommand.STOP_TOOL_ID)
        val state = AutoChatState()
        val engine = buildEngine(tools = setOf(stop), autoChat = state)

        engine.execute(request("стоп"))
        assertEquals(0, stop.received.size)

        state.set(
            AutoChatSession(
                contact = "zyrokomek", app = MessengerApp.TELEGRAM, topic = null, conversationId = 1,
                chatKey = null, chatName = null, introduced = true, startedAt = 0L
            )
        )
        val result = engine.execute(request("стоп"))
        assertTrue("result=$result", result is ExecutionResult.Success)
        assertEquals(1, stop.received.size)
    }

    @Test
    fun `question that only looks like a messenger command goes to ai`() = runBlocking {
        val cloud = FakeCloudAi()
        val engine = buildEngine(cloudAi = cloud, messageStore = storeWithMom())

        engine.execute(request("что Пушкин написал о любви"))
        engine.execute(request("ответь, кто написал Евгения Онегина"))

        assertEquals(2, cloud.calls)
    }

    @Test
    fun `phrase after announcement becomes the reply text`() = runBlocking {
        val reply = RecordingTool(MessengerVoiceCommand.REPLY_TOOL_ID)
        val store = storeWithMom()
        store.armReplyDialog(ReplyTarget("k1", MessengerApp.TELEGRAM, "Мама"))
        val engine = buildEngine(tools = setOf(reply), messageStore = store)

        val ask = engine.execute(request("да"))
        assertTrue("ask=$ask", ask is ExecutionResult.ClarificationRequired)

        val result = engine.execute(request("скоро буду"))
        assertTrue(
            "result=$result",
            reply.received.singleOrNull()?.get("message")?.jsonPrimitive?.content == "Скоро буду" ||
                result is ExecutionResult.ConfirmationRequired
        )
        assertEquals(null, store.peekReplyDialog())
    }

    // ------------------------------------------------------------------ journal

    @Test
    fun `journal entry with a promise offers a reminder and yes sets it`() = runBlocking {
        val journal = JournalStore(JournalStorage.InMemory())
        val reminder = RecordingTool(ReminderTool.TOOL_ID)
        val engine = buildEngine(tools = setOf(JournalTool(journal), reminder), journal = journal)

        val added = engine.execute(request("запиши в дневник: обещал позвонить Ахмеду в 18:00"))
        assertTrue("added=$added", added is ExecutionResult.Success)
        assertTrue((added as ExecutionResult.Success).text, added.text.startsWith("Записал. Напомнить"))
        assertEquals(1, journal.count())

        engine.execute(request("да"))
        assertEquals("напомни обещал позвонить Ахмеду в 18:00", reminder.received.single()["phrase"]?.jsonPrimitive?.content)
    }

    @Test
    fun `journal without text asks and the next phrase is the entry`() = runBlocking {
        val journal = JournalStore(JournalStorage.InMemory())
        val cloud = FakeCloudAi()
        val engine = buildEngine(tools = setOf(JournalTool(journal)), cloudAi = cloud, journal = journal)

        val ask = engine.execute(request("запиши в дневник"))
        assertTrue("ask=$ask", ask is ExecutionResult.ClarificationRequired)
        engine.execute(request("Встретился с Ахмедом"))
        assertEquals("Встретился с Ахмедом", journal.lastEntryText())

        val summary = engine.execute(request("итог дня"))
        assertTrue((summary as ExecutionResult.Success).text, summary.text.contains("Встретился с Ахмедом"))
        assertEquals(0, cloud.calls)
    }

    // ------------------------------------------- облако молчит → модель на телефоне (14.12)

    /** Облако отвечает через [delayMs]; [cancelled] — запрос отменили, не дождавшись. */
    private class SlowCloudAi(private val delayMs: Long) : CloudAiExecutor {
        var cancelled = false
            private set

        override fun isAvailable(): Boolean = true

        override suspend fun complete(request: ExecutionRequest): Resource<String> {
            try {
                delay(delayMs)
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw e
            }
            return Resource.Success("Облачный ответ")
        }
    }

    /**
     * Локальная модель отвечает только на принудительный запрос (localOnly) и,
     * как настоящая OnDeviceLocalAi, не берёт requiresWeb/preferCloud.
     */
    private class ForcedLocalAi(private val answer: LocalAiOutcome) : LocalAiExecutor {
        override val hasWebCapability: Boolean = false
        var forcedCalls = 0
            private set

        override suspend fun tryHandle(request: ExecutionRequest): LocalAiOutcome {
            if (!request.localOnly || request.requiresWeb || request.preferCloud) return LocalAiOutcome.Uncertain
            forcedCalls++
            return answer
        }
    }

    private val quickSilence = ExecutionDecisionConfig(cloudSilenceFallbackMs = 200L)

    @Test
    fun `silent cloud is replaced by the on-device answer and cancelled`() = runBlocking {
        val cloud = SlowCloudAi(delayMs = 30_000L)
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val result = buildEngine(localAi = local, cloudAi = cloud, config = quickSilence)
            .execute(request("расскажи что-нибудь интересное про космос"))

        assertTrue(result is ExecutionResult.Success)
        result as ExecutionResult.Success
        assertEquals(ExecutionType.LOCAL_AI, result.executionType)
        assertTrue(result.text, result.text.endsWith("Локальный ответ"))
        assertTrue(result.text, result.text.startsWith("Сеть не отвечает"))
        assertEquals("true", result.metadata["cloud_silent"])
        assertEquals(1, local.forcedCalls)
        assertTrue("облачный запрос отменён", cloud.cancelled)
    }

    // ------------------------------------------------ облако молчит, а ответ записан (аудит 24.12)

    private val brother = PhoneMemory { question, _ -> if ("брат" in question) "ПАМЯТЬ" else null }

    @Test
    fun `memory answers while the cloud is silent, before the phone model`() = runBlocking {
        val cloud = SlowCloudAi(delayMs = 30_000L)
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val result = buildEngine(localAi = local, cloudAi = cloud, config = quickSilence, phoneMemory = brother)
            .execute(request("где живёт мой брат?"))

        assertEquals("ПАМЯТЬ", (result as ExecutionResult.Success).text)
        assertEquals(0, local.forcedCalls)
        assertTrue("облачный запрос отменён", cloud.cancelled)
    }

    @Test
    fun `memory answers without network and with an unreachable server for any chosen model`() = runBlocking {
        val refused = Resource.Error(java.net.ConnectException("failed to connect"))
        for (choice in listOf(AiModelChoice.AUTO, AiModelChoice.CLOUD)) {
            for (cloud in listOf(FakeCloudAi(available = false), FakeCloudAi(response = refused))) {
                val result = buildEngine(cloudAi = cloud, choice = choice, phoneMemory = brother)
                    .execute(request("где живёт мой брат?"))
                assertEquals("$choice", "ПАМЯТЬ", (result as ExecutionResult.Success).text)
            }
        }
    }

    /** ИИ понял «напиши в ватсап Давуту» как «ввести текст в активное поле» (аудит 25.12). */
    @Test
    fun `typing instead of a message is replaced by an explanation`() = runBlocking {
        val plan = ExecutionPlan(
            goal = "написать",
            explanation = "",
            steps = listOf(PlanStep("ввод", ToolCall("accessibility.type_text", buildJsonObject { put("text", "привет") })))
        )
        val check = MessengerWriteCheck { phrase, tools ->
            assertEquals(listOf("accessibility.type_text"), tools)
            if ("ватсап" in phrase) "WhatsApp не установлен на этом телефоне." else null
        }
        val result = buildEngine(agent = FakeAgent(planForLlmOutput = plan), messengerCheck = check).execute(request("напиши в ватсап Давуту привет"))
        assertEquals("WhatsApp не установлен на этом телефоне.", (result as ExecutionResult.Success).text)
    }

    /** «А где он жил раньше?» без прошлого вопроса отвечало про чужие ключи (аудит 25.12). */
    @Test
    fun `a follow-up reaches the memory together with the question before it`() = runBlocking {
        var seen: Pair<String, String>? = null
        val memory = PhoneMemory { question, about -> "ПАМЯТЬ".also { seen = question to about } }
        val history = listOf(Message(role = MessageRole.USER, text = "где живёт мой брат"), Message(role = MessageRole.ASSISTANT, text = "В Ашхабаде"))
        buildEngine(cloudAi = FakeCloudAi(available = false), phoneMemory = memory)
            .execute(request("а где он жил раньше").copy(history = history))
        assertEquals("а где он жил раньше" to "где живёт мой брат\nа где он жил раньше", seen)
    }

    @Test
    fun `memory does not replace a working cloud, a refusal or an action`() = runBlocking {
        val always = PhoneMemory { _, _ -> "ПАМЯТЬ" }
        val answered = buildEngine(cloudAi = SlowCloudAi(delayMs = 10L), config = quickSilence, phoneMemory = always)
            .execute(request("где живёт мой брат?"))
        assertEquals("Облачный ответ", (answered as ExecutionResult.Success).text)

        val limit = FakeCloudAi(response = Resource.Error(IllegalStateException("QUOTA_EXCEEDED"), "Лимит исчерпан"))
        val refused = buildEngine(cloudAi = limit, phoneMemory = always).execute(request("где живёт мой брат?"))
        assertEquals("Лимит исчерпан", (refused as ExecutionResult.Error).message)

        val action = buildEngine(cloudAi = FakeCloudAi(available = false), phoneMemory = always)
            .execute(request("закажи пиццу брату домой"))
        assertTrue(action.toString(), action is ExecutionResult.Error)
    }

    @Test
    fun `fast cloud answers without asking the phone model`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val result = buildEngine(localAi = local, cloudAi = SlowCloudAi(delayMs = 10L), config = quickSilence)
            .execute(request("расскажи что-нибудь интересное про космос"))

        assertEquals("Облачный ответ", (result as ExecutionResult.Success).text)
        assertEquals(0, local.forcedCalls)
    }

    @Test
    fun `without a phone answer the slow cloud is still awaited`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Fallback("модель не установлена"))
        val result = buildEngine(localAi = local, cloudAi = SlowCloudAi(delayMs = 600L), config = quickSilence)
            .execute(request("расскажи что-нибудь интересное про космос"))

        assertEquals("Облачный ответ", (result as ExecutionResult.Success).text)
        assertEquals(1, local.forcedCalls)
    }

    @Test
    fun `web requests are not replaced by the phone model`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val result = buildEngine(localAi = local, cloudAi = SlowCloudAi(delayMs = 600L), config = quickSilence)
            .execute(request("какие новости сегодня", requiresWeb = true))

        assertEquals("Облачный ответ", (result as ExecutionResult.Success).text)
        assertEquals(0, local.forcedCalls)
    }

    // ------------------------------- сервер недоступен → модель на телефоне (15.12)

    @Test
    fun `unreachable server is answered by the phone model even for a web question`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Фильм называется «Стив Джобс»."))
        val cloud = FakeCloudAi(response = Resource.Error(java.net.ConnectException("failed to connect")))
        val result = buildEngine(localAi = local, cloudAi = cloud)
            .execute(request("как называется фильм про стива джобса", requiresWeb = true))

        assertTrue(result.toString(), result is ExecutionResult.Success)
        result as ExecutionResult.Success
        assertEquals(ExecutionType.LOCAL_AI, result.executionType)
        assertTrue(result.text, result.text.startsWith("Сеть не отвечает"))
        assertTrue(result.text, result.text.endsWith("«Стив Джобс»."))
        assertEquals(1, cloud.calls)
        assertEquals(1, local.forcedCalls)
    }

    @Test
    fun `unreachable server during a long wait still ends with the phone answer`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val cloud = FakeCloudAi(response = Resource.Error(java.net.UnknownHostException("no host")))
        val result = buildEngine(localAi = local, cloudAi = cloud, config = quickSilence)
            .execute(request("расскажи что-нибудь интересное про космос"))

        assertEquals(ExecutionType.LOCAL_AI, (result as ExecutionResult.Success).executionType)
        assertTrue(result.text, result.text.endsWith("Локальный ответ"))
    }

    @Test
    fun `server error with an answer is shown and the phone model is not asked`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val cloud = FakeCloudAi(response = Resource.Error(IllegalStateException("QUOTA_EXCEEDED"), "Лимит исчерпан"))
        val result = buildEngine(localAi = local, cloudAi = cloud)
            .execute(request("как называется фильм про стива джобса", requiresWeb = true))

        assertEquals("Лимит исчерпан", (result as ExecutionResult.Error).message)
        assertEquals(0, local.forcedCalls)
    }

    // ------------------------- Flash и Pro — только облако, модель на телефоне не отвечает (17.12)

    @Test
    fun `flash waits for a silent cloud instead of the phone model`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val result = buildEngine(localAi = local, cloudAi = SlowCloudAi(delayMs = 600L), choice = AiModelChoice.CLOUD, config = quickSilence)
            .execute(request("расскажи что-нибудь интересное про космос"))

        assertEquals("Облачный ответ", (result as ExecutionResult.Success).text)
        assertEquals(0, local.forcedCalls)
    }

    @Test
    fun `flash with an unreachable server is an error, not a phone answer`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val cloud = FakeCloudAi(response = Resource.Error(java.net.ConnectException("failed to connect")))
        val result = buildEngine(localAi = local, cloudAi = cloud, choice = AiModelChoice.CLOUD)
            .execute(request("расскажи что-нибудь интересное про космос"))

        assertTrue(result.toString(), result is ExecutionResult.Error)
        assertEquals(0, local.forcedCalls)
    }

    @Test
    fun `phone without network answers a web question with the phone model`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val cloud = FakeCloudAi(available = false)
        val result = buildEngine(localAi = local, cloudAi = cloud)
            .execute(request("как называется фильм про стива джобса", requiresWeb = true))

        assertEquals(ExecutionType.LOCAL_AI, (result as ExecutionResult.Success).executionType)
        assertEquals(0, cloud.calls)
    }

    // ------------------- без связи: файл и действие не достаются модели на телефоне (22.12)

    @Test
    fun `a file without the cloud gets an honest answer, not the phone model`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Привет, Slide!"))
        val cloud = FakeCloudAi(response = Resource.Error(java.net.ConnectException("failed to connect")))
        val text = com.omnix.assistant.domain.files.ChatAttachmentCodec.encode("a.pptx", "Slide 1", "Как тебе?")
        val result = buildEngine(localAi = local, cloudAi = cloud).execute(request(text))

        assertTrue(result.toString(), result is ExecutionResult.Error)
        assertTrue((result as ExecutionResult.Error).message.contains("Файлы и фото разбирает облако"))
        assertEquals(0, local.forcedCalls)
    }

    @Test
    fun `an unknown action without the cloud gets an honest answer, not the phone model`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Привет! Чем могу помочь?"))
        val cloud = FakeCloudAi(response = Resource.Error(java.io.InterruptedIOException("timeout")))
        val result = buildEngine(localAi = local, cloudAi = cloud).execute(request("закажи такси до аэропорта"))

        assertTrue(result.toString(), result is ExecutionResult.Error)
        assertTrue((result as ExecutionResult.Error).message.contains("мне нужно облако"))
        assertEquals(0, local.forcedCalls)
    }

    @Test
    fun `call timeout counts as an unreachable server`() = runBlocking {
        val local = ForcedLocalAi(LocalAiOutcome.Handled("Локальный ответ"))
        val cloud = FakeCloudAi(response = Resource.Error(java.io.InterruptedIOException("timeout")))
        val result = buildEngine(localAi = local, cloudAi = cloud)
            .execute(request("расскажи что-нибудь интересное про космос"))

        assertEquals(ExecutionType.LOCAL_AI, (result as ExecutionResult.Success).executionType)
    }

    @Test
    fun `dropped connection is retried once`() = runBlocking {
        val cloud = FlakyCloudAi(java.net.SocketException("Connection reset"))
        val result = buildEngine(cloudAi = cloud).execute(request("расскажи что-нибудь интересное про космос", source = RequestSource.CHAT))

        assertEquals("Облачный ответ", (result as ExecutionResult.Success).text)
        assertEquals(2, cloud.calls)
    }

    /** Отказ модели звучал сразу, а точный ответ облака, пришедший следом, уже молчал. */
    @Test
    fun `the phone does not refuse aloud while the cloud is still answering`() = runBlocking {
        val said = mutableListOf<String>()
        val phone = object : LocalAiExecutor {
            override val hasWebCapability = false
            override suspend fun tryHandle(request: ExecutionRequest): LocalAiOutcome {
                if (!request.localOnly) return LocalAiOutcome.Uncertain
                val refusal = ApiErrorTexts.Russian.local(ApiErrorTexts.Local.LOCAL_FACTS_NEED_CLOUD)
                request.onSentence?.invoke(refusal)
                return LocalAiOutcome.Handled(refusal)
            }
        }
        val result = buildEngine(localAi = phone, cloudAi = PausingCloud(paris, delayMs = 500), config = quickSilence)
            .execute(capital.copy(onSentence = { said += it }))
        assertEquals("Париж", (result as ExecutionResult.Success).text)
        assertEquals(emptyList<String>(), said)
    }

    /** Первый запрос обрывается, второй проходит. */
    private class FlakyCloudAi(private val failure: java.io.IOException) : CloudAiExecutor {
        var calls = 0
            private set

        override fun isAvailable(): Boolean = true

        override suspend fun complete(request: ExecutionRequest): Resource<String> {
            calls++
            return if (calls == 1) Resource.Error(failure) else Resource.Success("Облачный ответ")
        }
    }
}
