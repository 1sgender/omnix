package com.omnix.assistant.core.network.road

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RoadSocketTest {

    private val omnix = MockWebServer()
    private val guide = FakeGuide()
    private lateinit var entrance: FakeEntrance

    @Before
    fun start() {
        omnix.start()
        entrance = FakeEntrance(omnix.port)
    }

    @After
    fun stop() {
        entrance.close()
        omnix.shutdown()
    }

    private val through get() = RoadWay.Through(RoadEntrance(entrance.port, "user", "password"))

    private fun client(vararg hosts: String, retry: Boolean = false) = OkHttpClient.Builder()
        .guidedBy(guide, hosts.toSet())
        .retryOnConnectionFailure(retry)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private fun OkHttpClient.ask(host: String = "localhost"): String =
        newCall(Request.Builder().url("http://$host:${omnix.port}/").build()).execute().use { it.body!!.string() }

    @Test
    fun `a request to OMNIX goes through the entrance`() {
        guide.ways += through
        omnix.enqueue(MockResponse().setBody("привет"))
        assertEquals("привет", client("localhost").ask())
        assertEquals("имя ищет сам сервер VPN", listOf("localhost:${omnix.port}"), entrance.targets)
        assertEquals(1, guide.opened.size)
        assertTrue(guide.failures.isEmpty())
    }

    @Test
    fun `a request elsewhere goes directly`() {
        guide.ways += through
        omnix.enqueue(MockResponse().setBody("музыка"))
        assertEquals("музыка", client("omnix.example").ask())
        assertTrue(entrance.targets.isEmpty())
        assertTrue(guide.opened.isEmpty())
    }

    @Test
    fun `the direct way does not touch the entrance`() {
        guide.ways += RoadWay.Direct
        omnix.enqueue(MockResponse().setBody("прямо"))
        assertEquals("прямо", client("localhost").ask())
        assertTrue(entrance.targets.isEmpty())
        assertEquals(1, guide.opened.size)
    }

    @Test
    fun `an address inside the name is sent as an address`() {
        guide.ways += through
        omnix.enqueue(MockResponse().setBody("да"))
        assertEquals("да", client("omnix.127.0.0.1.sslip.io").ask("omnix.127.0.0.1.sslip.io"))
        assertEquals(listOf("127.0.0.1:${omnix.port}"), entrance.targets)
    }

    @Test
    fun `a refused connection says the way failed`() {
        val way = through
        guide.ways += way
        entrance.reply = 1
        assertThrows(IOException::class.java) { client("localhost").ask() }
        assertTrue(guide.failures.isNotEmpty() && guide.failures.all { it === way })
        assertTrue(guide.opened.isEmpty())
    }

    @Test
    fun `a wrong password says the way failed`() {
        guide.ways += RoadWay.Through(RoadEntrance(entrance.port, "user", "другой"))
        assertThrows(IOException::class.java) { client("localhost").ask() }
        assertTrue(guide.failures.isNotEmpty())
        assertTrue(entrance.targets.isEmpty())
    }

    @Test
    fun `after a dead way the same request takes the next one`() {
        val dead = ServerSocket(0).use { it.localPort }
        guide.ways += RoadWay.Through(RoadEntrance(dead, "user", "password"))
        guide.ways += through
        omnix.enqueue(MockResponse().setBody("вторая попытка"))
        assertEquals("вторая попытка", client("localhost", retry = true).ask())
        assertEquals(1, guide.failures.size)
    }

    @Test
    fun `a broken answer raises doubt about the way`() {
        guide.ways += through
        omnix.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertThrows(IOException::class.java) { client("localhost").ask() }
        assertEquals(1, guide.doubts)
        assertTrue(guide.failures.isEmpty())
    }

    @Test
    fun `a request cancelled by the person raises no doubt`() {
        guide.ways += through
        omnix.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = client("localhost").newCall(Request.Builder().url("http://localhost:${omnix.port}/").build())
        thread {
            omnix.takeRequest(5, TimeUnit.SECONDS)
            call.cancel()
        }
        assertThrows(IOException::class.java) { call.execute() }
        assertEquals(0, guide.doubts)
    }

    @Test
    fun `an answer that never comes raises doubt`() {
        guide.ways += through
        omnix.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val impatient = client("localhost").newBuilder().callTimeout(700, TimeUnit.MILLISECONDS).build()
        assertThrows(IOException::class.java) { impatient.ask() }
        assertEquals(1, guide.doubts)
    }

    private class FakeGuide : RoadGuide {
        val ways = ArrayDeque<RoadWay>()
        val opened = CopyOnWriteArrayList<Socket>()
        val failures = CopyOnWriteArrayList<RoadWay>()

        @Volatile
        var doubts = 0

        override val helps = true
        override fun way(abandoned: () -> Boolean) = ways.first()
        override fun connected(socket: Socket) {
            opened += socket
        }

        override fun failed(way: RoadWay) {
            failures += way
            if (ways.size > 1) ways.removeFirst()
        }

        override fun doubt() {
            doubts++
        }
    }

    /** Вход, какой открывает библиотека: SOCKS5 с паролем. Всё ведёт на [target]. */
    private class FakeEntrance(private val target: Int) {
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port get() = server.localPort
        val targets = CopyOnWriteArrayList<String>()

        @Volatile
        var reply = 0

        init {
            thread(isDaemon = true) {
                try {
                    while (true) server.accept().let { thread(isDaemon = true) { serve(it) } }
                } catch (_: IOException) {
                    // Тест закончился.
                }
            }
        }

        fun close() = server.close()

        private fun serve(client: Socket) {
            try {
                client.use(::talk)
            } catch (_: IOException) {
                // Собеседник ушёл.
            }
        }

        private fun talk(client: Socket) {
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            check(input.readByte().toInt() == 5)
            input.readFully(ByteArray(input.readUnsignedByte()))
            output.write(byteArrayOf(5, 2))
            input.readByte()
            val user = ByteArray(input.readUnsignedByte()).also(input::readFully)
            val password = ByteArray(input.readUnsignedByte()).also(input::readFully)
            val known = String(user) == "user" && String(password) == "password"
            output.write(byteArrayOf(1, if (known) 0 else 1))
            if (!known) return
            input.readFully(ByteArray(3))
            val host = when (input.readByte().toInt()) {
                1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
                else -> String(ByteArray(input.readUnsignedByte()).also(input::readFully))
            }
            targets += "$host:${input.readUnsignedShort()}"
            // Ответ приходит с именем вместо адреса: длина переменная, её тоже надо дочитать.
            output.write(byteArrayOf(5, reply.toByte(), 0, 3, 2, 'o'.code.toByte(), 'k'.code.toByte(), 0, 0))
            if (reply != 0) return
            Socket(InetAddress.getLoopbackAddress(), target).use { real ->
                val back = thread(isDaemon = true) { pump(real, client) }
                pump(client, real)
                back.join(2_000)
            }
        }

        private fun pump(from: Socket, to: Socket) {
            try {
                from.getInputStream().copyTo(to.getOutputStream())
                to.shutdownOutput()
            } catch (_: IOException) {
                // Одна из сторон закрылась.
            }
        }
    }
}
