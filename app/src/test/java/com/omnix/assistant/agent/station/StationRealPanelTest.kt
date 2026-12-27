package com.omnix.assistant.agent.station

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Настройка с телефона против НАСТОЯЩЕГО YaJarvis: его запускает `station.yml` и передаёт адрес в
 * `OMNIX_STATION_PANEL`. Подменён только сервер OMNIX — внутри дополнения.
 */
class StationRealPanelTest {

    private val station by lazy {
        val address = System.getenv("OMNIX_STATION_PANEL").orEmpty()
        assumeTrue("нет настоящей панели YaJarvis", address.isNotEmpty())
        FoundStation(address.substringBefore(':'), address.substringAfter(':').toInt())
    }
    private val store = StationStore.InMemory()

    private fun setup(server: String) = StationSetup(StationSetupTest.LocalNetwork, Invites, Patched(server), store, Dispatchers.IO, pauseMs = 500)

    @Test
    fun `a real speaker program accepts everything the phone does`(): Unit = runBlocking {
        val finder = StationFinder(
            object : StationNetwork by StationSetupTest.LocalNetwork {
                override fun neighbours() = listOf(station.host)
            },
            Dispatchers.IO
        )
        assertEquals(listOf(station), finder.find())

        // Звука у сервера проверок нет, поэтому сказала ли колонка вслух, здесь не важно.
        repeat(2) {
            val steps = ArrayList<StationStep>()
            val outcome = setup(ONLINE).run(station) { steps += it }
            assertTrue("$outcome", outcome is StationOutcome.Done)
            assertEquals(StationStep.entries.toList(), steps)
        }

        val panel = StationPanel(StationSetupTest.LocalNetwork, station, Dispatchers.IO)
        assertEquals(200, panel.post("/api/login", buildJsonObject { put("password", store.lastPassword) }).status)
        val state = panel.get("/api/state").body
        val omnix = state.objects("profiles").single { it.text("name") == "OMNIX" }
        assertEquals(omnix.text("id"), state.text("active"))
        listOf("stt_engine", "llm_engine", "tts_engine").forEach { assertEquals("omnix", omnix.text(it)) }
        val word = panel.get("/api/train/wake/profiles").body.objects("profiles").single { it.text("phrase") == "Омни" }
        assertEquals("""["profile:${word.text("id")}"]""", omnix["wake_words"].toString())
        val plugin = panel.get("/api/plugins").body.objects("installed").single { it.text("id") == "omnix" }
        assertTrue(plugin.toString(), plugin.flag("enabled") && plugin.flag("running"))

        assertEquals(StationOutcome.NeedsPassword(wrong = true), setup(ONLINE).run(station, password = "не тот пароль"))
        // Сервер недоступен: колонка просит VPN, а его часть ставится и принимает только настоящую ссылку.
        assertEquals(StationOutcome.NeedsVpn, setup(OFFLINE).run(station))
        assertEquals(StationOutcome.VpnRefused, setup(OFFLINE).run(station, vpn = "привет"))
        val link = "vless://00000000-0000-4000-8000-000000000000@127.0.0.1:443?type=tcp&security=tls&sni=example.org"
        assertEquals(StationOutcome.NeedsVpn, setup(OFFLINE).run(station, vpn = link))
    }

    private object Invites : StationApi {
        private var number = 0

        /** Код каждый раз новый, как у сервера: со старым дополнение осталось бы при прежнем ключе. */
        override suspend fun invite(name: String) = StationAnswer.Ok(StationInvite("s1", "TEST-CODE-${++number}"))
        override suspend fun list() = StationAnswer.Ok(emptyList<ConnectedStation>())
        override suspend fun remove(id: String) = list()
    }

    /** Дополнение как в приложении, но `jarvis.fetch` отвечает вместо сервера. */
    private class Patched(private val server: String) : StationPackage {
        override fun plugin(): ByteArray = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for (name in listOf("plugin.json", "main.lua", "icon.svg")) {
                    zip.putNextEntry(ZipEntry(name))
                    val text = File(StationSetupTest.assets(), name).readText()
                    zip.write((if (name == "main.lua") server + "\n" + text else text).toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()

        override fun wakeWord(): ByteArray = File(StationSetupTest.assets(), "omni.bin").readBytes()
    }

    private companion object {
        const val OFFLINE = "jarvis.fetch = function() error('нет сети') end"
        val ONLINE = """
            jarvis.fetch = function(url, opts)
              local body = jarvis.json.decode(opts.body)
              local function reply(value) return { ok = true, status = 200, body = jarvis.json.encode(value) } end
              if url:find('/v1/station/connect', 1, true) then
                assert(body.code:find('TEST-CODE-', 1, true) == 1 and body.device_id == opts.headers['X-Omnix-Device'])
                return reply({ access_token = 'key' })
              end
              assert(opts.headers.Authorization == 'Bearer key')
              if url:find('/v1/ai/execute', 1, true) then return reply({ text = 'Привет, я OMNIX.' }) end
              assert(url:find('/v1/station/speak', 1, true) and opts.response_encoding == 'base64')
              return { ok = true, status = 200, body_base64 = string.rep('AAAA', 4000) }
            end
        """.trimIndent()
    }
}
