package com.omnix.assistant.agent.decision

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.memory.manager.TalkMemory
import com.omnix.assistant.agent.memory.v2.OfflineAnswer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/** «Запомни …» и вопрос о записанном, когда облако молчит. */
fun interface PhoneMemory {
    /**
     * Готовый текст ответа; null — память тут не поможет.
     *
     * @param about вопрос вместе с прошлым, если этот на него ссылается («а где он жил раньше?»).
     */
    suspend fun answer(question: String, about: String): String?

    companion object {
        val NONE = PhoneMemory { _, _ -> null }
    }
}

@Singleton
class OmniPhoneMemory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val memoryManager: OmniMemoryManager,
    private val talks: TalkMemory
) : PhoneMemory {
    override suspend fun answer(question: String, about: String): String? = when (val answer = memoryManager.answerOffline(question, about)) {
        is OfflineAnswer.Remembered -> context.getString(R.string.omnix_memory_remembered, answer.text)
        is OfflineAnswer.Known -> context.getString(
            if (answer.past) R.string.omnix_memory_offline_past else R.string.omnix_memory_offline,
            answer.facts.joinToString("; ")
        )
        null -> told(question, about)
    }

    /** Отдельной записи нет, но человек об этом рассказывал: отвечают его слова с датой. */
    private suspend fun told(question: String, about: String): String? =
        talks.told(question, about).takeIf { it.isNotEmpty() }?.let { said ->
            val day = DateFormat.getDateInstance(DateFormat.LONG)
            context.getString(
                R.string.omnix_memory_offline_said,
                said.joinToString(" ") { context.getString(R.string.omnix_memory_quote, day.format(Date(it.atMs)), it.text.trim().trimEnd('.')) + "." }
            )
        }
}
