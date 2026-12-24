package com.omnix.assistant.agent.memory.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryLimitTest {
    private val facts = (1..40).joinToString("\n") { "• факт номер $it о человеке" }

    @Test
    fun `facts and quotes together never exceed the promised size`() {
        val limit = MemoryLimit(800)
        for (asked in listOf(true, false)) {
            val kept = limit.facts(facts, asked)
            assertTrue(kept.length + 1 + limit.room(kept) <= 800)
            assertTrue("строки целые", kept.lines().all { it in facts.lines() })
        }
        assertTrue(limit.room(limit.facts(facts, asked = true)) > limit.room(limit.facts(facts, asked = false)))
        assertEquals("коротко", limit.facts("коротко", asked = false))
    }
}
