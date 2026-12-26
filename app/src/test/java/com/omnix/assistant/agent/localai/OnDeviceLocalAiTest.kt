package com.omnix.assistant.agent.localai

import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.agent.decision.ExecutionRequest
import com.omnix.assistant.agent.decision.PrivacyLevel
import com.omnix.assistant.agent.decision.RequestSource
import com.omnix.assistant.core.dispatcher.CoroutineDispatchers
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Этап 2 — unit-тесты локального AI-слоя.
 *
 * Проверяется логика решения и классификации исходов БЕЗ MediaPipe и без
 * реальной модели: runtime и model manager заменены управляемыми дублёрами.
 */
class OnDeviceLocalAiTest {

    // ------------------------------------------------------------------ fakes

    private class TestDispatchers(
        private val dispatcher: CoroutineDispatcher
    ) : CoroutineDispatchers {
        override val main: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
        override val unconfined: CoroutineDispatcher = dispatcher
    }

    private class FakeRuntime(
        private val response: String = "Локальный ответ",
        private val throwOnGenerate: Throwable? = null,
        private val delayMs: Long = 0L
    ) : LocalModelRuntime {
        override val runtimeId: String = "fake-runtime"

        val calls = AtomicInteger(0)
        val cancelled = AtomicBoolean(false)
        var lastPrompt: String? = null
            private set
        var lastConfig: GenerationConfig? = null
            private set

        override suspend fun generate(
            prompt: String,
            config: GenerationConfig,
            onToken: ((String) -> Unit)?
        ): LocalGeneration {
            calls.incrementAndGet()
            lastPrompt = prompt
            lastConfig = config

            throwOnGenerate?.let { throw it }

            if (delayMs > 0) {
                try {
                    delay(delayMs)
                } catch (e: CancellationException) {
                    cancelled.set(true)
                    throw e
                }
            }

            return LocalGeneration(
                text = response,
                metrics = InferenceMetrics(responseChars = response.length, latencyMs = 5)
            )
        }
    }

    private class FakeModelManager(
        private val runtime: LocalModelRuntime?,
        override var state: LocalModelState = LocalModelState.Ready("fake", 10),
        private val throwOnInit: Throwable? = null
    ) : LocalModelManager {
        val initCalls = AtomicInteger(0)

        override val stateFlow: StateFlow<LocalModelState>
            get() = MutableStateFlow(state)

        override suspend fun initialize(): LocalModelState {
            initCalls.incrementAndGet()
            throwOnInit?.let { throw it }
            return state
        }

        override fun isReady(): Boolean = runtime != null

        override suspend fun runtimeOrNull(): LocalModelRuntime? {
            initCalls.incrementAndGet()
            throwOnInit?.let { throw it }
            return runtime
        }

        override suspend fun ensureModel(): LocalModelState = state

        override fun cancelDownload() = Unit

        override suspend fun deleteModel(): LocalModelState = state

        override suspend fun unload() = Unit
    }

    private fun buildLocalAi(
        manager: LocalModelManager,
        dispatcher: CoroutineDispatcher = Dispatchers.Default
    ) = OnDeviceLocalAi(
        modelManager = manager,
        promptBuilder = OmniLocalPromptBuilder(),
        dispatchers = TestDispatchers(dispatcher)
    )

    private fun request(
        text: String = "Что значит квантовая запутанность?",
        source: RequestSource = RequestSource.VOICE,
        requiresWeb: Boolean = false,
        requiresDeviceControl: Boolean = false,
        privacy: PrivacyLevel = PrivacyLevel.NORMAL
    ) = ExecutionRequest(
        text = text,
        source = source,
        requiresWeb = requiresWeb,
        requiresDeviceControl = requiresDeviceControl,
        privacyLevel = privacy
    )

    // ------------------------------------------------------------------ tests

    /** Базовый путь: запрос → LocalAi → Success. */
    @Test
    fun `knowledge question is answered locally`() = runBlocking {
        val runtime = FakeRuntime("Это квантовая корреляция двух частиц.")
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request())

        assertTrue("Ожидался Success, получено: $result", result is LocalAiResult.Success)
        assertEquals("Это квантовая корреляция двух частиц.", (result as LocalAiResult.Success).text)
        assertEquals(1, runtime.calls.get())
    }

    /** requiresWeb = true → Unsupported, инференс не запускается. */
    @Test
    fun `web request is unsupported and never reaches runtime`() = runBlocking {
        val runtime = FakeRuntime()
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("Какая сегодня цена биткоина", requiresWeb = true))

        assertTrue(result is LocalAiResult.Unsupported)
        assertEquals("Модель не должна вызываться", 0, runtime.calls.get())
    }

    /** Device-команда → Unsupported: локальная модель не управляет устройством. */
    @Test
    fun `device control request is unsupported`() = runBlocking {
        val runtime = FakeRuntime()
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("Открой Telegram", requiresDeviceControl = true))

        assertTrue(result is LocalAiResult.Unsupported)
        assertEquals(0, runtime.calls.get())
    }

    /** PRIVATE обрабатывается локально — в этом смысл локальной модели. */
    @Test
    fun `private request is processed locally`() = runBlocking {
        val runtime = FakeRuntime("Отвечаю локально.")
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(
            request("Мои личные заметки о здоровье", privacy = PrivacyLevel.PRIVATE)
        )

        assertTrue("PRIVATE должен обрабатываться локально: $result", result is LocalAiResult.Success)
        assertEquals(1, runtime.calls.get())
    }

    /** Исключение runtime → Error (а не падение и не Unsupported). */
    @Test
    fun `runtime exception becomes error`() = runBlocking {
        val runtime = FakeRuntime(throwOnGenerate = IllegalStateException("native crash"))
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request())

        assertTrue("Ожидался Error, получено: $result", result is LocalAiResult.Error)
        val message = (result as LocalAiResult.Error).message
        assertTrue("Не должно быть деталей исключения: $message", !message.contains("native crash"))
    }

    /** Модель не установлена → Unsupported (движок уйдёт в облако). */
    @Test
    fun `missing model yields unsupported not error`() = runBlocking {
        val manager = FakeModelManager(
            runtime = null,
            state = LocalModelState.NotInstalled("/data/.../Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task")
        )
        val localAi = buildLocalAi(manager)

        val result = localAi.execute(request())

        assertTrue("Отсутствие модели — не ошибка: $result", result is LocalAiResult.Unsupported)
    }

    /**
     * Провал инициализации модели — не приговор запросу (решение владельца
     * 2026-09-21): FailedToFallback с причиной, движок уйдёт в облако
     * и сообщит пользователю про офлайн-версию.
     */
    @Test
    fun `model initialization failure falls back with reason`() = runBlocking {
        val manager = FakeModelManager(
            runtime = null,
            state = LocalModelState.Failed("UnsatisfiedLinkError")
        )
        val localAi = buildLocalAi(manager)

        val result = localAi.execute(request())

        assertTrue("Ожидался FailedToFallback, получено: $result", result is LocalAiResult.FailedToFallback)
        assertEquals("UnsatisfiedLinkError", (result as LocalAiResult.FailedToFallback).reason)
    }

    /**
     * Провал инициализации — не приговор запросу (решение владельца
     * 2026-09-21): FailedToFallback, движок уйдёт в облако и сообщит
     * пользователю про офлайн-версию.
     */
    @Test
    fun `initialization exception falls back to cloud`() = runBlocking {
        val manager = FakeModelManager(
            runtime = null,
            throwOnInit = OutOfMemoryError("no memory").let { IllegalStateException(it) }
        )
        val localAi = buildLocalAi(manager)

        val result = localAi.execute(request())

        assertTrue("Ожидался FailedToFallback (уход в облако), получено: $result", result is LocalAiResult.FailedToFallback)
    }

    /**
     * Недостаточно RAM — ОЖИДАЕМОЕ состояние слабого устройства, а не сбой:
     * Unsupported (движок уйдёт в Cloud AI), а не Error. Регрессия бага
     * «Model failed to initialize: Недостаточно свободной RAM», при котором
     * чат показывал ошибку вместо ответа.
     */
    @Test
    fun `insufficient ram yields unsupported and falls back to cloud`() = runBlocking {
        val manager = FakeModelManager(
            runtime = null,
            state = LocalModelState.InsufficientMemory(requiredMb = 1536)
        )
        val localAi = buildLocalAi(manager)

        val result = localAi.execute(request())

        assertTrue("Ожидался Unsupported (уход в Cloud AI), получено: $result", result is LocalAiResult.Unsupported)
    }

    /** Пустой ответ модели — это Error, а не «успех с пустотой». */
    @Test
    fun `empty model output is an error`() = runBlocking {
        val localAi = buildLocalAi(FakeModelManager(FakeRuntime("   ")))

        val result = localAi.execute(request())

        assertTrue(result is LocalAiResult.Error)
    }

    /** Слишком длинный вход не отдаётся 1B-модели. */
    @Test
    fun `overly long input is unsupported`() = runBlocking {
        val runtime = FakeRuntime()
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("а".repeat(5000)))

        assertTrue(result is LocalAiResult.Unsupported)
        assertEquals(0, runtime.calls.get())
    }

    @Test
    fun `complex normal request is escalated but equally complex private request stays local`() = runBlocking {
        val complex = "Проанализируй подробно договор аренды, выдели юридические и финансовые риски, " +
            "сравни варианты расторжения и предложи улучшенную редакцию каждого спорного пункта."

        val normalRuntime = FakeRuntime()
        val normal = buildLocalAi(FakeModelManager(normalRuntime)).execute(request(complex))
        assertTrue(normal is LocalAiResult.Unsupported)
        assertEquals(0, normalRuntime.calls.get())

        val privateRuntime = FakeRuntime("Локальный приватный ответ")
        val privateResult = buildLocalAi(FakeModelManager(privateRuntime)).execute(
            request(complex, privacy = PrivacyLevel.PRIVATE)
        )
        assertTrue(privateResult is LocalAiResult.Success)
        assertEquals(1, privateRuntime.calls.get())
    }

    /** Отмена корутины прерывает инференс и не превращается в Error. */
    @Test
    fun `cancellation propagates and stops inference`() = runBlocking {
        val runtime = FakeRuntime(delayMs = 10_000)
        val localAi = buildLocalAi(FakeModelManager(runtime))
        val started = java.util.concurrent.CountDownLatch(1)
        var caught: Throwable? = null

        val job = launch(Dispatchers.Default) {
            try {
                started.countDown()
                localAi.execute(request())
            } catch (e: CancellationException) {
                caught = e
            }
        }

        // Дожидаемся реального старта генерации, затем отменяем.
        started.await()
        while (runtime.calls.get() == 0) Thread.sleep(5)
        job.cancelAndJoin()

        assertEquals("Генерация должна была начаться", 1, runtime.calls.get())
        assertTrue("Инференс должен быть отменён", runtime.cancelled.get())
        assertTrue("CancellationException должен пробрасываться", caught is CancellationException)
    }

    /** Голос получает более короткий бюджет токенов, чем чат. */
    @Test
    fun `voice requests use shorter generation budget than chat`() = runBlocking {
        val voiceRuntime = FakeRuntime()
        buildLocalAi(FakeModelManager(voiceRuntime)).execute(request(source = RequestSource.VOICE))

        val chatRuntime = FakeRuntime()
        buildLocalAi(FakeModelManager(chatRuntime)).execute(request(source = RequestSource.CHAT))

        val voiceTokens = voiceRuntime.lastConfig!!.maxTokens
        val chatTokens = chatRuntime.lastConfig!!.maxTokens
        assertTrue("voice=$voiceTokens должен быть < chat=$chatTokens", voiceTokens < chatTokens)
    }

    /** Промпт содержит запреты на device-действия и на выдумывание из сети. */
    /** Скриншот 26.12: «привет» → «Привет, Осман! Я приду.» — модель приняла справку из памяти за разговор. */
    @Test
    fun `a greeting is answered without the memory`() {
        val memory = "Из прошлых разговоров: «Напиши Осману привет, я приду»"
        fun prompt(text: String) = OmniLocalPromptBuilder().build(request(text).copy(memoryContext = memory, localOnlyMemoryContext = memory))
        assertFalse(prompt("привет").contains("Осману"))
        assertTrue(prompt("привет, что я просил написать Осману?").contains("Осману"))
    }

    @Test
    fun `prompt instructs model not to fake actions or web data`() {
        val prompt = OmniLocalPromptBuilder().build(request("тест"))

        assertTrue(prompt.contains("НЕ управляешь устройством"))
        assertTrue("Модель на телефоне тоже знает, кто её создал", prompt.contains("Тебя создала команда OMNIX"))
        assertTrue(prompt.contains("НЕТ доступа в интернет"))
        assertTrue("Текст запроса должен попасть в промпт", prompt.contains("тест"))
        assertTrue("Должен быть ChatML-шаблон Qwen", prompt.contains("<|im_start|>user"))
        assertTrue("Должен быть system-блок", prompt.contains("<|im_start|>system"))
        assertTrue("Промпт должен заканчиваться ходом ассистента", prompt.trimEnd().endsWith("<|im_start|>assistant"))
    }

    /** 26.12: правила занимали 2000 знаков из 2700, и модель читала их заново перед каждым ответом. */
    @Test
    fun `the rules are short unless the question is about OMNIX`() {
        fun prompt(text: String) = OmniLocalPromptBuilder().build(request(text))
        for (question in listOf("посоветуй фильм на вечер", "привет", "как дела", "расскажи сказку")) {
            assertTrue("$question: ${prompt(question).length}", prompt(question).length < 750)
        }
        for (question in listOf("что ты умеешь?", "удали мою память", "у тебя есть доступ к моим сообщениям?", "what can you do?")) {
            assertTrue(question, prompt(question).contains(AppConstants.IDENTITY_PROMPT_SHORT))
        }
    }

    @Test
    fun `the model is loaded ahead and a failure waits for the question`() = runBlocking {
        val manager = FakeModelManager(FakeRuntime())
        buildLocalAi(manager).getReady()
        assertEquals(1, manager.initCalls.get())
        buildLocalAi(FakeModelManager(null, throwOnInit = IllegalStateException("no memory"))).getReady()
    }

    /** Инференс не должен идти на Main-потоке. */
    private val musk = listOf(
        Message(role = MessageRole.USER, text = "кто такой Илон Маск"),
        Message(role = MessageRole.ASSISTANT, text = "Илон Маск — предприниматель, глава Tesla и SpaceX.")
    )

    /** Владелец 25.12: «а локал ии понимает?» Модель на телефоне прошлых реплик не видела. */
    @Test
    fun `the phone model sees the previous exchange when the question leans on it`() {
        fun prompt(text: String, history: List<Message> = musk) = OmniLocalPromptBuilder().build(request(text).copy(history = history))

        for (followUp in listOf("а чем он занимается?", "почему?", "а подробнее")) {
            val built = prompt(followUp)
            assertTrue(followUp, built.indexOf("кто такой Илон Маск") in 0 until built.indexOf("глава Tesla"))
            assertTrue(followUp, built.indexOf("глава Tesla") < built.lastIndexOf(followUp))
        }
        assertFalse("отдельный вопрос", prompt("посоветуй книгу на вечер").contains("Илон Маск"))
        assertFalse("ответа ещё не было", prompt("а чем он занимается?", musk.take(1)).contains("Илон Маск"))
    }

    @Test
    fun `the prompt leaves room for the answer`() {
        val memory = (1..30).joinToString("\n") { "- запись номер $it: любит гулять вечером у моря" }
        val long = musk.map { it.copy(text = it.text.repeat(20)) }
        for (history in listOf(emptyList(), long)) {
            val built = OmniLocalPromptBuilder().build(request("а что он любит?").copy(history = history, memoryContext = memory))
            assertTrue("${built.length}", built.length <= 2800)
            assertTrue("первая запись на месте", built.contains("запись номер 1: любит гулять вечером у моря"))
            assertFalse("последняя не поместилась", built.contains("запись номер 30"))
        }
    }

    @Test
    fun `inference does not run on main dispatcher`() = runBlocking {
        val threadNames = mutableListOf<String>()
        val runtime = object : LocalModelRuntime {
            override val runtimeId = "thread-probe"
            override suspend fun generate(
                prompt: String,
                config: GenerationConfig,
                onToken: ((String) -> Unit)?
            ): LocalGeneration {
                threadNames += Thread.currentThread().name
                return LocalGeneration("ok", InferenceMetrics())
            }
        }

        // default = отдельный пул, main здесь намеренно другой диспетчер.
        val dispatchers = object : CoroutineDispatchers {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
        }

        val localAi = OnDeviceLocalAi(
            modelManager = FakeModelManager(runtime),
            promptBuilder = OmniLocalPromptBuilder(),
            dispatchers = dispatchers
        )

        withContext(Dispatchers.Unconfined) {
            localAi.execute(request())
        }

        assertEquals(1, threadNames.size)
        assertTrue(
            "Инференс ушёл не в фоновый пул: ${threadNames.first()}",
            threadNames.first().contains("DefaultDispatcher") ||
                threadNames.first().contains("worker")
        )
    }

    /**
     * Пока модель качается — запрос НЕ ждёт и НЕ падает: Unsupported
     * спокойно уводит движок в Cloud AI.
     */
    @Test
    fun `downloading model declines to cloud instead of failing`() = runBlocking {
        val manager = FakeModelManager(
            runtime = null,
            state = LocalModelState.Downloading(
                progressPercent = 42,
                downloadedBytes = 42L,
                totalBytes = 100L
            )
        )
        val result = buildLocalAi(manager).execute(request())

        assertTrue("Ожидался Unsupported, получен $result", result is LocalAiResult.Unsupported)
        assertTrue(
            "Причина должна содержать прогресс",
            (result as LocalAiResult.Unsupported).reason.contains("42%")
        )
    }

    /** Провал загрузки — тоже Unsupported (повтор из настроек), а не Error. */
    @Test
    fun `failed download declines to cloud instead of failing`() = runBlocking {
        val manager = FakeModelManager(
            runtime = null,
            state = LocalModelState.DownloadFailed("Недостаточно места на устройстве")
        )
        val result = buildLocalAi(manager).execute(request())

        assertTrue("Ожидался Unsupported, получен $result", result is LocalAiResult.Unsupported)
    }

    // ------------------------------------------------- streaming (§13 ТЗ)

    /**
     * Рантайм, эмулирующий MediaPipe: шлёт дельты в onToken по одной, затем
     * возвращает склеенный текст. suspendAfter = индекс токена, после
     * которого генерация «зависает» до отмены (для теста barge-in).
     */
    private fun streamingRuntime(
        tokens: List<String>,
        suspendAfter: Int = -1
    ) = object : LocalModelRuntime {
        override val runtimeId = "streaming-fake"
        override suspend fun generate(
            prompt: String,
            config: GenerationConfig,
            onToken: ((String) -> Unit)?
        ): LocalGeneration {
            tokens.forEachIndexed { i, token ->
                onToken?.invoke(token)
                if (i == suspendAfter) delay(10_000)
            }
            return LocalGeneration(
                text = tokens.joinToString(""),
                metrics = InferenceMetrics()
            )
        }
    }

    /** Фрагменты токенов собираются в предложения; полный текст цел. */
    @Test
    fun `streaming emits sentences while full text stays intact`() = runBlocking {
        val sentences = mutableListOf<String>()
        val runtime = streamingRuntime(listOf("Пер", "вое предло", "жение. ", "Вто", "рое!"))
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("расскажи").copy(onSentence = sentences::add))

        assertTrue("Ожидался Success, получено: $result", result is LocalAiResult.Success)
        assertEquals("Первое предложение. Второе!", (result as LocalAiResult.Success).text)
        assertEquals(listOf("Первое предложение.", "Второе!"), sentences)
    }

    /** Хвост без точки озвучивается через flush, а не теряется. */
    @Test
    fun `streaming flushes tail without terminator`() = runBlocking {
        val sentences = mutableListOf<String>()
        val runtime = streamingRuntime(listOf("Одно. ", "Хвост"))
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("тест").copy(onSentence = sentences::add))

        assertTrue(result is LocalAiResult.Success)
        assertEquals(listOf("Одно.", "Хвост"), sentences)
    }

    /** Отмена mid-stream: сказанное остаётся, недосказанное не договаривается. */
    @Test
    fun `cancellation mid-stream drops unspoken remainder`() = runBlocking {
        // Потокобезопасный список: onToken приходит с потока генерации.
        val sentences = java.util.concurrent.CopyOnWriteArrayList<String>()
        val runtime = streamingRuntime(listOf("Первое. ", "Втор"), suspendAfter = 1)
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val job = launch(Dispatchers.Default) {
            try {
                localAi.execute(request("тест").copy(onSentence = sentences::add))
            } catch (e: CancellationException) {
                // Ожидаемо: barge-in.
            }
        }

        // Ждём первое озвученное предложение, затем рвём генерацию.
        var spins = 0
        while (sentences.isEmpty() && spins++ < 1000) delay(5)
        job.cancelAndJoin()

        assertEquals(listOf("Первое."), sentences.toList())
    }

    /** Без onSentence стрим не включается: onToken=null, но текст цел. */
    @Test
    fun `no callback means no streaming but full text returned`() = runBlocking {
        var tokenCallbackSeen: ((String) -> Unit)? = null
        val runtime = object : LocalModelRuntime {
            override val runtimeId = "probe-fake"
            override suspend fun generate(
                prompt: String,
                config: GenerationConfig,
                onToken: ((String) -> Unit)?
            ): LocalGeneration {
                tokenCallbackSeen = onToken
                return LocalGeneration("А. Б.", InferenceMetrics())
            }
        }
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("тест"))

        assertTrue(result is LocalAiResult.Success)
        assertEquals("А. Б.", (result as LocalAiResult.Success).text)
        assertEquals("onToken должен быть null без подписчика", null, tokenCallbackSeen)
    }

    // ------------------------------------- негодный ответ офлайн-модели (14.12)

    /** «Иди нахуй» → модель повторила: в режиме «только телефон» — спокойная фраза. */
    @Test
    fun `rude echo is replaced with a calm reply when on-device only`() = runBlocking {
        val localAi = buildLocalAi(FakeModelManager(FakeRuntime("Иди нахуй.")))

        val result = localAi.execute(request("Иди нахуй").copy(localOnly = true))

        assertTrue("Ожидался Success, получено: $result", result is LocalAiResult.Success)
        assertEquals("Давайте без грубостей. Чем могу помочь?", (result as LocalAiResult.Success).text)
    }

    /** Повтор вопроса без мата — «не понял», а не повтор. */
    @Test
    fun `plain echo becomes not understood when on-device only`() = runBlocking {
        val localAi = buildLocalAi(FakeModelManager(FakeRuntime("Как дела у Марса?")))

        val result = localAi.execute(request("как дела у марса").copy(localOnly = true))

        assertEquals(
            "Не совсем понял. Скажите, пожалуйста, по-другому.",
            (result as LocalAiResult.Success).text
        )
    }

    /** Облако разрешено — негодный ответ отдаём облаку. */
    @Test
    fun `unusable reply goes to the cloud when allowed`() = runBlocking {
        val localAi = buildLocalAi(FakeModelManager(FakeRuntime("Сам такой, бля.")))

        val result = localAi.execute(request("ты тупой"))

        assertTrue("Ожидался Unsupported, получено: $result", result is LocalAiResult.Unsupported)
    }

    /** Мат не уходит в голос; озвучено только нормальное предложение. */
    @Test
    fun `profane sentence is never spoken while streaming`() = runBlocking {
        val sentences = mutableListOf<String>()
        val runtime = streamingRuntime(listOf("Хорошо. ", "Иди нахуй."))
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("скажи что-нибудь").copy(onSentence = sentences::add))

        assertEquals(listOf("Хорошо."), sentences)
        assertEquals("Хорошо.", (result as LocalAiResult.Success).text)
    }

    /** Приветствие на приветствие — нормальный ответ, не повтор. */
    @Test
    fun `greeting answered with a greeting is fine`() = runBlocking {
        val localAi = buildLocalAi(FakeModelManager(FakeRuntime("Привет!")))

        val result = localAi.execute(request("Привет").copy(localOnly = true))

        assertEquals("Привет!", (result as LocalAiResult.Success).text)
    }

    /** Мат в реплике: модель не запускается, сразу спокойная фраза (скриншот 14.12, 19:32). */
    @Test
    fun `rude request skips the model when on-device only`() = runBlocking {
        val runtime = FakeRuntime("Мне создала команда OMNIX.")
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("Иди нахуй я ебал твою команду").copy(localOnly = true))

        assertEquals("Давайте без грубостей. Чем могу помочь?", (result as LocalAiResult.Success).text)
        assertEquals("модель не должна запускаться", null, runtime.lastPrompt)
    }

    /** Мат при разрешённом облаке — отвечает облако, модель не запускается. */
    @Test
    fun `rude request goes to the cloud when allowed`() = runBlocking {
        val runtime = FakeRuntime("Мне создала команда OMNIX.")
        val localAi = buildLocalAi(FakeModelManager(runtime))

        val result = localAi.execute(request("иди нахуй"))

        assertTrue("Ожидался Unsupported, получено: $result", result is LocalAiResult.Unsupported)
        assertEquals(null, runtime.lastPrompt)
    }

    /** «Меня создала команда OMNIX» не к месту — «не понял» (скриншот 14.12, 19:32). */
    @Test
    fun `identity reply to an unrelated request becomes not understood`() = runBlocking {
        val localAi = buildLocalAi(FakeModelManager(FakeRuntime("Меня создала команда OMNIX.")))

        val result = localAi.execute(request("Давай ты мне ответь также").copy(localOnly = true))

        assertEquals(
            "Не совсем понял. Скажите, пожалуйста, по-другому.",
            (result as LocalAiResult.Success).text
        )
    }

    /** На вопрос «кто тебя создал» фраза о команде OMNIX — правильный ответ. */
    @Test
    fun `identity reply to an identity question is fine`() {
        listOf("Кто тебя создал?", "Омни, ты кто?", "Что такое OMNIX?", "Who made you?", "Seni kim döretdi?")
            .forEach {
                assertEquals(it, LocalReplyGuard.Verdict.OK, LocalReplyGuard.check(it, "Меня создала команда OMNIX."))
            }
        assertEquals(
            LocalReplyGuard.Verdict.OFF_TOPIC,
            LocalReplyGuard.check("Омни, поставь будильник", "Меня создала команда OMNIX.")
        )
    }

    @Test
    fun `guard does not flag ordinary words`() {
        listOf("Небо сегодня ясное.", "Сукно для стола.", "Не оскорбляй меня.", "Ребята, хлеб и ябеда.", "Оставь себе.", "Ухудшение погоды.")
            .forEach { assertEquals(it, LocalReplyGuard.Verdict.OK, LocalReplyGuard.check("вопрос", it)) }
    }
}
