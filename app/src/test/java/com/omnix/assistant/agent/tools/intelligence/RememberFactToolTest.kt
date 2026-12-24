package com.omnix.assistant.agent.tools.intelligence

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.memory.model.MemoryType
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RememberFactToolTest {

    private val memory = mockk<OmniMemoryManager>(relaxed = true) {
        every { workingMemory.getLastMessage() } returns null
    }
    private val context = mockk<Context> {
        every { getString(R.string.omnix_memory_remembered, any()) } answers {
            "Запомнил: «${(args[1] as Array<*>).first()}»."
        }
    }
    private val tool = RememberFactTool(context, memory)

    @Test
    fun `the person sees and keeps their own phrase, not the technical key`() = runTest {
        val result = tool.execute(
            buildJsonObject {
                put("key", "user.favorite_color")
                put("value", "зелёный")
                put("fact", "мой любимый цвет — зелёный.")
            }
        )

        assertEquals("Запомнил: «мой любимый цвет — зелёный».", result.summary)
        coVerify(exactly = 1) {
            memory.remember(
                type = MemoryType.FACT,
                content = "мой любимый цвет — зелёный.",
                key = "user.favorite_color",
                value = "зелёный",
                importance = 0.9f,
                confidence = any()
            )
        }
    }

    @Test
    fun `a plan without the phrase still hides the key`() = runTest {
        val result = tool.execute(
            buildJsonObject {
                put("key", "user.name")
                put("value", "Александр")
            }
        )

        assertEquals("Запомнил: «Александр».", result.summary)
    }

    /** Alcatel, 23.12: «Запомни: мой любимый чай зелёный» → «Не указан ключ или значение для сохранения». */
    @Test
    fun `the phrase alone is enough`() = runTest {
        val result = tool.execute(buildJsonObject { put("fact", "мой любимый чай зелёный") })

        assertEquals("Запомнил: «мой любимый чай зелёный».", result.summary)
        coVerify(exactly = 1) {
            memory.remember(
                type = MemoryType.FACT,
                content = "мой любимый чай зелёный",
                key = null,
                value = null,
                importance = 0.9f,
                confidence = any()
            )
        }
    }

    /** Alcatel, 24.12: «моего брата зовут Мурад, он живёт в Мары» → «Запомнил: «Мурад»». */
    @Test
    fun `one word from the ai becomes the person's own sentence`() = runTest {
        every { memory.workingMemory.getLastMessage() } returns "моего брата зовут Мурад, он живёт в Мары"

        val result = tool.execute(buildJsonObject { put("key", "brother.name"); put("value", "Мурад") })

        assertEquals("Запомнил: «моего брата зовут Мурад, он живёт в Мары».", result.summary)
    }

    @Test
    fun `a phrase with a question is not stored as a fact`() = runTest {
        every { memory.workingMemory.getLastMessage() } returns "я Мурад, какая завтра погода?"

        val result = tool.execute(buildJsonObject { put("key", "user.name"); put("value", "Мурад") })

        assertEquals("Запомнил: «Мурад».", result.summary)
    }

    @Test
    fun `nothing to remember is an honest failure without technical words`() = runTest {
        val result = tool.execute(buildJsonObject { put("key", "user.name") })

        assertFalse(result.isSuccess)
        assertFalse(result.summary.contains("ключ"))
    }
}
