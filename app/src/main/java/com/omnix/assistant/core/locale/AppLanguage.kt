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
     * Свой захват микрофона вместо распознавателя Android. Туркменского у него нет. Русский —
     * всегда, когда на телефоне есть улучшенная модель ([russianModel]): слова так же появляются
     * по ходу речи, а бипа, который Android не даёт отключить, нет вовсе (просьба владельца
     * 25.12). Без неё — только без интернета: маленькая модель давала мусор (отчёт 27.11).
     */
    fun usesServerRecognition(
        language: AppLanguage = AppLanguage.current(),
        russianModel: Boolean = false,
        online: () -> Boolean = { true }
    ): Boolean = language == AppLanguage.TK || (language == AppLanguage.RU && (russianModel || !online()))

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
            latin >= letters * SCRIPT_SHARE -> latinLanguage(lower) ?: when {
                app != AppLanguage.RU && app != AppLanguage.KK -> app
                // «Size kim gerek?»: ни одной особой буквы, но на английский не похоже.
                LetterTriples.share(lower, LetterTriples.TURKMEN) >= TURKMEN_SHARE -> AppLanguage.TK
                else -> AppLanguage.EN
            }
            else -> app
        }
    }

    /** Язык [text], если он виден по самому тексту; null — не ясно (имя, число, пара слов). */
    fun certainLanguage(text: String): AppLanguage? {
        val letters = text.count { it.isLetter() }
        if (letters == 0) return null
        val cyrillic = text.count { it.isLetter() && it in 'Ѐ'..'ӿ' }
        val lower = text.lowercase()
        return when {
            cyrillic >= letters * SCRIPT_SHARE ->
                if (lower.any { it in KAZAKH_LETTERS }) AppLanguage.KK else AppLanguage.RU
            letters - cyrillic >= letters * SCRIPT_SHARE -> latinLanguage(lower)
            else -> null
        }
    }

    /** Язык латинского текста по особым буквам и частым словам; null — не ясно. */
    private fun latinLanguage(lower: String): AppLanguage? = when {
        lower.any { it in TURKMEN_LETTERS } -> AppLanguage.TK
        lower.any { it in TURKISH_LETTERS } -> AppLanguage.TR
        isPlainTurkmen(lower) -> AppLanguage.TK
        // Английский раньше узбекского: «who's» содержит «o'», но это не узбекская буква.
        lower.split(NON_LETTERS).count { it in ENGLISH_WORDS } >= MIN_ENGLISH_WORDS -> AppLanguage.EN
        UZBEK_MARKS.any { it in lower } -> AppLanguage.UZ
        else -> null
    }

    /**
     * Туркменский без особых букв: в переписке пишут «nahili, nirede sen, gelyarin».
     * Коротким сообщениям хватает одного такого слова, длинным — двух.
     */
    private fun isPlainTurkmen(lower: String): Boolean {
        val words = lower.split(NON_LETTERS).filter { it.isNotEmpty() }
        val hits = words.count { it in TURKMEN_WORDS || TURKMEN_VERB.matches(it) }
        return hits >= if (words.size <= SHORT_MESSAGE_WORDS) 1 else 2
    }

    private const val SHORT_MESSAGE_WORDS = 4
    private val TURKMEN_VERB = Regex("\\p{L}{2,}(yaryn|yarin|yarsyn|yarsin|yarys|yaris|yarlar)")
    private val TURKMEN_WORDS = setOf(
        "nahili", "nahilisin", "nirede", "nirde", "nira", "nireden", "hacan", "haçan", "nace", "naçe", "nadip",
        "bolyar", "bolya", "bolyarmy", "yagday", "yagdaylar", "yagdayyn", "gowy", "gowumy", "gowymy", "gowuja",
        "sagbol", "sagboluň", "hawa", "habar", "habarlar", "habaryn", "ertir", "agsam", "agşam", "dusundim",
        "düşündim", "dusnukli", "düşnükli", "dostum", "hazir", "häzir", "gelyan", "gidyan", "edyan", "aydyan",
        "aydaray", "ugrat", "ugradaryn", "ugradayyn", "oyde", "öýde", "okuwda", "kakam", "ejem", "howwa",
        "yogam", "eyle", "eyleme", "seyle", "şeyle", "beyle", "gaty", "onat", "yagsy", "ýagşy",
        "tuweleme", "gerekmi", "geldim", "geldin", "geldinmi", "gelersin", "gideris", "gelsene", "aytsana",
        "salam", "salamalar", "hayys", "haýyş", "wagtyn", "wagtyň", "bilyan", "bilemok", "bilmedim"
    )

    /** Доля букв одного письма, с которой текст считается написанным им. */
    private const val SCRIPT_SHARE = 0.6

    /** Туркменские фразы без особых букв набирают от 0,8, английские и названия — до 0,7 (26.12). */
    private const val TURKMEN_SHARE = 0.75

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

    /** То же для модели на телефоне: каждое слово правил она читает перед ответом. */
    fun shortAnswerHint(language: AppLanguage = AppLanguage.current()): String =
        "Отвечай на языке вопроса, обычно это ${language.promptName}."
}
