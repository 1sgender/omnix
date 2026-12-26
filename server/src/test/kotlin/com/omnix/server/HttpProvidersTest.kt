package com.omnix.server

import com.omnix.server.config.ProviderConfig
import com.omnix.server.provider.BaseHttpProvider
import com.omnix.server.provider.GeminiProvider
import com.omnix.server.provider.GroqProvider
import com.omnix.server.provider.HttpTransport
import com.omnix.server.provider.HttpTransportResponse
import com.omnix.server.provider.OpenRouterProvider
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.provider.ProviderId
import com.omnix.server.provider.ProviderMessage
import com.omnix.server.provider.ProviderRequest
import com.omnix.server.provider.ProviderResult
import com.omnix.server.provider.TransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpProvidersTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private data class Captured(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
        val connectTimeoutMs: Long,
        val requestTimeoutMs: Long
    )

    private class FakeTransport(
        private val response: HttpTransportResponse? = null,
        private val failure: Throwable? = null
    ) : HttpTransport {
        var captured: Captured? = null

        override suspend fun post(
            url: String,
            headers: Map<String, String>,
            body: String,
            connectTimeoutMs: Long,
            requestTimeoutMs: Long
        ): HttpTransportResponse {
            captured = Captured(url, headers, body, connectTimeoutMs, requestTimeoutMs)
            failure?.let { throw it }
            return response ?: error("no scripted response")
        }
    }

    private fun config(id: ProviderId, enabled: Boolean = true, key: String? = "secret") =
        ProviderConfig(
            id = id,
            enabled = enabled,
            priority = 1,
            apiKey = key,
            model = if (id == ProviderId.GEMINI) "gemini-test" else "oai-test",
            baseUrl = if (id == ProviderId.GEMINI) "https://gemini.invalid/models" else "https://oai.invalid/chat",
            connectTimeoutMs = 123,
            requestTimeoutMs = 456
        )

    private fun request() = ProviderRequest(
        requestId = "r-1",
        prompt = "hello",
        systemPrompt = "system rules",
        maxTokens = 77,
        temperature = 0.25
    )

    @Test
    fun `groq sends reasoning effort only to gpt-oss models`() = runBlocking {
        val ok = """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
        val req = request().copy(reasoningEffort = "low")

        val oss = FakeTransport(HttpTransportResponse(200, ok))
        GroqProvider(config(ProviderId.GROQ).copy(model = "openai/gpt-oss-120b"), oss, json).execute(req)
        val ossBody = json.parseToJsonElement(oss.captured!!.body).jsonObject
        assertEquals("low", ossBody["reasoning_effort"]!!.jsonPrimitive.content)

        val llama = FakeTransport(HttpTransportResponse(200, ok))
        GroqProvider(config(ProviderId.GROQ), llama, json).execute(req)
        assertFalse(json.parseToJsonElement(llama.captured!!.body).jsonObject.containsKey("reasoning_effort"))

        val plain = FakeTransport(HttpTransportResponse(200, ok))
        GroqProvider(config(ProviderId.GROQ).copy(model = "openai/gpt-oss-120b"), plain, json).execute(request())
        assertFalse(json.parseToJsonElement(plain.captured!!.body).jsonObject.containsKey("reasoning_effort"))
    }

    @Test
    fun `small groq model replaces the main one and is named in the answer`() = runBlocking {
        val ok = """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
        val transport = FakeTransport(HttpTransportResponse(200, ok))
        val req = request().copy(smallGroqModel = "openai/gpt-oss-20b", reasoningEffort = "low")

        val result = GroqProvider(config(ProviderId.GROQ), transport, json).execute(req) as ProviderResult.Success

        val body = json.parseToJsonElement(transport.captured!!.body).jsonObject
        assertEquals("openai/gpt-oss-20b", body["model"]!!.jsonPrimitive.content)
        assertEquals("low", body["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals("openai/gpt-oss-20b", result.model)
    }

    @Test
    fun `gpt-oss thoughts never reach the person`() = runBlocking {
        fun answer(text: String) = HttpTransportResponse(
            200, buildJsonObject { putJsonArray("choices") { addJsonObject { putJsonObject("message") { put("role", "assistant"); put("content", text) } } } }.toString()
        )
        val oss = config(ProviderId.GROQ).copy(model = "openai/gpt-oss-120b")
        val leaked = "User says \"угу\".We need to respond in Russian.Чем помочь?"

        val transport = FakeTransport(answer(leaked))
        val req = request().copy(history = listOf(ProviderMessage("user", "угу"), ProviderMessage("assistant", leaked)))
        val result = GroqProvider(oss, transport, json).execute(req) as ProviderResult.Success
        assertEquals("Чем помочь?", result.text)
        val sent = json.parseToJsonElement(transport.captured!!.body).jsonObject["messages"]!!.jsonArray
        assertEquals("Чем помочь?", sent[2].jsonObject["content"]!!.jsonPrimitive.content)

        val nothing = GroqProvider(oss, FakeTransport(answer("User says \"та\".We need to respond.")), json).execute(request())
        assertTrue((nothing as ProviderResult.Failure).detail.startsWith("empty completion"))
    }

    @Test
    fun `qwen on groq answers without reasoning`() = runBlocking {
        val transport = FakeTransport(HttpTransportResponse(200, """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""))
        val req = request().copy(smallGroqModel = "qwen/qwen3.8-27b", reasoningEffort = "low", jsonAnswer = true)

        GroqProvider(config(ProviderId.GROQ), transport, json).execute(req)

        val body = json.parseToJsonElement(transport.captured!!.body).jsonObject
        assertEquals("none", body["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals("json_object", body["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    /** У маленькой модели свой лимит: её 429 не отнимает ключ у основной. */
    @Test
    fun `a key exhausted by the small model still serves the main one`() = runBlocking {
        val used = mutableListOf<Pair<String, String>>()
        val transport = object : HttpTransport {
            override suspend fun post(
                url: String, headers: Map<String, String>, body: String, connectTimeoutMs: Long, requestTimeoutMs: Long
            ): HttpTransportResponse {
                val model = json.parseToJsonElement(body).jsonObject["model"]!!.jsonPrimitive.content
                used += headers.getValue("Authorization").removePrefix("Bearer ") to model
                return if (model == "small") HttpTransportResponse(429, "") else HttpTransportResponse(
                    200, """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
                )
            }
        }
        val provider = GroqProvider(config(ProviderId.GROQ).copy(apiKeys = listOf("k1", "k2")), transport, json)

        assertTrue(provider.execute(request().copy(smallGroqModel = "small")) is ProviderResult.Failure)
        assertTrue(provider.execute(request()) is ProviderResult.Success)
        assertTrue(provider.execute(request()) is ProviderResult.Success)

        assertEquals(listOf("k1" to "oai-test", "k2" to "oai-test"), used.filter { it.second != "small" })
    }

    @Test
    fun `groq includes history in system-user-assistant order`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
            )
        )
        val req = request().copy(
            history = listOf(
                ProviderMessage("user", "hi"),
                ProviderMessage("assistant", "hello"),
                ProviderMessage("user", "how are you")
            )
        )
        GroqProvider(config(ProviderId.GROQ), transport, json).execute(req)
        val body = json.parseToJsonElement(transport.captured!!.body).jsonObject
        val messages = body["messages"]!!.jsonArray
        // 1 system + 3 history + 1 current user = 5
        assertEquals(5, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("system rules", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("user", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hi", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("assistant", messages[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hello", messages[2].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("user", messages[3].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("how are you", messages[3].jsonObject["content"]!!.jsonPrimitive.content)
        // last = current prompt
        assertEquals("user", messages[4].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hello", messages[4].jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `groq trims history to 24 KB budget dropping oldest first`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
            )
        )
        val big = "x".repeat(5_000) // 5000 bytes in UTF-8 per message
        val req = request().copy(
            history = listOf(
                ProviderMessage("user", "first-$big"),
                ProviderMessage("assistant", "second-$big"),
                ProviderMessage("user", "third-$big"),
                ProviderMessage("assistant", "fourth-$big"),
                ProviderMessage("user", "fifth-$big"),
                ProviderMessage("assistant", "sixth-$big")
            )
        )
        GroqProvider(config(ProviderId.GROQ), transport, json).execute(req)
        val messages = json.parseToJsonElement(transport.captured!!.body)
            .jsonObject["messages"]!!.jsonArray
        // 1 system + latest history fits in 24KB + 1 current prompt
        // The first (oldest) message(s) must be dropped.
        val roleContents = messages.map {
            val c = it.jsonObject["content"]!!.jsonPrimitive.content
            c.take(15)
        }
        // "first-" must be gone
        assertTrue(roleContents.none { it.startsWith("first-") })
        // Latest history ("sixth-") must remain, and current prompt "hello" is last.
        assertTrue(roleContents.any { it.startsWith("sixth-") })
        assertEquals("hello", messages.last().jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `groq with empty history preserves old behavior (system + user)`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
            )
        )
        GroqProvider(config(ProviderId.GROQ), transport, json).execute(request())
        val messages = json.parseToJsonElement(transport.captured!!.body)
            .jsonObject["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("user", messages[1].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test
    fun `gemini maps assistant role to model and preserves history order`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}"""
            )
        )
        val req = request().copy(
            history = listOf(
                ProviderMessage("user", "hi"),
                ProviderMessage("assistant", "hello"),
                ProviderMessage("system", "be nice")
            )
        )
        GeminiProvider(config(ProviderId.GEMINI), transport, json).execute(req)
        val body = json.parseToJsonElement(transport.captured!!.body).jsonObject
        val contents = body["contents"]!!.jsonArray
        // 3 turns (hi user, hello model, how-are-you user? — wait: system folded into instruction)
        // history has 2 user/assistant turns + 1 current = 3 contents entries
        assertEquals(3, contents.size)
        assertEquals("user", contents[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hi", contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("model", contents[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hello", contents[1].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("user", contents[2].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("hello", contents[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        // system from history must be folded into systemInstruction
        val sys = body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(sys.contains("system rules"))
        assertTrue(sys.contains("be nice"))
    }

    @Test
    fun `gemini includes google_search_retrieval tool only when requiresWeb=true`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}"""
            )
        )
        val cfg = config(ProviderId.GEMINI)

        // Without web — tools либо отсутствует, либо пустой.
        GeminiProvider(cfg, transport, json).execute(request().copy(requiresWeb = false))
        val bodyNoWeb = json.parseToJsonElement(transport.captured!!.body).jsonObject
        val toolsNoWeb = bodyNoWeb["tools"]?.jsonArray
        val hasSearchNoWeb = toolsNoWeb?.any {
            it.jsonObject.containsKey("google_search_retrieval")
        } ?: false
        assertFalse("requiresWeb=false should not add google_search_retrieval", hasSearchNoWeb)

        val transport2 = FakeTransport(
            HttpTransportResponse(
                200,
                """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}"""
            )
        )
        GeminiProvider(cfg, transport2, json).execute(request().copy(requiresWeb = true))
        val bodyWeb = json.parseToJsonElement(transport2.captured!!.body).jsonObject
        val toolsWeb = bodyWeb["tools"]!!.jsonArray
        assertTrue(
            "requiresWeb=true must add google_search_retrieval tool",
            toolsWeb.any { it.jsonObject.containsKey("google_search_retrieval") }
        )
    }

    @Test
    fun `gemini advertises supportsWeb=true`() {
        assertTrue(
            "Gemini must declare supportsWeb for CR-16 routing",
            GeminiProvider(
                config(ProviderId.GEMINI),
                FakeTransport(HttpTransportResponse(200, "{}")),
                json
            ).capabilities.supportsWeb
        )
    }

    @Test
    fun `HISTORY_BUDGET_BYTES constant is 24 KB`() {
        assertEquals(24 * 1024, BaseHttpProvider.HISTORY_BUDGET_BYTES)
    }

    @Test
    fun `groq sends normalized OpenAI request and parses usage`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"choices":[{"message":{"role":"assistant","content":"  answer  "}}],"usage":{"prompt_tokens":2,"completion_tokens":3,"total_tokens":5},"ignored":true}"""
            )
        )
        val result = GroqProvider(config(ProviderId.GROQ), transport, json).execute(request())

        val success = result as ProviderResult.Success
        assertEquals("answer", success.text)
        assertEquals(2L, success.inputTokens)
        assertEquals(3L, success.outputTokens)
        assertEquals(5L, success.totalTokens)

        val sent = transport.captured!!
        assertEquals("https://oai.invalid/chat", sent.url)
        assertEquals("Bearer secret", sent.headers["Authorization"])
        assertEquals(123L, sent.connectTimeoutMs)
        assertEquals(456L, sent.requestTimeoutMs)
        val body = json.parseToJsonElement(sent.body).jsonObject
        assertEquals("oai-test", body["model"]!!.jsonPrimitive.content)
        assertEquals(77, body["max_tokens"]!!.jsonPrimitive.content.toInt())
        val messages = body["messages"]!!.jsonArray
        assertEquals("system rules", messages[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("hello", messages[1].jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `openrouter adds attribution without exposing it in result`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(200, """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}""")
        )
        val result = OpenRouterProvider(config(ProviderId.OPENROUTER), transport, json).execute(request())

        assertTrue(result is ProviderResult.Success)
        assertEquals("OMNIX", transport.captured!!.headers["X-Title"])
        assertEquals("https://omnix.ai", transport.captured!!.headers["HTTP-Referer"])
    }

    @Test
    fun `gemini thinking tokens are billed as output`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}],"usageMetadata":{"promptTokenCount":40,"candidatesTokenCount":300,"thoughtsTokenCount":2000,"totalTokenCount":2340}}"""
            )
        )
        val success = GeminiProvider(config(ProviderId.GEMINI), transport, json).execute(request()) as ProviderResult.Success
        assertEquals(2300L, success.outputTokens)
        assertEquals(2340L, success.totalTokens)
    }

    @Test
    fun `gemini uses provider format endpoint and joins response parts`() = runBlocking {
        val transport = FakeTransport(
            HttpTransportResponse(
                200,
                """{"candidates":[{"content":{"parts":[{"text":"hello "},{"text":"world"}]}}],"usageMetadata":{"promptTokenCount":4,"candidatesTokenCount":6,"totalTokenCount":10}}"""
            )
        )
        val result = GeminiProvider(config(ProviderId.GEMINI), transport, json).execute(request())

        val success = result as ProviderResult.Success
        assertEquals("hello world", success.text)
        assertEquals(10L, success.totalTokens)
        val sent = transport.captured!!
        assertEquals("https://gemini.invalid/models/gemini-test:generateContent", sent.url)
        assertEquals("secret", sent.headers["x-goog-api-key"])
        val body = json.parseToJsonElement(sent.body).jsonObject
        assertEquals("hello", body["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("system rules", body["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `all relevant HTTP statuses are normalized`() = runBlocking {
        val expected = mapOf(
            400 to ProviderFailureKind.BAD_REQUEST,
            401 to ProviderFailureKind.AUTH,
            403 to ProviderFailureKind.AUTH,
            404 to ProviderFailureKind.BAD_REQUEST,
            408 to ProviderFailureKind.TIMEOUT,
            418 to ProviderFailureKind.UNKNOWN,
            422 to ProviderFailureKind.BAD_REQUEST,
            429 to ProviderFailureKind.RATE_LIMITED,
            500 to ProviderFailureKind.SERVER_ERROR,
            599 to ProviderFailureKind.SERVER_ERROR
        )
        for ((status, kind) in expected) {
            val provider = GroqProvider(
                config(ProviderId.GROQ),
                FakeTransport(HttpTransportResponse(status, "upstream secret body must be ignored")),
                json
            )
            val failure = provider.execute(request()) as ProviderResult.Failure
            assertEquals("status=$status", kind, failure.kind)
            assertFalse(failure.detail.contains("secret"))
            assertEquals(status, failure.httpStatus)
        }
    }

    @Test
    fun `disabled and missing-key providers never touch transport`() = runBlocking {
        for (cfg in listOf(config(ProviderId.GROQ, enabled = false), config(ProviderId.GROQ, key = null))) {
            val transport = FakeTransport(HttpTransportResponse(200, "{}"))
            val result = GroqProvider(cfg, transport, json).execute(request()) as ProviderResult.Failure
            assertEquals(ProviderFailureKind.NOT_CONFIGURED, result.kind)
            assertEquals(null, transport.captured)
        }
    }

    @Test
    fun `malformed and empty successful upstream responses fail safely`() = runBlocking {
        for (body in listOf("{not-json", "{}", """{"choices":[{"message":{"role":"assistant","content":"   "}}]}""")) {
            val result = GroqProvider(
                config(ProviderId.GROQ),
                FakeTransport(HttpTransportResponse(200, body)),
                json
            ).execute(request())
            assertTrue(result is ProviderResult.Failure)
            assertEquals(ProviderFailureKind.UNKNOWN, (result as ProviderResult.Failure).kind)
        }
    }

    @Test
    fun `transport failures preserve normalized kind and cancellation propagates`() = runBlocking {
        val timeout = GroqProvider(
            config(ProviderId.GROQ),
            FakeTransport(failure = TransportException(ProviderFailureKind.TIMEOUT, "socket timeout")),
            json
        ).execute(request()) as ProviderResult.Failure
        assertEquals(ProviderFailureKind.TIMEOUT, timeout.kind)

        var cancelled = false
        try {
            GroqProvider(
                config(ProviderId.GROQ),
                FakeTransport(failure = CancellationException("cancel")),
                json
            ).execute(request())
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    /** Транспорт со scripted-очередью ответов (для ротации ключей). */
    private class ScriptedTransport(
        private val script: ArrayDeque<HttpTransportResponse>
    ) : HttpTransport {
        val usedAuthorizations = mutableListOf<String?>()

        override suspend fun post(
            url: String,
            headers: Map<String, String>,
            body: String,
            connectTimeoutMs: Long,
            requestTimeoutMs: Long
        ): HttpTransportResponse {
            usedAuthorizations.add(headers["Authorization"])
            return script.removeFirst()
        }
    }

    private fun multiKeyConfig() = config(ProviderId.GROQ).copy(
        apiKey = "k1",
        apiKeys = listOf("k1", "k2")
    )

    private fun okResponse() = HttpTransportResponse(
        200,
        """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
    )

    @Test
    fun `429 rotates to next key and succeeds`() = runBlocking {
        val transport = ScriptedTransport(
            ArrayDeque(listOf(HttpTransportResponse(429, "rate limited"), okResponse()))
        )
        val result = GroqProvider(multiKeyConfig(), transport, json).execute(request())

        assertTrue(result is ProviderResult.Success)
        assertEquals("ok", (result as ProviderResult.Success).text)
        // Первый запрос k1 → 429, ретрай уже k2.
        assertEquals(listOf("Bearer k1", "Bearer k2"), transport.usedAuthorizations)
    }

    @Test
    fun `all keys rate limited returns honest 429`() = runBlocking {
        val transport = ScriptedTransport(
            ArrayDeque(
                listOf(
                    HttpTransportResponse(429, "slow down"),
                    HttpTransportResponse(429, "slow down")
                )
            )
        )
        val result = GroqProvider(multiKeyConfig(), transport, json).execute(request())
            as ProviderResult.Failure

        assertEquals(ProviderFailureKind.RATE_LIMITED, result.kind)
        assertEquals(429, result.httpStatus)
        assertEquals(listOf("Bearer k1", "Bearer k2"), transport.usedAuthorizations)
    }

    @Test
    fun `non-429 failures do not rotate keys`() = runBlocking {
        val transport = ScriptedTransport(
            ArrayDeque(listOf(HttpTransportResponse(500, "boom")))
        )
        val result = GroqProvider(multiKeyConfig(), transport, json).execute(request())

        assertTrue(result is ProviderResult.Failure)
        assertEquals(ProviderFailureKind.SERVER_ERROR, (result as ProviderResult.Failure).kind)
        // Один запрос — ретрая другим ключом нет.
        assertEquals(listOf("Bearer k1"), transport.usedAuthorizations)
    }
}
