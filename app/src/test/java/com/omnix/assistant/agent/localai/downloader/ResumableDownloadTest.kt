package com.omnix.assistant.agent.localai.downloader

import com.omnix.assistant.agent.localai.downloader.ResumableDownload.End
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Alcatel 3L, 23.12: VPN оборвался на 71 %, и голос начал качаться с нуля. */
class ResumableDownloadTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val content = Random(1).nextBytes(700_000)
    private val dest by lazy { File(folder.root, "offline-speech/ru-voice.zip") }
    private val part get() = ResumableDownload.partOf(dest)
    private val http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private fun url(path: String) = server.url(path).toString()

    private fun answer(respond: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = respond(request)
        }
    }

    private fun from(request: RecordedRequest): Int? =
        request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()

    /** Обычный сервер файлов: с заголовком Range отдаёт остаток. */
    private fun file(request: RecordedRequest): MockResponse {
        val start = from(request) ?: return MockResponse().setBody(Buffer().write(content))
        if (start >= content.size) return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${content.size}")
        return MockResponse().setResponseCode(206)
            .setHeader("Content-Range", "bytes $start-${content.size - 1}/${content.size}")
            .setBody(Buffer().write(content, start, content.size - start))
    }

    private fun run(vararg urls: String) = ResumableDownload(http, stepPauseMs = 1).run(urls.toList(), dest)

    private fun havePart(bytes: Int) {
        dest.parentFile!!.mkdirs()
        part.writeBytes(content.copyOf(bytes))
        File(part.path + ".size").writeText(content.size.toString())
    }

    @Test
    fun `the download gives way to a question and goes on from the same byte`() {
        val starts = mutableListOf<Int?>()
        var looks = 0
        // Вопрос пришёл посреди загрузки и длится несколько проверок.
        val asking = { looks++ in 2..6 }
        answer { request ->
            starts += from(request)
            file(request)
        }

        val end = ResumableDownload(http, stepPauseMs = 1, personWaits = asking).run(listOf(url("/a")), dest)

        assertEquals(End.DONE, end)
        assertEquals("канал отдали и вернулись за остатком", 2, starts.size)
        assertTrue("продолжили, а не начали заново", starts[1]!! > 0)
        assertArrayEquals(content, dest.readBytes())
    }

    @Test
    fun `a broken connection costs nothing that was downloaded`() {
        var breaks = 3
        val starts = mutableListOf<Int?>()
        answer { request ->
            starts += from(request)
            file(request).apply { if (breaks-- > 0) socketPolicy = SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY }
        }

        assertEquals(End.DONE, run(url("/ru-voice.zip")))

        assertArrayEquals(content, dest.readBytes())
        assertFalse(part.exists())
        assertEquals("$starts", null, starts.first())
        assertTrue("$starts", starts.drop(1).filterNotNull().zipWithNext().all { (a, b) -> b > a } && starts.last()!! > 0)
    }

    @Test
    fun `the second mirror goes on from the same byte`() {
        havePart(400_000)
        answer { if (it.path == "/dead") MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START) else file(it) }

        assertEquals(End.DONE, run(url("/dead"), url("/alive")))
        assertArrayEquals(content, dest.readBytes())
    }

    @Test
    fun `no connection keeps the part for the next time`() {
        havePart(400_000)
        answer { MockResponse().setResponseCode(503) }
        assertEquals(End.INTERRUPTED, run(url("/a"), url("/b")))
        assertEquals(400_000L, part.length())

        answer(::file)
        assertEquals(End.DONE, run(url("/a")))
        assertArrayEquals(content, dest.readBytes())
    }

    @Test
    fun `a page of the provider does not wipe the file`() {
        havePart(400_000)
        answer { MockResponse().setBody("<html>доступ ограничен</html>") }

        assertEquals(End.INTERRUPTED, run(url("/a")))
        assertEquals(400_000L, part.length())
    }

    @Test
    fun `a server without ranges sends the file again`() {
        havePart(400_000)
        answer { MockResponse().setBody(Buffer().write(content)) }

        assertEquals(End.DONE, run(url("/a")))
        assertArrayEquals(content, dest.readBytes())
    }

    @Test
    fun `a new version of the file starts over`() {
        havePart(400_000)
        File(part.path + ".size").writeText("999")
        answer(::file)

        assertEquals(End.DONE, run(url("/a")))
        assertArrayEquals(content, dest.readBytes())
    }

    @Test
    fun `a whole part only needs its name`() {
        havePart(content.size)
        answer(::file)

        assertEquals(End.DONE, run(url("/a")))
        assertArrayEquals(content, dest.readBytes())
    }

    @Test
    fun `a file that is nowhere is refused`() {
        answer { MockResponse().setResponseCode(404) }
        assertEquals(End.REFUSED, run(url("/a"), url("/b")))
    }

    @Test
    fun `one missing mirror does not matter`() {
        answer { if (it.path == "/a") MockResponse().setResponseCode(404) else file(it) }
        assertEquals(End.DONE, run(url("/a"), url("/b")))
    }

    @Test
    fun `the system stops the work and the bytes stay`() {
        answer { file(it).throttleBody(50_000, 100, TimeUnit.MILLISECONDS) }
        val download = ResumableDownload(http, stepPauseMs = 1)
        val worker = Thread { assertEquals(End.INTERRUPTED, download.run(listOf(url("/a")), dest)) }.apply { start() }
        while (part.length() < 100_000) Thread.sleep(5)
        download.stop()
        worker.join(2_000)

        assertFalse("загрузка не остановилась", worker.isAlive)
        assertFalse(dest.exists())
        val kept = part.length().toInt()
        assertArrayEquals(content.copyOf(kept), part.readBytes())
    }
}
