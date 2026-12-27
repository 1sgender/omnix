package com.omnix.assistant.domain.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.omnix.assistant.agent.decision.AiTier
import com.omnix.assistant.agent.decision.ExecutionType
import com.omnix.assistant.core.admin.AdminModelTesting
import com.omnix.assistant.core.license.ReserveNote
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Read-model «этот ответ ассистента пришёл из облака» для подписи
 * «Ответ из облака» под ним в чате (design v2).
 *
 * Промежуточное решение без смены Room-схемы: история чата ([Message][com.omnix.assistant.domain.models.Message])
 * не хранит источник выполнения. Пока — ин-мемори множество id сообщений,
 * помеченных при сохранении: [SendPromptUseCase][com.omnix.assistant.domain.usecases.SendPromptUseCase]
 * знает и id (результат insert), и [ExecutionType][com.omnix.assistant.agent.decision.ExecutionType].
 *
 * Ограничения (осознанные): метки живут в рамках процесса — после перезапуска
 * подпись пропадает у старых сообщений; без пометки подписи нет, так что
 * ответ никогда не назван облачным по ошибке.
 */
@Singleton
class ChatAnswerOriginStore @Inject constructor(
    private val adminModels: AdminModelTesting
) {

    /** Без теста моделей (юнит-тесты). Не через значение по умолчанию: Kotlin
     *  сделал бы второй конструктор с @Inject, а Hilt допускает только один. */
    constructor() : this(AdminModelTesting.OFF)

    private val _cloudMessageIds = MutableStateFlow<Set<Long>>(emptySet())

    /** id сообщений ассистента, полученных из облачной модели (CLOUD_AI). */
    val cloudMessageIds: StateFlow<Set<Long>> = _cloudMessageIds.asStateFlow()

    /**
     * Пометить сообщение как облачный ответ. Невалидные id (0 = insert не
     * вернул строку) игнорируются — молча, это телеметрия отображения, а не
     * источник правды.
     */
    fun markCloud(messageId: Long) {
        if (messageId <= 0L) return
        _cloudMessageIds.update { ids -> ids + messageId }
    }

    private val _answeredTiers = MutableStateFlow<Map<Long, AiTier>>(emptyMap())

    /** Облачный ответ → кто ответил (Flash или Pro): мелкая моно-метка под ответом. */
    val answeredTiers: StateFlow<Map<Long, AiTier>> = _answeredTiers.asStateFlow()

    fun markTier(messageId: Long, tier: AiTier) {
        if (messageId <= 0L) return
        _answeredTiers.update { tiers -> tiers + (messageId to tier) }
    }

    private val _flashFallbackIds = MutableStateFlow<Set<Long>>(emptySet())

    /** Выбран Pro, а ответил Flash (Pro временно недоступен): под ответом «Ответил Flash». */
    val flashFallbackIds: StateFlow<Set<Long>> = _flashFallbackIds.asStateFlow()

    fun markFlashFallback(messageId: Long) {
        if (messageId <= 0L) return
        _flashFallbackIds.update { ids -> ids + messageId }
    }

    private val _proQuotaIds = MutableStateFlow<Set<Long>>(emptySet())

    /** Сообщения «лимит Pro исчерпан»: под ними кнопка «Переключиться на Flash». */
    val proQuotaIds: StateFlow<Set<Long>> = _proQuotaIds.asStateFlow()

    fun markProQuota(messageId: Long) {
        if (messageId <= 0L) return
        _proQuotaIds.update { ids -> ids + messageId }
    }

    /** Переключились на Flash: кнопки под прежними сообщениями о лимите больше не нужны. */
    fun clearProQuota() {
        _proQuotaIds.value = emptySet()
    }

    private val _reserveNotes = MutableStateFlow<Map<Long, ReserveNote>>(emptyMap())

    /** Ответ, после которого запас стал мал или кончился: под ним строка с остатком. */
    val reserveNotes: StateFlow<Map<Long, ReserveNote>> = _reserveNotes.asStateFlow()

    fun markReserve(messageId: Long, note: ReserveNote) {
        if (messageId <= 0L) return
        _reserveNotes.update { notes -> notes + (messageId to note) }
    }

    private val _adminLabels = MutableStateFlow<Map<Long, String>>(emptyMap())

    /** Тест моделей: id ответа → кто ответил («Groq · …», «Телефон · …»). Только у админа. */
    val adminLabels: StateFlow<Map<Long, String>> = _adminLabels.asStateFlow()

    fun markAdminLabel(messageId: Long, executionType: ExecutionType?) {
        if (messageId <= 0L) return
        val label = adminModels.answerLabel(executionType) ?: return
        _adminLabels.update { labels -> labels + (messageId to label) }
    }
}
