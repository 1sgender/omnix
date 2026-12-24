package com.omnix.assistant.domain.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageTextTest {

    private val withFile = ChatAttachmentCodec.encode(fileName = "отчёт.pdf", content = "текст файла", question = "Что здесь?")

    @Test
    fun `plain text is visible as is`() {
        assertEquals("Привет", ChatMessageText.visible("Привет"))
        assertEquals("Пока", ChatMessageText.withWords("Привет", " Пока "))
    }

    @Test
    fun `only the words of a message with a file are shown and edited`() {
        assertEquals("Что здесь?", ChatMessageText.visible(withFile))
        val edited = ChatMessageText.withWords(withFile, "Сделай выжимку")
        assertEquals("Сделай выжимку", ChatMessageText.visible(edited))
        assertTrue("файл остаётся в сообщении", ChatAttachmentCodec.hasFile(edited) && edited.contains("текст файла"))
    }

    @Test
    fun `links are found once and without trailing punctuation`() {
        assertEquals(
            listOf("https://omnix.tm/a", "http://b.com/x?y=1"),
            ChatMessageText.links("Смотри https://omnix.tm/a, потом (http://b.com/x?y=1) и снова https://omnix.tm/a.")
        )
    }
}
