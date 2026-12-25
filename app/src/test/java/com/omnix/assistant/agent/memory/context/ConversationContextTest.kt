package com.omnix.assistant.agent.memory.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Подстановка имени и места: только в команды, которые выполняет сам телефон. */
class ConversationContextTest {

    private val resolver = ReferenceResolver()

    @Test
    fun `write to her after calling mom names mom in dative case`() {
        assertEquals("напиши маме", resolver.rewrite("напиши ей", ConversationContext(lastContact = "мама")))
        assertEquals("Позвони маме!", resolver.rewrite("Позвони ей!", ConversationContext(lastContact = "мама")))
    }

    @Test
    fun `write to him without a known person stays as said`() {
        assertEquals("напиши ему", resolver.rewrite("напиши ему", ConversationContext()))
        assertEquals("напиши ему сообщение", resolver.rewrite("напиши ему сообщение", ConversationContext(lastApp = "Telegram")))
    }

    @Test
    fun `there in a weather question is the last place`() {
        val context = ConversationContext(lastLocation = "Париж")
        assertEquals("какая в Париж погода", resolver.rewrite("какая там погода", context))
        assertEquals("а завтра в Париж дождь?", resolver.rewrite("а завтра там дождь?", context))
        assertEquals("какая там погода", resolver.rewrite("какая там погода", ConversationContext()))
    }

    @Test
    fun `questions of the talk are never rewritten`() {
        val context = ConversationContext(lastApp = "YouTube", lastContact = "Иван", lastLocation = "Берлин", lastFile = "план.pdf")
        listOf(
            "сколько ему лет?", "где он живёт?", "а это долго?", "объясни это проще", "что там с работой?",
            "о ней расскажи подробнее", "а какой из них дешевле?", "включи фонарик"
        ).forEach { assertEquals(it, resolver.rewrite(it, context)) }
    }

    @Test
    fun `context slots are independent`() {
        val context = ConversationContext()
            .with(ContextSlot.APP, "Telegram")
            .with(ContextSlot.LOCATION, "Берлин")

        assertEquals("Telegram", context.lastApp)
        assertEquals("Берлин", context.lastLocation)
        assertNull(context.lastContact)
    }

    @Test
    fun `blank value does not overwrite slot`() {
        val context = ConversationContext(lastApp = "Telegram").with(ContextSlot.APP, "   ")
        assertEquals("Telegram", context.lastApp)
    }

    @Test
    fun `summary lists known slots`() {
        val summary = ConversationContext(lastApp = "Telegram", lastContact = "Иван").summary()
        assertTrue(summary.contains("Telegram"))
        assertTrue(summary.contains("Иван"))
    }

    @Test
    fun `empty context has empty summary`() {
        assertEquals("", ConversationContext().summary())
        assertTrue(ConversationContext().isEmpty())
    }
}
