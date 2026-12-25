package com.omnix.assistant.agent.memory.copy

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
import java.nio.file.Files

/** Скрытая папка на Google Диске: сервер здесь — маленький Диск, который отвечает как настоящий. */
class GoogleFolderTest {

    private class Drive(val base: () -> String) : Dispatcher() {
        class Kept(val name: String, var bytes: ByteArray)

        val files = LinkedHashMap<String, Kept>()
        val wrong = ArrayList<String>()
        var broken = false
        var foreign: String? = null

        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl!!
            if (broken) return MockResponse().setResponseCode(403)
            if (request.getHeader("Authorization") != "Bearer token") wrong += "нет ключа доступа: ${url.encodedPath}"
            val id = url.pathSegments.last()
            return when {
                url.queryParameter("uploadType") == "resumable" -> {
                    val about = request.body.readUtf8()
                    val target = if (request.method == "POST") {
                        if ("appDataFolder" !in about) wrong += "не в скрытую папку: $about"
                        "id${files.size}".also { files[it] = Kept(Regex("\"name\":\"([^\"]+)\"").find(about)!!.groupValues[1], ByteArray(0)) }
                    } else {
                        id
                    }
                    MockResponse().setHeader("Location", foreign ?: "${base()}session/$target")
                }
                "session" in url.pathSegments -> MockResponse().also { files.getValue(id).bytes = request.body.readByteArray() }
                request.method == "DELETE" -> MockResponse().setResponseCode(204).also { files.remove(id) }
                url.queryParameter("alt") == "media" -> MockResponse().setBody(Buffer().write(files.getValue(id).bytes))
                else -> page(url.queryParameter("spaces"), url.queryParameter("pageToken"))
            }
        }

        /** По одному файлу на страницу: список обязан дочитываться до конца. */
        private fun page(space: String?, token: String?): MockResponse {
            if (space != "appDataFolder") wrong += "чужое место: $space"
            val at = token?.toInt() ?: 0
            val here = files.entries.drop(at).take(1).joinToString { (id, file) -> """{"kind":"drive#file","id":"$id","name":"${file.name}"}""" }
            val next = if (at + 1 < files.size) """"nextPageToken":"${at + 1}",""" else ""
            return MockResponse().setBody("""{$next"files":[$here]}""")
        }
    }

    private val server = MockWebServer()
    private val drive = Drive { server.url("/").toString() }
    private var answer: GoogleAccess.Answer = GoogleAccess.Answer.Token("token")
    private val access = object : GoogleAccess {
        override suspend fun ask(account: String) = answer
    }
    private val dir = Files.createTempDirectory("omnix-folder").toFile()

    @Before
    fun start() {
        server.dispatcher = drive
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun folder(phone: String) = GoogleFolder("mergen@example.com", phone, access, OkHttpClient(), server.url("/"))
    private fun file(text: String) = File(dir, "copy").apply { writeText(text) }

    @Test
    fun `the key and the copies of all phones live side by side`() = runBlocking {
        val first = folder("one")
        assertNull(first.key())
        first.putKey("ABCD-EFGH")
        assertFalse(first.kept())
        assertTrue(first.put(file("память первого")))
        assertTrue(first.put(file("память первого, новее")))
        assertTrue(first.kept())
        assertTrue(folder("two").put(file("память второго")))
        assertEquals(3, drive.files.size)

        val third = folder("three")
        assertEquals("ABCD-EFGH", third.key())
        assertEquals(listOf("память первого, новее", "память второго"), third.others().map { it.read().decodeToString() })
        assertEquals(1, first.others().size)
        assertEquals(emptyList<String>(), drive.wrong)
    }

    @Test
    fun `erasing removes every copy and leaves the key`() = runBlocking {
        folder("one").run { putKey("ABCD-EFGH"); put(file("раз")) }
        folder("two").put(file("два"))
        assertTrue(folder("one").erase())
        assertEquals(emptyList<PhoneMemory>(), folder("three").others())
        assertEquals("ABCD-EFGH", folder("three").key())
    }

    @Test
    fun `a file comes back byte for byte`() = runBlocking {
        val bytes = ByteArray(300_000) { (it * 31).toByte() }
        folder("one").put(File(dir, "big").apply { writeBytes(bytes) })
        assertArrayEquals(bytes, folder("two").others().single().read())
    }

    @Test
    fun `a refusal is a failed copy, not a crash`() = runBlocking {
        drive.broken = true
        assertFalse(folder("one").put(file("раз")))
        assertFalse(folder("one").erase())
        assertTrue("нет связи — не повод считать копию пропавшей", folder("one").kept())
        assertTrue(runCatching { folder("one").key() }.exceptionOrNull() is IOException)
        drive.broken = false
        answer = GoogleAccess.Answer.NoConnection
        assertFalse(folder("one").put(file("раз")))
    }

    @Test
    fun `the access token never leaves for another address`() = runBlocking {
        drive.foreign = "https://example.com/session/id0"
        assertFalse(folder("one").put(file("раз")))
    }
}
