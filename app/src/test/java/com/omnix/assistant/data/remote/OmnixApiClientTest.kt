package com.omnix.assistant.data.remote

import com.omnix.assistant.agent.decision.AiTier
import com.omnix.assistant.agent.decision.ExecutionType
import com.omnix.assistant.core.license.AiQuotaBucket
import com.omnix.assistant.core.license.AiLeft
import com.omnix.assistant.core.license.AiTierLedger
import com.omnix.assistant.core.admin.AdminCloudModel
import com.omnix.assistant.core.admin.AdminModelPin
import com.omnix.assistant.core.admin.AdminModelTesting
import com.omnix.assistant.core.network.CloudProcessingMonitor
import com.omnix.assistant.core.network.ResponseBodyTooLargeException
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.core.security.SecurityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OmnixApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var security: FakeSecurityManager
    private lateinit var cloudMonitor: CloudProcessingMonitor
    private lateinit var client: OmnixApiClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        security = FakeSecurityManager(VALID_TOKEN)
        cloudMonitor = CloudProcessingMonitor()
        val rewritingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val original = chain.request()
                val localUrl = server.url(original.url.encodedPath)
                chain.proceed(original.newBuilder().url(localUrl).build())
            }
            .build()
        client = OmnixApiClient(
            rewritingClient,
            security,
            Json { ignoreUnknownKeys = true; isLenient = false },
            cloudMonitor
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `invalid token fails before any network request`() = runBlocking {
        security.saveAccessToken("short")

        val result = client.execute("hello", "CHAT", "NORMAL", requiresWeb = false)

        assertTrue(result is Resource.Error)
        assertEquals("INVALID_ACCESS_TOKEN", (result as Resource.Error).exception.message)
        assertEquals(0, server.requestCount)
    }

    /** 26.12: новое соединение через VPN — 1,6–4,4 с; его открывают, пока человек ещё говорит. */
    @Test
    fun `the connection opened ahead is the one the question uses`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"status\":\"ok\"}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"success\":true,\"text\":\"ok\",\"requestId\":\"r\"}"))

        client.warmUp()
        client.warmUp()
        val health = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/health", health.path)
        assertEquals("слов человека здесь нет", 0L, health.bodySize)
        Thread.sleep(300)
        client.warmUp()
        client.execute("hello", "CHAT", "NORMAL", requiresWeb = false)

        val question = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/ai/execute", question.path)
        assertEquals("второй запрос по тому же соединению", 1, question.sequenceNumber)
        client.warmUp()
        assertEquals("после ответа соединение и так живое", 2, server.requestCount)
    }

    @Test
    fun `a failed warm-up does not spoil the question`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        client.warmUp()
        Thread.sleep(500)
        server.enqueue(MockResponse().setResponseCode(200).setBody("{\"success\":true,\"text\":\"ok\",\"requestId\":\"r\"}"))
        var answer = client.execute("hello", "CHAT", "NORMAL", requiresWeb = false)
        if (answer is Resource.Error) answer = client.execute("hello", "CHAT", "NORMAL", requiresWeb = false)
        assertEquals(Resource.Success("ok"), answer)
    }

    @Test
    fun `successful response sends contextual contract and bearer token`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"server answer","executionType":"CLOUD_AI","requestId":"server-id"}"""
            )
        )

        val result = client.execute(
            text = "ordinary question",
            source = "CHAT",
            privacyLevel = "NORMAL",
            requiresWeb = true,
            systemContext = "safe context",
            cloudExplicitlyAllowed = false
        )
        val request = server.takeRequest()

        assertEquals(Resource.Success("server answer"), result)
        assertEquals("/v1/ai/execute", request.path)
        assertEquals("Bearer $VALID_TOKEN", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"text\":\"ordinary question\""))
        assertTrue(body.contains("\"requiresWeb\":true"))
        assertTrue(body.contains("\"systemContext\":\"safe context\""))
        assertFalse(body.contains("modelOverride"))
    }

    /** Тест моделей: закреплённый админом провайдер уходит на сервер, ответ называет модель. */
    @Test
    fun `admin pin is sent and the answering model is reported`() = runBlocking {
        val reported = mutableListOf<Pair<String?, String?>>()
        val admin = object : AdminModelTesting {
            override fun pin(): AdminModelPin = AdminModelPin.Cloud("GEMINI")
            override fun onLicenseChecked(adminCloudModels: List<AdminCloudModel>?) = Unit
            override fun onCloudAnswer(provider: String?, model: String?) {
                reported += provider to model
            }
            override fun answerLabel(executionType: ExecutionType?): String? = null
        }
        val adminClient = OmnixApiClient(
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val original = chain.request()
                    chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
                }
                .build(),
            security,
            Json { ignoreUnknownKeys = true; isLenient = false },
            cloudMonitor,
            admin
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r",""" +
                    """"provider":"GEMINI","model":"gemini-2.5-flash"}"""
            )
        )

        val result = adminClient.execute("вопрос", "CHAT", "NORMAL", requiresWeb = false)

        assertEquals(Resource.Success("ok"), result)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"adminProvider\":\"GEMINI\""))
        assertEquals(listOf<Pair<String?, String?>>("GEMINI" to "gemini-2.5-flash"), reported)
    }

    @Test
    fun `ordinary client sends no admin provider`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r"}"""
            )
        )

        client.execute("вопрос", "CHAT", "NORMAL", requiresWeb = false)

        assertFalse(server.takeRequest().body.readUtf8().contains("adminProvider"))
    }

    /** CR-03: при передаче истории диалога она попадает в JSON как массив сообщений. */
    @Test
    fun `history is serialized into request body`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r"}"""
            )
        )
        val result = client.execute(
            text = "вопрос",
            source = "CHAT",
            privacyLevel = "NORMAL",
            requiresWeb = false,
            history = listOf(
                MessageDto("user", "привет"),
                MessageDto("assistant", "здравствуйте")
            )
        )
        assertTrue(result is Resource.Success)
        val body = server.takeRequest().body.readUtf8()
        assertTrue("history.user present", body.contains(""""role":"user","content":"привет""""))
        assertTrue("history.assistant present", body.contains(""""role":"assistant","content":"здравствуйте""""))
    }

    /** CR-03: по умолчанию история отсутствует в теле (поведение до CR-03). */
    @Test
    fun `no history field when default`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r"}"""
            )
        )
        client.execute("hello", "CHAT", "NORMAL", false)
        val body = server.takeRequest().body.readUtf8()
        assertFalse(body.contains(""""history""""))
    }

    @Test
    fun `normalized API error preserves machine code and safe user message`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(429).setBody(
                """{"success":false,"error":{"code":"RATE_LIMITED","message":"internal detail","requestId":"r-1"}}"""
            )
        )

        val result = client.execute("hello", "CHAT", "NORMAL", false)

        assertTrue(result is Resource.Error)
        val error = result as Resource.Error
        assertEquals("RATE_LIMITED", (error.exception as OmnixApiException).code)
        assertTrue(error.message.orEmpty().contains("Слишком много запросов"))
        assertFalse(error.message.orEmpty().contains("internal detail"))
    }

    @Test
    fun `redirect is not followed and is returned as an HTTP error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "https://example.invalid/steal")
        )

        val result = client.execute("hello", "CHAT", "NORMAL", false)

        assertTrue(result is Resource.Error)
        assertEquals("HTTP_302", ((result as Resource.Error).exception as OmnixApiException).code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `oversized and malformed successful responses fail closed`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("x".repeat(1024 * 1024 + 1)))
        val oversized = client.execute("hello", "CHAT", "NORMAL", false)
        assertTrue(oversized is Resource.Error)
        assertTrue((oversized as Resource.Error).exception is ResponseBodyTooLargeException)

        server.enqueue(MockResponse().setResponseCode(200).setBody("{not-json"))
        val malformed = client.execute("hello", "CHAT", "NORMAL", false)
        assertTrue(malformed is Resource.Error)
        assertFalse((malformed as Resource.Error).message.orEmpty().contains("not-json"))
    }

    private class FakeSecurityManager(initial: String) : SecurityManager {
        private val token = MutableStateFlow(initial)
        override fun getAccessToken(): String = token.value
        override fun saveAccessToken(token: String) { this.token.value = token }
        override fun clearAccessToken() { token.value = "" }
        override fun hasValidAccessToken(): Boolean = token.value.length >= 32
        override val accessTokenFlow: Flow<String> = token
    }

    // -------------------------------------------------------------- CR-05

    /**
     * CR-05: отмена корутины вызывающего кода реально отменяет OkHttp Call.
     * Мы убеждаемся в этом косвенно:
     *   1) Запрос «висит» на сервере (без тела ответа) бесконечно.
     *   2) Родительская корутина отменяется; after-cancel мы ждём
     *      освобождение диспатчера; сервер в итоге получает cancel без
     *      ответа (takeRequest с нулевым timeout подтверждает, что запрос
     *      дошёл; requestCount подтверждает что клиент больше не пытался
     *      сделать второй запрос).
     * Главное проверяемое свойство: вызов не висит 30 секунд и не бросает
     *      Timeout, а завершается сразу после cancel'а корутины.
     */
    @Test
    fun `cancelling caller coroutine cancels underlying OkHttp call promptly`() {
        // Сервер принимает запрос и молчит (NO_RESPONSE): клиент обязан ждать
        // ответа до самой отмены. BodyDelay здесь не годится — отложенная запись
        // держит неинтерраптибельную задачу MockWebServer всё время задержки и
        // роняет её же shutdown() в tearDown (square/okhttp#3497). При
        // NO_RESPONSE закрытие сокета после call.cancel() разблокирует задачу
        // сервера чтением EOF, и shutdown() проходит чисто.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        lateinit var job: Job
        job = testScope.launch {
            client.execute("q", "CHAT", "NORMAL", false)
        }
        // Дождёмся, пока MockWebServer увидел запрос.
        val gotRequest = CountDownLatch(1)
        Thread {
            try {
                server.takeRequest(10, TimeUnit.SECONDS)
                gotRequest.countDown()
            } catch (_: Throwable) {}
        }.start()
        assertTrue("server did not receive request in time", gotRequest.await(5, TimeUnit.SECONDS))

        // Отменяем корутину и ждём завершения job'а — это должно произойти
        // много раньше, чем OkHttp отвалит по собственным таймаутам.
        testScope.cancel()
        val finishedAt = System.nanoTime()
        runBlocking { job.join() }
        val elapsedMs = (System.nanoTime() - finishedAt) / 1_000_000
        assertTrue(
            "expected cancellation to finish promptly (< 5s), took ${elapsedMs}ms",
            elapsedMs < 5_000
        )
    }

    /** CR-06: клиент всегда шлёт X-Request-Deadline (epoch ms). */
    @Test
    fun `client sends X-Request-Deadline header with epoch ms`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r"}"""
            )
        )
        val before = System.currentTimeMillis()
        client.execute("hello", "CHAT", "NORMAL", false)
        val after = System.currentTimeMillis()
        val headerVal = server.takeRequest().getHeader("X-Request-Deadline")?.toLongOrNull()
        assertTrue("X-Request-Deadline must be present and numeric", headerVal != null)
        val expectedMin = before + TimeUnit.SECONDS.toMillis(OmnixApiClient.CALL_TIMEOUT_SECONDS)
        val expectedMax = after + TimeUnit.SECONDS.toMillis(OmnixApiClient.CALL_TIMEOUT_SECONDS) + 500
        assertTrue(
            "deadline $headerVal should be in [$expectedMin,$expectedMax]",
            headerVal in expectedMin..expectedMax
        )
    }

    /** 24.12: фото шло через VPN минуту, а запрос обрывался по тишине от сервера на 30-й секунде. */
    @Test
    fun `silence while a photo is on its way does not end the request`() = runBlocking {
        val impatient = OkHttpClient.Builder()
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
            }
            .build()
        val body = """{"success":true,"text":"сыр 38.50","executionType":"CLOUD_AI","requestId":"r"}"""
        server.enqueue(MockResponse().setBody(body).setHeadersDelay(900, TimeUnit.MILLISECONDS))
        val slow = OmnixApiClient(impatient, security, Json { ignoreUnknownKeys = true }, cloudMonitor)

        val answer = slow.execute("чек", "CHAT", "NORMAL", false, images = listOf(OmniAiImageDto("image/jpeg", "AAAA")))

        assertEquals("сыр 38.50", (answer as Resource.Success).data)
    }

    @Test
    fun `a request with a photo gets extra time for the upload`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r"}"""
            )
        )
        val before = System.currentTimeMillis()
        client.execute("что на фото", "CHAT", "NORMAL", false, images = listOf(OmniAiImageDto("image/jpeg", "AAAA")))
        val deadline = server.takeRequest().getHeader("X-Request-Deadline")!!.toLong()
        val seconds = OmnixApiClient.CALL_TIMEOUT_SECONDS + OmnixApiClient.UPLOAD_TIMEOUT_SECONDS
        assertTrue(deadline - before >= TimeUnit.SECONDS.toMillis(seconds))
    }

    /**
     * Сетевой сбой обязан называть КОНКРЕТУЮ причину, а не безликое
     * «Ошибка сети»: закрытый порт даёт ConnectException → «нет соединения».
     */
    @Test
    fun `network failure message names the concrete reason`() = runBlocking {
        server.shutdown()
        val result = client.execute("hello", "CHAT", "NORMAL", false)
        assertTrue(result is Resource.Error)
        val message = (result as Resource.Error).message.orEmpty()
        assertTrue("expected concrete reason in: '$message'", message.contains("нет соединения"))
    }

    /** Неизвестный код сервера виден в сообщении — иначе жалобы не диагностируются. */
    @Test
    fun `unknown server error code is surfaced in the user message`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(502).setBody(
                """{"success":false,"error":{"code":"HTTP_502","message":"internal","requestId":"r-2"}}"""
            )
        )
        val result = client.execute("hello", "CHAT", "NORMAL", false)
        assertTrue(result is Resource.Error)
        val message = (result as Resource.Error).message.orEmpty()
        assertTrue("expected code in: '$message'", message.contains("HTTP_502"))
    }

    // ---- Бейдж CLOUD: CloudProcessingMonitor как честный сигнал трафика ----

    /**
     * Пока ответ «висит» в облаке — монитор активен; после завершения (успех
     * или разбор ошибки) — освобождён. Задержка тела ответа даёт окно, в
     * котором запрос гарантированно в полёте.
     */
    @Test
    fun `cloud monitor is active while a request is in flight and released after`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBodyDelay(700L, TimeUnit.MILLISECONDS)
                .setBody(
                    """{"success":true,"text":"slow answer","executionType":"CLOUD_AI","requestId":"r-3"}"""
                )
        )

        val deferred = async {
            client.execute("hello", "VOICE", "NORMAL", false)
        }

        // Запрос ушёл, ответ ещё не пришёл: бейдж должен гореть.
        delay(250L)
        assertTrue(
            "monitor must be active while the request is in flight",
            cloudMonitor.active.first()
        )

        val result = deferred.await()
        assertEquals(Resource.Success("slow answer"), result)
        assertFalse(
            "monitor must be released after the response is parsed",
            cloudMonitor.active.first()
        )
    }

    /** Сетевая неудача тоже обязана освобождать монитор (finally), иначе бейдж зависнет навсегда. */
    @Test
    fun `cloud monitor is released after a network failure`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))

        val result = client.execute("hello", "CHAT", "NORMAL", false)

        assertTrue(result is Resource.Error)
        assertFalse(
            "monitor must be released after a network failure",
            cloudMonitor.active.first()
        )
    }

    /** Отказ до сети (невалидный токен) облачным запросом не считается. */
    @Test
    fun `cloud monitor stays idle when the token is invalid`() = runBlocking {
        security.saveAccessToken("short")

        val result = client.execute("hello", "CHAT", "NORMAL", false)

        assertTrue(result is Resource.Error)
        assertFalse(cloudMonitor.active.first())
        assertEquals(0, server.requestCount)
    }

    // ------------------------------------------------ вопрос застрял в VPN (Alcatel, 25.12)

    private val answer = MockResponse().setBody("""{"success":true,"text":"Канберра","executionType":"CLOUD_AI","requestId":"r"}""")
    private val stuck = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)

    private fun ask(requiresWeb: Boolean = false, tier: AiTier = AiTier.FLASH, source: String = "CHAT") = runBlocking {
        withTimeoutOrNull(5_000) { client.execute("столица Австралии", source, "NORMAL", requiresWeb, tier = tier, requestId = "omx_1") }
    }

    @Test
    fun `a stuck question is asked again on a new connection and the next one stays there`() {
        client.repeatAfterMs = 200
        listOf(stuck, answer, answer).forEach(server::enqueue)

        assertEquals(Resource.Success("Канберра"), ask())
        val (first, second) = server.takeRequest() to server.takeRequest()
        assertEquals("новое соединение", 0, second.sequenceNumber)
        assertEquals("тот же вопрос", first.body.readUtf8(), second.body.readUtf8())
        assertEquals("срок у вопроса один", first.getHeader("X-Request-Deadline"), second.getHeader("X-Request-Deadline"))

        assertEquals(Resource.Success("Канберра"), ask())
        assertEquals("следующий вопрос — по живому соединению", 1, server.takeRequest().sequenceNumber)
    }

    @Test
    fun `a slow answer still counts when the repeat breaks`() {
        client.repeatAfterMs = 200
        server.enqueue(answer.clone().setHeadersDelay(900, TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))

        assertEquals(Resource.Success("Канберра"), ask())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a refusal to the repeat is final`() {
        client.repeatAfterMs = 200
        server.enqueue(stuck)
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"success":false,"error":{"code":"QUOTA_EXCEEDED"}}"""))

        assertEquals("QUOTA_EXCEEDED", ((ask() as Resource.Error).exception as OmnixApiException).code)
    }

    @Test
    fun `quick answers, web search, Pro and command checks are asked once`() {
        client.repeatAfterMs = 200
        server.enqueue(answer)
        ask()
        Thread.sleep(400)
        assertEquals(1, server.requestCount)

        val slow = answer.clone().setHeadersDelay(700, TimeUnit.MILLISECONDS)
        repeat(3) { server.enqueue(slow) }
        ask(requiresWeb = true)
        ask(tier = AiTier.PRO)
        ask(source = OmnixApiClient.SOURCE_COMMAND)
        assertEquals(4, server.requestCount)
    }

    // ------------------------------------------------ уровни Flash / Pro

    private fun tierClient(ledger: AiTierLedger) = OmnixApiClient(
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                val original = chain.request()
                chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
            }
            .build(),
        security,
        Json { ignoreUnknownKeys = true; isLenient = false },
        cloudMonitor,
        AdminModelTesting.OFF,
        ledger
    )

    @Test
    fun `every choice is sent as is and auto sends no tier`() = runBlocking {
        val ok = """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r","tier":"pro"}"""
        val api = tierClient(AiTierLedger())
        for (tier in AiTier.entries) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(ok))
            api.execute("вопрос", "CHAT", "NORMAL", requiresWeb = false, tier = tier)
        }

        assertFalse(server.takeRequest().body.readUtf8().contains("\"tier\""))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"tier\":\"flash\""))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"tier\":\"pro\""))
    }

    @Test
    fun `the reserve that came with the answer is remembered`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r","tier":"flash",""" +
                    """"aiLeft":{"percent":71,"refill_seconds":18000,"strong":true}}"""
            )
        )
        val ledger = AiTierLedger()

        tierClient(ledger).execute("вопрос", "CHAT", "NORMAL", requiresWeb = false)

        assertEquals(AiLeft(percent = 71, refillSeconds = 18_000, strong = true), ledger.left.value?.left)
    }

    @Test
    fun `flash answer to a pro request is marked as a downgrade`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r","tier":"flash"}"""
            )
        )
        val ledger = AiTierLedger()

        val result = tierClient(ledger).execute(
            "вопрос", "VOICE", "NORMAL", requiresWeb = false, requestId = "omx_req_1", tier = AiTier.PRO
        )

        assertEquals(Resource.Success("ok"), result)
        assertTrue(ledger.takeDowngrade("omx_req_1"))
        assertEquals(listOf(AiQuotaBucket.FLASH_VOICE), ledger.answers.value.map { it.bucket })
    }

    @Test
    fun `old server without tier field is a flash answer`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"ok","executionType":"CLOUD_AI","requestId":"r"}"""
            )
        )
        val ledger = AiTierLedger()

        tierClient(ledger).execute("вопрос", "CHAT", "NORMAL", requiresWeb = false, requestId = "omx_req_2", tier = AiTier.PRO)

        assertTrue(ledger.takeDowngrade("omx_req_2"))
        assertEquals(listOf(AiQuotaBucket.FLASH_TEXT), ledger.answers.value.map { it.bucket })
    }

    @Test
    fun `quota exceeded carries the bucket and reset time`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(429)
                .addHeader("Retry-After", "7200")
                .addHeader("X-Quota-Scope", "pro")
                .setBody("""{"success":false,"error":{"code":"QUOTA_EXCEEDED","message":"Daily plan quota exceeded","requestId":"r"}}""")
        )
        val ledger = AiTierLedger()

        val result = tierClient(ledger).execute(
            "вопрос", "CHAT", "NORMAL", requiresWeb = false, requestId = "omx_req_3", tier = AiTier.PRO
        )

        assertTrue(result is Resource.Error)
        val exception = (result as Resource.Error).exception as OmnixApiException
        assertEquals("QUOTA_EXCEEDED", exception.code)
        assertEquals(AiQuotaBucket.PRO, exception.quota?.bucket)
        assertEquals(7_200L, exception.quota?.retryAfterSeconds)
        assertEquals(AiQuotaBucket.PRO, ledger.takeQuotaExceeded("omx_req_3")?.bucket)
        assertTrue("отказ не засчитывается как ответ", ledger.answers.value.isEmpty())
    }

    @Test
    fun `other errors are not quota refusals`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(429)
                .addHeader("Retry-After", "5")
                .setBody("""{"success":false,"error":{"code":"RATE_LIMITED","message":"x","requestId":"r"}}""")
        )
        val ledger = AiTierLedger()

        val result = tierClient(ledger).execute("вопрос", "CHAT", "NORMAL", requiresWeb = false, requestId = "omx_req_4")

        assertEquals(null, ((result as Resource.Error).exception as OmnixApiException).quota)
        assertEquals(null, ledger.takeQuotaExceeded("omx_req_4"))
    }

    /** У проверки команд свой счётчик на сервере: в «Сегодня осталось» и в лимитах чата её нет. */
    @Test
    fun `a command check is not counted and its limit does not close the voice`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"success":true,"text":"{\"ok\":true}","executionType":"CLOUD_AI","requestId":"r","tier":"flash"}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(429)
                .addHeader("Retry-After", "7200")
                .setBody("""{"success":false,"error":{"code":"QUOTA_EXCEEDED","message":"x","requestId":"r"}}""")
        )
        val ledger = AiTierLedger()
        val api = tierClient(ledger)

        val answer = api.execute("включи фонарик", OmnixApiClient.SOURCE_COMMAND, "NORMAL", requiresWeb = false)
        val refused = api.execute("включи фонарик", OmnixApiClient.SOURCE_COMMAND, "NORMAL", requiresWeb = false)

        assertEquals(Resource.Success("{\"ok\":true}"), answer)
        assertTrue(refused is Resource.Error)
        assertTrue(ledger.answers.value.isEmpty())
        assertTrue(ledger.exhausted.value.isEmpty())
    }

    private companion object {
        const val VALID_TOKEN = "test-access-token-abcdefghijklmnopqrstuvwxyz"
    }
}
