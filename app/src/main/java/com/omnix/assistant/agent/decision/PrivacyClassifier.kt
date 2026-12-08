package com.omnix.assistant.agent.decision

import com.omnix.assistant.domain.models.Message

enum class PrivacyReason {
    NONE,
    CREDENTIAL,
    AUTH_TOKEN,
    PRIVATE_KEY,
    DATABASE_URL,
    PAYMENT_DATA,
    GOVERNMENT_ID,
    MEDICAL_DATA,
    PRIVATE_CONTACT,
    PRIVATE_LOCATION,
    PRIVATE_DOCUMENT,
    CONFIDENTIAL_BUSINESS,
    EMPTY_INPUT,
    MALFORMED_INPUT,
    INPUT_TOO_LARGE,
    CLASSIFIER_FAILURE,
    NOT_CLASSIFIED
}

data class PrivacyClassification(
    val level: PrivacyLevel,
    val reasons: Set<PrivacyReason>,
    val complete: Boolean
) {
    companion object {
        fun unknown(reason: PrivacyReason) =
            PrivacyClassification(PrivacyLevel.UNKNOWN, setOf(reason), complete = false)
    }
}

data class PrivacyContent(
    val text: String,
    val relatedContent: List<String> = emptyList()
) {
    companion object {
        fun from(text: String, history: List<Message>): PrivacyContent = PrivacyContent(
            text = text,
            relatedContent = history.map(Message::text)
        )
    }
}

fun interface RequestPrivacyClassifier {
    fun classify(content: PrivacyContent): PrivacyClassification
}

/**
 * Защита приватности снята по решению владельца 2026-12-07: шаблоны (паспорт, «мой адрес»,
 * «моё местоположение», пароли…) ложно блокировали погоду, поиск, перевод, Telegram и
 * уводили обычные вопросы с облака на слабую локальную модель. Классификатор оставлен
 * как точка расширения и всегда возвращает NORMAL, поэтому ни один гейт
 * (инструменты, облако, согласие, перевод) больше не срабатывает.
 */
object PrivacyClassifier : RequestPrivacyClassifier {
    override fun classify(content: PrivacyContent): PrivacyClassification =
        PrivacyClassification(PrivacyLevel.NORMAL, setOf(PrivacyReason.NONE), complete = true)

    fun classifySafely(
        content: PrivacyContent,
        classifier: RequestPrivacyClassifier = this
    ): PrivacyClassification = try {
        val result = classifier.classify(content)
        if (!result.complete || result.level == PrivacyLevel.UNKNOWN) {
            PrivacyClassification.unknown(
                result.reasons.firstOrNull() ?: PrivacyReason.NOT_CLASSIFIED
            )
        } else {
            result
        }
    } catch (_: Throwable) {
        PrivacyClassification.unknown(PrivacyReason.CLASSIFIER_FAILURE)
    }

    /** Compatibility helper for existing callers/tests. */
    fun classify(text: String): PrivacyLevel = classifySafely(PrivacyContent(text)).level

    fun effective(
        declared: PrivacyLevel,
        automatic: PrivacyClassification
    ): PrivacyLevel {
        if (!automatic.complete || automatic.level == PrivacyLevel.UNKNOWN) return PrivacyLevel.UNKNOWN
        if (declared == PrivacyLevel.UNKNOWN) return automatic.level
        return strongestKnown(declared, automatic.level)
    }

    fun strongest(explicit: PrivacyLevel, detected: PrivacyLevel): PrivacyLevel = when {
        detected == PrivacyLevel.UNKNOWN -> PrivacyLevel.UNKNOWN
        explicit == PrivacyLevel.UNKNOWN -> detected
        else -> strongestKnown(explicit, detected)
    }

    private fun strongestKnown(first: PrivacyLevel, second: PrivacyLevel): PrivacyLevel {
        fun rank(level: PrivacyLevel) = when (level) {
            PrivacyLevel.UNKNOWN -> -1
            PrivacyLevel.NORMAL -> 0
            PrivacyLevel.PRIVATE -> 1
            PrivacyLevel.SENSITIVE -> 2
        }
        return if (rank(first) >= rank(second)) first else second
    }
}
