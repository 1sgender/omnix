package com.omnix.assistant.core.network.road

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RoadTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine = FakeEngine()
    private val store = FakeStore()
    private val net = FakeNet()

    @Volatile
    private var now = 0L
    private val road = Road(engine, store, net, scope) { now }

    @After
    fun stop() = scope.cancel()

    private fun found(): RoadWay = runBlocking { withTimeout(10_000) { road.way.filterNotNull().first() } }

    private fun link(vararg servers: String) {
        store.subscription = "https://vpn.example/sub"
        store.servers = servers.toList()
        store.updatedAt = System.currentTimeMillis()
    }

    private fun server(name: String) = "vless://id@$name.example:443?security=tls"

    @Test
    fun `without a link nothing changes`() {
        assertFalse(road.helps)
        assertNull(road.way { false })
        road.start()
        Thread.sleep(50)
        assertEquals(0, net.checks.get())
    }

    @Test
    fun `without the library nothing changes`() {
        link(server("a"))
        engine.available = false
        assertFalse(road.helps)
        assertNull(road.way { false })
    }

    @Test
    fun `an open direct way is taken and no server is asked`() {
        link(server("a"))
        net.direct = { true }
        assertSame(RoadWay.Direct, road.way { false })
        assertTrue(engine.probed.isEmpty())
    }

    @Test
    fun `the server that answers first and reaches OMNIX is taken`() {
        val (dead, useless, good) = listOf(server("dead"), server("useless"), server("good"))
        link(dead, useless, good)
        engine.answers[useless] = 0
        engine.answers[good] = 150
        net.reaches += good
        val way = road.way { false } as RoadWay.Through
        assertEquals(good, engine.serverOf(way.entrance))
        assertEquals(setOf(dead, useless, good), engine.probed.toSet())
    }

    @Test
    fun `when all known servers are dead the fresh list is tried`() {
        val (old, new) = listOf(server("old"), server("new"))
        link(old)
        net.list = "$old#1\n$new#2"
        engine.answers[new] = 0
        net.reaches += new
        val way = road.way { false } as RoadWay.Through
        assertEquals(new, engine.serverOf(way.entrance))
        assertEquals(listOf(old, new), store.servers)
        assertEquals("проверенный сервер второй раз не проверяется", 1, engine.probed.count { it == old })
    }

    @Test
    fun `with everything dead the way is closed and the search repeats later`() {
        link(server("a"))
        assertSame(RoadWay.Closed, road.way { false })
        val checks = net.checks.get()
        assertSame(RoadWay.Closed, road.way { false })
        assertEquals(checks, net.checks.get())

        net.direct = { true }
        now += TimeUnit.SECONDS.toNanos(31)
        assertSame(RoadWay.Direct, road.way { false })
    }

    @Test
    fun `an abandoned request does not wait for the search`() {
        link(server("a"))
        net.direct = { awaitCancellation() }
        engine.answers[server("a")] = 5_000
        val started = System.nanoTime()
        assertNull(road.way { System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(300) })
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3))
    }

    @Test
    fun `a failed way is replaced by another`() {
        val (first, second) = listOf(server("first"), server("second"))
        link(first, second)
        engine.answers[first] = 0
        engine.answers[second] = 200
        net.reaches += listOf(first, second)
        val way = road.way { false } as RoadWay.Through
        assertEquals(first, engine.serverOf(way.entrance))

        net.reaches -= first
        road.failed(way)
        assertEquals(second, engine.serverOf((road.way { false } as RoadWay.Through).entrance))
    }

    @Test
    fun `an old failure does not break the new way`() {
        link(server("a"))
        net.direct = { true }
        val way = road.way { false }
        road.failed(RoadWay.Through(RoadEntrance(1, "", "")))
        assertSame(way, road.way.value)
    }

    @Test
    fun `doubt keeps a living way and replaces a dead one`() {
        link(server("a"))
        net.direct = { true }
        assertSame(RoadWay.Direct, road.way { false })
        val checks = net.checks.get()

        road.doubt()
        waitFor { net.checks.get() == checks + 1 }
        road.doubt()
        Thread.sleep(50)
        assertEquals("частые сомнения не проверяются", checks + 1, net.checks.get())
        assertSame(RoadWay.Direct, road.way.value)

        net.direct = { false }
        engine.answers[server("a")] = 0
        net.reaches += server("a")
        now += TimeUnit.SECONDS.toNanos(11)
        road.doubt()
        waitFor { road.way.value is RoadWay.Through }
    }

    @Test
    fun `a new way closes the connections of the old one`() {
        link(server("a"))
        net.direct = { true }
        val way = road.way { false }!!
        val socket = Socket()
        road.connected(socket)

        net.direct = { false }
        engine.answers[server("a")] = 0
        net.reaches += server("a")
        road.failed(way)
        assertTrue(road.way { false } is RoadWay.Through)
        assertTrue(socket.isClosed)
    }

    @Test
    fun `coming back to the direct way closes the server`() {
        link(server("a"))
        engine.answers[server("a")] = 0
        net.reaches += server("a")
        assertTrue(road.way { false } is RoadWay.Through)
        net.direct = { true }
        road.look()
        waitFor { road.way.value == RoadWay.Direct }
        assertNull(engine.open)
    }

    @Test
    fun `another network means another search`() {
        link(server("a"))
        net.direct = { true }
        road.start()
        assertSame(RoadWay.Direct, found())
        val checks = net.checks.get()
        net.networkChanged!!.invoke()
        assertNull(road.way.value)
        assertSame(RoadWay.Direct, road.way { false })
        assertTrue(net.checks.get() > checks)
    }

    @Test
    fun `a pasted link is kept and used at once`() {
        assertFalse(road.use("привет"))
        assertFalse(road.helps)
        net.list = server("a")
        engine.answers[server("a")] = 0
        net.reaches += server("a")
        assertTrue(road.use("https://vpn.example/sub"))
        assertTrue(road.way { false } is RoadWay.Through)
        road.forgetLink()
        assertFalse(road.helps)
        assertNull(road.way { false })
    }

    @Test
    fun `the screen can check the direct way without a link`() {
        net.direct = { true }
        road.look()
        assertSame(RoadWay.Direct, found())
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("не дождались", System.nanoTime() < end)
            Thread.sleep(10)
        }
    }

    private inner class FakeEngine : RoadEngine {
        override var available = true

        /** Через сколько миллисекунд отвечает сервер; кого здесь нет, тот не отвечает. */
        val answers = ConcurrentHashMap<String, Long>()
        val probed = CopyOnWriteArrayList<String>()
        private val ports = AtomicInteger(1)
        private val entrances = ConcurrentHashMap<Int, String>()

        @Volatile
        var open: String? = null

        fun serverOf(entrance: RoadEntrance) = entrances.getValue(entrance.port)

        override fun probe(server: String, timeoutMs: Int): Boolean {
            probed += server
            Thread.sleep(answers[server] ?: return false)
            return true
        }

        override fun open(server: String): RoadEntrance {
            open = server
            return RoadEntrance(ports.getAndIncrement().also { entrances[it] = server }, "user", "password")
        }

        override fun close() {
            open = null
        }
    }

    private class FakeStore : RoadStore {
        override var own = false
        override var subscription: String? = null
        override var servers: List<String> = emptyList()
        override var updatedAt = 0L

        override fun use(link: RoadLink) {
            own = true
            subscription = (link as? RoadLink.Subscription)?.url
            servers = (link as? RoadLink.Servers)?.links.orEmpty()
            updatedAt = 0
        }

        override fun forget() {
            own = false
            subscription = null
            servers = emptyList()
        }

        override fun update(subscription: String, servers: List<String>) {
            this.servers = servers
            updatedAt = System.currentTimeMillis()
        }
    }

    private inner class FakeNet : RoadNet {
        val checks = AtomicInteger()

        @Volatile
        var direct: suspend () -> Boolean = { false }
        val reaches: MutableSet<String> = ConcurrentHashMap.newKeySet()

        @Volatile
        var list: String? = null
        var networkChanged: (() -> Unit)? = null

        override suspend fun answers(entrance: RoadEntrance?): Boolean {
            checks.incrementAndGet()
            return if (entrance == null) direct() else engine.serverOf(entrance) in reaches
        }

        override suspend fun subscription(url: String): String? = list

        override fun onNetworkChange(action: () -> Unit) {
            networkChanged = action
        }
    }
}
