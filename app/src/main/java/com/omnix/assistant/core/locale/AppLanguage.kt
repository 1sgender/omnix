package com.omnix.assistant.core.locale

import java.util.Locale

/**
 * Языки OMNIX (решение владельца 2026-10-22): интерфейс и речь. Язык
 * приложения выбирается в «Я → Язык» (per-app language Android 13+) или
 * берётся из системы; [current] читает то, что действует сейчас.
 */
enum class AppLanguage(val code: String, val speechTag: String, val nativeName: String, val promptName: String) {
    TK("tk", "tk-TM", "Türkmençe", "туркменский"),
    RU("ru", "ru-RU", "Русский", "русский"),
    EN("en", "en-US", "English", "английский"),
    TR("tr", "tr-TR", "Türkçe", "турецкий"),
    UZ("uz", "uz-UZ", "Oʻzbekcha", "узбекский"),
    KK("kk", "kk-KZ", "Қазақша", "казахский");

    val locale: Locale get() = Locale.forLanguageTag(speechTag)

    companion object {
        /** Язык процесса: per-app язык Android меняет Locale.getDefault(). */
        fun current(): AppLanguage = fromLocale(Locale.getDefault())

        fun fromLocale(locale: Locale): AppLanguage = fromCode(locale.language) ?: RU

        fun fromCode(code: String?): AppLanguage? {
            val c = code?.lowercase() ?: return null
            // Старый код туркменского в некоторых системах — «tuk».
            return entries.firstOrNull { it.code == c } ?: if (c == "tuk") TK else null
        }
    }
}

/** Языки распознавания и озвучки: у системных движков туркменского нет. */
object SpeechLanguage {

    /** Код языка для серверного распознавания (Whisper). */
    const val SERVER_HINT_TK = "tk"

    const val SERVER_HINT_RU = "ru"

    /**
     * Свой захват микрофона: сначала модель на телефоне, затем сервер. Туркменского у
     * Android-распознавателя нет — он всегда так. Русский — только без интернета: с интернетом
     * распознаватель Google быстрее (слова на экране по ходу речи) и точнее маленькой модели на
     * телефоне, которая давала мусор (отчёт владельца 2026-11-27, заменяет решение 2026-11-17).
     */
    fun usesServerRecognition(language: AppLanguage = AppLanguage.current(), online: Boolean = true): Boolean =
        language == AppLanguage.TK || (language == AppLanguage.RU && !online)

    /** Код языка для распознавания на телефоне и сервере. */
    fun serverHint(language: AppLanguage = AppLanguage.current()): String =
        if (language == AppLanguage.RU) SERVER_HINT_RU else SERVER_HINT_TK

    /** Распознаватель Android: туркменского нет — слушаем по-русски (запасной тег). */
    fun recognitionTag(language: AppLanguage = AppLanguage.current()): String =
        if (language == AppLanguage.TK) AppLanguage.RU.speechTag else language.speechTag

    /**
     * Голос: язык интерфейса, если движок его знает, иначе русский, иначе
     * английский. Туркменский голос появится вместе с собственным голосом OMNIX.
     */
    fun ttsLocale(language: AppLanguage = AppLanguage.current(), isAvailable: (Locale) -> Boolean): Locale =
        sequenceOf(language.locale, AppLanguage.RU.locale, Locale.US).firstOrNull(isAvailable) ?: Locale.US

    /**
     * Каким голосом читать [text]. Ответ приходит на языке, на котором спросили ([answerHint]),
     * а не обязательно на языке интерфейса: русский ответ при туркменском интерфейсе читал
     * туркменский голос, туркменский при русском — русский. Язык угадывается по письму и
     * буквам, которые есть только в одном из языков OMNIX; неясно — язык интерфейса [app].
     */
    fun voiceLanguageFor(text: String, app: AppLanguage = AppLanguage.current()): AppLanguage {
        var cyrillic = 0
        var latin = 0
        for (c in text) {
            if (!c.isLetter()) continue
            if (c in 'Ѐ'..'ӿ') cyrillic++ else latin++
        }
        val letters = cyrillic + latin
        if (letters == 0) return app
        val lower = text.lowercase()
        return when {
            cyrillic >= letters * SCRIPT_SHARE ->
                if (lower.any { it in KAZAKH_LETTERS }) AppLanguage.KK else AppLanguage.RU
            latin >= letters * SCRIPT_SHARE -> latinLanguage(lower)
                ?: if (app == AppLanguage.RU || app == AppLanguage.KK) AppLanguage.EN else app
            else -> app
        }
    }

    /** Язык латинского текста по особым буквам и частым английским словам; null — не ясно. */
    private fun latinLanguage(lower: String): AppLanguage? = when {
        lower.any { it in TURKMEN_LETTERS } -> AppLanguage.TK
        lower.any { it in TURKISH_LETTERS } -> AppLanguage.TR
        // Английский раньше узбекского: «who's» содержит «o'», но это не узбекская буква.
        lower.split(NON_LETTERS).count { it in ENGLISH_WORDS } >= MIN_ENGLISH_WORDS -> AppLanguage.EN
        UZBEK_MARKS.any { it in lower } -> AppLanguage.UZ
        else -> null
    }

    /** Доля букв одного письма, с которой текст считается написанным им. */
    private const val SCRIPT_SHARE = 0.6

    private const val KAZAKH_LETTERS = "әғқңөұүһі"
    private const val TURKMEN_LETTERS = "ňýäž"
    private const val TURKISH_LETTERS = "ğı"
    private val UZBEK_MARKS = listOf("oʻ", "gʻ", "o‘", "g‘", "o'", "g'")
    private val ENGLISH_WORDS = setOf(
        "the", "you", "your", "is", "are", "and", "what", "this", "that", "it's", "i'm", "with", "for", "of", "to"
    )
    private const val MIN_ENGLISH_WORDS = 2
    private val NON_LETTERS = Regex("[^\\p{L}']+")

    /**
     * Строка для системного промпта: на каком языке отвечать. Пользователь
     * может заговорить на другом — тогда отвечаем на его языке.
     */
    fun answerHint(language: AppLanguage = AppLanguage.current()): String =
        "Язык интерфейса пользователя — ${language.promptName}. Отвечай на том языке, на котором " +
            "пользователь к тебе обратился; если язык непонятен — на ${language.promptName}."
}
