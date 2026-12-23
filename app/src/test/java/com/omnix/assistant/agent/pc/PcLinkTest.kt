package com.omnix.assistant.agent.pc

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Телефон против настоящей программы для ПК (`tools/pc`, Node.js): протокол у обеих сторон один. */
class PcLinkTest {

    private class LocalNetwork(private val port: Int, private val pcId: String) : PcNetwork {
        var searches = 0
        override fun connect(host: String, port: Int): Socket {
            if (host != "127.0.0.1") throw IOException("no route")
            return Socket().apply { connect(InetSocketAddress(host, port), 2_000) }
        }
        override fun discover(): List<FoundPc> {
            searches++
            return listOf(FoundPc("other", "Чужой", "127.0.0.1", 1), FoundPc(pcId, "ПК", "127.0.0.1", port))
        }
    }

    private lateinit var process: Process
    private lateinit var output: BufferedReader
    private var port = 0
    private val store = PcStore.InMemory()
    private lateinit var network: LocalNetwork
    private lateinit var link: PcLink

    private fun startPc(vararg args: String) {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools/pc") }.firstOrNull { File(it, "test-pc.mjs").isFile }
        assumeTrue("нет tools/pc", dir != null)
        process = try {
            ProcessBuilder(listOf("node", "test-pc.mjs") + args).directory(dir).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        } catch (e: IOException) {
            assumeTrue("нет Node.js: ${e.message}", false)
            return
        }
        output = process.inputStream.bufferedReader()
        val (_, number, id) = output.readLine().split(' ')
        port = number.toInt()
        network = LocalNetwork(port, id)
        link = PcLink(store, network, Dispatchers.IO)
    }

    @After
    fun stop() {
        if (::process.isInitialized) process.destroy()
    }

    private suspend fun pair(): String {
        var shown = ""
        val result = link.pair("127.0.0.1", port, "S24 Ultra") { code ->
            shown = code
            true
        }
        assertTrue("$result", result is PcPairResult.Done)
        return shown
    }

    private fun live(block: suspend () -> Unit) = runBlocking { withTimeout(20_000) { block() } }

    @Test
    fun `both screens show the same code and commands work after pairing`() = live {
        startPc()
        assertEquals(PcReply.NotPaired, link.call("volume"))
        val shown = pair()
        assertEquals("code $shown S24 Ultra", output.readLine())
        assertEquals(6, shown.length)

        val volume = link.call("volume", buildJsonObject { put("level", 30) })
        assertEquals("30", (volume as PcReply.Ok).data["level"].toString())
        assertEquals(PcReply.Refused("NOT_FOUND", "фотошоп"), link.call("open", buildJsonObject { put("target", "фотошоп") }))
        // Снимок экрана — несколько мегабайт одним кадром.
        assertEquals(3_000_000, (link.call("screenshot") as PcReply.Ok).data.text("jpeg")?.length)
    }

    @Test
    fun `a computer with a new address is found again`() = live {
        startPc()
        pair()
        store.save(store.load()!!.copy(host = "192.168.1.77", port = 5))
        assertTrue(link.call("volume") is PcReply.Ok)
        assertEquals(1, network.searches)
        assertEquals("127.0.0.1", store.load()?.host)
        assertTrue(link.call("volume") is PcReply.Ok)
        assertEquals("новый адрес запомнен", 1, network.searches)
    }

    @Test
    fun `nothing is saved when the person says the code differs`() = live {
        startPc()
        assertEquals(PcPairResult.Cancelled, link.pair("127.0.0.1", port, "S24") { false })
        assertNull(store.load())
    }

    @Test
    fun `a computer that is not waiting refuses`() = live {
        startPc("closed")
        assertEquals(PcPairResult.NotWaiting, link.pair("127.0.0.1", port, "S24") { true })
        assertEquals(PcPairResult.Unreachable, link.pair("10.0.0.9", port, "S24") { true })
    }

    @Test
    fun `a phone disconnected on the computer is told so and a wrong key gets nothing`() = live {
        startPc()
        pair()
        val good = store.load()!!
        store.save(good.copy(key = PcCrypto.encode(ByteArray(32))))
        assertEquals(PcReply.Unreachable, link.call("volume"))
        store.save(good)
        output.readLine()
        process.outputStream.apply { write("forget\n".toByteArray()); flush() }
        assertEquals("forgotten", output.readLine())
        assertEquals(PcReply.Forgotten, link.call("volume"))
        assertNotNull("ключ стирает только сам человек", store.load())
    }

    private class Shown : PcClaudeView {
        val steps = CopyOnWriteArrayList<String>()
        val finished = CopyOnWriteArrayList<Pair<String, Long>>()
        override fun onRunning(job: PcJob) {
            steps += job.step
        }
        override suspend fun onFinished(job: PcJob, conversationId: Long) {
            finished += job.text to conversationId
        }
        override fun onLost() = Unit
    }

    @Test
    fun `a Claude Code task is followed to the end and its answer is shown once`() = live {
        startPc()
        pair()
        val shown = Shown()
        val claude = PcClaude(link, store, shown)
        val assistant = PcAssistant(link, claude, { 7L }) { _, _ -> true }
        assertEquals(
            "Передал Claude Code, проект omnix-fix-list. Ответ придёт сюда, в чат.",
            assistant.run(PcCommand.ClaudeStart("В проекте омникс почини тесты", fresh = true))
        )
        while (shown.finished.isEmpty()) kotlinx.coroutines.delay(20)
        assertEquals(listOf("Готово, заново" to 7L), shown.finished)
        assertTrue("${shown.steps}", "run:npm test" in shown.steps)
        assertEquals("Claude Code закончил. Ответ — в чате.", assistant.run(PcCommand.ClaudeStatus))
        assertEquals(1, shown.finished.size)
    }

    @Test
    fun `answers are plain sentences`() = live {
        startPc()
        val assistant = PcAssistant(link, PcClaude(link, store, Shown()), { 1L }) { _, _ -> true }
        assertEquals(PcAssistant.NOT_PAIRED, assistant.run(PcCommand.Screenshot))
        pair()
        assertEquals("Громкость на компьютере 30%.", assistant.run(PcCommand.Volume(level = 30)))
        assertEquals("Звук на компьютере выключен.", assistant.run(PcCommand.Volume(mute = true)))
        assertEquals("На компьютере нет программы «фотошоп».", assistant.run(PcCommand.Open("фотошоп")))
        assertEquals("Экран компьютера — в чате.", assistant.run(PcCommand.Screenshot))
        process.destroy()
        process.waitFor()
        assertTrue(assistant.run(PcCommand.Screenshot).startsWith("Компьютер не отвечает."))
    }
}
