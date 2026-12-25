package com.omnix.assistant.agent.memory.v2

import kotlinx.coroutines.CancellationException

/** Что произошло со смыслом факта: состояние, смена, прошлое или отрицание. */
enum class ChangeKind {
    /** «Я живу в Мары». */
    STATE,
    /** «Я переехал в Мары», «теперь живу…» — прежнее значение стало историей. */
    CHANGE,
    /** «Раньше я жил в Ашхабаде». */
    PAST,
    /** «Я больше не живу в Мары», «больше не люблю кофе». */
    NEGATION
}

/** Кандидат на запоминание из одной фразы. */
data class FactCandidate(
    val subject: String,
    val predicate: String,
    val obj: String,
    val language: String,
    val confidence: Float,
    val change: ChangeKind = ChangeKind.STATE,
    /** Время события из фразы, если названо («месяц назад»). */
    val validFrom: Long? = null,
    /** Прежнее значение из той же фразы: «переехал из Ашхабада в Мары». */
    val previousObj: String? = null,
    /** Как пользователь назвал проект или человека. */
    val entityDisplay: String? = null,
    val source: FactSource = FactSource.USER_STATEMENT
) {
    override fun toString(): String = "FactCandidate($predicate, $change, conf=$confidence)"
}

/** Итог разбора реплики. */
sealed interface ExtractionResult {
    /** [level]: 1 — правила, 3 — локальная модель. */
    data class Facts(val candidates: List<FactCandidate>, val level: Int) : ExtractionResult
    /** «Забудь, что …». */
    data class Forget(val target: String) : ExtractionResult
    /** Вопрос, команда, разговор — запоминать нечего. */
    data object Nothing : ExtractionResult
}

/**
 * Уровень 3: небольшая локальная модель для неоднозначных фраз. Вызывается
 * только если правила ничего не нашли, а фраза похожа на рассказ о себе, и
 * только если модель уже загружена — ради памяти её не грузят и в облако не
 * ходят.
 */
fun interface LocalFactExtractor {
    suspend fun extract(text: String, language: String): List<FactCandidate>
}

/**
 * Memory Extraction Engine: реплика → факты.
 *
 * Уровень 1 — правила RU/TK/EN для явных фактов (имя, город, работа, семья,
 * предпочтения, режим, цели, проекты и решения, здоровье, просьбы).
 * Уровень 2 — нормализация: язык, вопросы, неуверенность («кажется»),
 * время события, именительный падеж, города в трёх написаниях.
 * Уровень 3 — [LocalFactExtractor], если подключён.
 */
class MemoryExtractionEngine(
    private val localExtractor: LocalFactExtractor? = null,
    private val nowMs: () -> Long = System::currentTimeMillis
) {

    /** Уровни 1–2: без модели, синхронно, микросекунды. */
    fun extractFast(rawText: String): ExtractionResult {
        val text = rawText.trim().replace('’', '\'').replace(Regex("\\s+"), " ")
        if (text.length < MIN_LENGTH) return ExtractionResult.Nothing
        val language = MemoryText.language(text)

        // «Забудь …» и «не запоминай …» — не факт о человеке: сохранять нечего.
        (forgetTarget(text) ?: match(KEEP_OUT, text))?.let { return ExtractionResult.Forget(it) }

        explicitBody(text)?.let { body ->
            val run = runRules(body, MemoryText.language(body), explicit = true)
            // Просьба «запомни» выполняется целиком: чего правила не разобрали, остаётся записью как сказано.
            val said = if (run.facts.isEmpty()) cleanObject(body) else body.trimEnd('.', '!', ' ').takeIf { run.missed && it.length <= MAX_OBJECT }
            val note = said?.let { FactCandidate(Subjects.USER, Predicates.NOTE, it, language, 1.0f, source = FactSource.USER_EXPLICIT) }
            val facts = run.facts + listOfNotNull(note)
            return if (facts.isEmpty()) ExtractionResult.Nothing else ExtractionResult.Facts(facts, 1)
        }

        if (isQuestion(text, language) || isHypothetical(text)) return ExtractionResult.Nothing
        val facts = runRules(text, language, explicit = false).facts
        return if (facts.isEmpty()) ExtractionResult.Nothing else ExtractionResult.Facts(facts, 1)
    }

    /** Все уровни: если правила ничего не нашли, а фраза о себе, — локальная модель. */
    suspend fun extract(rawText: String): ExtractionResult {
        val fast = extractFast(rawText)
        if (fast != ExtractionResult.Nothing || localExtractor == null) return fast
        val text = rawText.trim()
        val language = MemoryText.language(text)
        if (!looksPersonal(text, language) || isQuestion(text, language) || text.length > MAX_LLM_LENGTH) return fast
        // Модель любой факт приписывает самому пользователю: рассказ о другом ей не отдаётся.
        if (clauses(text, language).any { WhoseFact.of(it.text, language)?.own == false }) return fast
        val facts = try {
            localExtractor.extract(text, language)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        // Модель может ошибиться: значение обязано быть словами из самой фразы.
        val folded = MemoryText.fold(MemoryText.normalize(text))
        val valid = facts.filter { c ->
            c.obj.isNotBlank() && MemoryText.words(MemoryText.fold(c.obj)).all { folded.contains(it) }
        }.map { it.copy(confidence = it.confidence.coerceAtMost(LLM_MAX_CONFIDENCE), source = FactSource.LOCAL_LLM) }
        return if (valid.isEmpty()) fast else ExtractionResult.Facts(valid, 3)
    }

    // ---------------------------------------------------------------- правила

    /** @property missed в какой-то части фразы правила не нашли ничего. */
    private class RuleRun(val facts: List<FactCandidate>, val missed: Boolean)

    private fun runRules(text: String, language: String, explicit: Boolean): RuleRun {
        val now = nowMs()
        val eventTime = TimeExpressions.eventTime(text, now)
        val result = ArrayList<FactCandidate>()
        // «Кажется, я живу в Ашхабаде»: неуверенность относится ко всей фразе, а не к первой части.
        val hedged = HEDGE.containsMatchIn(MemoryText.normalize(text))
        var missed = false
        var whose: WhoseFact? = null
        clauses(text, language).forEachIndexed { index, clause ->
            // «Я живу в Мары. Какая погода?» — вопрос не мешает факту из соседней части.
            // Вопросительное слово в начале считается только у первой части: «…, что не люблю…» — союз.
            val question = clause.question || (index == 0 && isQuestion(clause.text, language))
            if (!explicit && (question || isHypothetical(clause.text))) return@forEachIndexed
            val facts = rulesOnClause(clause.text, language, explicit, now, eventTime, hedged, whose)
            if (facts.isEmpty()) missed = missed || MemoryText.words(clause.text).size >= MIN_CLAUSE_WORDS
            result += facts
            whose = WhoseFact.of(clause.text, language) ?: when {
                facts.isEmpty() -> whose
                facts.all { Subjects.isPerson(it.subject) } -> WhoseFact.OTHER
                else -> WhoseFact.SELF
            }
        }
        return RuleRun(result.distinctBy { "${it.subject}|${it.predicate}|${MemoryText.key(it.obj)}|${it.change}" }, missed)
    }

    private fun rulesOnClause(
        text: String,
        language: String,
        explicit: Boolean,
        now: Long,
        eventTime: Long?,
        hedged: Boolean,
        previous: WhoseFact?
    ): List<FactCandidate> {
        val normalized = MemoryText.normalize(text)
        val folded = MemoryText.fold(normalized)
        val ctx = Ctx(text, normalized, folded, language, now)
        val hedge = if (hedged) HEDGE_FACTOR else 1f
        val result = ArrayList<FactCandidate>()
        val firedGroups = HashSet<String>()
        for (rule in RULES) {
            if (rule.group in firedGroups) continue
            // Событие — только если в этой части нет более точного факта («вчера переехал в Мары»).
            if (rule.group == EVENT_GROUP && result.isNotEmpty()) continue
            val haystack = if (rule.folded) folded else normalized
            val match = rule.pattern.find(haystack) ?: continue
            if (rule.anyone && aboutSomeoneElse(rule, match, ctx, previous)) continue
            // «Я НЕ работаю в выходные», «больше не работаю в Belet»: отрицание прямо перед
            // совпадением. «больше не / no longer» — прежнее значение закрывается, просто «не» — ничего не запоминаем.
            val before = haystack.substring(0, match.range.first).trimEnd()
            val negated = NEGATION_BEFORE.containsMatchIn(before)
            val stopped = STOPPED_BEFORE.containsMatchIn(before)
            val built = rule.build(match, ctx).mapNotNull { raw ->
                val flips = raw.change != ChangeKind.NEGATION && raw.predicate !in NEGATION_SAFE
                if (negated && flips && !stopped) return@mapNotNull null
                val c = if (stopped && flips) raw.copy(change = ChangeKind.NEGATION) else raw
                val obj = c.obj.trim()
                if (obj.isEmpty()) return@mapNotNull null
                val confidence = (if (explicit) 1.0f else c.confidence * hedge).coerceIn(0.05f, 1f)
                c.copy(
                    obj = obj,
                    confidence = confidence,
                    validFrom = c.validFrom ?: eventTime.takeIf { c.change != ChangeKind.STATE || c.predicate == Predicates.EVENT },
                    source = if (explicit) FactSource.USER_EXPLICIT else c.source
                )
            }
            if (built.isNotEmpty()) {
                firedGroups += rule.group
                result += built
            }
        }
        return result
    }

    /** Глагол сам не говорит, чей это факт: подлежащее ищется перед ним, внутри и в предыдущей части. */
    private fun aboutSomeoneElse(rule: Rule, match: MatchResult, ctx: Ctx, previous: WhoseFact?): Boolean {
        val said = if (ctx.original.length == ctx.normalized.length) ctx.original else ctx.normalized
        val matched = said.substring(match.range)
        val verb = WhoseFact.verbGender(matched)
        // «Чай каждый день пью» — о себе, «Мурад каждый день бегает» и «каждый день брат звонит» — нет.
        val habit = rule.group == HABIT_GROUP
        val whose = WhoseFact.named(matched)
            ?: WhoseFact.before(said.substring(0, match.range.first), verb, ctx.language, names = !habit || WhoseFact.isThirdPerson(matched))
            ?: (if (habit) WhoseFact.of(matched, ctx.language) else null)
            ?: previous?.takeIf { it.fits(verb) }
        return whose?.own == false
    }

    /** Часть фразы и был ли после неё знак вопроса. */
    private class Clause(val text: String, val question: Boolean)

    /**
     * Фраза делится на части по знакам и союзам: «меня зовут Аман, я живу в Мары
     * и работаю программистом» → три части, в каждой свой факт. «7.30» не режется.
     */
    private fun clauses(text: String, language: String): List<Clause> {
        val result = ArrayList<Clause>()
        var start = 0
        // «we» — союз «и» только в туркменском; в английском это «мы» («in OMNIX we use Kotlin»).
        val split = if (language == "tk") CLAUSE_SPLIT_TK else CLAUSE_SPLIT
        for (m in split.findAll(text)) {
            val piece = text.substring(start, m.range.first).trim()
            if (piece.isNotEmpty()) result += Clause(stripConjunction(piece), m.value.contains('?'))
            start = m.range.last + 1
        }
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) result += Clause(stripConjunction(tail), false)
        return result
    }

    /** «что не люблю такие планы» → «не люблю такие планы»: союз в начале части не вопрос. */
    private fun stripConjunction(piece: String): String = LEADING_CONJUNCTION.replace(piece, "")

    private class Ctx(
        val original: String,
        val normalized: String,
        val folded: String,
        val language: String,
        val now: Long
    ) {
        /** Группа совпадения в регистре оригинала (длины строк совпадают: lowercase и fold не меняют длину). */
        fun raw(m: MatchResult, group: Int): String? {
            val g = m.groups[group] ?: return null
            return if (original.length == normalized.length) original.substring(g.range) else g.value
        }

        fun obj(m: MatchResult, group: Int): String? = raw(m, group)?.let { cleanObject(it) }

        fun user(predicate: String, obj: String?, confidence: Float = RULE_CONFIDENCE, change: ChangeKind = ChangeKind.STATE, previous: String? = null) =
            if (obj == null) null else FactCandidate(Subjects.USER, predicate, obj, language, confidence, change, previousObj = previous)
    }

    private class Rule(
        val group: String,
        val pattern: Regex,
        /** Искать по тексту без туркменских диакритик (STT пишет «yasayaryn» и «ýaşaýaryn»). */
        val folded: Boolean = false,
        /** Так говорят и о себе, и о других («переехал», «решил»): прежде чем записать, выясняется, о ком речь. */
        val anyone: Boolean = false,
        val build: (MatchResult, Ctx) -> List<FactCandidate>
    )

    companion object {
        private const val MIN_LENGTH = 4
        private const val MIN_CLAUSE_WORDS = 3
        private const val EVENT_GROUP = "event"
        private const val HABIT_GROUP = "habit"
        /** Отрицание сразу перед правилом (последние слова перед совпадением). */
        private val NEGATION_BEFORE = Regex("(?:^|\\s)(не|ни|not|don't|doesn't|didn't|never|no longer|däl|dal)$")
        private val STOPPED_BEFORE = Regex("(?:^|\\s)(больше не|уже не|no longer|не\\s+больше)$")
        /** Правила, где отрицание — часть смысла («не люблю», «не предлагай»). */
        private val NEGATION_SAFE = setOf(Predicates.DISLIKES, Predicates.INSTRUCTION, Predicates.STRUGGLES_WITH, Predicates.HEALTH)
        private const val MAX_LLM_LENGTH = 280
        private const val RULE_CONFIDENCE = 0.9f
        private const val WEAK_CONFIDENCE = 0.75f
        private const val HEDGE_FACTOR = 0.65f
        private const val LLM_MAX_CONFIDENCE = 0.6f
        private const val MAX_OBJECT = 80

        private const val B = "(?<![\\p{L}\\p{N}])"
        private const val E = "(?![\\p{L}\\p{N}])"
        private const val NAME = "(\\p{L}[\\p{L}-]{1,30})"
        private const val TIME_WORDS = "(?:час|два|три|четыре|пять|шесть|семь|восемь|девять|десять|одиннадцать|двенадцать|полночь|полдень|" +
            "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|midnight|noon|" +
            "bir|iki|uc|dort|bas|alty|yedi|sekiz|dokuz|on|on bir|on iki)(?:da|de|ta|te)?"
        private const val TIME = "(\\d{1,2}(?:[:.]\\d{2})?(?:\\s?[ap]\\.?m\\.?)?|$TIME_WORDS(?:\\s+(?:утра|вечера|ночи|дня|am|pm|in the morning|in the evening))?)"
        private const val PROJECT = "[«\"']?([\\p{L}\\p{N}][\\p{L}\\p{N}._-]{1,40})[»\"']?"

        private fun re(pattern: String) = Regex(pattern)

        private val CLAUSE_SPLIT = re(
            "(?:[,;]|[.!?]+)(?=\\s|$)\\s*|\\s*[?!]+\\s*|\\s+(?:и|а|но|однако|and|but)\\s+"
        )
        private val CLAUSE_SPLIT_TK = re(
            "(?:[,;]|[.!?]+)(?=\\s|$)\\s*|\\s*[?!]+\\s*|\\s+(?:we|emma|ýöne|yone)\\s+"
        )
        private val LEADING_CONJUNCTION = re("^(?i)(что|чтобы|будто|that|тебе|you|saňa|sana)\\s+")
        private val HEDGE = re("$B(кажется|наверное|наверно|вроде|может быть|возможно|maybe|probably|perhaps|i think|i guess|belki|öýdýän|oydyan)$E")
        private val HYPOTHETICAL = re("$B(если бы|если я|будто|как будто|if i|if my|suppose|imagine|eger|egerde)$E")

        private val PRONOUN_OBJECTS = setOf(
            "тебя", "его", "ее", "её", "их", "это", "этого", "то", "того", "всё", "все", "так", "там", "тут",
            "you", "it", "that", "this", "them", "him", "her", "so", "seni", "ony", "muny", "şuny", "suny"
        )

        private val CLAUSE_CUT = re(
            "(\\s*[,.;!?()]|\\s+[—–-]\\s+|$B(и|а|но|потому|потому что|так как|поэтому|чтобы|когда|уже|and|but|because|so|since|when|we|hem|sebäbi|sebabi|emma|ýöne|yone)$E)"
        )
        private val TRAILING = re("\\s+(тоже|очень|сильно|больше|теперь|сейчас|anymore|too|as well|now|really|indi|hem|eyyam)$")
        private val LEADING = re("^(the|a|an|в|во|на|мой|моя|моё|мое|мои|my|meniň|menin|такие|такой|такая|такое|этот|эта|это|эти|such|these|those|bu|şu|su)\\s+")

        /** Значение без хвоста фразы: «Мары и работаю программистом» → «Мары». */
        fun cleanObject(raw: String): String? {
            var s = raw.trim().trim('"', '«', '»', '\'', '“', '”')
            CLAUSE_CUT.find(s)?.let { m -> if (m.range.first > 0) s = s.substring(0, m.range.first) }
            repeat(2) {
                s = TRAILING.replace(s.trim(), "")
                s = LEADING.replace(s.trim(), "")
            }
            s = s.trim().trimEnd('.', ',', '!', '?', ':', ';', '-').trim()
            if (s.length < 2 || s.length > MAX_OBJECT) return null
            if (MemoryText.normalize(s) in PRONOUN_OBJECTS) return null
            return s
        }

        /** Прямой приказ стереть. «Unutma» и «don't forget» — наоборот, «помни». */
        private val FORGET = listOf(
            re("^(?:омни,?\\s*|omni,?\\s*)?(?:забудь(?:те)?|удали(?:те)? из памяти|сотри(?:те)? из памяти)(?!\\p{L})[,:\\s]*(?:что\\s+|про\\s+|о том,?\\s+что\\s+|обо?\\s+)?(.*)$"),
            re("^(?:forget|delete from (?:your )?memory)(?!\\p{L})[,:\\s]*(?:that\\s+|about\\s+)?(.*)$"),
            re("^(?:омни,?\\s*)?(?:удали(?:те)?|сотри(?:те)?|убери(?:те)?)\\s+(.*?)\\s*из (?:своей |твоей )?памяти[.!?]*$"),
            re("^(?:омни,?\\s*)?(?:удали(?:те)?|сотри(?:те)?|очисти(?:те)?)\\s+((?:всю\\s+|свою\\s+)*память)[.!?]*$"),
            re("^(?:delete|remove|erase)\\s+(.*?)\\s+from (?:your |the )?memory[.!?]*$"),
            re("^(?:yatdan cykar|unut)(?!\\p{L})[,:\\s]*(.*)$")
        )

        /** «Не запоминай» — не сохранять сказанное; уже сохранённое остаётся. */
        private val KEEP_OUT = listOf(
            re("^(?:омни,?\\s*|omni,?\\s*)?(?:не помни|не запоминай)(?!\\p{L})[,:\\s]*(.*)$"),
            re("^don't remember(?!\\p{L})[,:\\s]*(.*)$"),
            re("^yatda saklama(?!\\p{L})[,:\\s]*(.*)$")
        )

        private val EXPLICIT = listOf(
            re("^(?:омни,?\\s*)?(?:запомни|запиши в память|сохрани в память)[,:\\s]+(?:что\\s+)?(.+)$"),
            re("^(?:remember|note|save to memory)[,:\\s]+(?:that\\s+)?(.+)$"),
            re("^(?:yatda sakla|yadyňda sakla|yadynda sakla)[,:\\s]+(.+)$")
        )

        /** Что запомнить, если фраза целиком — «запомни …»; иначе null. */
        fun rememberTarget(text: String): String? = explicitBody(text)?.trimEnd('.', '!', ' ')?.takeIf { it.isNotBlank() }

        /** Что стереть, если фраза целиком — приказ забыть; иначе null. */
        fun forgetTarget(text: String): String? = match(FORGET, text)

        private fun match(patterns: List<Regex>, text: String): String? {
            val n = MemoryText.fold(MemoryText.normalize(text))
            return patterns.firstNotNullOfOrNull { it.find(n) }?.groupValues?.get(1)?.trim()?.trim('.', '!', '?', ',')?.trim()
        }

        private fun explicitBody(text: String): String? {
            val n = MemoryText.normalize(text)
            val f = MemoryText.fold(n)
            for (p in EXPLICIT) {
                val m = p.find(n) ?: p.find(f) ?: continue
                val group = m.groups[1] ?: continue
                return if (text.length == n.length) text.substring(group.range).trim() else group.value.trim()
            }
            return null
        }

        private val QUESTION_RU = setOf(
            "как", "какой", "какая", "какое", "какие", "кто", "что", "где", "когда", "куда", "откуда", "сколько",
            "зачем", "почему", "ли", "чей", "чья", "чьё", "чем", "кем", "скажи", "напомни", "помнишь", "знаешь"
        )
        private val QUESTION_EN = setOf(
            "what", "where", "who", "when", "why", "how", "which", "whose", "do", "does", "did", "is", "are", "can",
            "could", "would", "will", "should", "tell", "remind"
        )
        private val QUESTION_TK = re("$B(näme|name|nirede|nire|haçan|hacan|kim|näçe|nace|nähili|nahili|näme üçin|haýsy|haysy)$E|\\p{L}(mi|my|mı)$")

        fun isQuestion(text: String, language: String): Boolean {
            val t = text.trim()
            if (t.endsWith("?")) return true
            val first = MemoryText.words(t).firstOrNull() ?: return false
            return when (language) {
                "en" -> first in QUESTION_EN
                "tk" -> QUESTION_TK.containsMatchIn(MemoryText.normalize(t))
                else -> first in QUESTION_RU
            }
        }

        private fun isHypothetical(text: String): Boolean = HYPOTHETICAL.containsMatchIn(MemoryText.normalize(text))

        private val FIRST_PERSON = re("$B(я|мне|меня|мой|моя|моё|мое|мои|у меня|men|meniň|menin|maňa|mana|mende|i|my|me|mine)$E")

        fun looksPersonal(text: String, language: String): Boolean =
            FIRST_PERSON.containsMatchIn(MemoryText.normalize(text)) && language.isNotEmpty()

        // ------------------------------------------------------------ помощники

        private val ROLES_RU = mapOf(
            "маму" to "mother", "мать" to "mother", "мамы" to "mother", "матери" to "mother",
            "папу" to "father", "отца" to "father", "папы" to "father",
            "жену" to "wife", "жены" to "wife", "мужа" to "husband",
            "сына" to "son", "дочь" to "daughter", "дочку" to "daughter", "дочери" to "daughter",
            "брата" to "brother", "сестру" to "sister", "сестры" to "sister",
            "бабушку" to "grandmother", "бабушки" to "grandmother", "дедушку" to "grandfather", "дедушки" to "grandfather",
            "друга" to "friend", "подругу" to "friend", "начальника" to "boss", "начальницу" to "boss"
        )
        private val ROLES_NOMINATIVE = mapOf(
            "мама" to "mother", "мать" to "mother", "папа" to "father", "отец" to "father", "жена" to "wife", "муж" to "husband",
            "сын" to "son", "сына" to "son", "дочь" to "daughter", "дочка" to "daughter", "дочку" to "daughter",
            "брат" to "brother", "сестра" to "sister", "сестру" to "sister", "бабушка" to "grandmother", "дедушка" to "grandfather",
            "друг" to "friend", "подруга" to "friend"
        )
        private val ROLES_EN = mapOf(
            "mom" to "mother", "mother" to "mother", "mum" to "mother", "dad" to "father", "father" to "father",
            "wife" to "wife", "husband" to "husband", "son" to "son", "daughter" to "daughter",
            "brother" to "brother", "sister" to "sister", "grandma" to "grandmother", "grandmother" to "grandmother",
            "grandpa" to "grandfather", "grandfather" to "grandfather", "friend" to "friend", "boss" to "boss"
        )
        private val ROLES_TK = mapOf(
            "ejem" to "mother", "kakam" to "father", "ayalym" to "wife", "adamym" to "husband", "oglum" to "son",
            "gyzym" to "daughter", "doganym" to "brother", "uyam" to "sister", "jigim" to "sister", "agam" to "brother",
            "mamam" to "grandmother", "atam" to "grandfather", "dostum" to "friend"
        )

        private fun person(role: String, name: String?, ctx: Ctx): List<FactCandidate> {
            val n = name?.let { cleanName(it) } ?: return emptyList()
            return listOf(FactCandidate(Subjects.person(role), Predicates.NAME, n, ctx.language, RULE_CONFIDENCE))
        }

        private fun cleanName(raw: String): String? {
            val n = raw.trim().trim('-', '.', ',')
            if (n.length < 2 || MemoryText.normalize(n) in PRONOUN_OBJECTS || MemoryText.normalize(n) in MemoryText.STOP_WORDS) return null
            return n.replaceFirstChar { it.titlecase() }
        }

        /** Город — каноническое имя на языке фразы, иначе как сказано (именительный падеж по возможности). */
        private fun place(raw: String?, language: String, case: Char = 'n'): String? {
            val obj = raw?.let { cleanObject(it) } ?: return null
            City.find(obj)?.let { return it.display(language) }
            if (language != "ru") return obj.replaceFirstChar { it.titlecase() }
            return RuCase.placeNominative(obj, case).replaceFirstChar { it.titlecase() }
        }

        /** Турменский аффикс места/направления у последнего слова: «Maryda» → «Mary». */
        private fun tkPlace(raw: String?, language: String): String? {
            val obj = raw?.let { cleanObject(it) } ?: return null
            // «Mara göçdüm»: дательный падеж срезал «y» у «Mary» — ищем и по началу названия.
            City.findLoose(obj)?.let { return it.display(language) }
            return obj.replaceFirstChar { it.titlecase() }
        }

        private fun tkAccusative(raw: String?): String? {
            val obj = raw?.let { cleanObject(it) } ?: return null
            val words = obj.split(' ').toMutableList()
            val last = words.last()
            val stripped = Regex("(ny|ni|y|i)$").replace(last, "").takeIf { it.length >= 2 } ?: last
            words[words.size - 1] = stripped
            return words.joinToString(" ")
        }

        private val HOUR_WORDS = mapOf(
            "час" to 1, "два" to 2, "три" to 3, "четыре" to 4, "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8,
            "девять" to 9, "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12, "полдень" to 12, "полночь" to 0,
            "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
            "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "noon" to 12, "midnight" to 0,
            "bir" to 1, "iki" to 2, "uc" to 3, "dort" to 4, "bas" to 5, "alty" to 6, "yedi" to 7, "sekiz" to 8,
            "dokuz" to 9, "on" to 10, "on bir" to 11, "on iki" to 12
        )

        /** «7», «6:30», «11 pm», «в шесть утра», «sagat altyda», «midnight» → «HH:MM». */
        private fun time(raw: String?): String? {
            val t = MemoryText.fold(raw?.trim()?.lowercase() ?: return null)
            val evening = Regex("(pm|p\\.m|вечера|ночи|evening|agsam)").containsMatchIn(t)
            val digits = Regex("(\\d{1,2})(?:[:.](\\d{2}))?").find(t)
            var h: Int
            var m = "00"
            if (digits != null) {
                h = digits.groupValues[1].toInt()
                m = digits.groupValues[2].ifEmpty { "00" }
            } else {
                val word = HOUR_WORDS.keys.sortedByDescending { it.length }
                    .firstOrNull { w -> Regex("(?<![\\p{L}])$w(?:da|de|ta|te)?(?![\\p{L}])").containsMatchIn(t) } ?: return null
                h = HOUR_WORDS.getValue(word)
            }
            if (evening && h in 1..11) h += 12
            if (h > 23) return null
            return "${h.toString().padStart(2, '0')}:$m"
        }

        private fun projectFact(project: String?, predicate: String, obj: String?, ctx: Ctx, change: ChangeKind = ChangeKind.STATE): List<FactCandidate> {
            val name = project?.let { cleanObject(it) } ?: return emptyList()
            if (!looksLikeProjectName(name, ctx)) return emptyList()
            val value = obj?.let { cleanObject(it) } ?: return emptyList()
            return listOf(
                FactCandidate(
                    Subjects.project(name), predicate, value, ctx.language, RULE_CONFIDENCE, change, entityDisplay = name
                )
            )
        }

        /** Имя проекта — с заглавной буквы или с цифрой в исходной фразе, не служебное слово. */
        private fun looksLikeProjectName(name: String, ctx: Ctx): Boolean {
            val n = MemoryText.normalize(name)
            if (n in MemoryText.STOP_WORDS || n in PRONOUN_OBJECTS || n in NOT_PROJECTS) return false
            val idx = ctx.original.indexOf(name)
            val asSaid = if (idx >= 0) ctx.original.substring(idx, idx + name.length) else name
            return asSaid.any { it.isUpperCase() || it.isDigit() } || ctx.original == ctx.normalized
        }

        private val NOT_PROJECTS = setOf("проекте", "проект", "project", "taslama", "работе", "жизни", "life", "school", "школе")

        // --------------------------------------------------------------- правила

        private val RULES: List<Rule> = listOf(
            // ============ ИМЯ
            Rule("name", re("$B(?:меня зовут|мое имя|зови меня|называй меня|my name is|call me)\\s+$NAME")) { m, c ->
                listOfNotNull(c.raw(m, 1)?.let { cleanName(it) }?.let { c.user(Predicates.NAME, it, 1.0f) })
            },
            Rule("name", re("$B(?:menin\\s+)?adym\\s+$NAME"), folded = true) { m, c ->
                listOfNotNull(c.raw(m, 1)?.let { cleanName(it) }?.let { c.user(Predicates.NAME, it, 1.0f) })
            },
            Rule("name", re("${B}meni\\s+$NAME\\s+diyip\\s+cagyr"), folded = true) { m, c ->
                listOfNotNull(c.raw(m, 1)?.let { cleanName(it) }?.let { c.user(Predicates.NAME, it, 1.0f) })
            },

            // ============ СЕМЬЯ И БЛИЗКИЕ
            Rule("family", re("$B(?:мою\\s+|моего\\s+|моей\\s+)?(${ROLES_RU.keys.joinToString("|")})\\s+зовут\\s+$NAME")) { m, c ->
                person(ROLES_RU.getValue(m.groupValues[1]), c.raw(m, 2), c)
            },
            Rule("family", re("${B}имя\\s+(?:моей\\s+|моего\\s+)?(${ROLES_RU.keys.joinToString("|")})\\s*[—:-]?\\s*$NAME")) { m, c ->
                person(ROLES_RU.getValue(m.groupValues[1]), c.raw(m, 2), c)
            },
            Rule("family", re("${B}my\\s+(${ROLES_EN.keys.joinToString("|")})(?:'s)?\\s+(?:name\\s+is|is\\s+called|is\\s+named)\\s+$NAME")) { m, c ->
                person(ROLES_EN.getValue(m.groupValues[1]), c.raw(m, 2), c)
            },
            // «Моя дочка Ширин пошла в школу», «my son Tom» — имя с заглавной сразу после родства.
            Rule("family", re("$B(?:моя|мой|мою|моего|моей|my)\\s+(${(ROLES_NOMINATIVE.keys + ROLES_EN.keys).joinToString("|")})\\s+(\\p{L}[\\p{L}-]{1,30})")) { m, c ->
                val raw = c.raw(m, 2)
                val role = ROLES_NOMINATIVE[m.groupValues[1]] ?: ROLES_EN.getValue(m.groupValues[1])
                if (raw != null && raw.first().isUpperCase()) person(role, raw, c) else emptyList()
            },
            Rule("family", re("$B(${ROLES_TK.keys.joinToString("|")})(?:in|yn|un|nin|nyn)\\s+ady\\s+$NAME"), folded = true) { m, c ->
                person(ROLES_TK.getValue(m.groupValues[1]), c.raw(m, 2), c)
            },

            // ============ МЕСТО ЖИТЕЛЬСТВА: переезд, отрицание, прошлое, теперь, сейчас
            Rule("location", re("$B(?:я\\s+)?(?:недавно\\s+)?переех(?:ал|ала|али)\\s+(?:из\\s+(.+?)\\s+)?(?:в|во|на)\\s+(.+)"), anyone = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 2), c.language, 'l'), change = ChangeKind.CHANGE, previous = place(c.raw(m, 1), c.language, 'g')))
            },
            Rule("location", re("$B(?:i|we)(?:'ve| have)?\\s+(?:just\\s+|recently\\s+)?moved\\s+(?:from\\s+(.+?)\\s+)?to\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 2), c.language), change = ChangeKind.CHANGE, previous = place(c.raw(m, 1), c.language)))
            },
            Rule("location", re("$B(?:men\\s+)?(?:(\\p{L}+?)(?:dan|den|tan|ten)\\s+)?(\\p{L}+?)(?:ya|ye|ga|ge|ka|ke|a|e)\\s+gocdum"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, tkPlace(c.raw(m, 2), c.language), change = ChangeKind.CHANGE, previous = tkPlace(c.raw(m, 1), c.language)))
            },
            Rule("location", re("$B(?:я\\s+)?больше не живу\\s+(?:в|во|на)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language, 'l'), change = ChangeKind.NEGATION))
            },
            Rule("location", re("${B}i\\s+(?:no longer|don't|do not)\\s+live\\s+in\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language), change = ChangeKind.NEGATION))
            },
            Rule("location", re("$B(?:men\\s+)?(?:indi\\s+)?(\\p{L}+?)(?:da|de|ta|te)\\s+(?:indi\\s+)?(?:yasamok|yasamayaryn)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, tkPlace(c.raw(m, 1), c.language), change = ChangeKind.NEGATION))
            },
            Rule("location", re("$B(?:я\\s+)?(?:раньше\\s+|когда-то\\s+|прежде\\s+|до этого\\s+)?(?:я\\s+)?жил(?:а|и)?\\s+(?:в|во|на)\\s+(.+)"), anyone = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language, 'l'), change = ChangeKind.PAST))
            },
            Rule("location", re("${B}i\\s+(?:used to live|lived)\\s+in\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language), change = ChangeKind.PAST))
            },
            Rule("location", re("$B(?:men\\s+)?(?:on|ozal)\\s+(\\p{L}+?)(?:da|de|ta|te)\\s+yasa(?:dym|pdym|yardym)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, tkPlace(c.raw(m, 1), c.language), change = ChangeKind.PAST))
            },
            Rule("location", re("$B(?:теперь|сейчас|now)\\s+(?:я\\s+|i\\s+)?(?:живу|live)\\s+(?:в|во|на|in)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language, 'l'), change = ChangeKind.CHANGE))
            },
            Rule("location", re("$B(?:я\\s+)?(?:теперь\\s+|сейчас\\s+)?(?:в|во)\\s+(\\p{L}[\\p{L}-]+)\\s+(?:и\\s+)?живу$E")) { m, c ->
                val change = if (Regex("(теперь|сейчас)").containsMatchIn(c.normalized)) ChangeKind.CHANGE else ChangeKind.STATE
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language, 'l'), change = change))
            },
            Rule("location", re("$B(?:я\\s+)?(?:живу|проживаю)\\s+(?:в|во|на)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language, 'l')))
            },
            Rule("location", re("${B}мой\\s+дом\\s+(?:находится\\s+|расположен\\s+|сейчас\\s+)?(?:в|во|на)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language, 'l')))
            },
            Rule("location", re("${B}мой\\s+город\\s*[—:-]?\\s*(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language)))
            },
            Rule("location", re("${B}(?:(?:i|we)\\s+(?:currently\\s+)?live\\s+in|(?:i'm|i am|we're|we are|i've been|i have been|we've been)\\s+(?:currently\\s+)?living\\s+in|my\\s+home\\s+is\\s+in|my\\s+city\\s+is)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, place(c.raw(m, 1), c.language)))
            },
            Rule("location", re("$B(?:men\\s+)?(\\p{L}+?)(?:da|de|ta|te)\\s+yasa(?:yaryn|yan(?!\\s+(?:${ROLES_TK.keys.joinToString("|")})(?!\\p{L}))|yas)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, tkPlace(c.raw(m, 1), c.language)))
            },
            Rule("location", re("$B(?:menin\\s+)?oyum\\s+(\\p{L}+?)(?:da|de|ta|te)$E"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIVES_IN, tkPlace(c.raw(m, 1), c.language)))
            },

            // ============ ОТКУДА РОДОМ
            Rule("from", re("${B}я\\s+(?:родом\\s+из|родился\\s+в|родилась\\s+в)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.FROM, place(c.raw(m, 1), c.language, 'g')))
            },
            Rule("from", re("${B}я\\s+из\\s+(.+)")) { m, c ->
                // Голое «я из …» — только с известным городом: «я из дома» не место рождения.
                val p = c.raw(m, 1)?.let { City.find(it) }?.display(c.language)
                listOfNotNull(c.user(Predicates.FROM, p, WEAK_CONFIDENCE))
            },
            Rule("from", re("${B}(?:i(?:'m| am)\\s+from|i\\s+was\\s+born\\s+in)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.FROM, place(c.raw(m, 1), c.language)))
            },
            Rule("from", re("$B(?:men\\s+)?(\\p{L}+?)(?:da|de|ta|te)\\s+doguldym"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.FROM, tkPlace(c.raw(m, 1), c.language)))
            },

            // ============ РАБОТА: профессия
            Rule("work_as", re("$B(?:я\\s+)?(?:теперь|сейчас)\\s+работаю\\s+(\\p{L}+(?:ом|ем|ой|ей))$E")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.raw(m, 1)?.let { RuCase.instrumentalToNominative(it) }, change = ChangeKind.CHANGE))
            },
            Rule("work_as", re("$B(?:я\\s+)?работаю\\s+(\\p{L}+(?:ом|ем|ой|ей))$E")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.raw(m, 1)?.let { RuCase.instrumentalToNominative(it) }))
            },
            Rule("work_as", re("$B(?:я\\s+)?по\\s+профессии\\s+(.+)"), anyone = true) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.obj(m, 1)))
            },
            Rule("work_as", re("${B}моя\\s+профессия\\s*[—:-]?\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.obj(m, 1)))
            },
            Rule("work_as", re("${B}я\\s+(программист|разработчик|врач|учитель|учительница|инженер|дизайнер|студент|студентка|менеджер|бухгалтер|водитель|юрист|предприниматель|фрилансер|строитель|продавец|повар|медсестра|школьник|школьница)$E")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.raw(m, 1)))
            },
            Rule("work_as", re("${B}(?:i\\s+work\\s+as|my\\s+job\\s+is)\\s+(?:an?\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.obj(m, 1)))
            },
            Rule("work_as", re("${B}i(?:'m| am)\\s+an?\\s+(developer|programmer|doctor|teacher|engineer|designer|student|manager|accountant|driver|lawyer|entrepreneur|freelancer|nurse|cook|builder)$E")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.raw(m, 1)))
            },
            Rule("work_as", re("$B(?:menin\\s+)?(?:isim|karim|hunarim)\\s+(.+)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.obj(m, 1)))
            },
            Rule("work_as", re("$B(?:men\\s+)?(.+?)\\s+bolup\\s+isleyarin"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AS, c.obj(m, 1)))
            },

            // ============ РАБОТА: место
            Rule("work_at", re("$B(?:я\\s+)?(?:уволился|уволилась|ушел с работы|ушла с работы|quit my job|i quit)$E"), anyone = true) { _, c ->
                listOfNotNull(c.user(Predicates.WORKS_AT, ANY, change = ChangeKind.NEGATION))
            },
            Rule("work_at", re("$B(?:я\\s+)?(?:теперь|сейчас)\\s+работаю\\s+(?:в|во|на)\\s+(?:компании\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AT, c.obj(m, 1), change = ChangeKind.CHANGE))
            },
            Rule("work_at", re("$B(?:я\\s+)?работаю\\s+(?:в|во|на)\\s+(?:компании\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AT, c.obj(m, 1)))
            },
            Rule("work_at", re("${B}i\\s+(?:now\\s+)?work\\s+(?:at|for)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AT, c.obj(m, 1)))
            },
            Rule("work_at", re("$B(?:men\\s+)?(\\p{L}+?)(?:da|de|ta|te)\\s+isleyarin"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.WORKS_AT, tkPlace(c.raw(m, 1), c.language)))
            },

            // ============ ПИТАНИЕ: «я вегетарианец» — не ест мясо
            Rule("diet", re("${B}я\\s+(вегетарианец|вегетарианка|веган|веганка)$E")) { _, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, "мясо"))
            },
            Rule("diet", re("${B}i(?:'m| am)\\s+(?:a\\s+)?(vegetarian|vegan)$E")) { _, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, "meat"))
            },
            Rule("diet", re("${B}men\\s+(wegetarian|vegetarian)$E"), folded = true) { _, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, "et"))
            },

            // ============ УЧЁБА
            Rule("study", re("$B(?:я\\s+)?(?:учусь|обучаюсь)\\s+(?:в|во|на)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.STUDIES_AT, c.obj(m, 1)?.let { RuCase.placeNominative(it, 'l') }))
            },
            Rule("study", re("${B}i\\s+(?:study|am studying|'m studying)\\s+(?:at|in)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.STUDIES_AT, c.obj(m, 1)))
            },
            Rule("study", re("$B(?:men\\s+)?(\\p{L}+?)(?:da|de|ta|te)\\s+okayaryn"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.STUDIES_AT, tkPlace(c.raw(m, 1), c.language)))
            },

            // ============ ПРЕДПОЧТЕНИЯ (порядок важен: «больше не люблю» раньше «не люблю»)
            Rule("preference", re("$B(?:я\\s+)?больше\\s+не\\s+(?:люблю|ем|пью)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, c.obj(m, 1), change = ChangeKind.NEGATION))
            },
            Rule("preference", re("${B}i\\s+(?:no longer|don't|do not)\\s+(?:like|love|eat|drink)\\s+(.+?)\\s+anymore")) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, c.obj(m, 1), change = ChangeKind.NEGATION))
            },
            Rule("preference", re("$B(?:я\\s+)?(?:не пью|не ем|не курю|не употребляю)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, c.obj(m, 1), WEAK_CONFIDENCE))
            },
            Rule("preference", re("${B}i\\s+(?:don't|do not|never)\\s+(?:drink|eat|smoke)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, c.obj(m, 1), WEAK_CONFIDENCE))
            },
            Rule("preference", re("$B(?:я\\s+)?(?:не люблю|ненавижу|терпеть не могу|не перевариваю)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, c.obj(m, 1)))
            },
            Rule("preference", re("${B}мне\\s+(?:совсем\\s+)?не\\s+нрав(?:ится|ятся)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, c.obj(m, 1)))
            },
            Rule("preference", re("${B}i\\s+(?:really\\s+)?(?:don't|do not|hate|dislike|can't stand)\\s+(?:like\\s+|enjoy\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, c.obj(m, 1)))
            },
            Rule("preference", re("$B(?:men\\s+)?(.+?)\\s+(?:halamok|halamayaryn|gowy gormok|yigrenyarin)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.DISLIKES, tkAccusative(c.raw(m, 1))))
            },
            Rule("preference", re("${B}мо(?:й|я|е|ё|и)\\s+любим(?:ый|ая|ое|ые)\\s+(\\p{L}+)\\s*[—:-]?\\s*(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, c.obj(m, 2)?.let { "$it (${m.groupValues[1]})" }))
            },
            Rule("preference", re("${B}my\\s+favou?rite\\s+(\\p{L}+)\\s+is\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, c.obj(m, 2)?.let { "$it (${m.groupValues[1]})" }))
            },
            Rule("preference", re("$B(?:я\\s+)?(?:очень\\s+|сильно\\s+|просто\\s+)?(?:люблю|обожаю|предпочитаю)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, c.obj(m, 1)))
            },
            Rule("preference", re("${B}мне\\s+(?:очень\\s+)?нрав(?:ится|ятся)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, c.obj(m, 1)))
            },
            Rule("preference", re("${B}i\\s+(?:really\\s+)?(?:like|love|enjoy|prefer|adore)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, c.obj(m, 1)))
            },
            Rule("preference", re("$B(?:men\\s+)?(.+?)\\s+(?:halayaryn|gowy goryarin|soyyarin|halap)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.LIKES, tkAccusative(c.raw(m, 1))))
            },

            // ============ РЕЖИМ ДНЯ
            Rule("wake", re("$B(?:я\\s+)?(?:обычно\\s+|всегда\\s+)?(?:просыпаюсь|встаю)\\s+(?:обычно\\s+|всегда\\s+)?(?:в|около|к)\\s+$TIME")) { m, c ->
                listOfNotNull(c.user(Predicates.WAKE_TIME, time(c.raw(m, 1))))
            },
            Rule("wake", re("${B}i\\s+(?:usually\\s+|always\\s+)?(?:wake up|get up)\\s+(?:at|around)\\s+$TIME")) { m, c ->
                listOfNotNull(c.user(Predicates.WAKE_TIME, time(c.raw(m, 1))))
            },
            Rule("wake", re("${B}(?:men\\s+)?(?:irden\\s+)?sagat\\s+$TIME(?:-?(?:da|de|ta|te))?\\s+(?:turyaryn|oyanyaryn)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.WAKE_TIME, time(c.raw(m, 1))))
            },
            Rule("wake", re("${B}(?:men\\s+)?(?:irden\\s+)?(?:sagat\\s+)?$TIME(?:-?(?:da|de|ta|te))?\\s+(?:irden\\s+)?(?:turyaryn|oyanyaryn)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.WAKE_TIME, time(c.raw(m, 1))))
            },
            Rule("sleep", re("$B(?:я\\s+)?(?:обычно\\s+|всегда\\s+)?(?:ложусь(?:\\s+спать)?|засыпаю)\\s+(?:обычно\\s+|всегда\\s+)?(?:в|около|к)\\s+$TIME")) { m, c ->
                listOfNotNull(c.user(Predicates.SLEEP_TIME, time(c.raw(m, 1))))
            },
            Rule("sleep", re("${B}i\\s+(?:usually\\s+|always\\s+)?(?:go to bed|go to sleep|fall asleep|sleep)\\s+(?:at|around)\\s+$TIME")) { m, c ->
                listOfNotNull(c.user(Predicates.SLEEP_TIME, time(c.raw(m, 1))))
            },
            Rule("sleep", re("${B}(?:men\\s+)?(?:agsam\\s+)?sagat\\s+$TIME(?:-?(?:da|de|ta|te))?\\s+(?:yatyaryn|uklayaryn)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.SLEEP_TIME, time(c.raw(m, 1))))
            },

            // ============ ТРУДНОСТИ
            Rule("struggle", re("${B}мне\\s+(?:очень\\s+|всегда\\s+)?(?:тяжело|трудно|сложно)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.STRUGGLES_WITH, c.obj(m, 1)))
            },
            Rule("struggle", re("${B}у\\s+меня\\s+(?:проблемы|проблема|трудности)\\s+с\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.STRUGGLES_WITH, c.obj(m, 1)))
            },
            Rule("struggle", re("$B(?:я\\s+)?(плохо сплю|не высыпаюсь|не могу уснуть|не могу заснуть|не могу проснуться|поздно засыпаю)$E")) { m, c ->
                listOfNotNull(c.user(Predicates.STRUGGLES_WITH, c.raw(m, 1)))
            },
            Rule("struggle", re("${B}(?:it(?:'s| is)\\s+hard\\s+for\\s+me\\s+to|i\\s+(?:struggle|have trouble|have a hard time)\\s+(?:with|to)?)\\s*(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.STRUGGLES_WITH, c.obj(m, 1)))
            },
            Rule("struggle", re("${B}i\\s+(can't fall asleep|can't sleep|can't wake up|don't get enough sleep)$E")) { m, c ->
                listOfNotNull(c.user(Predicates.STRUGGLES_WITH, c.raw(m, 1)))
            },
            Rule("struggle", re("${B}mana\\s+(.+?)\\s+kyn$E"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.STRUGGLES_WITH, c.obj(m, 1)))
            },

            // ============ ПРИВЫЧКИ
            Rule("habit", re("$B(?:я\\s+)?(каждое утро|каждый день|каждый вечер|по утрам|по вечерам|каждую неделю|по выходным)\\s+(?:я\\s+)?(.+)"), anyone = true) { m, c ->
                listOfNotNull(c.user(Predicates.HABIT, c.obj(m, 2)?.let { "${m.groupValues[1]} $it" }))
            },
            Rule("habit", re("$B(every morning|every day|every evening|every week|on weekends),?\\s+i\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.HABIT, c.obj(m, 2)?.let { "${m.groupValues[1]} $it" }))
            },
            Rule("habit", re("$B(her gun|her irden|her agsam|her hepde)\\s+(?:men\\s+)?(.+)"), folded = true, anyone = true) { m, c ->
                listOfNotNull(c.user(Predicates.HABIT, c.obj(m, 2)?.let { "${c.raw(m, 1)} $it" }))
            },

            // ============ ЦЕЛИ И ЖЕЛАНИЯ
            Rule("wants", re("$B(?:я\\s+)?(?:хочу|собираюсь)\\s+купить\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.WANTS, c.obj(m, 1)))
            },
            Rule("wants", re("${B}i\\s+(?:want|plan|am going)\\s+to\\s+buy\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.WANTS, c.obj(m, 1)))
            },
            Rule("goal", re("$B(?:я\\s+)?хочу\\s+(научиться|выучить|стать|начать|бросить|похудеть|накопить|открыть|переехать|поступить|построить|запустить|закончить)\\s*(.*)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, cleanObject("${m.groupValues[1]} ${c.raw(m, 2).orEmpty()}")))
            },
            Rule("goal", re("$B(?:моя\\s+цель|my\\s+goal\\s+is)\\s*[—:-]?\\s*(?:to\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1)))
            },
            Rule("goal", re("$B(?:я\\s+)?собираюсь\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1), WEAK_CONFIDENCE))
            },
            Rule("goal", re("$B(?:я\\s+)?намерена?\\s+(.+)"), anyone = true) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1), WEAK_CONFIDENCE))
            },
            Rule("goal", re("$B(?:я\\s+)?(?:учу|изучаю)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1)?.let { "учить $it" }))
            },
            Rule("goal", re("${B}i(?:'m| am)\\s+(?:learning|studying)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1)?.let { "learn $it" }))
            },
            Rule("goal", re("$B(?:я\\s+)?(?:планирую|мечтаю)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1), WEAK_CONFIDENCE))
            },
            Rule("goal", re("${B}i\\s+want\\s+to\\s+(learn|become|start|quit|lose|save|open|move|study|build|launch|finish)\\s*(.*)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, cleanObject("${m.groupValues[1]} ${c.raw(m, 2).orEmpty()}")))
            },
            Rule("goal", re("${B}i\\s+(?:plan|am planning|dream)\\s+(?:to|of)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1), WEAK_CONFIDENCE))
            },
            Rule("goal", re("$B(?:men\\s+)?(.+?(?:mak|mek))\\s+isleyarin"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1)))
            },
            Rule("goal", re("${B}maksadym\\s+(.+)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.GOAL, c.obj(m, 1)))
            },

            // ============ ЗДОРОВЬЕ (только на телефоне)
            Rule("health", re("${B}у\\s+меня\\s+(диабет|астма|аллергия(?:\\s+на\\s+[\\p{L} ]+)?|гипертония|высокое давление|мигрень|гастрит|депрессия|бессонница)")) { m, c ->
                listOfNotNull(c.user(Predicates.HEALTH, c.obj(m, 1)))
            },
            Rule("health", re("${B}i\\s+have\\s+(diabetes|asthma|allerg(?:y|ies)(?:\\s+to\\s+[\\p{L} ]+)?|hypertension|high blood pressure|migraines?|depression|insomnia)")) { m, c ->
                listOfNotNull(c.user(Predicates.HEALTH, c.obj(m, 1)))
            },
            Rule("health", re("${B}i(?:'m| am)\\s+(allergic\\s+to\\s+.+|diabetic|asthmatic)")) { m, c ->
                listOfNotNull(c.user(Predicates.HEALTH, c.obj(m, 1)))
            },
            Rule("health", re("${B}mende\\s+(diabet|astma|allergiya|gan basysy)\\s+(?:keseli\\s+)?bar"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.HEALTH, c.obj(m, 1)))
            },

            // ============ ИМУЩЕСТВО
            Rule("owns", re("${B}у\\s+меня\\s+(?:есть\\s+)?(машина|автомобиль|собака|кошка|кот|ноутбук|мотоцикл|квартира|дача)\\s*(.*)")) { m, c ->
                listOfNotNull(c.user(Predicates.OWNS, cleanObject("${m.groupValues[1]} ${c.raw(m, 2).orEmpty()}")))
            },
            Rule("owns", re("${B}(?:моя\\s+машина|my\\s+car\\s+is)\\s*[—:-]?\\s*(?:an?\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.OWNS, c.obj(m, 1)?.let { "car $it".takeIf { _ -> c.language == "en" } ?: "машина $it" }))
            },
            Rule("owns", re("${B}i\\s+have\\s+an?\\s+(car|dog|cat|laptop|motorcycle|apartment|house)\\s*(.*)")) { m, c ->
                listOfNotNull(c.user(Predicates.OWNS, cleanObject("${m.groupValues[1]} ${c.raw(m, 2).orEmpty()}")))
            },

            // ============ ПРОЕКТЫ: отказ, использование, сам проект
            Rule("project_drop", re("$B(?:я\\s+|мы\\s+)?(?:решил[аи]?\\s+)?(?:отказаться|отказался|отказалась|отказались|убрать|убрал[аи]?)\\s+(?:от\\s+)?(.+?)\\s+(?:в|во|из|для)\\s+(?:проекте?\\s+|проекта\\s+)?$PROJECT")) { m, c ->
                projectFact(c.raw(m, 2), Predicates.ABANDONED, c.raw(m, 1), c, ChangeKind.CHANGE)
            },
            Rule("project_drop", re("$B(?:в|во)\\s+(?:проекте\\s+)?$PROJECT\\s+(?:я\\s+|мы\\s+)?(?:решил[аи]?\\s+)?(?:отказаться|отказался|отказалась|отказались)\\s+от\\s+(.+)")) { m, c ->
                projectFact(c.raw(m, 1), Predicates.ABANDONED, c.raw(m, 2), c, ChangeKind.CHANGE)
            },
            Rule("project_drop", re("$B(?:i|we)\\s+(?:decided\\s+to\\s+)?(?:drop|dropped|abandon|abandoned|stop using|stopped using|remove|removed)\\s+(.+?)\\s+(?:in|from)\\s+(?:the\\s+)?(?:project\\s+)?$PROJECT")) { m, c ->
                projectFact(c.raw(m, 2), Predicates.ABANDONED, c.raw(m, 1), c, ChangeKind.CHANGE)
            },
            Rule("project_drop", re("$B$PROJECT\\s+(?:taslamasynda|taslamada)\\s+(.+?)(?:dan|den|tan|ten)\\s+(?:yuz owurdim|yuz dondurdim|bas cekdim)"), folded = true) { m, c ->
                projectFact(c.raw(m, 1), Predicates.ABANDONED, c.raw(m, 2), c, ChangeKind.CHANGE)
            },
            Rule("project_use", re("$B(?:в|во)\\s+(?:проекте\\s+)?$PROJECT\\s+(?:я\\s+|мы\\s+)?(?:использую|используем|используется|стоит)\\s+(.+)")) { m, c ->
                projectFact(c.raw(m, 1), Predicates.USES, c.raw(m, 2), c)
            },
            Rule("project_use", re("$B(?:in\\s+)?$PROJECT\\s+(?:i|we)\\s+use\\s+(.+)")) { m, c ->
                projectFact(c.raw(m, 1), Predicates.USES, c.raw(m, 2), c)
            },
            Rule("project_use", re("$B$PROJECT\\s+(?:написан|сделан|построен|работает|is built|runs|is written)\\s+(?:на|on|in)\\s+(.+)")) { m, c ->
                projectFact(c.raw(m, 1), Predicates.USES, c.raw(m, 2), c)
            },
            Rule("project", re("$B(?:мой|наш|my|our)\\s+(?:проект|стартап|сервис|продукт|приложение|project|startup|app)\\s+(?:называется\\s+|is\\s+called\\s+|—\\s+)?$PROJECT")) { m, c ->
                projectFact(c.raw(m, 1), Predicates.IS_A, "project", c)
            },
            Rule("project", re("$B(?:я\\s+|мы\\s+)?(?:делаю|делаем|разрабатываю|разрабатываем|создаю|создаём|создаем|пишу|строю)\\s+(?:проект|стартап|сервис|приложение)\\s+$PROJECT")) { m, c ->
                projectFact(c.raw(m, 1), Predicates.IS_A, "project", c)
            },
            Rule("project", re("${B}(?:menin\\s+)?taslamam\\s+$PROJECT"), folded = true) { m, c ->
                projectFact(c.raw(m, 1), Predicates.IS_A, "project", c)
            },

            // ============ РЕШЕНИЯ
            Rule("decision", re("$B(?:я\\s+|мы\\s+)?(?:твердо\\s+)?решил[аи]?\\s+(?!отказаться)(.+)"), anyone = true) { m, c ->
                listOfNotNull(c.user(Predicates.DECISION, c.obj(m, 1)))
            },
            Rule("decision", re("$B(?:i|we)\\s+(?:have\\s+)?decided\\s+(?:to\\s+)?(?!drop|abandon|stop using)(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.DECISION, c.obj(m, 1)))
            },
            Rule("decision", re("$B(?:men\\s+)?(.+?)\\s+(?:karar etdim|karara geldim)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.DECISION, c.obj(m, 1)))
            },

            // ============ ДЕНЬ РОЖДЕНИЯ
            Rule("birthday", re("$B(?:мой\\s+день\\s+рождения|я\\s+родил(?:ся|ась)|my\\s+birthday\\s+is|i\\s+was\\s+born\\s+on)\\s+(?:on\\s+)?(\\d{1,2}(?:\\s+\\p{L}+|[./]\\d{1,2})|\\p{L}+\\s+\\d{1,2})")) { m, c ->
                listOfNotNull(c.user(Predicates.BIRTHDAY, c.obj(m, 1)))
            },

            // ============ ПРОСЬБЫ НА БУДУЩЕЕ (обратная связь — сильнее предпочтений)
            Rule("instruction", re("$B(?:больше\\s+|никогда\\s+|в\\s+дальнейшем\\s+|впредь\\s+)?не\\s+(предлагай|советуй|напоминай|присылай|говори|рекомендуй)\\s+(?:мне\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.INSTRUCTION, c.obj(m, 2)?.let { "не ${m.groupValues[1]} $it" }, 1.0f))
            },
            Rule("instruction", re("$B(?:всегда|в\\s+дальнейшем|впредь|отныне)\\s+(отвечай|говори|обращайся|пиши|называй)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.INSTRUCTION, c.obj(m, 2)?.let { "${m.groupValues[1]} $it" }, 1.0f))
            },
            Rule("instruction", re("$B(?:don't|do not|never|stop)\\s+(suggest(?:ing)?|recommend(?:ing)?|remind(?:ing)?|send(?:ing)?|tell(?:ing)?)\\s+(?:me\\s+)?(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.INSTRUCTION, c.obj(m, 2)?.let { "don't ${m.groupValues[1]} $it" }, 1.0f))
            },
            Rule("instruction", re("$B(?:always|from now on,?)\\s+(answer|reply|speak|call me|write)\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.INSTRUCTION, c.obj(m, 2)?.let { "${m.groupValues[1]} $it" }, 1.0f))
            },
            Rule("instruction", re("$B(?:mana\\s+)?(.+?)\\s+(?:teklip etme|maslahat berme|yatlatma)$E"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.INSTRUCTION, c.obj(m, 1)?.let { "$it teklip etme" }, 1.0f))
            },

            // ============ СОБЫТИЯ С ВРЕМЕНЕМ («вчера я сдал экзамен»)
            Rule("event", re("$B(вчера|позавчера|на прошлой неделе|в прошлом месяце|в прошлом году|\\p{L}+\\s+(?:дней|дня|недель|недели|месяцев|месяца|лет|года)\\s+назад|неделю назад|месяц назад|год назад)\\s+(?:я\\s+)(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.EVENT, c.obj(m, 2)?.let { "${m.groupValues[1]} $it" }, WEAK_CONFIDENCE))
            },
            Rule("event", re("$B(yesterday|last week|last month|last year|\\p{L}+\\s+(?:days|weeks|months|years)\\s+ago|a week ago|a month ago|a year ago),?\\s+i\\s+(.+)")) { m, c ->
                listOfNotNull(c.user(Predicates.EVENT, c.obj(m, 2)?.let { "${m.groupValues[1]} $it" }, WEAK_CONFIDENCE))
            },
            Rule("event", re("$B(duyn|gecen hepde|gecen ay|gecen yyl)\\s+(?:men\\s+)(.+)"), folded = true) { m, c ->
                listOfNotNull(c.user(Predicates.EVENT, c.obj(m, 2)?.let { "${c.raw(m, 1)} $it" }, WEAK_CONFIDENCE))
            }
        )

        /** Значение «любое»: «я уволился» закрывает текущее место работы, каким бы оно ни было. */
        const val ANY = "*"
    }
}

/** Русские падежи для значений: «работаю учителем» → «учитель», «в Самарканде» → «Самарканд». */
object RuCase {

    fun instrumentalToNominative(word: String): String {
        val w = word.trim()
        val lower = w.lowercase()
        return when {
            lower.length <= 4 -> w
            lower.endsWith("ой") -> w.dropLast(2) + "а"
            lower.endsWith("ей") && lower.length > 5 -> w.dropLast(2) + "я"
            lower.endsWith("ем") && lower[lower.length - 3] in "лр" -> w.dropLast(2) + "ь"
            lower.endsWith("ом") || lower.endsWith("ем") -> w.dropLast(2)
            else -> w
        }
    }

    /**
     * Место без падежного окончания, если оно очевидно: «Самарканде» → «Самарканд»
     * (предложный), «Самарканда» → «Самарканд» (родительный). Иначе как сказано.
     * [case]: 'l' — после «в/на», 'g' — после «из», 'n' — без предлога.
     */
    fun placeNominative(obj: String, case: Char): String {
        val words = obj.split(' ')
        if (words.size != 1) return obj
        val w = words[0]
        val lower = w.lowercase()
        if (lower.length < 5) return w
        val consonantBefore = lower[lower.length - 2] !in "аеёиоуыэюяй"
        return when {
            case == 'l' && lower.endsWith("е") && consonantBefore -> w.dropLast(1)
            case == 'g' && lower.endsWith("а") && consonantBefore -> w.dropLast(1)
            else -> w
        }
    }
}
