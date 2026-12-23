package com.omnix.assistant.presentation.chat

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Недописанное сообщение, пока экран чата закрыт: уход на «Главную» уничтожает экран вместе с полем
 * ввода. Только в памяти — на диск черновик не пишется.
 */
@Singleton
class ChatDraft @Inject constructor() {
    private var text = ""

    fun keep(draft: String) {
        text = draft
    }

    fun take(): String = text.also { text = "" }
}
