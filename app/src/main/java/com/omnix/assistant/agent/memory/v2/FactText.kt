package com.omnix.assistant.agent.memory.v2

/**
 * Человеческая фраза факта на языке, на котором он сказан: «Место жительства: Мары»,
 * «Lives in: Mary», «Ýaşaýan ýeri: Mary». Её видит пользователь на экране
 * «Память» и получает модель в контексте.
 */
object FactText {

    private val ROLE_RU = mapOf(
        "mother" to "Маму", "father" to "Папу", "wife" to "Жену", "husband" to "Мужа", "son" to "Сына",
        "daughter" to "Дочь", "brother" to "Брата", "sister" to "Сестру", "grandmother" to "Бабушку",
        "grandfather" to "Дедушку", "friend" to "Друга", "boss" to "Начальника"
    )
    private val ROLE_EN = mapOf(
        "mother" to "Mother", "father" to "Father", "wife" to "Wife", "husband" to "Husband", "son" to "Son",
        "daughter" to "Daughter", "brother" to "Brother", "sister" to "Sister", "grandmother" to "Grandmother",
        "grandfather" to "Grandfather", "friend" to "Friend", "boss" to "Boss"
    )
    private val ROLE_TK = mapOf(
        "mother" to "Ejesiniň", "father" to "Kakasynyň", "wife" to "Aýalynyň", "husband" to "Adamsynyň",
        "son" to "Oglunyň", "daughter" to "Gyzynyň", "brother" to "Doganynyň", "sister" to "Uýasynyň",
        "grandmother" to "Mamasynyň", "grandfather" to "Atasynyň", "friend" to "Dostunyň", "boss" to "Müdiriniň"
    )

    fun render(
        subject: String,
        predicate: String,
        obj: String,
        language: String,
        status: FactStatus = FactStatus.ACTIVE
    ): String {
        val project = if (Subjects.isProject(subject)) projectName(subject, obj) else ""
        val role = subject.removePrefix("person:")
        val past = status == FactStatus.HISTORICAL || status == FactStatus.SUPERSEDED
        val base = when (language) {
            "en" -> en(predicate, obj, project, role, past)
            "tk" -> tk(predicate, obj, project, role, past)
            else -> ru(predicate, obj, project, role, past)
        }
        return base.trim()
    }

    /** Имя проекта для фраз: из субъекта «project:freelancetm» берётся как было сказано, если известно. */
    private fun projectName(subject: String, obj: String): String =
        ProjectNames.display(subject) ?: subject.removePrefix("project:").ifEmpty { obj }

    private fun ru(p: String, o: String, project: String, role: String, past: Boolean): String = when (p) {
        Predicates.NAME -> if (role == Subjects.USER) "Имя: $o" else "${ROLE_RU[role] ?: role} зовут $o"
        Predicates.LIVES_IN -> if (past) "Раньше жил(а) в: $o" else "Место жительства: $o"
        Predicates.FROM -> "Родом из: $o"
        Predicates.WORKS_AS -> if (past) "Раньше работал(а): $o" else "Профессия: $o"
        Predicates.WORKS_AT -> if (past) "Раньше место работы: $o" else "Место работы: $o"
        Predicates.STUDIES_AT -> if (past) "Раньше учился(-ась): $o" else "Учится: $o"
        Predicates.LIKES -> if (past) "Раньше любил(а): $o" else "Любит: $o"
        Predicates.DISLIKES -> if (past) "Раньше не любил(а): $o" else "Не любит: $o"
        Predicates.WAKE_TIME -> "Просыпается в $o"
        Predicates.SLEEP_TIME -> "Ложится спать в $o"
        Predicates.STRUGGLES_WITH -> "Трудно: $o"
        Predicates.HABIT -> "Привычка: $o"
        Predicates.GOAL -> "Цель: $o"
        Predicates.OWNS -> "Есть: $o"
        Predicates.WANTS -> "Хочет купить: $o"
        Predicates.HEALTH -> "Здоровье: $o"
        Predicates.IS_A -> "Проект $project"
        Predicates.USES -> if (past) "Проект $project раньше использовал: $o" else "Проект $project использует: $o"
        Predicates.ABANDONED -> "Проект $project: отказ от $o"
        Predicates.DECISION -> if (project.isNotEmpty()) "Решение по проекту $project: $o" else "Решение: $o"
        Predicates.EVENT -> "Событие: $o"
        Predicates.INSTRUCTION -> "Просьба пользователя: $o"
        Predicates.BIRTHDAY -> "День рождения: $o"
        Predicates.SCENARIO -> "Сценарий: $o"
        Predicates.FEEDBACK -> "Не понравилось: $o"
        else -> if (past) "Раньше: $o" else o
    }

    private fun en(p: String, o: String, project: String, role: String, past: Boolean): String = when (p) {
        Predicates.NAME -> if (role == Subjects.USER) "Name: $o" else "${ROLE_EN[role] ?: role}'s name: $o"
        Predicates.LIVES_IN -> if (past) "Previously lived in: $o" else "Lives in: $o"
        Predicates.FROM -> "From: $o"
        Predicates.WORKS_AS -> if (past) "Previously worked as: $o" else "Job: $o"
        Predicates.WORKS_AT -> if (past) "Previously worked at: $o" else "Works at: $o"
        Predicates.STUDIES_AT -> if (past) "Previously studied at: $o" else "Studies at: $o"
        Predicates.LIKES -> if (past) "Used to like: $o" else "Likes: $o"
        Predicates.DISLIKES -> if (past) "Used to dislike: $o" else "Dislikes: $o"
        Predicates.WAKE_TIME -> "Wakes up at $o"
        Predicates.SLEEP_TIME -> "Goes to bed at $o"
        Predicates.STRUGGLES_WITH -> "Finds it hard: $o"
        Predicates.HABIT -> "Habit: $o"
        Predicates.GOAL -> "Goal: $o"
        Predicates.OWNS -> "Has: $o"
        Predicates.WANTS -> "Wants to buy: $o"
        Predicates.HEALTH -> "Health: $o"
        Predicates.IS_A -> "Project $project"
        Predicates.USES -> if (past) "Project $project used: $o" else "Project $project uses: $o"
        Predicates.ABANDONED -> "Project $project: dropped $o"
        Predicates.DECISION -> if (project.isNotEmpty()) "Decision for project $project: $o" else "Decision: $o"
        Predicates.EVENT -> "Event: $o"
        Predicates.INSTRUCTION -> "User's request: $o"
        Predicates.BIRTHDAY -> "Birthday: $o"
        Predicates.SCENARIO -> "Scenario: $o"
        Predicates.FEEDBACK -> "Did not like: $o"
        else -> if (past) "Previously: $o" else o
    }

    private fun tk(p: String, o: String, project: String, role: String, past: Boolean): String = when (p) {
        Predicates.NAME -> if (role == Subjects.USER) "Ady: $o" else "${ROLE_TK[role] ?: role} ady: $o"
        Predicates.LIVES_IN -> if (past) "Öň ýaşan ýeri: $o" else "Ýaşaýan ýeri: $o"
        Predicates.FROM -> "Asly: $o"
        Predicates.WORKS_AS -> if (past) "Öňki käri: $o" else "Käri: $o"
        Predicates.WORKS_AT -> if (past) "Öň işlän ýeri: $o" else "Işleýän ýeri: $o"
        Predicates.STUDIES_AT -> if (past) "Öň okan ýeri: $o" else "Okaýan ýeri: $o"
        Predicates.LIKES -> if (past) "Öň halaýardy: $o" else "Halaýar: $o"
        Predicates.DISLIKES -> if (past) "Öň halamaýardy: $o" else "Halamaýar: $o"
        Predicates.WAKE_TIME -> "Sagat $o-da turýar"
        Predicates.SLEEP_TIME -> "Sagat $o-da ýatýar"
        Predicates.STRUGGLES_WITH -> "Kyn: $o"
        Predicates.HABIT -> "Endigi: $o"
        Predicates.GOAL -> "Maksady: $o"
        Predicates.OWNS -> "Bar: $o"
        Predicates.WANTS -> "Satyn almak isleýär: $o"
        Predicates.HEALTH -> "Saglyk: $o"
        Predicates.IS_A -> "Taslama $project"
        Predicates.USES -> if (past) "$project taslamasy öň ulanýardy: $o" else "$project taslamasy ulanýar: $o"
        Predicates.ABANDONED -> "$project taslamasy: $o aýryldy"
        Predicates.DECISION -> if (project.isNotEmpty()) "$project taslamasy boýunça karar: $o" else "Karar: $o"
        Predicates.EVENT -> "Waka: $o"
        Predicates.INSTRUCTION -> "Haýyşy: $o"
        Predicates.BIRTHDAY -> "Doglan güni: $o"
        Predicates.SCENARIO -> "Ssenariý: $o"
        Predicates.FEEDBACK -> "Halamady: $o"
        else -> if (past) "Öň: $o" else o
    }
}

/**
 * Как пользователь называет проекты («FreelanceTM», «OMNIX»): ключ субъекта
 * хранит только нормализованное имя, а показывать нужно как сказано.
 * Заполняется движком памяти при чтении фактов is_a.
 */
object ProjectNames {
    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun remember(subject: String, display: String) {
        if (Subjects.isProject(subject) && display.isNotBlank()) names[subject] = display
    }

    fun display(subject: String): String? = names[subject]

    fun clear() = names.clear()
}
