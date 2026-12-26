package com.omnix.assistant.voice.stt

/**
 * На каком языке распознавать фразу и можно ли доверять ответу модели на телефоне.
 *
 * Язык интерфейса — только подсказка: человек может при русском интерфейсе сказать фразу
 * по-туркменски или по-английски, и тогда русская модель выдаст мусор. Язык фразы определяет
 * встроенная модель (Whisper tiny) — [effectiveLanguage] решает, верить ли ей.
 */
object RecognitionRouting {

    /** Распознаётся только на телефоне, звук в облако не уходит (решение владельца 2026-11-27). */
    const val LANG_ON_DEVICE_ONLY = "tk"
    const val LANG_RU = "ru"

    /** Языки OMNIX, на которые разрешено переключиться по определению языка. */
    val SUPPORTED = setOf("ru", "tk", "en", "tr", "uz", "kk")

    /** Маленькая модель часто путает туркменский с соседними тюркскими языками. */
    private val TURKMEN_LOOKALIKES = setOf("tk", "tr", "az", "uz", "tt", "ba")

    /** …а русский — с близкими славянскими. */
    private val RUSSIAN_LOOKALIKES = setOf("ru", "uk", "be", "bg", "sr", "mk")

    /** Не меньше стольких букв в секунду речи; меньше — модель на телефоне, похоже, не расслышала. */
    private const val MIN_LETTERS_PER_SECOND = 4

    /** Короткие фразы («да», «стоп») проверке на полноту не подлежат. */
    private const val MIN_CHECK_MS = 1_500L
    private const val RELIABLE_LANGUAGE_MS = 3_500L

    /**
     * @param appHint язык интерфейса («ru», «tk»…).
     * @param detected язык, определённый по звуку; null — не определён (короткая фраза, нет модели).
     */
    fun effectiveLanguage(appHint: String, detected: String?): String {
        val d = detected?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return appHint
        if (isLookalike(appHint, d)) return appHint
        return if (d in SUPPORTED) d else appHint
    }

    /**
     * Фраза не похожа ни на русский, ни на туркменский: какой это язык. Английский определитель
     * узнаёт даже коротким и не путает с туркменским (26.12: 12 из 12 и 0 из 60). Турецкий и
     * узбекский не слушаем: ими он называет туркменский, а тот в облако не уходит.
     * Стук и гул он тоже называет английским, поэтому без слов ([heardWords]) верим только длинной фразе.
     */
    fun thirdLanguage(detected: String?, durationMs: Long, heardWords: Boolean): String? = when (detected) {
        "en" -> detected.takeIf { heardWords || durationMs >= RELIABLE_LANGUAGE_MS }
        "kk" -> detected.takeIf { durationMs >= RELIABLE_LANGUAGE_MS }
        else -> null
    }

    /** Маленькая модель путает [language] с [detected]: на деле это, скорее всего, [language]. */
    fun isLookalike(language: String, detected: String): Boolean = when (language) {
        "tk" -> detected in TURKMEN_LOOKALIKES
        "ru" -> detected in RUSSIAN_LOOKALIKES
        else -> false
    }

    /**
     * Можно ли по звуку понять, на каком языке фраза. Короткую русскую определитель принимает за
     * другую: 23 % ошибок на 1,2 с, 10 % на 2 с, ни одной на 3 с (26.12, 160 записей).
     */
    fun canTellLanguage(appHint: String, durationMs: Long): Boolean =
        appHint != LANG_RU || durationMs >= RELIABLE_LANGUAGE_MS

    /**
     * Можно ли заменять ответ телефона ответом сервера. Туркменский — нет: замер 27.11 на записи
     * с подтверждённым текстом — сервер (Whisper large-v3) WER 122% / CER 45%, телефон
     * (Omnilingual 300M) WER 39% / CER 10%, теперь whisper-base-turkmen-v3 — 37% / 10%.
     */
    fun serverCanImprove(language: String): Boolean = language != LANG_ON_DEVICE_ONLY

    /**
     * Слушать фразу своим захватом (модель на телефоне, затем сервер), а не распознавателем
     * Android. Только для языка приложения ([languageTag] == [appTag]) и когда язык этого
     * требует ([usesOwnRecognizer]: туркменский и русский). Звук из канала
     * ([hasAudioSource]) — тоже своим захватом, если это одна фраза (перебивание OMNIX);
     * непрерывное распознавание из канала — речь собеседника в переводчике — остаётся у Android:
     * свой захват не даёт промежуточного текста.
     */
    fun ownCapture(
        languageTag: String,
        appTag: String,
        usesOwnRecognizer: Boolean,
        hasAudioSource: Boolean,
        continuous: Boolean
    ): Boolean = usesOwnRecognizer && languageTag == appTag && !(hasAudioSource && continuous)

    /** Текст подозрительно короткий для такой длинной фразы — стоит переспросить у сервера. */
    fun looksIncomplete(text: String, durationMs: Long): Boolean {
        if (durationMs < MIN_CHECK_MS) return false
        val letters = text.count { it.isLetter() }
        return letters < durationMs * MIN_LETTERS_PER_SECOND / 1000
    }
}
