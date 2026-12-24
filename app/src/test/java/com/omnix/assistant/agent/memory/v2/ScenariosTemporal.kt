package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.BenchCategory.CONTRADICTION
import com.omnix.assistant.agent.memory.v2.BenchCategory.DEDUP
import com.omnix.assistant.agent.memory.v2.BenchCategory.GRAPH
import com.omnix.assistant.agent.memory.v2.BenchCategory.HISTORY
import com.omnix.assistant.agent.memory.v2.BenchCategory.OLD_EVENTS
import com.omnix.assistant.agent.memory.v2.BenchCategory.UPDATE
import com.omnix.assistant.agent.memory.v2.Predicates as P

/** Время, обновления, противоречия, история, связи, дедупликация. */
object ScenariosTemporal {

    private const val DAY = Scenario.DAY

    fun register(b: ScenarioBook) = with(b) {
        // ------------------------------------------------------------ обновления
        scenario("UPD-RU-01", UPDATE, "ru") {
            say("Я живу в Ашхабаде"); say("Я переехал в Мары", daysLater = 30)
            active(P.LIVES_IN, "Мары", kind = CheckKind.UPDATE); past(P.LIVES_IN, "Ашхабад")
            askTop("Где я сейчас живу?", "Мары"); askTop("Где я жил раньше?", "Ашхабад")
        }
        scenario("UPD-RU-02", UPDATE, "ru") {
            say("Я живу в Ашхабаде"); say("Я живу в Мары", daysLater = 40)
            active(P.LIVES_IN, "Мары", kind = CheckKind.UPDATE); past(P.LIVES_IN, "Ашхабад")
        }
        scenario("UPD-RU-03", UPDATE, "ru") {
            say("Я переехал из Ашхабада в Мары")
            active(P.LIVES_IN, "Мары", kind = CheckKind.UPDATE); past(P.LIVES_IN, "Ашхабад")
            relation(RelationType.REPLACES, "Мары", "Ашхабад")
        }
        scenario("UPD-RU-04", UPDATE, "ru") {
            say("Я работаю программистом"); say("Теперь я работаю дизайнером", daysLater = 60)
            active(P.WORKS_AS, "дизайнер", kind = CheckKind.UPDATE); past(P.WORKS_AS, "программист")
        }
        scenario("UPD-RU-05", UPDATE, "ru") {
            say("Я работаю в компании Belet"); say("Я уволился", daysLater = 90)
            count(P.WORKS_AT, 0); past(P.WORKS_AT, "Belet")
        }
        scenario("UPD-RU-06", UPDATE, "ru") {
            say("Я люблю кофе"); say("Я больше не люблю кофе", daysLater = 10)
            count(P.LIKES, 0); past(P.LIKES, "кофе")
        }
        scenario("UPD-RU-07", UPDATE, "ru") {
            say("Я люблю кофе"); say("Я не люблю кофе", daysLater = 10)
            active(P.DISLIKES, "кофе", kind = CheckKind.UPDATE); count(P.LIKES, 0)
        }
        scenario("UPD-RU-08", UPDATE, "ru") {
            say("Я встаю в 7"); say("Я встаю в 6", daysLater = 20)
            active(P.WAKE_TIME, "06:00", kind = CheckKind.UPDATE); past(P.WAKE_TIME, "07:00")
        }
        scenario("UPD-RU-09", UPDATE, "ru") {
            say("Меня зовут Аман"); say("Зови меня Ама", daysLater = 3)
            active(P.NAME, "Ама", kind = CheckKind.UPDATE); count(P.NAME, 1)
        }
        scenario("UPD-RU-10", UPDATE, "ru") {
            say("Я живу в Мары"); say("Я больше не живу в Мары", daysLater = 100)
            count(P.LIVES_IN, 0); past(P.LIVES_IN, "Мары")
        }
        scenario("UPD-EN-01", UPDATE, "en") {
            say("I live in Ashgabat"); say("I moved to Mary", daysLater = 30)
            active(P.LIVES_IN, "Mary", kind = CheckKind.UPDATE); past(P.LIVES_IN, "Ashgabat")
            askTop("Where do I live now?", "Mary"); askTop("Where did I live before?", "Ashgabat")
        }
        scenario("UPD-EN-02", UPDATE, "en") {
            say("I work at Google"); say("Now I work for Microsoft", daysLater = 200)
            active(P.WORKS_AT, "Microsoft", kind = CheckKind.UPDATE); past(P.WORKS_AT, "Google")
        }
        scenario("UPD-EN-03", UPDATE, "en") {
            say("I love coffee"); say("I don't like coffee anymore", daysLater = 7)
            count(P.LIKES, 0); past(P.LIKES, "coffee")
        }
        scenario("UPD-TK-01", UPDATE, "tk") {
            say("Men Aşgabatda ýaşaýaryn"); say("Men Mara göçdüm", daysLater = 30)
            active(P.LIVES_IN, "Mary", kind = CheckKind.UPDATE); past(P.LIVES_IN, "Aşgabat")
            askTop("Men häzir nirede ýaşaýaryn?", "Mary")
        }
        scenario("UPD-TK-02", UPDATE, "tk") {
            say("Men Maryda ýaşaýaryn"); say("Men indi Maryda ýaşamok", daysLater = 50)
            count(P.LIVES_IN, 0); past(P.LIVES_IN, "Mary")
        }
        scenario("UPD-MIX-01", UPDATE, "mix") {
            say("Я живу в Ашхабаде"); say("I moved to Mary", daysLater = 15)
            active(P.LIVES_IN, "Mary", kind = CheckKind.UPDATE); past(P.LIVES_IN, "Ашхабад")
        }

        // ---------------------------------------------------------- противоречия
        scenario("CON-RU-01", CONTRADICTION, "ru") {
            say("Я живу в Мары"); say("Я живу в Ашхабаде")
            active(P.LIVES_IN, "Ашхабад", kind = CheckKind.UPDATE); disputed(P.LIVES_IN, "Мары")
            relation(RelationType.CONTRADICTS, "Ашхабад", "Мары")
        }
        scenario("CON-RU-02", CONTRADICTION, "ru") {
            say("Я живу в Мары"); say("Кажется, я живу в Ашхабаде", daysLater = 5)
            active(P.LIVES_IN, "Мары", kind = CheckKind.UPDATE); disputed(P.LIVES_IN, "Ашхабад")
        }
        scenario("CON-RU-03", CONTRADICTION, "ru") {
            say("Я живу в Мары"); say("Я живу в Ашхабаде"); say("Я живу в Ашхабаде", daysLater = 1)
            active(P.LIVES_IN, "Ашхабад", kind = CheckKind.UPDATE)
            custom(CheckKind.UPDATE, "dispute resolved") { run -> run.memory.store.find(null, P.LIVES_IN, setOf(FactStatus.DISPUTED)).isEmpty() }
        }
        scenario("CON-RU-04", CONTRADICTION, "ru") {
            say("Я люблю чай"); say("Я не люблю чай")
            active(P.DISLIKES, "чай", kind = CheckKind.UPDATE); count(P.LIKES, 0)
            relation(RelationType.CONTRADICTS, "чай", "чай")
        }
        scenario("CON-EN-01", CONTRADICTION, "en") {
            say("I live in Mary"); say("I live in Ashgabat")
            active(P.LIVES_IN, "Ashgabat", kind = CheckKind.UPDATE); disputed(P.LIVES_IN, "Mary")
        }
        scenario("CON-EN-02", CONTRADICTION, "en") {
            say("My name is John"); say("Maybe my name is Jack", daysLater = 2)
            active(P.NAME, "John", kind = CheckKind.UPDATE); disputed(P.NAME, "Jack")
        }
        scenario("CON-TK-01", CONTRADICTION, "tk") {
            say("Men Maryda ýaşaýaryn"); say("Men Aşgabatda ýaşaýaryn")
            active(P.LIVES_IN, "Aşgabat", kind = CheckKind.UPDATE); disputed(P.LIVES_IN, "Mary")
        }

        // --------------------------------------------------------------- история
        scenario("HIS-RU-01", HISTORY, "ru") { say("Раньше я жил в Дашогузе"); past(P.LIVES_IN, "Дашогуз"); count(P.LIVES_IN, 0) }
        scenario("HIS-RU-02", HISTORY, "ru") {
            say("Я живу в Мары, а раньше жил в Ашхабаде")
            active(P.LIVES_IN, "Мары"); past(P.LIVES_IN, "Ашхабад")
            askTop("Где я жил раньше?", "Ашхабад")
        }
        scenario("HIS-RU-03", HISTORY, "ru") {
            say("Месяц назад я переехал в Мары")
            custom(CheckKind.TEMPORAL, "validFrom ≈ месяц назад") { run ->
                val f = run.memory.store.find(null, P.LIVES_IN, MemoryStore.CURRENT).firstOrNull()
                f?.validFrom?.let { kotlin.math.abs((run.now - it) - 30 * DAY) < 2 * DAY } == true
            }
        }
        scenario("HIS-RU-04", HISTORY, "ru") {
            say("Я переехал в Мары")
            custom(CheckKind.TEMPORAL, "время события не выдумано") { run ->
                run.memory.store.find(null, P.LIVES_IN, MemoryStore.CURRENT).firstOrNull()?.let { it.validFrom == null } == true
            }
        }
        scenario("HIS-RU-05", HISTORY, "ru") {
            say("Я живу в Ашхабаде"); say("Я переехал в Мары", daysLater = 30); say("Я переехал в Дашогуз", daysLater = 300)
            active(P.LIVES_IN, "Дашогуз"); past(P.LIVES_IN, "Мары"); past(P.LIVES_IN, "Ашхабад")
            custom(CheckKind.TEMPORAL, "цепочка замен из 2 шагов") { run ->
                val current = run.memory.store.find(null, P.LIVES_IN, MemoryStore.CURRENT).first()
                run.memory.graph.history(current.id).size == 2
            }
        }
        scenario("HIS-EN-01", HISTORY, "en") { say("I used to live in London"); past(P.LIVES_IN, "London"); count(P.LIVES_IN, 0) }
        scenario("HIS-EN-02", HISTORY, "en") {
            say("I live in Mary"); say("I used to live in Ashgabat")
            active(P.LIVES_IN, "Mary"); past(P.LIVES_IN, "Ashgabat"); askTop("Where did I live before?", "Ashgabat")
        }
        scenario("HIS-TK-01", HISTORY, "tk") { say("Men öň Daşoguzda ýaşadym"); past(P.LIVES_IN, "Daşoguz") }
        scenario("HIS-RU-06", HISTORY, "ru") {
            say("Я работаю в компании Belet"); say("Теперь я работаю в OMNIX", daysLater = 100)
            askTop("Где я работаю?", "OMNIX"); ask("Где я работал раньше?", "Belet")
        }

        // -------------------------------------------------------- давние события
        scenario("OLD-RU-01", OLD_EVENTS, "ru") {
            say("Вчера я сдал экзамен по вождению")
            custom(CheckKind.TEMPORAL, "событие вчера") { run ->
                val f = run.memory.store.find(null, P.EVENT, MemoryStore.CURRENT).firstOrNull()
                f?.validFrom?.let { kotlin.math.abs((run.now - it) - DAY) < DAY / 2 } == true
            }
            say("Привет", daysLater = 200)
            ask("Когда я сдавал экзамен по вождению?", "экзамен")
        }
        scenario("OLD-RU-02", OLD_EVENTS, "ru") {
            say("Три года назад я переехал в Ашхабад")
            custom(CheckKind.TEMPORAL, "три года назад") { run ->
                val f = run.memory.store.find(null, P.LIVES_IN, MemoryStore.ALL_STATUSES).firstOrNull()
                f?.validFrom?.let { kotlin.math.abs((run.now - it) - 3 * 365 * DAY) < 5 * DAY } == true
            }
        }
        scenario("OLD-EN-01", OLD_EVENTS, "en") {
            say("Two weeks ago I started a new job")
            custom(CheckKind.TEMPORAL, "two weeks ago") { run ->
                val f = run.memory.store.find(null, P.EVENT, MemoryStore.CURRENT).firstOrNull()
                f?.validFrom?.let { kotlin.math.abs((run.now - it) - 14 * DAY) < DAY } == true
            }
        }
        scenario("OLD-RU-03", OLD_EVENTS, "ru") {
            say("Я переехал в Мары в 2020 году")
            custom(CheckKind.TEMPORAL, "2020 год") { run ->
                val f = run.memory.store.find(null, P.LIVES_IN, MemoryStore.CURRENT).firstOrNull()
                val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
                f?.validFrom?.let { cal.timeInMillis = it; cal.get(java.util.Calendar.YEAR) == 2020 } == true
            }
        }
        scenario("OLD-TK-01", OLD_EVENTS, "tk") {
            say("Düýn men ekzamen tabşyrdym")
            active(P.EVENT, "ekzamen", kind = CheckKind.TEMPORAL)
        }
        scenario("OLD-RU-04", OLD_EVENTS, "ru") {
            say("Меня зовут Аман"); say("Я живу в Мары", daysLater = 400)
            ask("Как меня зовут?", "Аман")
        }

        // ------------------------------------------------------------------- граф
        scenario("GRA-RU-01", GRAPH, "ru") {
            say("Мой проект называется FreelanceTM")
            say("В FreelanceTM мы используем TON")
            say("Я решил отказаться от TON в FreelanceTM", daysLater = 10)
            past(P.USES, "TON", Subjects.project("FreelanceTM"))
            active(P.ABANDONED, "TON", Subjects.project("FreelanceTM"), kind = CheckKind.RELATION)
            relation(RelationType.REPLACES, "TON", "TON")
            relation(RelationType.BELONGS_TO, "TON", "FreelanceTM")
        }
        scenario("GRA-RU-02", GRAPH, "ru") {
            say("Мой проект называется OMNIX"); say("В OMNIX мы используем TON")
            say("Мой проект называется FreelanceTM"); say("В FreelanceTM мы используем TON")
            say("Я решил отказаться от TON в FreelanceTM", daysLater = 5)
            active(P.USES, "TON", Subjects.project("OMNIX"), kind = CheckKind.RELATION)
            past(P.USES, "TON", Subjects.project("FreelanceTM"))
        }
        scenario("GRA-RU-03", GRAPH, "ru") {
            say("Мой проект называется FreelanceTM"); say("В FreelanceTM мы используем TON"); say("В FreelanceTM мы используем Kotlin")
            ask("Что у меня с проектом FreelanceTM?", "TON"); ask("Что у меня с проектом FreelanceTM?", "Kotlin")
        }
        scenario("GRA-RU-04", GRAPH, "ru") {
            say("Мой проект называется OMNIX"); say("Я решил переписать OMNIX на Kotlin")
            relation(RelationType.BELONGS_TO, "переписать", "OMNIX")
        }
        scenario("GRA-EN-01", GRAPH, "en") {
            say("My project is called Zyro"); say("In Zyro we use Firebase"); say("We dropped Firebase from Zyro", daysLater = 3)
            past(P.USES, "Firebase", Subjects.project("Zyro")); active(P.ABANDONED, "Firebase", Subjects.project("Zyro"), kind = CheckKind.RELATION)
            relation(RelationType.BELONGS_TO, "Firebase", "Zyro")
        }
        scenario("GRA-TK-01", GRAPH, "tk") {
            say("Meniň taslamam OMNIX"); say("OMNIX taslamasynda Firebasedan ýüz öwürdim")
            active(P.ABANDONED, "Firebase", Subjects.project("OMNIX"), kind = CheckKind.RELATION)
        }
        scenario("GRA-RU-05", GRAPH, "ru") {
            say("Мой проект называется OMNIX"); say("В OMNIX мы используем Kotlin"); say("Мой проект называется Zyro"); say("В Zyro мы используем Flutter")
            askNot("Что у меня с проектом OMNIX?", "Flutter")
        }
        scenario("GRA-RU-06", GRAPH, "ru") {
            say("Я переехал из Ашхабада в Мары"); say("Я переехал в Дашогуз", daysLater = 100)
            relation(RelationType.REPLACES, "Дашогуз", "Мары"); relation(RelationType.REPLACES, "Мары", "Ашхабад")
        }

        // --------------------------------------------------------- дедупликация
        scenario("DED-RU-01", DEDUP, "ru") { say("Я люблю плов"); say("Обожаю плов", daysLater = 2); count(P.LIKES, 1) }
        scenario("DED-RU-02", DEDUP, "ru") { say("Я живу в Мары"); say("Мой дом находится в Мары", daysLater = 2); count(P.LIVES_IN, 1) }
        scenario("DED-RU-03", DEDUP, "ru") { say("Меня зовут Аман"); say("Меня зовут Аман", daysLater = 2); count(P.NAME, 1) }
        scenario("DED-RU-04", DEDUP, "ru") { say("Я живу в Ашхабаде"); say("Я живу в Ашхабаде", daysLater = 40); count(P.LIVES_IN, 1); count(P.LIVES_IN, 0, MemoryStore.PAST) }
        scenario("DED-EN-01", DEDUP, "en") { say("I live in Mary"); say("My home is in Mary"); count(P.LIVES_IN, 1) }
        scenario("DED-MIX-01", DEDUP, "mix") { say("Я живу в Мары"); say("I live in Mary"); count(P.LIVES_IN, 1) }
        scenario("DED-TK-01", DEDUP, "tk") { say("Men palow halaýaryn"); say("Men palowy halaýaryn", daysLater = 4); count(P.LIKES, 1) }
        scenario("DED-RU-05", DEDUP, "ru") {
            say("Я люблю плов"); say("Я люблю чай")
            count(P.LIKES, 2) // разные предпочтения не схлопываются (старая память стирала первое)
        }
        scenario("DED-RU-06", DEDUP, "ru") {
            say("Мне нравится плов"); say("Я люблю чай"); say("Я люблю кофе")
            count(P.LIKES, 3)
        }
    }
}
