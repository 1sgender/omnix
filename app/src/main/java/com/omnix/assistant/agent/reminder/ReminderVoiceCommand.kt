package com.omnix.assistant.agent.reminder

/**
 * Голосовой ответ на сработавшее напоминание: «готово» / «отложи на 10 минут» — и отмена
 * того, что ещё ждёт: «отмени напоминание про хлеб». И вопрос «какие у меня напоминания».
 * Языки: русский, английский, туркменский, турецкий, узбекский (латиница), казахский.
 *
 * Берём только фразу целиком: «отложи звонок маме» или «готово, поехали» сюда не
 * попадают, лишние слова пропускаются только из списка безобидных. Чистая логика
 * без Android: проверяется юнит-тестами.
 */
object ReminderVoiceCommand {

    /** Инструмент, который исполняет команду (см. ReminderVoiceTool). */
    const val TOOL_ID = "productivity.reminder_reply"

    const val ARG_ACTION = "action"
    const val ARG_MINUTES = "minutes"
    const val ACTION_DONE = "done"
    const val ACTION_SNOOZE = "snooze"
    const val ACTION_CANCEL = "cancel"
    const val ACTION_LIST = "list"
    const val ARG_ABOUT = "about"

    /** На сколько откладываем, если срок не назван. */
    const val DEFAULT_SNOOZE_MINUTES = ReminderManager.SNOOZE_MINUTES

    /** Больше суток откладывать голосом не даём: скорее всего это ошибка распознавания. */
    const val MAX_SNOOZE_MINUTES = 24 * 60

    sealed interface Command {
        data object Done : Command
        data class Snooze(val minutes: Int) : Command

        /** [about] — о чём напоминание или на когда; пусто — человек не уточнил. */
        data class Cancel(val about: String) : Command

        /** «Покажи мои напоминания»: раньше отвечал ИИ, не видя их, — «напоминаний нет» (аудит 24.12). */
        data object ShowAll : Command
    }

    private val APOSTROPHES = Regex("['’ʼ‘ʻ`´]")
    private val PUNCTUATION = Regex("[,.!?«»\":;…]")
    private val SPACES = Regex("\\s+")
    private val LEADING_WAKE = Regex("^(?:омни|omni|омникс|omnix)\\s+")

    // Границы слов через lookaround: \b в разных движках по-разному понимает кириллицу.
    private const val L0 = "(?<![\\p{L}\\p{N}])"
    private const val L1 = "(?![\\p{L}\\p{N}])"

    // ---------- «Готово» ----------

    /** Слова, которые можно выкинуть, не меняя смысла: «напоминание выполнено», «it is done». */
    private val DONE_FILLER = setOf(
        "напоминание", "напоминание", "пожалуйста", "все", "всё", "уже", "я", "это", "оно", "мое", "моё",
        "it", "its", "is", "i", "im", "ive", "all", "the", "reminder", "please", "thats", "that", "this",
        "hatırlatma", "hatirlatma", "artık", "artik", "bu", "ben",
        "ýatlatma", "indi", "men", "bu",
        "eslatma", "endi", "men", "bu",
        "еске", "салу", "ескерту", "енді", "мен", "бұл"
    )

    private val DONE_PHRASES = setOf(
        // ru
        "готово", "готов", "сделано", "сделал", "сделала", "выполнено", "выполнил", "выполнила",
        "закончил", "закончила", "завершено", "отметь выполненным", "отметь выполненной", "отметь выполненное",
        "отметь как выполненное", "отметь как выполненный", "отметь как сделанное", "отметь сделанным",
        "отметить выполненным", "закрой", "закрыто",
        // en
        "done", "finished", "completed", "complete", "mark done", "mark as done", "mark as complete",
        "mark as completed", "mark as finished", "mark complete", "mark completed",
        // tk
        "taýýar", "taýyn", "edildi", "ýerine ýetirildi", "ýerine ýetirdim", "gutardym", "etdim",
        "tamamlandy", "bitdi", "tamamlady", "bellik et ýerine ýetirildi",
        // tr
        "tamamlandı", "tamamlandi", "yapıldı", "yapildi", "bitti", "yaptım", "yaptim", "bitirdim",
        "tamamlandı olarak işaretle", "tamamlandı işaretle",
        // uz
        "bajarildi", "bajardim", "tayyor", "tugadi", "qildim", "bitdi", "tamom", "bajarildi deb belgila",
        // kk
        "дайын", "орындалды", "орындадым", "жасадым", "аяқталды", "бітті", "аяқтадым", "орындалды деп белгіле"
    )

    // ---------- «Отложи» ----------

    private val SNOOZE_VERB = Regex(
        L0 + "(?:" +
            // ru
            "отложи(?:ть)?|отлож|перенеси(?:ть)?|напомни\\s+(?:мне\\s+)?(?:еще\\s+раз|ещё\\s+раз|позже|попозже|потом|позднее)|" +
            // en
            "snooze|postpone|remind\\s+me\\s+(?:again\\s+)?(?:later|again)|later|" +
            // tk
            "yza\\s+goý|yza\\s+goy|soňa\\s+goý|sona\\s+goy|soňrak\\s+ýatla|soňrak\\s+ýatlat|ýene\\s+ýatla|" +
            // tr
            "ertele|sonra\\s+(?:tekrar\\s+)?hatırlat|sonra\\s+(?:tekrar\\s+)?hatirlat|tekrar\\s+hatırlat|" +
            // uz
            "keyinga\\s+qoldir|keyinga\\s+surib\\s+qo[yg]|surib\\s+qo[yg]|kechiktir|keyinroq\\s+eslat|" +
            // kk
            "кейінге\\s+қалдыр|кейінірек\\s+еске\\s+сал|кейін\\s+еске\\s+сал|ысыр" +
            ")" + L1
    )

    /** Слова вокруг срока, которые не несут смысла: «отложи ЭТО напоминание НА 10 минут». */
    private val SNOOZE_FILLER = setOf(
        "напоминание", "это", "его", "её", "ее", "мне", "пожалуйста", "на", "через", "ещё", "еще", "его",
        "it", "the", "reminder", "please", "for", "by", "in", "this", "that", "me", "my",
        "hatırlatmayı", "hatırlatma", "hatirlatma", "bunu", "onu", "lütfen", "lutfen", "beni", "bana",
        "ýatlatmany", "ýatlatma", "muny", "bu", "haýyş", "haysy",
        "eslatmani", "eslatma", "buni", "iltimos", "meni",
        "еске", "салуды", "ескертуді", "мұны", "оны", "өтінемін", "маған"
    )

    private const val NUMBER_WORDS =
        "(?:один|одну|одна|пять|десять|пятнадцать|двадцать|тридцать|an?|one|five|ten|fifteen|twenty|thirty|bir|бір)"
    private const val AMOUNT = "(\\d{1,4}|$NUMBER_WORDS)"
    private const val MIN_UNIT =
        "(?:минут\\p{L}*|мин|minutes?|mins?|dakika\\p{L}*|dk|minut\\p{L}*|daqiqa\\p{L}*|дақиқа\\p{L}*)"
    private const val HOUR_UNIT = "(?:час\\p{L}*|hours?|hrs?|saat\\p{L}*|sagat\\p{L}*|soat\\p{L}*|сағат\\p{L}*)"

    private val HALF_HOUR = Regex(
        L0 + "(?:полчаса|half\\s+an?\\s+hour|half\\s+hour|yarım\\s+saat\\p{L}*|yarim\\s+saat\\p{L}*|" +
            "ýarym\\s+sagat\\p{L}*|yarim\\s+soat\\p{L}*|жарты\\s+сағат\\p{L}*)" + L1
    )
    private val ONE_WORD = Regex(L0 + "(час|минуту|минутку)" + L1)
    private val MINUTES = Regex(L0 + AMOUNT + "\\s*" + MIN_UNIT + L1)
    private val HOURS = Regex(L0 + AMOUNT + "\\s*" + HOUR_UNIT + L1)

    private val WORD_VALUES = mapOf(
        "один" to 1, "одну" to 1, "одна" to 1, "a" to 1, "an" to 1, "one" to 1, "bir" to 1, "бір" to 1,
        "пять" to 5, "five" to 5, "десять" to 10, "ten" to 10, "пятнадцать" to 15, "fifteen" to 15,
        "двадцать" to 20, "twenty" to 20, "тридцать" to 30, "thirty" to 30
    )

    /** Срок и кусок фразы, который его назвал (его потом вычёркиваем). */
    private class Duration(val minutes: Int, val range: IntRange)

    private fun findDuration(q: String): Duration? {
        HALF_HOUR.find(q)?.let { return Duration(30, it.range) }
        for ((regex, unit) in listOf(MINUTES to 1, HOURS to 60)) {
            val match = regex.find(q) ?: continue
            val raw = match.groupValues[1]
            val amount = raw.toIntOrNull() ?: WORD_VALUES[raw] ?: continue
            return Duration(amount * unit, match.range)
        }
        // «на час», «на минуту»: без числа, поэтому проверяем после «1 час».
        ONE_WORD.find(q)?.let { return Duration(if (it.groupValues[1] == "час") 60 else 1, it.range) }
        return null
    }

    internal fun normalize(text: String): String = text.lowercase()
        .replace(APOSTROPHES, "")
        .replace(PUNCTUATION, " ")
        .replace(SPACES, " ")
        .trim()
        .replace(LEADING_WAKE, "")
        .trim()

    /** Фраза пользователя → «готово» или «отложи»; null — это не ответ на напоминание. */
    fun parse(text: String): Command? {
        val q = normalize(text)
        if (q.isEmpty()) return null
        return parseCancel(q) ?: parseSnooze(q) ?: parseList(q) ?: parseDone(q)
    }

    // ---------- «Какие у меня напоминания» ----------

    private val LIST_NOUN = Regex(
        L0 + "(?:напоминани[яй]|напоминалк[иу]|reminders|ýatlatma(?:lar\\p{L}*|m)|" +
            "hatırlat(?:ma|ıcı)lar\\p{L}*|eslatmalar\\p{L}*|ескертулер\\p{L}*|еске\\s+салулар\\p{L}*)" + L1
    )

    /** Слова вокруг, с которыми это всё ещё просьба показать, а не поставить или убрать. */
    internal val LIST_FILLER = setOf(
        "покажи", "покажите", "назови", "перечисли", "прочитай", "скажи", "расскажи", "какие", "сколько", "есть", "ли",
        "у", "меня", "мне", "мои", "моих", "все", "всё", "список", "всех", "стоят", "стоит", "поставлены", "поставлено",
        "запланированы", "запланировано", "активные", "ближайшие", "сейчас", "сегодня", "завтра", "на", "неделю", "эту",
        "про", "а", "и", "пожалуйста", "будут",
        "show", "list", "read", "tell", "me", "what", "which", "are", "do", "i", "have", "any", "all", "my", "the", "of",
        "active", "upcoming", "set", "for", "today", "tomorrow", "there", "please", "how", "many",
        "görkez", "aýt", "oka", "haýsy", "näçe", "bar", "barmy", "meniň", "mende", "ähli", "hemme", "şu", "gün", "ertir",
        "göster", "söyle", "oku", "hangi", "kaç", "var", "mı", "benim", "tüm", "bütün", "bugün", "yarın", "neler", "bugünkü",
        "korsat", "ayt", "oqi", "qanday", "qaysi", "nechta", "bor", "bormi", "mening", "menda", "barcha", "hamma", "bugun", "ertaga",
        "көрсет", "айт", "оқы", "қандай", "қайсы", "қанша", "бар", "ма", "менің", "менде", "барлық", "бүгін", "ертең", "бүгінгі"
    )

    private val LIST_ABOUT_WHAT = Regex("^о\\s+ч[её]м\\s+(?:ты\\s+)?(?:мне\\s+)?(?:должен\\s+|должна\\s+)?напомни(?:шь|ть)(?:\\s+мне)?(?:\\s+(?:сегодня|завтра))?$")

    private fun parseList(q: String): Command? {
        if (LIST_ABOUT_WHAT.matches(q)) return Command.ShowAll
        val noun = LIST_NOUN.find(q) ?: return null
        val around = q.removeRange(noun.range).split(' ').filter { it.isNotEmpty() }
        return if (around.all { it in LIST_FILLER }) Command.ShowAll else null
    }

    private val CANCEL = listOf(
        // ru, en: глагол впереди, о чём — после слова «напоминание».
        Regex("^(?:отмени|удали|убери|отключи|сними)(?:те)?\\s+(?:(?:мое|моё|это|мне|все|всё)\\s+)?напоминани[ея]$L1(.*)$"),
        Regex("^(?:cancel|delete|remove)\\s+(?:(?:the|my|this)\\s+)?reminder$L1(.*)$"),
        // tk, tr, uz, kk: глагол в конце, о чём — перед словом «напоминание».
        Regex("^(.*?)$L0(?:ýatlatmany|ýatlatmamy)\\s+(?:aýyr|ýatyr|poz|öçür)$"),
        Regex("^(.*?)$L0(?:hatırlatmayı|hatırlatmamı|hatırlatıcıyı)\\s+(?:iptal\\s+et|kaldır|sil)$"),
        Regex("^(.*?)$L0(?:eslatmani|eslatmamni)\\s+(?:bekor\\s+qil|ochir|olib\\s+tashla)$"),
        Regex("^(.*?)$L0(?:еске\\s+салуды|ескертуді)\\s+(?:болдырма|жой|өшір)$")
    )

    private val CANCEL_FILLER = setOf(
        "про", "о", "об", "обо", "на", "в", "к", "что", "надо", "нужно", "мне", "пожалуйста", "все", "всё",
        "about", "to", "for", "at", "on", "the", "please", "hakynda", "barada", "üçin", "için", "haqida", "туралы"
    )

    private fun parseCancel(q: String): Command? = CANCEL.firstNotNullOfOrNull { it.find(q) }?.let { match ->
        Command.Cancel(match.groupValues[1].trim())
    }

    /**
     * Говорят ли об этом напоминании: каждое слово [about] есть в его тексте или времени. Окончания
     * не важны («про хлеб» — «Купить хлеба»), числа сравниваются целиком.
     */
    fun isAbout(about: String, reminder: String): Boolean {
        val words = wordsOf(reminder)
        return wordsOf(about).filter { it !in CANCEL_FILLER }.all { said -> words.any { sameWord(said, it) } }
    }

    private fun wordsOf(text: String): List<String> =
        text.lowercase().split(NOT_WORD).filter { it.isNotEmpty() }.map { it.toIntOrNull()?.toString() ?: it }

    private fun sameWord(a: String, b: String): Boolean {
        if (a.first().isDigit() || b.first().isDigit()) return a == b
        val shorter = minOf(a.length, b.length)
        return a.commonPrefixWith(b).length >= if (shorter <= SHORT_WORD) shorter.coerceAtMost(2) else maxOf(SHORT_WORD, shorter - 2)
    }

    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private const val SHORT_WORD = 3

    private fun parseDone(q: String): Command? {
        val rest = q.split(' ').filter { it !in DONE_FILLER }.joinToString(" ")
        return if (rest in DONE_PHRASES) Command.Done else null
    }

    private fun parseSnooze(q: String): Command? {
        val verb = SNOOZE_VERB.find(q) ?: return null
        // Срок ищем вне глагола: «напомни через 10 минут» не должно превращаться в отложить.
        val outside = q.removeRange(verb.range.first, verb.range.last + 1)
        val duration = findDuration(outside)
        val rest = (if (duration == null) outside else outside.removeRange(duration.range.first, duration.range.last + 1))
            .split(' ')
            .filter { it.isNotEmpty() }
        if (rest.any { it !in SNOOZE_FILLER }) return null
        val minutes = duration?.minutes ?: DEFAULT_SNOOZE_MINUTES
        return if (minutes in 1..MAX_SNOOZE_MINUTES) Command.Snooze(minutes) else null
    }
}
