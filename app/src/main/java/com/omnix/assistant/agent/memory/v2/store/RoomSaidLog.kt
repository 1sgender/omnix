package com.omnix.assistant.agent.memory.v2.store

import com.omnix.assistant.agent.memory.v2.recall.SaidLog
import com.omnix.assistant.agent.memory.v2.recall.SaidTurn
import com.omnix.assistant.agent.tools.accessibility.ScreenContentPrivacy
import com.omnix.assistant.domain.chat.PhoneOnlyText
import com.omnix.assistant.data.local.dao.MessageDao
import com.omnix.assistant.data.local.entity.HistoryMark
import com.omnix.assistant.data.local.entity.MessageEntity
import com.omnix.assistant.domain.files.ChatAttachmentCodec
import com.omnix.assistant.domain.files.ChatImageCodec
import com.omnix.assistant.domain.models.MessageRole
import javax.inject.Inject
import javax.inject.Singleton

/** Прошлые разговоры из истории чата. Второй копии переписки на диске нет. */
@Singleton
class RoomSaidLog @Inject constructor(private val messages: MessageDao) : SaidLog {

    private class Seen(val mark: HistoryMark, val turns: List<SaidTurn>)

    @Volatile
    private var seen: Seen? = null

    /** После новой реплики читается только она: история в тысячи сообщений разбирается один раз. */
    override suspend fun turns(): List<SaidTurn> {
        val mark = messages.getHistoryMark()
        val before = seen
        if (before != null && before.mark == mark) return before.turns
        val added = if (before == null) emptyList() else messages.getSaidAfter(before.mark.lastId)
        val onlyAdded = before != null && messages.countAfter(before.mark.lastId) + before.mark.total == mark.total
        val turns = if (before != null && onlyAdded && before.turns.size < MAX_TURNS + SPARE_TURNS) before.turns + added.mapNotNull { turnOf(it) }
        else messages.getSaid(MAX_TURNS).mapNotNull { turnOf(it) }
        seen = Seen(mark, turns)
        return turns
    }

    /** Из копии вернулись старые реплики: их место — по времени, а не в конце. */
    fun forgetSeen() {
        seen = null
    }

    override suspend fun stamp(): String = messages.getHistoryMark().let { "${it.total}:${it.lastId}" }

    override suspend fun existing(ids: Set<Long>): Set<Long> = ids.chunked(IDS_PER_QUERY).flatMapTo(HashSet()) { messages.getExistingIds(it) }

    companion object {
        /** Год ежедневных разговоров; более старое ищется в записанных фактах. */
        private const val MAX_TURNS = 6_000

        /** Самое старое отбрасывается не на каждой реплике, а раз в несколько дней. */
        private const val SPARE_TURNS = 500
        private const val IDS_PER_QUERY = 500
        private const val MAX_ANSWER_CHARS = 1_500

        fun turnOf(message: MessageEntity): SaidTurn? {
            val byUser = MessageRole.fromString(message.role) == MessageRole.USER
            val text = plain(message.text).let { if (byUser) it else it.take(MAX_ANSWER_CHARS) }
            if (text.isBlank() || text == ScreenContentPrivacy.PLACEHOLDER || PhoneOnlyText.isMarked(text)) return null
            return SaidTurn(message.id, message.conversationId, message.timestamp, text, byUser)
        }

        /** Слова человека без картинок и содержимого файлов: файл — не то, что он говорил о себе. */
        fun plain(text: String): String {
            val file = ChatAttachmentCodec.decode(ChatImageCodec.decode(text).question)
            return listOfNotNull(file.fileName, file.question.takeIf { it.isNotBlank() }).joinToString(": ")
        }
    }
}
