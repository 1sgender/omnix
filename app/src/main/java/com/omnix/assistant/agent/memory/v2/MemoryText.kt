package com.omnix.assistant.agent.memory.v2

/**
 * Лёгкая обработка текста для памяти (уровень 2 извлечения и лексический
 * сигнал поиска): язык фразы, нормализация, основы слов RU/TK/EN, общие
 * понятия между языками («сон» = «uky» = «sleep»), города Туркменистана в трёх
 * написаниях. Без моделей и сети, микросекунды на фразу.
 */
object MemoryText {

    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private const val TURKMEN_LETTERS = "äçňöşüýž"
    private val TURKMEN_WORDS = setOf(
        "men", "meniň", "menin", "maňa", "mana", "mende", "biz", "bilen", "üçin", "ucin", "hem", "däl", "dal",
        "ýaşaýaryn", "yasayaryn", "işleýärin", "isleyarin", "halaýaryn", "halayaryn", "adym", "ýok", "yok", "näme", "name"
    )
    /** Служебные английские слова: «we», «bar» бывают и туркменскими, решает перевес. */
    private val ENGLISH_WORDS = setOf("i", "my", "me", "we", "you", "the", "a", "an", "is", "am", "are", "in", "to", "of", "and", "use", "have")

    /** ru, tk или en: туркменские буквы или служебные слова — tk, кириллица — ru. */
    fun language(text: String): String {
        val lower = text.lowercase()
        if (lower.any { it in TURKMEN_LETTERS }) return "tk"
        val words = words(lower)
        val tk = words.count { it in TURKMEN_WORDS }
        if (tk >= 1 && tk > words.count { it in ENGLISH_WORDS } && lower.none { it in 'а'..'я' }) return "tk"
        val cyr = lower.count { it in 'а'..'я' || it == 'ё' }
        val lat = lower.count { it in 'a'..'z' }
        return if (cyr >= lat && cyr > 0) "ru" else "en"
    }

    /** Нижний регистр, ё → е, туркменские буквы сохраняются. */
    fun normalize(text: String): String = text.lowercase().replace('ё', 'е').trim()

    /** Туркменские буквы в латиницу ASCII: «ýaşaýaryn» → «yasayaryn» (STT пишет по-разному). */
    fun fold(text: String): String = buildString(text.length) {
        for (c in text) {
            append(
                when (c) {
                    'ä' -> 'a'
                    'ç' -> 'c'
                    'ň' -> 'n'
                    'ö' -> 'o'
                    'ş' -> 's'
                    'ü' -> 'u'
                    'ý' -> 'y'
                    'ž' -> 'z'
                    'ё' -> 'е'
                    else -> c
                }
            )
        }
    }

    fun words(text: String): List<String> = normalize(text).split(SPLIT).filter { it.isNotEmpty() }

    /** Ключ сравнения значения: «Мары», «мары.» → «мары»; «FreelanceTM» → «freelancetm». */
    fun key(text: String): String = fold(normalize(text)).split(SPLIT).filter { it.isNotEmpty() }.joinToString("-")

    private val RU_ENDINGS = listOf(
        "иями", "ями", "ами", "его", "ого", "ему", "ому", "ыми", "ими", "ешь", "ишь", "ете", "ите",
        "ают", "яют", "уют", "ют", "ут", "ат", "ят", "ах", "ях", "ов", "ев", "ей", "ой", "ом", "ем", "ам", "ям", "им", "ым", "их", "ых",
        "ую", "юю", "ая", "яя", "ое", "ее", "ые", "ие", "ый", "ий", "ть", "ся", "сь", "ла", "ли", "ло",
        "а", "я", "ы", "и", "е", "у", "ю", "о", "ь", "й"
    )
    private val TK_SUFFIXES = listOf(
        "lardan", "lerden", "larda", "lerde", "lary", "leri", "lar", "ler",
        "nyň", "niň", "nyn", "nin", "dan", "den", "tan", "ten", "da", "de", "ta", "te",
        "ga", "ge", "ka", "ke", "ymyz", "imiz", "ym", "im", "um", "üm", "yň", "iň", "y", "i", "a", "e"
    )
    private val EN_SUFFIXES = listOf("ing", "ed", "es", "ly", "s")

    /** Основа слова: окончания срезаются, но основа не короче трёх букв. */
    fun stem(word: String, language: String = language(word)): String {
        val w = normalize(word)
        val suffixes = when (language) {
            "ru" -> RU_ENDINGS
            "tk" -> TK_SUFFIXES
            else -> EN_SUFFIXES
        }
        var result = w
        // Два прохода: «просыпаться» → «просыпать» → «просыпа».
        repeat(2) {
            val suffix = suffixes.firstOrNull { result.endsWith(it) && result.length - it.length >= MIN_STEM }
            if (suffix != null) result = result.dropLast(suffix.length)
        }
        return fold(result)
    }

    /** Основы значимых слов фразы (без служебных). */
    fun stems(text: String): List<String> {
        val lang = language(text)
        return words(text).filter { it.length >= 2 && it !in STOP_WORDS }.map { stem(it, lang) }
    }

    /**
     * Общие понятия по основам слов на трёх языках. «Мне тяжело просыпаться» и
     * «как наладить режим сна» делят понятие «sleep» без общих слов.
     */
    fun concepts(text: String): Set<String> {
        val folded = fold(normalize(text))
        val tokens = words(folded)
        val result = HashSet<String>()
        for ((concept, prefixes) in CONCEPTS) {
            if (tokens.any { t -> prefixes.any { p -> matchesConcept(t, p) } }) result += concept
        }
        City.find(text)?.let { result += "city:${it.id}" }
        return result
    }

    /** «=слово» — только целое слово, иначе начало слова. */
    private fun matchesConcept(token: String, pattern: String): Boolean =
        if (pattern.startsWith("=")) token == pattern.substring(1) else token.startsWith(pattern)

    /** Одна основа у двух слов: совпадает или одно — начало другого (не короче четырёх букв). */
    fun sameStem(a: String, b: String): Boolean =
        a == b || (a.length >= MIN_COMMON && b.length >= MIN_COMMON && (a.startsWith(b) || b.startsWith(a)))

    private const val MIN_STEM = 3
    private const val MIN_COMMON = 4

    val STOP_WORDS: Set<String> = setOf(
        // ru
        "я", "мне", "меня", "мной", "мой", "моя", "мое", "моё", "мои", "у", "в", "во", "на", "и", "а", "но", "с", "со",
        "по", "к", "ко", "о", "об", "от", "до", "из", "за", "это", "этот", "эта", "что", "как", "так", "же", "ли",
        "не", "да", "нет", "ты", "вы", "он", "она", "они", "мы", "его", "ее", "её", "их", "для", "при", "уже",
        "еще", "ещё", "очень", "там", "тут", "был", "была", "было", "будет", "есть",
        // tk
        "men", "meniň", "menin", "maňa", "mana", "sen", "siz", "ol", "biz", "olar", "we", "bilen", "hem", "bu",
        "şu", "su", "näme", "name", "nähili", "nahili", "nirede", "üçin", "ucin", "däl", "dal",
        // en
        "i", "me", "my", "mine", "you", "your", "he", "she", "it", "we", "they", "a", "an", "the", "and", "or",
        "but", "in", "on", "at", "to", "of", "for", "with", "is", "am", "are", "was", "were", "be", "do", "does",
        "did", "what", "how", "where", "when", "that", "this"
    )

    /** Понятие → начала слов (после [fold]): ru, tk, en вместе. */
    private val CONCEPTS: Map<String, List<String>> = conceptTable().mapValues { (_, list) -> list.map { fold(it) } }

    private fun conceptTable(): Map<String, List<String>> = mapOf(
        "sleep" to listOf(
            "сон", "сна", "сну", "спат", "сплю", "спит", "просып", "проснут", "уснут", "засып", "бессон", "высып",
            "будиль", "режим", "подъем", "вставать", "встаю", "=встать", "uky", "ukla", "yatyp", "yatmak", "oyan", "=turmak", "turmagy", "=turyaryn", "sleep", "slept", "wake", "woke", "insomn", "bedtime"
        ),
        "home" to listOf("живу", "живет", "жила", "жил", "дом", "переех", "кварт", "yasa", "=oy", "=oyum", "goc", "live", "home", "moved", "apartment"),
        "work" to listOf(
            "работ", "професс", "должн", "компан", "офис", "карьер", "программ", "разработ",
            "isle", "=isim", "=isde", "kar", "work", "job", "office", "career", "developer", "engineer"
        ),
        "food" to listOf(
            "еда", "кофе", "чай", "плов", "кушат", "поест", "=ем", "ужин", "обед", "завтрак", "приготов", "рецепт", "пить", "выпи", "попи", "напит",
            "nahar", "kofe", "=cay", "palow", "iym", "iyse", "iyme", "agsamlyk", "ertirlik",
            "food", "=eat", "coffee", "=tea", "dinner", "lunch", "breakfast", "cook", "recipe", "drink"
        ),
        "pet" to listOf("собак", "кошк", "=кот", "питом", "щен", "itim", "pisik", "dog", "=cat", "=pet", "puppy"),
        "family" to listOf(
            "мам", "пап", "отец", "мать", "жен", "муж", "сын", "доч", "брат", "сестр", "семья", "семьи", "семье", "семей", "родител",
            "eje", "kaka", "ayal", "adam", "ogl", "gyz", "dogan", "uya", "maşgala", "masgala",
            "mom", "mother", "dad", "father", "wife", "husband", "son", "daughter", "brother", "sister", "family"
        ),
        "health" to listOf(
            "здоров", "болез", "болит", "врач", "лекарств", "диабет", "давлен", "аллерг",
            "saglyk", "kesel", "lukman", "derman", "health", "doctor", "medicine", "allerg", "diabet"
        ),
        "project" to listOf("проект", "стартап", "приложен", "taslama", "proyekt", "project", "startup", "=app"),
        "study" to listOf("учеб", "учит", "учу", "изуч", "выуч", "курс", "экзамен", "okay", "okamak", "owren", "study", "learn", "course", "exam"),
        "language" to listOf("англ", "русск", "туркм", "язык", "iňlis", "inlis", "rus", "turkmen", "dil", "english", "language"),
        "sport" to listOf("спорт", "бег", "зал", "трениров", "футбол", "sport", "ylga", "türgen", "turgen", "gym", "run", "football", "workout"),
        "car" to listOf("машин", "авто", "bmw", "toyota", "maşyn", "masyn", "car", "drive"),
        "money" to listOf("деньг", "зарплат", "кредит", "долг", "pul", "aylyk", "karz", "money", "salary", "loan", "debt"),
        "plans" to listOf("план", "цел", "мечт", "хочу", "meyil", "maksat", "arzuw", "isleyan", "plan", "goal", "dream", "want")
    )
}

/** Города Туркменистана и частые города в трёх написаниях: «в Ашхабаде» = «Aşgabatda» = «in Ashgabat». */
data class City(val id: String, val ru: String, val tk: String, val en: String, val forms: List<String>) {

    fun display(language: String): String = when (language) {
        "tk" -> tk
        "en" -> en
        else -> ru
    }

    companion object {
        val ALL: List<City> = listOf(
            City("ashgabat", "Ашхабад", "Aşgabat", "Ashgabat", listOf("ашхабад", "ашгабат", "asgabat", "asgabad", "ashgabat", "ashkhabad")),
            City("mary", "Мары", "Mary", "Mary", listOf("мары", "mary", "mara")),
            City("turkmenabat", "Туркменабат", "Türkmenabat", "Turkmenabat", listOf("туркменабат", "turkmenabat", "turkmenabad", "чарджоу", "чарджев")),
            City("dashoguz", "Дашогуз", "Daşoguz", "Dashoguz", listOf("дашогуз", "дашховуз", "dasoguz", "dashoguz")),
            City("balkanabat", "Балканабат", "Balkanabat", "Balkanabat", listOf("балканабат", "небитдаг", "balkanabat", "balkanabad")),
            City("turkmenbashi", "Туркменбаши", "Türkmenbaşy", "Turkmenbashi", listOf("туркменбаши", "красноводск", "turkmenbasy", "turkmenbashi")),
            City("tejen", "Теджен", "Tejen", "Tejen", listOf("теджен", "tejen")),
            City("bayramaly", "Байрамали", "Baýramaly", "Bayramaly", listOf("байрамали", "bayramaly")),
            City("abadan", "Абадан", "Abadan", "Abadan", listOf("абадан", "abadan")),
            City("anew", "Анау", "Änew", "Anau", listOf("анау", "anew", "anau")),
            City("arkadag", "Аркадаг", "Arkadag", "Arkadag", listOf("аркадаг", "arkadag")),
            City("moscow", "Москва", "Moskwa", "Moscow", listOf("москв", "moskwa", "moscow")),
            City("istanbul", "Стамбул", "Stambul", "Istanbul", listOf("стамбул", "stambul", "istanbul")),
            City("ankara", "Анкара", "Ankara", "Ankara", listOf("анкар", "ankara")),
            City("dubai", "Дубай", "Dubaý", "Dubai", listOf("дуба", "dubay", "dubai")),
            City("tashkent", "Ташкент", "Daşkent", "Tashkent", listOf("ташкент", "daskent", "tashkent")),
            City("almaty", "Алматы", "Almaty", "Almaty", listOf("алмат", "almaty")),
            City("baku", "Баку", "Baku", "Baku", listOf("баку", "baku")),
            City("kazan", "Казань", "Kazan", "Kazan", listOf("казан", "kazan"))
        )

        /** Как [find], но и по началу названия: туркменский аффикс мог съесть букву («Mar-a» от «Mary»). */
        fun findLoose(text: String): City? = find(text) ?: run {
            val tokens = MemoryText.words(MemoryText.fold(text)).filter { it.length >= 3 }
            ALL.firstOrNull { city -> tokens.any { t -> city.forms.any { f -> MemoryText.fold(f).startsWith(t) } } }
        }

        /** Город, названный во фразе (в любом падеже/аффиксе), или null. */
        fun find(text: String): City? {
            val tokens = MemoryText.words(MemoryText.fold(text))
            return ALL.firstOrNull { city -> tokens.any { t -> city.forms.any { f -> t.startsWith(MemoryText.fold(f)) } } }
        }
    }
}
