package com.omnix.assistant.agent.media

/**
 * Стиль или настроение вместо названия: «включи восточную музыку», «поставь что-нибудь спокойное»,
 * «музыку для спорта», «включи джаз», «gündogar sazy goý».
 *
 * Раньше такие фразы уходили в поиск Hiňlen дословно («восточную музыку») и OMNIX отвечал
 * «Не нашёл». Поиск Hiňlen ищет по названиям треков, а жанры в его каталоге почти пустые
 * (у «Восточной музыки» нет ни одного плейлиста), поэтому стиль раскрывается в несколько
 * запросов, которые реально находят такую музыку: «восточная» → arabic, oriental, habibi.
 *
 * Стилем фраза считается, только если ВСЕ её слова после глагола, слова «музыка» и связок
 * относятся к одному стилю: «включи Arab Money» остаётся поиском песни.
 */
enum class MusicStyle(
    /** Как назвать стиль в ответе: «Включаю восточную музыку». */
    val spokenRu: String,
    /** Запросы в Hiňlen, которые находят этот стиль. */
    val queries: List<String>,
    /** Начала слов (от 4 букв) — сравниваются как префикс. */
    private val stems: List<String>,
    /** Короткие слова — только целиком. */
    private val words: List<String> = emptyList()
) {
    ORIENTAL(
        "восточную музыку", listOf("arabic", "oriental", "habibi"),
        stems = listOf("восточн", "арабск", "oriental", "arabic", "gündogar", "gundogar", "doğu", "arapça", "sharq"),
        words = listOf("arab", "arap", "şark", "востока")
    ),
    CAUCASIAN(
        "кавказскую музыку", listOf("kavkaz", "lezginka"),
        stems = listOf("кавказ", "kavkaz", "лезгин", "lezgin")
    ),
    TURKMEN(
        "туркменскую музыку", listOf("türkmen", "dutar", "mukam"),
        stems = listOf("туркмен", "türkmen", "turkmen", "народн", "milli", "фольк", "folk", "halk")
    ),
    DUTAR(
        "дутар", listOf("dutar"),
        stems = listOf("дутар", "dutar")
    ),
    CALM(
        "спокойную музыку", listOf("chill", "relax", "lofi"),
        stems = listOf("спокойн", "расслаб", "релакс", "relax", "chill", "лофай", "lofi", "lo-fi", "тихую", "тихие", "тихое", "мягк", "calm", "sakin", "rahat", "ýuwaş", "дингил"),
        words = listOf("чил", "чилл")
    ),
    SLEEP(
        "музыку для сна", listOf("sleep", "lullaby"),
        stems = listOf("засып", "колыбельн", "sleep", "lullab", "ukla", "uyku"),
        words = listOf("сна", "сон", "uky")
    ),
    SAD(
        "грустную музыку", listOf("sad"),
        stems = listOf("грустн", "печальн", "тоскл", "sad", "gamly", "hüzün", "hazin", "qaygʻu", "мұңды"),
        words = listOf("sad")
    ),
    HAPPY(
        "весёлую музыку", listOf("happy", "party"),
        stems = listOf("весел", "весёл", "позитив", "радостн", "бодр", "happy", "şadyýan", "neşeli", "şen")
    ),
    DANCE(
        "танцевальную музыку", listOf("dance", "party", "remix"),
        stems = listOf("танц", "dance", "клубн", "дискотек", "tans", "dans", "raks", "party", "вечеринк")
    ),
    WORKOUT(
        "музыку для спорта", listOf("workout", "gym", "sport"),
        stems = listOf("спорт", "тренировк", "качалк", "фитнес", "workout", "gym", "sport", "пробежк", "бега", "türgen", "idman"),
        words = listOf("бег", "зал", "зала")
    ),
    LOVE(
        "музыку о любви", listOf("love"),
        stems = listOf("романтич", "романтик", "любовн", "любви", "love", "romantic", "söýgi", "aşk", "sevgi", "muhabbat", "махаббат")
    ),
    ROCK(
        "рок", listOf("rock"),
        stems = listOf("rock", "рокерск", "роковую", "роковые"),
        words = listOf("рок", "rok")
    ),
    RAP(
        "рэп", listOf("rap", "hip hop"),
        stems = listOf("хип-хоп", "хипхоп", "hip-hop", "hiphop"),
        words = listOf("рэп", "реп", "rap", "хип", "хоп", "hip", "hop", "репчик", "рэпчик")
    ),
    JAZZ(
        "джаз", listOf("jazz"),
        stems = listOf("джаз", "jazz", "caz")
    ),
    CLASSICAL(
        "классическую музыку", listOf("classical", "piano"),
        stems = listOf("классик", "классическ", "classical", "classic", "klassik", "klasik")
    ),
    PIANO(
        "пианино", listOf("piano"),
        stems = listOf("пианино", "фортепиан", "piano", "piyano")
    ),
    INSTRUMENTAL(
        "инструментальную музыку", listOf("instrumental"),
        stems = listOf("инструментал", "instrumental", "enstrümantal")
    ),
    ISLAMIC(
        "нашиды", listOf("nasheed"),
        stems = listOf("исламск", "нашид", "nasheed", "nashid", "ilahi", "dini")
    ),
    WEDDING(
        "свадебную музыку", listOf("toý", "wedding"),
        stems = listOf("свадеб", "свадьб", "wedding", "düğün", "toýa", "toý"),
        words = listOf("toy", "той")
    ),
    REMIX(
        "ремиксы", listOf("remix"),
        stems = listOf("ремикс", "remix")
    ),
    MEDITATION(
        "музыку для медитации", listOf("meditation"),
        stems = listOf("медитац", "meditat", "йог", "yoga")
    );

    private fun matches(token: String): Boolean =
        token in words || stems.any { token.startsWith(it) }

    companion object {
        /** Глаголы и слова «музыка/песни», которые сами стилем не являются. */
        private val COMMAND_WORDS = setOf(
            // ru
            "включи", "включите", "включить", "вруби", "запусти", "поставь", "поставьте", "сыграй", "проиграй",
            "играй", "хочу", "послушать", "послушаем", "дай", "давай", "найди", "найти",
            "музыку", "музыка", "музыки", "музычку", "музон", "песни", "песню", "песенки", "песенку", "треки", "трек",
            "мелодию", "мелодии", "подборку", "плейлист", "жанр", "жанра", "жанре", "стиль", "стиле", "стиля",
            // en
            "play", "put", "on", "some", "music", "songs", "song", "tracks", "playlist", "genre", "style",
            // tk / tr
            "goý", "goy", "aç", "çal", "saz", "sazy", "sazlar", "sazlary", "aýdym", "aýdymlar", "aýdymlary",
            "aydym", "şarkı", "şarkılar", "şarkıları", "müzik", "müzikler", "müziği", "bir", "birnäçe", "biraz",
            // kk / uz
            "қос", "ойнат", "ән", "әндер", "әуен", "музыканы", "qo'y", "qo‘y", "qoy", "musiqa", "musiqasi", "qo'shiq", "qo'shiqlar"
        )

        /** Связки и вежливость. */
        private val FILLER_WORDS = setOf(
            "мне", "нам", "что-нибудь", "что-то", "что", "нибудь", "какую-нибудь", "какую-то", "какую", "какие-нибудь",
            "немного", "немножко", "чуть", "хорошую", "хорошие", "красивую", "красивые", "побольше", "лучшую",
            "лучшие", "для", "под", "в", "во", "о", "про", "на", "из", "пожалуйста", "омни", "omni", "omnix",
            "me", "a", "the", "something", "for", "of", "please", "good",
            "maňa", "mana", "bana", "üçin", "için", "haýyş", "lütfen", "маған", "үшін", "menga", "uchun",
            "-", "—"
        )

        /** Стиль фразы или null, если это название песни, команда плеера или вообще не музыка. */
        fun fromPhrase(rawPhrase: String): MusicStyle? {
            val tokens = tokenize(rawPhrase)
            if (tokens.isEmpty()) return null
            val hasCommand = tokens.any { it in COMMAND_WORDS }
            val rest = tokens.filter { it !in COMMAND_WORDS && it !in FILLER_WORDS }
            if (rest.isEmpty()) return null
            // Без глагола и без слова «музыка» одно прилагательное («грустно») — не просьба о музыке.
            if (!hasCommand) return null
            return values().firstOrNull { style -> rest.all { style.matches(it) } }
        }

        /** Стиль, переданный как запрос инструменту: «восточная музыка», «джаз», «спокойное». */
        fun fromQuery(query: String): MusicStyle? {
            val tokens = tokenize(query)
            val rest = tokens.filter { it !in COMMAND_WORDS && it !in FILLER_WORDS }
            if (rest.isEmpty()) return null
            return values().firstOrNull { style -> rest.all { style.matches(it) } }
        }

        private fun tokenize(raw: String): List<String> =
            raw.lowercase()
                .replace('ё', 'е').replace('’', '\'').replace('ʻ', '\'')
                .replace(Regex("[^\\p{L}\\d'\\- ]"), " ")
                .split(Regex("\\s+"))
                .map { it.trim('-', '\'') }
                .filter { it.isNotEmpty() }
    }
}
