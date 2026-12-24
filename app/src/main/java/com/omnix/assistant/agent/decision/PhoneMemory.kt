package com.omnix.assistant.agent.decision

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.memory.v2.OfflineAnswer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** «Запомни …» и вопрос о записанном, когда облако молчит. */
fun interface PhoneMemory {
    /** Готовый текст ответа; null — память тут не поможет. */
    suspend fun answer(text: String): String?

    companion object {
        val NONE = PhoneMemory { null }
    }
}

@Singleton
class OmniPhoneMemory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val memoryManager: OmniMemoryManager
) : PhoneMemory {
    override suspend fun answer(text: String): String? = when (val answer = memoryManager.answerOffline(text)) {
        is OfflineAnswer.Remembered -> context.getString(R.string.omnix_memory_remembered, answer.text)
        is OfflineAnswer.Known -> context.getString(
            if (answer.past) R.string.omnix_memory_offline_past else R.string.omnix_memory_offline,
            answer.facts.joinToString("; ")
        )
        null -> null
    }
}
