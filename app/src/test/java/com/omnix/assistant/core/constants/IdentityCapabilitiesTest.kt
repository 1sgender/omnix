package com.omnix.assistant.core.constants

import com.omnix.assistant.agent.messages.MessengerApp
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Облако и модель на телефоне знают, что умеет OMNIX (владелец 14.12): список
 * умений в [AppConstants.IDENTITY_PROMPT] идёт в каждый запрос. Добавили
 * мессенджер в [MessengerApp] — допишите его и туда, иначе модель скажет
 * «у меня нет доступа».
 */
class IdentityCapabilitiesTest {

    @Test
    fun `identity prompt names every messenger OMNIX reads`() {
        for (prompt in listOf(AppConstants.IDENTITY_PROMPT, AppConstants.IDENTITY_PROMPT_SHORT)) {
            MessengerApp.entries.forEach { app ->
                assertTrue("нет ${app.label} в списке умений", prompt.contains(app.label))
            }
        }
    }

    @Test
    fun `identity prompt forbids claiming that the memory was deleted`() {
        val prompt = AppConstants.IDENTITY_PROMPT
        listOf("НЕ удаляешь", "«Конфиденциальность»", "Никогда не говори, что удалил").forEach { rule ->
            assertTrue("нет правила «$rule»", prompt.contains(rule))
            assertTrue("модель на телефоне: нет правила «$rule»", AppConstants.IDENTITY_PROMPT_SHORT.contains(rule))
        }
    }

    @Test
    fun `identity prompt forbids saying no access for listed abilities`() {
        val prompt = AppConstants.IDENTITY_PROMPT
        listOf("почта", "напоминания", "музыку", "переводить", "нет доступа").forEach { word ->
            assertTrue("нет «$word» в списке умений", prompt.contains(word))
        }
    }
}
