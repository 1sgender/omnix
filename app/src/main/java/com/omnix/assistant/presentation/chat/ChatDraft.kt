package com.omnix.assistant.presentation.chat

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Неотправленное сообщение, пока экран чата закрыт: уход на «Главную» уничтожает экран вместе с полем
 * ввода и приложенным файлом. Только в памяти — на диск черновик не пишется.
 */
@Singleton
class ChatDraft @Inject constructor() {
    data class Unsent(val text: String, val attachment: PendingAttachmentUi? = null, val imageId: String? = null)

    private var unsent: Unsent? = null

    fun keep(message: Unsent) {
        unsent = message
    }

    fun take(): Unsent? = unsent.also { unsent = null }
}
