package com.omnix.assistant.agent.memory.v2.store

import com.omnix.assistant.agent.decision.AiModelChoice
import com.omnix.assistant.agent.decision.AiModelChoiceSource
import com.omnix.assistant.agent.decision.PrivacyClassifier
import com.omnix.assistant.agent.memory.v2.recall.RequestInterpreter
import com.omnix.assistant.core.request.RequestIds
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.data.remote.OmnixApiClient
import com.omnix.assistant.domain.repository.AIRepository
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Спрашивает облачный ИИ, что накрывает просьба. Инструкция для него лежит на сервере (source = MEMORY). */
@Singleton
class CloudRequestInterpreter @Inject constructor(
    private val aiRepository: AIRepository,
    private val choice: AiModelChoiceSource,
    private val settings: MemorySettingsStore
) : RequestInterpreter {

    override suspend fun ask(prompt: String): String? {
        // Человек выбрал модель на телефоне — в облако не уходит ничего.
        if (choice.current() == AiModelChoice.ON_DEVICE) return null
        // «Личное из памяти — не в облако» касается и строк, по которым ИИ ищет, что скрыть.
        if (!settings.current().cloudPersonal) return null
        if (prompt.length > MAX_PROMPT) return null
        val answer = withTimeoutOrNull(TIMEOUT_MS) {
            aiRepository.generateResponse(
                prompt = prompt,
                systemPrompt = "",
                source = OmnixApiClient.SOURCE_MEMORY,
                // Уровень определяет тот же классификатор, что и для обычных вопросов. Личное без разрешения
                // репозиторий не отправит, и просьбу разберут правила на телефоне.
                privacyLevel = PrivacyClassifier.classify(prompt).name,
                requiresWeb = false,
                requestId = RequestIds.newId()
            )
        }
        return (answer as? Resource.Success)?.data
    }

    private companion object {
        const val TIMEOUT_MS = 8_000L

        /** Больше сервер не принимает (MAX_TEXT_LENGTH). */
        const val MAX_PROMPT = 8_000
    }
}
