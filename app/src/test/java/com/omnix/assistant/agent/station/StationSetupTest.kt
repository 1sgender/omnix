package com.omnix.assistant.agent.station

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.zip.ZipInputStream

/** Настройка колонки с телефона против подставной панели YaJarvis с теми же правилами. */
class StationSetupTest {

    private val panel = FakePanel()
    private val server = MockWebServer()
    private val store = StationStore.InMemory()
    private val api = FakeApi()
    private val steps = ArrayList<StationStep>()

    @Before
    fun start() {
        server.dispatcher = panel
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stop() = server.shutdown()

    private fun connect(password: String? = null, vpn: String? = null, network: StationNetwork = LocalNetwork): StationOutcome {
        steps.clear()
        val setup = StationSetup(network, api, assetsPackage(), store, Dispatchers.IO, pauseMs = 0)
        return runBlocking { setup.run(FoundStation("127.0.0.1", server.port), password, vpn) { steps += it } }
    }

    @Test
    fun `a new speaker becomes OMNIX without a single question`() {
        assertEquals(StationOutcome.Done(spoke = true), connect())

        assertEquals(StationStep.entries.toList(), steps)
        assertEquals("Станция Мини 3", api.invited.single())
        assertEquals(listOf("plugin.json", "main.lua", "icon.svg"), panel.packageFiles)
        assertEquals("CODE-1", panel.code)
        assertTrue(panel.enabled.containsAll(listOf("omnix", "training")))
        assertArrayEquals(File(assets(), "omni.bin").readBytes(), panel.wakeWord)
        val profile = panel.profiles.last()
        assertEquals("OMNIX", profile.text("name"))
        listOf("stt_engine", "llm_engine", "tts_engine").forEach { assertEquals("omnix", profile.text(it)) }
        assertEquals("classic", profile.text("mode"))
        assertEquals(JsonArray(listOf(JsonPrimitive("profile:w1"))), profile["wake_words"])
        assertEquals(profile.text("id"), panel.active)
        assertTrue(panel.onboarded)
        // Пароль придумал телефон: он подходит колонке и остаётся у человека.
        assertTrue(panel.password!!.length >= 6)
        assertEquals(panel.password, store.password("s1"))
    }

    @Test
    fun `a speaker with a password asks for it and says when it is wrong`() {
        panel.password = "секрет-1"
        assertEquals(StationOutcome.NeedsPassword(wrong = false), connect())
        assertTrue(api.invited.isEmpty())
        assertEquals(StationOutcome.NeedsPassword(wrong = true), connect(password = "не тот"))
        assertEquals(StationOutcome.Done(spoke = true), connect(password = "секрет-1"))
        // В другой раз телефон входит сам.
        assertEquals(StationOutcome.Done(spoke = true), connect())
    }

    @Test
    fun `connecting again keeps what the owner changed`() {
        connect()
        val mine = panel.profiles.last()
        panel.profiles[panel.profiles.lastIndex] = JsonObject(
            mine + mapOf("name" to JsonPrimitive("Дом"), "volume" to JsonPrimitive(40), "wake_words" to JsonArray(listOf(JsonPrimitive("alice"), JsonPrimitive("profile:w1"))))
        )
        val uploads = panel.wakeUploads
        assertEquals(StationOutcome.Done(spoke = true), connect())
        val after = panel.profiles.last()
        assertEquals(2, panel.profiles.size)
        assertEquals("Дом", after.text("name"))
        assertEquals(JsonPrimitive(40), after["volume"])
        assertEquals(JsonArray(listOf(JsonPrimitive("alice"), JsonPrimitive("profile:w1"))), after["wake_words"])
        assertEquals(uploads, panel.wakeUploads)
        assertEquals("CODE-2", panel.code)
    }

    @Test
    fun `without a way to OMNIX the speaker asks for a VPN and then goes on`() {
        panel.online = false
        assertEquals(StationOutcome.NeedsVpn, connect())
        assertFalse(StationStep.WAKE_WORD in steps)

        assertEquals(StationOutcome.Done(spoke = true), connect(vpn = " vless://id@host:443 "))
        assertEquals("vless://id@host:443", panel.vless)
        assertTrue("vpn" in panel.enabled)
        assertTrue(panel.pluginsThroughVpn)
    }

    @Test
    fun `a VPN subscription picks a server that works`() {
        panel.online = false
        assertEquals(StationOutcome.Done(spoke = true), connect(vpn = "https://vpn.example/sub"))
        assertEquals("n2", panel.vless)
        panel.vless = ""
        // Та же подписка второй раз: колонка её уже знает.
        assertEquals(StationOutcome.Done(spoke = true), connect(vpn = "https://vpn.example/sub"))
        assertEquals("n2", panel.vless)
    }

    @Test
    fun `a bad VPN link is refused`() {
        panel.online = false
        assertEquals(StationOutcome.VpnRefused, connect(vpn = "привет"))
    }

    @Test
    fun `OMNIX refuses before the speaker is changed for good`() {
        api.answer = StationAnswer.Refused(StationProblem.NO_PLAN)
        assertEquals(StationOutcome.Refused(StationProblem.NO_PLAN), connect())
        assertNull(panel.active)
    }

    @Test
    fun `the first password is accepted only right after power on`() {
        panel.setupClosed = true
        assertEquals(StationOutcome.NeedsRestart, connect())
        assertNull(store.lastPassword)
    }

    @Test
    fun `a restart in the middle is waited out`() {
        panel.rebootAfterInstall = true
        assertEquals(StationOutcome.Done(spoke = true), connect())
        assertEquals("boot-2", panel.bootId)
    }

    @Test
    fun `a busy speaker is asked again`() {
        panel.busy = 3
        assertEquals(StationOutcome.Done(spoke = true), connect())
    }

    @Test
    fun `no internet on the speaker is told apart from other failures`() {
        panel.downloads = false
        assertEquals(StationOutcome.NoDownload, connect())
    }

    @Test
    fun `the reason of a failure comes in the words of the speaker`() {
        panel.uploadError = "плагину нужен Джарвис 0.11.6 или новее"
        assertEquals(StationOutcome.Failed("плагину нужен Джарвис 0.11.6 или новее"), connect())
    }

    @Test
    fun `a silent speaker is still connected`() {
        panel.speaks = false
        assertEquals(StationOutcome.Done(spoke = false), connect())
    }

    @Test
    fun `a speaker that is gone is not a crash`() {
        val gone = object : StationNetwork by LocalNetwork {
            override fun connect(host: String, port: Int, timeoutMs: Int): Socket = throw IOException("no route")
        }
        assertEquals(StationOutcome.Lost, connect(network = gone))
    }

    @Test
    fun `the finder knows the speaker by its answer`() = runBlocking {
        val stranger = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setBody("<html>")
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        try {
            // На 8080 чужая страница, колонка заняла следующий порт; второй адрес молчит.
            val network = object : StationNetwork {
                override fun neighbours() = listOf("192.168.1.7", "192.168.1.8")
                override fun connect(host: String, port: Int, timeoutMs: Int): Socket {
                    if (host == "192.168.1.8") throw IOException("timeout")
                    return LocalNetwork.connect("127.0.0.1", if (port == 8080) stranger.port else server.port, timeoutMs)
                }
            }
            val finder = StationFinder(network, Dispatchers.IO)
            assertEquals(listOf(FoundStation("192.168.1.7", 8088)), finder.find())
            assertEquals(FoundStation("192.168.1.7", 8088), finder.at("192.168.1.7"))
            assertNull(finder.at("192.168.1.8"))
        } finally {
            stranger.shutdown()
        }
    }

    @Test
    fun `the whole home network is searched except the phone itself`() {
        val found = neighboursOf("192.168.1.5")
        assertEquals(253, found.size)
        assertTrue("192.168.1.1" in found && "192.168.1.254" in found && "192.168.1.5" !in found)
    }

    /** Колонка передаёт от дополнения только текст: он обязан совпадать с тем, который узнаёт телефон. */
    @Test
    fun `the phone understands what the add-on says`() {
        val lua = File(assets(), "main.lua").readText()
        assertTrue(StationSetup.CONNECTED in lua)
        assertTrue(StationSetup.NO_CONNECTION in lua)
        assertEquals(StationSetup.PLUGIN, Json.parseToJsonElement(File(assets(), "plugin.json").readText()).jsonObject.text("id"))
    }

    private class FakeApi : StationApi {
        var answer: StationAnswer<StationInvite>? = null
        val invited = ArrayList<String>()
        override suspend fun invite(name: String): StationAnswer<StationInvite> {
            answer?.let { return it }
            invited += name
            return StationAnswer.Ok(StationInvite("s${invited.size}", "CODE-${invited.size}"))
        }
        override suspend fun list() = StationAnswer.Ok(emptyList<ConnectedStation>())
        override suspend fun remove(id: String) = list()
    }

    /** Правила панели YaJarvis 0.11.7, от которых зависит настройка. */
    private class FakePanel : Dispatcher() {
        var password: String? = null
        var setupClosed = false
        var online = true
        var downloads = true
        var speaks = true
        var busy = 0
        var uploadError: String? = null
        var rebootAfterInstall = false
        var bootId = "boot-1"
        var code = ""
        var vless = ""
        var pluginsThroughVpn = false
        var active: String? = null
        var onboarded = false
        var wakeUploads = 0
        var wakeWord = ByteArray(0)
        var packageFiles = emptyList<String>()
        val enabled = HashSet<String>()
        val profiles = arrayListOf(buildJsonObject { put("id", "p0"); put("name", "Джарвис") })
        private val installed = HashSet<String>()
        private var subscribed = false
        private val subscription = """{"id":"v1","nodes":[{"id":"n1","supported":false},{"id":"n2","supported":true}]}"""

        private fun answer(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setBody(body)
        private fun ok() = answer("""{"ok":true}""")
        private fun bad(text: String, status: Int = 400) = answer("""{"error":"$text"}""", status)

        @Synchronized
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            val raw = request.body.readByteArray()
            val json = runCatching { Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject }.getOrDefault(JsonObject(emptyMap()))
            if (path == "/healthz") return answer("""{"ready":true,"version":"0.11.7","boot_id":"$bootId"}""")
            if (request.method != "GET" && request.getHeader("X-Jarvis") != "1") return answer("нужен заголовок X-Jarvis", 403)
            when (path) {
                "/api/setup" -> {
                    if (setupClosed) return bad("Перезагрузите её", 403)
                    if (password != null) return bad("Пароль уже задан", 409)
                    password = json.text("password")
                    return ok().addHeader("Set-Cookie", "jarvis_session=ok; Path=/; HttpOnly")
                }
                "/api/login" ->
                    return if (json.text("password") == password) ok().addHeader("Set-Cookie", "jarvis_session=ok; Path=/") else bad("Неверный пароль", 401)
            }
            if (password == null) return bad("Задайте пароль", 428)
            if (request.getHeader("Cookie") != "jarvis_session=ok") return bad("Нужно войти", 401)
            return signedIn(request.method + " " + path, json, raw)
        }

        private fun signedIn(call: String, json: JsonObject, raw: ByteArray): MockResponse = when (call) {
            "GET /api/state" -> answer(
                """{"speaker":{"model":"Станция Мини 3","model_id":"mini3"},"profiles":${JsonArray(profiles)},"vpn_subscriptions":[${if (subscribed) subscription else ""}]}"""
            )
            "GET /api/plugins" -> answer("""{"installed":[${installed.joinToString { """{"id":"$it"}""" }}]}""")
            "POST /api/plugins/upload" -> when {
                uploadError != null -> bad(uploadError!!)
                busy-- > 0 -> bad("Подождите завершения изменений плагинов на колонке")
                else -> {
                    packageFiles = ZipInputStream(raw.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
                    installed += "omnix"
                    ok()
                }
            }
            "POST /api/plugins/install" -> when {
                !downloads -> bad("Релиз плагина недоступен")
                else -> {
                    installed += json.text("id")
                    if (rebootAfterInstall) {
                        rebootAfterInstall = false
                        val before = bootId
                        bootId = "boot-2"
                        answer("""{"ok":true,"reboot_from":"$before"}""")
                    } else {
                        answer("""{"ok":true,"reboot_from":null}""")
                    }
                }
            }
            "POST /api/plugins/omnix/settings" -> ok().also { code = json.text("code") }
            "POST /api/plugins/omnix/actions/check" -> when {
                "omnix" !in enabled -> bad("Плагин выключен")
                online || (vless.isNotEmpty() && pluginsThroughVpn) -> answer("""{"message":"Колонка подключена к OMNIX."}""")
                else -> answer("""{"message":"Нет связи с сервером OMNIX."}""")
            }
            "PUT /api/vless" -> if ("://" in json.text("link")) ok().also { vless = json.text("link") } else bad("Неверная ссылка")
            "POST /api/vpn/subscriptions" ->
                if (subscribed) bad("Эта подписка уже добавлена") else answer("""{"ok":true,"subscription":$subscription}""").also { subscribed = true }
            "POST /api/vpn/subscriptions/v1/select" -> ok().also { vless = json.text("node_id") }
            "PUT /api/settings" -> ok().also { pluginsThroughVpn = (json["vpn"] as JsonObject).flag("plugins") }
            "GET /api/train/wake/profiles" ->
                if ("training" !in enabled) bad("Включите плагин", 403) else answer("""{"profiles":[${if (wakeUploads > 0) """{"id":"w1","phrase":"Омни"}""" else ""}]}""")
            "PUT /api/train/wake/profiles?phrase=%D0%9E%D0%BC%D0%BD%D0%B8" -> {
                wakeUploads++
                wakeWord = raw
                answer("""{"ok":true,"profile":{"id":"w1","phrase":"Омни"}}""")
            }
            "PUT /api/profile" -> {
                val id = json.text("id").ifEmpty { "p${profiles.size}" }
                profiles.removeAll { it.text("id") == id }
                profiles += JsonObject(json + ("id" to JsonPrimitive(id)))
                answer("""{"ok":true,"id":"$id"}""")
            }
            "POST /api/active" -> ok().also { active = json.text("id") }
            "POST /api/onboarded" -> ok().also { onboarded = true }
            "POST /api/say" -> if (speaks) answer("""{"ok":true,"reply":"Привет!"}""") else bad("Голос не ответил")
            else -> Regex("POST /api/plugins/(\\w+)/enable").matchEntire(call)?.let { match ->
                if (match.groupValues[1] in installed) ok().also { enabled += match.groupValues[1] } else bad("нет такого плагина")
            } ?: bad("неизвестный запрос $call", 404)
        }
    }

    /** Соединение с этим же компьютером. */
    internal object LocalNetwork : StationNetwork {
        override fun neighbours() = emptyList<String>()
        override fun connect(host: String, port: Int, timeoutMs: Int): Socket = Socket().apply { connect(InetSocketAddress(host, port), timeoutMs) }
    }

    companion object {
        internal fun assets(): File = generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main/assets/station"), File(it, "app/src/main/assets/station")) }
            .first { it.isDirectory }

        internal fun assetsPackage(): StationPackage = ZippedStationPackage { File(assets(), it).inputStream() }
    }
}
