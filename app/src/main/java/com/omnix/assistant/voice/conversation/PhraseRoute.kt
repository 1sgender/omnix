package com.omnix.assistant.voice.conversation

import com.omnix.assistant.voice.stt.RecognitionRouting

/** Кто распознаёт фразу разговора. */
internal enum class PhraseRoute {
    /** Моя речь или эхо моего перевода: переводить нечего, слушаем только «стоп». */
    MINE,

    /** Туркменская речь собеседника: только телефон, звук в облако не уходит (владелец, 27.11). */
    TURKMEN_ON_PHONE,

    /** Остальные языки: сервер распознаёт и называет язык. */
    SERVER,

    /** «Без интернета»: язык собеседника выбран, распознаёт телефон. */
    PHONE;

    companion object {
        private const val TK = RecognitionRouting.LANG_ON_DEVICE_ONLY

        /** Язык собеседника неизвестен: маленькая модель часто слышит туркменский как азербайджанский. */
        private val HEARD_AS_TURKMEN = setOf(TK, "az")

        /** Есть ли смысл определять язык по звуку: только когда в разговоре возможен туркменский. */
        fun needsLanguage(mine: String, theirs: String?): Boolean = mine == TK || theirs == TK || theirs == null

        /**
         * @param detected язык по звуку; null — фраза короче секунды или модели нет.
         */
        fun of(mine: String, theirs: String?, detected: String?): PhraseRoute = when {
            theirs == TK -> if (soundsLike(mine, detected)) MINE else TURKMEN_ON_PHONE
            // Мой язык туркменский: неопознанная короткая фраза может быть моей — в облако её не отдаём.
            mine == TK -> if (detected == null || detected != theirs && soundsLike(TK, detected)) MINE else SERVER
            theirs == null && detected in HEARD_AS_TURKMEN -> TURKMEN_ON_PHONE
            else -> SERVER
        }

        /** Без интернета язык фразы называет только сам телефон; не узнал — считаем собеседником. */
        fun offline(mine: String, detected: String?): PhraseRoute = if (detected == mine) MINE else PHONE

        private fun soundsLike(language: String, detected: String?): Boolean = when (detected) {
            null -> false
            language -> true
            // «Туркменский» в паре с похожим языком (турецкий, узбекский) — это собеседник.
            TK -> false
            else -> RecognitionRouting.isLookalike(language, detected)
        }
    }
}
