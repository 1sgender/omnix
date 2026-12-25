package com.omnix.assistant.agent.memory.v2

/**
 * О ком часть фразы. «Живу» и «работаю» говорят о себе сами, а «переехал», «жил», «решил» — нет:
 * «мой брат переехал в Ашхабад» записывалось как город самого пользователя (аудит 25.12).
 *
 * Не уверены — считаем, что о другом: сказанное остаётся в памяти разговоров, а чужой город
 * в профиле испортил бы и ответы, и утреннюю сводку.
 */
internal class WhoseFact private constructor(val own: Boolean, private val gender: Gender?) {

    internal enum class Gender { HE, SHE, THEY }

    /** «Жена родила, переехали в Мары» — о жене одной так не говорят. */
    fun fits(verb: Gender?): Boolean = own || gender == null || verb == null || gender == verb

    companion object {
        val SELF = WhoseFact(true, null)
        val OTHER = WhoseFact(false, null)

        private val WORD = Regex("\\p{L}[\\p{L}-]*")
        private val CYRILLIC = Regex("[а-яё-]+", RegexOption.IGNORE_CASE)
        private val PAST_VERB = Regex("(?<!\\p{L})(?:намерен(а|ы)?|\\p{L}+л(а|и)?(?:ся|сь)?)(?!\\p{L})")
        private val THIRD_PERSON_VERB = Regex("(?<!\\p{L})\\p{L}{2,}(?:[её]т|ит|[уюая]т)(?:ся)?(?!\\p{L})")

        private val SELF_WORDS = setOf("я", "мы", "мне", "меня", "нас", "нам", "men", "biz", "mana", "bize", "i", "we", "me")

        private val OTHERS: Map<String, Gender?> = buildMap {
            listOf(
                "он", "брат", "братишка", "отец", "папа", "муж", "сын", "дед", "дедушка", "дядя", "друг", "сосед", "начальник",
                "директор", "племянник", "внук", "тесть", "свекор", "зять", "парень", "человек", "знакомый", "приятель", "товарищ",
                "ребенок", "который"
            ).forEach { put(it, Gender.HE) }
            listOf(
                "она", "сестра", "сестренка", "мама", "мать", "жена", "дочь", "дочка", "бабушка", "тетя", "подруга", "соседка",
                "невестка", "свекровь", "теща", "племянница", "внучка", "девушка", "женщина", "начальница", "которая"
            ).forEach { put(it, Gender.SHE) }
            listOf(
                "они", "родители", "дети", "друзья", "братья", "сестры", "соседи", "коллеги", "ребята", "которые"
            ).forEach { put(it, Gender.THEY) }
            listOf(
                "коллега", "кто-то", "ol", "olar", "doganym", "agam", "jigim", "uyam", "ejem", "kakam", "ayalym", "adamym", "oglum",
                "gyzym", "dostum", "mamam", "atam", "enem"
            ).forEach { put(it, null) }
        }

        private val PREPOSITIONS = setOf(
            "в", "во", "на", "с", "со", "из", "от", "до", "к", "ко", "по", "за", "для", "без", "у", "о", "об", "при", "под", "над",
            "после", "перед", "через", "около", "из-за", "про", "между", "ради"
        )

        /** Слова, после которых подлежащее ещё может стоять рядом: «Мурад недавно переехал». */
        private val BETWEEN = setOf(
            "недавно", "уже", "тоже", "также", "снова", "опять", "наконец", "потом", "затем", "теперь", "сейчас", "раньше", "давно",
            "вчера", "сегодня", "позавчера", "все-таки", "наконец-то", "indi", "duyn"
        )

        /** Стоят перед глаголом, но не имена, хотя окончанием похожи. */
        private val NOT_NAMES = BETWEEN + PREPOSITIONS + setOf(
            "сам", "сама", "один", "одна", "там", "тут", "здесь", "вот", "раз", "как", "так", "лет", "год", "года", "дня", "день", "месяц",
            "месяца", "неделя", "назад", "вновь", "очень", "лишь", "ведь", "семь", "восемь", "когда", "тогда", "всегда", "иногда",
            "летом", "зимой", "весной", "осенью", "утром", "днем", "вечером", "ночью", "семьей", "вместе", "мой", "моя", "твой", "твоя",
            "наш", "наша", "семья", "наверняка", "вообщем", "целиком", "января", "февраля", "марта", "апреля", "мая", "июня", "июля",
            "августа", "сентября", "октября", "ноября", "декабря", "март", "апрель", "июнь", "июль", "август", "сентябрь", "октябрь",
            "ноябрь", "декабрь", "если", "омни", "привет", "нет", "затем", "совсем", "просто"
        )
        private const val CONSONANTS = "бвгджзйклмнпрстфхцчшщь"

        /** Род глагола прошедшего времени в начале найденного: «переехала» → она. */
        fun verbGender(matched: String): Gender? {
            val m = PAST_VERB.find(MemoryText.normalize(matched)) ?: return null
            return when (m.groupValues[1].ifEmpty { m.groupValues[2] }) {
                "а" -> Gender.SHE
                "и", "ы" -> Gender.THEY
                else -> Gender.HE
            }
        }

        /** «Раньше я жил…», «я недавно переехал…» — человек назван внутри самого найденного. */
        fun named(matched: String): WhoseFact? =
            SELF.takeIf { WORD.findAll(matched).take(LEADING_WORDS).any { key(it.value) in SELF_WORDS } }

        /**
         * Ближайшее подлежащее перед глаголом; null — не названо.
         * @param names считать ли подлежащим незнакомое слово, похожее на имя («Мурад переехал»).
         */
        fun before(prefix: String, verb: Gender?, language: String, names: Boolean = true): WhoseFact? {
            val words = WORD.findAll(prefix).map { it.value }.toList()
            var near = true
            for (i in words.indices.reversed()) {
                val word = key(words[i])
                val afterPreposition = i > 0 && key(words[i - 1]) in PREPOSITIONS
                if (!afterPreposition) {
                    if (word in SELF_WORDS) return SELF
                    if (word in OTHERS) WhoseFact(false, OTHERS[word]).takeIf { it.fits(verb) }?.let { return it }
                    val phrase = i > 1 && key(words[i - 2]) in PREPOSITIONS
                    if (names && looksLikeName(words[i], word, first = i == 0, near = near && !phrase, verb = verb, language = language)) {
                        return OTHER
                    }
                }
                near = near && !afterPreposition && word in BETWEEN
            }
            return null
        }

        /** О ком часть фразы целиком: следующая часть без подлежащего («…и переехал в Мары») — о нём же. */
        fun of(clause: String, language: String): WhoseFact? {
            val normalized = MemoryText.normalize(clause)
            val verb = sequenceOf(PAST_VERB, THIRD_PERSON_VERB)
                .mapNotNull { r -> r.findAll(normalized).firstOrNull { it.value !in OTHERS && it.value !in NOT_NAMES } }
                .minByOrNull { it.range.first }
            if (verb != null && clause.length == normalized.length) {
                val prefix = clause.substring(0, verb.range.first)
                val gender = verbGender(verb.value)
                before(prefix, gender, language, names = prefix.trim().firstOrNull()?.isUpperCase() == true)?.let { return it }
            }
            return before(clause, null, language, names = false)
        }

        /** «Каждый день брат звонит» — подлежащее стоит после найденного. */
        fun isThirdPerson(text: String): Boolean = THIRD_PERSON_VERB.containsMatchIn(MemoryText.normalize(text))

        private fun looksLikeName(original: String, word: String, first: Boolean, near: Boolean, verb: Gender?, language: String): Boolean {
            if (word.length < MIN_NAME || word in NOT_NAMES) return false
            val capital = original.first().isUpperCase()
            // Имя с заглавной в середине фразы видно и издалека; латиница в русской фразе — проекты и сервисы.
            if (language != "ru") return language == "tk" && capital && !first
            if (!CYRILLIC.matches(original)) return false
            if (capital && !first) return true
            if (!near || word.endsWith("сь") || word.endsWith("ть") || word.endsWith("шь")) return false
            val last = word.last()
            return last in CONSONANTS || last == 'ы' || (last == 'а' || last == 'я') && (capital || verb == Gender.SHE)
        }

        private fun key(word: String): String = MemoryText.fold(MemoryText.normalize(word))

        private const val LEADING_WORDS = 3
        private const val MIN_NAME = 3
    }
}
