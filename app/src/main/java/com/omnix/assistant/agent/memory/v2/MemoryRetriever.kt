package com.omnix.assistant.agent.memory.v2

/** Какая память нужна для ответа. */
enum class MemoryIntentKind {
    /** Общий вопрос («что такое фотосинтез») — личная память не нужна. */
    NONE,
    /** Прямой вопрос о себе: «как меня зовут», «где я живу». */
    SELF_FACT,
    /** О прошлом: «где я жил раньше». */
    PAST,
    /** О проекте: «что с FreelanceTM». */
    PROJECT,
    /** Совет о себе: «как мне наладить режим сна». */
    PERSONAL_ADVICE,
    /** «Что ты обо мне знаешь». */
    OVERVIEW
}

data class MemoryIntent(
    val kind: MemoryIntentKind,
    val predicates: Set<String> = emptySet(),
    val categories: Set<FactCategory> = emptySet(),
    val subjects: Set<String> = emptySet(),
    val includePast: Boolean = false,
    /** Динамический лимит: 1–3 для простого вопроса, 5–10 для проекта, до 15 для обзора. */
    val maxFacts: Int = 3,
    val maxChars: Int = 500
)

/** Определение намерения по фразе: правила RU/TK/EN, без модели. */
object MemoryIntentDetector {

    private fun re(p: String) = Regex(p)
    private const val B = "(?<![\\p{L}\\p{N}])"

    /**
     * «Что ты обо мне знаешь» — с опечатками (17.12, скриншот владельца: «Что ты знаеш об о мне»
     * не узнавалось из-за «знаеш» без «ь», и память в ответ не попадала).
     */
    private val OVERVIEW = re(
        "(что (?:ты )?(?:обо мне |об о мне |о мне |про меня )(?:знаеш|помниш)" +
            "|что (?:ты )?(?:знаеш|помниш)ь?\\s*[?.!]*$|что ты запомнил" +
            "|(?:знаеш|помниш)ь? (?:обо мне|об о мне|о мне|про меня)" +
            "|расскажи (?:обо мне|об о мне|про меня)|кто я (?:такой|такая)" +
            "|what do you (?:know|remember) about me|what do you remember|tell me about (?:me|myself)" +
            "|men hakda name bil|meni name bil)"
    )
    private val FIRST_PERSON = re("$B(я|мне|меня|мной|мой|моя|мое|моё|мои|моих|моим|моими|моему|моего|моем|моей|мою|у меня|men|menin|mana|mende|meni|i|me|my|mine|myself)(?![\\p{L}\\p{N}])")
    private val REMEMBER = re("$B(помнишь|напомни|ты знаешь|remember|do you know|yadyňda|yadynda)")
    /** Просьба о совете — про самого пользователя, даже без «мне»: «посоветуй, как высыпаться». */
    private val ADVICE = re("$B(посоветуй|подскажи|помоги|порекомендуй|advise|recommend|suggest|help me|maslahat ber|kömek et|komek et)")
    private val FAMILY_WORD = re("$B(мам|пап|жен|муж|сын|доч|брат|сестр|бабушк|дедушк|ejem|kakam|ayalym|adamym|oglum|gyzym|mom|dad|wife|husband|son|daughter|brother|sister)")

    private val NAME_WORD = re("(зовут|имя|name|ady)")

    private data class Cue(val pattern: Regex, val predicates: Set<String>, val subject: String? = null)

    private val CUES = listOf(
        Cue(re("(как меня зовут|мое имя|моё имя|my name|menin adym|adym name)"), setOf(Predicates.NAME), Subjects.USER),
        Cue(re("(где я (?:сейчас |теперь )?жив|где я жил|где мой дом|в каком городе я|where do i live|where did i live|where(?:'s| is) my home|nirede yasay|nirede yasap)"), setOf(Predicates.LIVES_IN)),
        Cue(re("(откуда я|where am i from|men nireden)"), setOf(Predicates.FROM)),
        Cue(re("(кем я работаю|где я работаю|моя работа|моя профессия|what(?:'s| is) my job|where do i work|what do i do for a living|name is edyan|nirede isleyan)"), setOf(Predicates.WORKS_AS, Predicates.WORKS_AT)),
        Cue(re("(во сколько я (?:встаю|просыпаюсь)|when do i wake|what time do i (?:wake|get up))"), setOf(Predicates.WAKE_TIME)),
        Cue(re("(во сколько я ложусь|когда я ложусь|when do i go to bed|what time do i (?:go to bed|sleep))"), setOf(Predicates.SLEEP_TIME)),
        Cue(re("(что я люблю|что мне нравится|что я не люблю|what do i (?:like|love|hate)|name halayan)"), setOf(Predicates.LIKES, Predicates.DISLIKES)),
        Cue(re("(мои цели|моя цель|чего я хочу|my goals?|maksadym)"), setOf(Predicates.GOAL, Predicates.WANTS)),
        Cue(re("(когда (?:у меня )?день рождения|мой день рождения|when is my birthday|doglan gunum)"), setOf(Predicates.BIRTHDAY))
    )

    private val ROLE_CUES = mapOf(
        "mother" to re("$B(мам|мать|матер|ejem|mom|mother|mum)"),
        "father" to re("$B(пап|отц|отец|kakam|dad|father)"),
        "wife" to re("$B(жен[аыуе]|ayalym|wife)"),
        "husband" to re("$B(муж[аеу]?(?![\\p{L}])|adamym|husband)"),
        "son" to re("$B(сын|oglum|son(?![\\p{L}]))"),
        "daughter" to re("$B(доч|gyzym|daughter)"),
        "brother" to re("$B(брат|doganym|brother)"),
        "sister" to re("$B(сестр|uyam|sister)")
    )

    private val CONCEPT_CATEGORIES = mapOf(
        "sleep" to setOf(FactCategory.ROUTINE, FactCategory.HABIT, FactCategory.INSTRUCTION),
        "food" to setOf(FactCategory.PREFERENCE, FactCategory.HEALTH),
        "sport" to setOf(FactCategory.HABIT, FactCategory.GOAL, FactCategory.HEALTH),
        "study" to setOf(FactCategory.GOAL, FactCategory.HABIT),
        "language" to setOf(FactCategory.GOAL),
        "work" to setOf(FactCategory.WORK, FactCategory.PROJECT),
        "health" to setOf(FactCategory.HEALTH),
        "money" to setOf(FactCategory.GOAL, FactCategory.POSSESSION),
        "family" to setOf(FactCategory.FAMILY),
        "home" to setOf(FactCategory.LOCATION),
        "plans" to setOf(FactCategory.GOAL, FactCategory.INSTRUCTION, FactCategory.PREFERENCE),
        "project" to setOf(FactCategory.PROJECT, FactCategory.DECISION),
        "car" to setOf(FactCategory.POSSESSION, FactCategory.GOAL)
    )

    /** Спрашивают о своей жизни: «мой», «у меня», «помнишь» или кто-то из семьи. */
    fun isPersonal(query: String): Boolean = TypoFix.apply(MemoryText.fold(MemoryText.normalize(query))).let { n ->
        FIRST_PERSON.containsMatchIn(n) || REMEMBER.containsMatchIn(n) || FAMILY_WORD.containsMatchIn(n)
    }

    /** «Как зовут …»: спрашивают имя. */
    fun asksName(query: String): Boolean = NAME_WORD.containsMatchIn(TypoFix.apply(MemoryText.fold(MemoryText.normalize(query))))

    /**
     * @param projects субъект → имя проекта, как его называет пользователь.
     */
    fun detect(query: String, projects: Map<String, String> = emptyMap()): MemoryIntent {
        val n = TypoFix.apply(MemoryText.fold(MemoryText.normalize(query)))
        val past = TimeExpressions.asksAboutPast(query)

        if (OVERVIEW.containsMatchIn(n)) {
            return MemoryIntent(MemoryIntentKind.OVERVIEW, includePast = past, maxFacts = 15, maxChars = 1500)
        }
        val words = MemoryText.words(n).toSet()
        val mentioned = projects.filter { (_, display) -> MemoryText.key(display).let { it.isNotEmpty() && (it in words || n.contains(it)) } }.keys
        if (mentioned.isNotEmpty()) {
            return MemoryIntent(MemoryIntentKind.PROJECT, subjects = mentioned, includePast = past, maxFacts = 10, maxChars = 1200)
        }

        val personal = FIRST_PERSON.containsMatchIn(n) || REMEMBER.containsMatchIn(n) || FAMILY_WORD.containsMatchIn(n) ||
            ADVICE.containsMatchIn(n)
        if (!personal) return MemoryIntent(MemoryIntentKind.NONE, maxFacts = 0, maxChars = 0)

        for (cue in CUES) {
            if (cue.pattern.containsMatchIn(n)) {
                return MemoryIntent(
                    if (past) MemoryIntentKind.PAST else MemoryIntentKind.SELF_FACT,
                    predicates = cue.predicates,
                    subjects = setOfNotNull(cue.subject),
                    includePast = past,
                    maxFacts = if (past) 5 else 3,
                    maxChars = 500
                )
            }
        }
        // «Как зовут мою маму?» — имя человека из семьи.
        if (NAME_WORD.containsMatchIn(n)) {
            val role = ROLE_CUES.entries.firstOrNull { it.value.containsMatchIn(n) }?.key
            if (role != null) {
                return MemoryIntent(MemoryIntentKind.SELF_FACT, predicates = setOf(Predicates.NAME), subjects = setOf(Subjects.person(role)), maxFacts = 2)
            }
        }
        val concepts = MemoryText.concepts(query)
        val categories = concepts.flatMap { CONCEPT_CATEGORIES[it].orEmpty() }.toSet()
        if (categories.isNotEmpty()) {
            return MemoryIntent(
                if (past) MemoryIntentKind.PAST else MemoryIntentKind.PERSONAL_ADVICE,
                categories = categories,
                includePast = past,
                maxFacts = 6,
                maxChars = 800
            )
        }
        return MemoryIntent(if (past) MemoryIntentKind.PAST else MemoryIntentKind.SELF_FACT, includePast = past, maxFacts = 3, maxChars = 500)
    }
}

/** Контекст памяти для модели: облачной — без чувствительного, локальной — дополнительно чувствительное. */
data class MemoryContexts(
    val cloud: String,
    val localOnly: String,
    val facts: List<MemoryFact>,
    val intent: MemoryIntent,
    /**
     * Кто пользователь: имя, работа, город, цели, проекты — в каждом запросе, как бы ни был
     * сформулирован вопрос (17.12: правила по словам не ловят все опечатки и пересказы).
     */
    val profileCloud: String = "",
    val profileLocal: String = ""
) {
    companion object {
        val EMPTY = MemoryContexts("", "", emptyList(), MemoryIntent(MemoryIntentKind.NONE, maxFacts = 0, maxChars = 0))
    }
}

/** Настройки памяти (Я → Память). */
data class MemoryPreferences(
    /** Долгосрочная память включена: запоминать и вспоминать. */
    val enabled: Boolean = true,
    /** Личные (не чувствительные) факты могут уходить облачной модели, если нужны для ответа. */
    val cloudPersonal: Boolean = true
)

/**
 * Memory Retriever: намерение → нужна ли память → категории → поиск →
 * связи → время → дедупликация → ранжирование → компактный контекст в
 * пределах динамического бюджета.
 */
class MemoryRetriever(
    private val store: MemoryStore,
    private val search: HybridSearchEngine,
    private val graph: MemoryGraph,
    private val preferences: () -> MemoryPreferences,
    private val nowMs: () -> Long = System::currentTimeMillis
) {

    suspend fun retrieve(query: String): MemoryContexts {
        val prefs = preferences()
        if (!prefs.enabled || query.isBlank()) return MemoryContexts.EMPTY
        val projects = store.find(null, Predicates.IS_A, MemoryStore.CURRENT)
            .filter { Subjects.isProject(it.subject) }
            .associate { it.subject to it.obj }
        projects.forEach { (subject, display) -> ProjectNames.remember(subject, display) }
        val intent = MemoryIntentDetector.detect(query, projects)
        val core = profileFacts()

        val picked = LinkedHashMap<String, ScoredFact>()
        fun add(list: List<ScoredFact>) {
            for (s in list) {
                val key = "${s.fact.subject}|${s.fact.predicate}|${ObjectKeys.of(s.fact.predicate, s.fact.obj)}|${s.fact.status.isPast()}"
                val existing = picked[key]
                if (existing == null || existing.score < s.score) picked[key] = s
            }
        }

        if (intent.kind != MemoryIntentKind.NONE) {
            val statuses = HashSet(MemoryStore.CURRENT_AND_DISPUTED)
            if (intent.includePast) statuses += MemoryStore.PAST
            add(
                search.search(
                    SearchQuery(
                        text = query,
                        statuses = statuses,
                        categories = intent.categories,
                        predicates = intent.predicates,
                        subjects = intent.subjects,
                        limit = intent.maxFacts,
                        minRelevance = if (intent.kind == MemoryIntentKind.OVERVIEW) 0f else 0.12f,
                        categoryIsRelevant = intent.kind == MemoryIntentKind.PERSONAL_ADVICE,
                        preferPast = intent.kind == MemoryIntentKind.PAST
                    )
                )
            )
            expandWithGraph(intent, picked, ::add)
        }
        // Просьбы пользователя («не предлагай мне планы с ранним подъёмом») — к теме вопроса.
        // Их немного: берутся прямым запросом, без второго прохода по всей памяти.
        val queryProfile = LexicalProfile.of(query)
        add(
            store.find(Subjects.USER, Predicates.INSTRUCTION, MemoryStore.CURRENT)
                .map { f -> f to LexicalProfile.of(f.text + " " + f.obj).similarity(queryProfile) }
                .filter { (_, lexical) -> lexical >= INSTRUCTION_RELEVANCE }
                .sortedByDescending { it.second }
                .take(INSTRUCTION_SLOTS)
                .map { (f, lexical) -> ScoredFact(f, lexical * f.importance, SearchSignals(0f, lexical, 1f, f.importance, 0f, f.confidence)) }
        )

        val ranked = picked.values.sortedByDescending { it.score }.map { it.fact }
        val limited = ranked.take(intent.maxFacts.coerceAtLeast(INSTRUCTION_SLOTS).coerceAtMost(MAX_FACTS))
        if (limited.isEmpty()) {
            val (pc, pl) = profileTexts(core, emptyList(), prefs)
            return MemoryContexts.EMPTY.copy(intent = intent, profileCloud = pc, profileLocal = pl)
        }
        store.recordAccess(limited.map { it.id }, nowMs())

        val cloudFacts = limited.filter { MemoryPrivacy.cloudAllowed(it, prefs.cloudPersonal) }
        val localFacts = limited - cloudFacts.toSet()
        val budget = intent.maxChars.coerceAtLeast(MIN_BUDGET)
        val (pc, pl) = profileTexts(core, limited, prefs)
        return MemoryContexts(
            cloud = format(cloudFacts, budget, CLOUD_HEADER),
            localOnly = format(localFacts, budget, LOCAL_HEADER),
            facts = limited,
            intent = intent,
            profileCloud = pc,
            profileLocal = pl
        )
    }

    /** Ядро профиля: несколько главных фактов о пользователе и его проекты. */
    private suspend fun profileFacts(): List<MemoryFact> {
        val own = PROFILE_PREDICATES.flatMap { store.find(Subjects.USER, it, MemoryStore.CURRENT) }
        val projects = store.find(null, Predicates.IS_A, MemoryStore.CURRENT).filter { Subjects.isProject(it.subject) }
        return (own + projects).sortedByDescending { it.importance }.take(PROFILE_FACTS)
    }

    private fun profileTexts(core: List<MemoryFact>, shown: List<MemoryFact>, prefs: MemoryPreferences): Pair<String, String> {
        val shownIds = shown.mapTo(HashSet()) { it.id }
        val rest = core.filter { it.id !in shownIds }
        val cloud = rest.filter { MemoryPrivacy.cloudAllowed(it, prefs.cloudPersonal) }
        val local = rest - cloud.toSet()
        return format(cloud, PROFILE_BUDGET, PROFILE_HEADER) to format(local, PROFILE_BUDGET, PROFILE_LOCAL_HEADER)
    }

    /** Проект — все его актуальные факты; прошлое — цепочка замен у найденного. */
    private suspend fun expandWithGraph(intent: MemoryIntent, picked: Map<String, ScoredFact>, add: (List<ScoredFact>) -> Unit) {
        if (intent.kind == MemoryIntentKind.PROJECT) {
            val statuses = if (intent.includePast) MemoryStore.ALL_STATUSES else MemoryStore.CURRENT_AND_DISPUTED
            for (subject in intent.subjects) {
                val facts = graph.entityFacts(subject, statuses).filter { it.predicate != Predicates.IS_A || picked.isEmpty() }
                add(facts.map { ScoredFact(it, GRAPH_SCORE * it.importance, SearchSignals(0f, 0f, 1f, it.importance, 0f, it.confidence)) })
            }
        }
        if (intent.includePast) {
            for (s in picked.values.toList()) {
                val history = graph.history(s.fact.id)
                add(history.map { ScoredFact(it, s.score * HISTORY_DECAY, s.signals) })
            }
        }
    }

    private fun format(facts: List<MemoryFact>, budget: Int, header: String): String {
        if (facts.isEmpty()) return ""
        val sb = StringBuilder(header)
        for (f in facts) {
            val line = "\n• ${f.text}${suffix(f)}"
            if (sb.length + line.length > budget) break
            sb.append(line)
        }
        return if (sb.length == header.length) "" else sb.toString()
    }

    private fun suffix(f: MemoryFact): String {
        val parts = ArrayList<String>()
        f.validFrom?.let { parts += "с ${month(it)}" }
        f.validUntil?.let { parts += "до ${month(it)}" }
        if (f.status == FactStatus.DISPUTED) parts += "не подтверждено"
        if (f.status == FactStatus.HISTORICAL || f.status == FactStatus.SUPERSEDED) parts += "прежнее"
        return if (parts.isEmpty()) "" else " (${parts.joinToString(", ")})"
    }

    private fun month(ms: Long): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = ms
        return "%04d-%02d".format(java.util.Locale.ROOT, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1)
    }

    private fun FactStatus.isPast(): Boolean = this == FactStatus.HISTORICAL || this == FactStatus.SUPERSEDED

    companion object {
        private const val MAX_FACTS = 15
        private const val INSTRUCTION_RELEVANCE = 0.2f
        private const val INSTRUCTION_SLOTS = 2
        private const val MIN_BUDGET = 300
        private const val GRAPH_SCORE = 0.6f
        private const val HISTORY_DECAY = 0.9f
        const val CLOUD_HEADER = "Память о пользователе (актуальное важнее прежнего):"
        const val LOCAL_HEADER = "Личное, только для ответа на телефоне:"
        const val PROFILE_HEADER = "Кто пользователь (используй, если к месту):"
        const val PROFILE_LOCAL_HEADER = "Кто пользователь, только для ответа на телефоне:"
        private const val PROFILE_FACTS = 8
        private const val PROFILE_BUDGET = 450
        private val PROFILE_PREDICATES = listOf(
            Predicates.NAME, Predicates.WORKS_AS, Predicates.WORKS_AT, Predicates.STUDIES_AT,
            Predicates.LIVES_IN, Predicates.FROM, Predicates.GOAL
        )
    }
}
