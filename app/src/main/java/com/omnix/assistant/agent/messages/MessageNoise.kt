package com.omnix.assistant.agent.messages

/**
 * Служебные уведомления мессенджеров, которые не являются сообщениями:
 * «5 новых сообщений», «Проверка новых сообщений», «WhatsApp Web активен».
 */
object MessageNoise {

    private val PATTERNS = listOf(
        Regex("^\\d+\\s+(new\\s+)?messages?(\\s+from\\s+\\d+\\s+chats?)?$", RegexOption.IGNORE_CASE),
        Regex("^\\d+\\s+(новое|новых|новые)?\\s*сообщени\\p{L}*(\\s+(из|в)\\s+\\d+\\s+чат\\p{L}*)?$", RegexOption.IGNORE_CASE),
        Regex("^\\d+\\s+(täze\\s+)?habar(lar)?", RegexOption.IGNORE_CASE),
        Regex("(checking for new messages|проверка новых сообщений|поиск новых сообщений)", RegexOption.IGNORE_CASE),
        Regex("(whatsapp web|is currently active|сейчас активен|синхронизац|syncing|backup|резервн)", RegexOption.IGNORE_CASE),
        Regex("^(incoming|missed|входящий|пропущенный)\\s+(voice\\s+|video\\s+|голосовой\\s+|видео)?(call|звонок|вызов)", RegexOption.IGNORE_CASE)
    )

    fun isServiceText(title: String, body: String, app: MessengerApp): Boolean {
        if (title.equals(app.label, ignoreCase = true)) return true
        val text = body.trim()
        return PATTERNS.any { it.containsMatchIn(text) }
    }
}
