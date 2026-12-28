package com.omnix.assistant.core.network.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadEngineTest {

    @Test
    fun `the library's answers are understood`() {
        assertTrue(RoadAnswer.parse("""{"ok":true,"ms":412,"mode":"tcp"}""").ok)
        assertFalse(RoadAnswer.parse("""{"ok":false,"error":"[probe] timeout"}""").ok)
        val entrance = RoadAnswer.parse("""{"socks":"127.0.0.1:40123","user":"u","pass":"p"}""").entrance()!!
        assertEquals(Triple(40123, "u", "p"), Triple(entrance.port, entrance.user, entrance.password))
    }

    @Test
    fun `an error is not an entrance`() {
        listOf("""{"error":"нет"}""", "{}", "", "null", """{"socks":"127.0.0.1","user":"u","pass":"p"}""").forEach {
            assertNull(it, RoadAnswer.parse(it).entrance())
        }
    }

    @Test
    fun `without the library the engine is just unavailable`() {
        val engine = NativeRoadEngine()
        assertFalse(engine.available)
        assertFalse(engine.probe("vless://x", 1_000))
        assertNull(engine.open("vless://x"))
        engine.close()
    }
}
