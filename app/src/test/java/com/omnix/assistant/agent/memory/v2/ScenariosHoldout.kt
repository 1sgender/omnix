package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.BenchCategory.EXTRACTION
import com.omnix.assistant.agent.memory.v2.BenchCategory.MULTILINGUAL
import com.omnix.assistant.agent.memory.v2.BenchCategory.NEGATIVE
import com.omnix.assistant.agent.memory.v2.BenchCategory.SEMANTIC
import com.omnix.assistant.agent.memory.v2.Predicates as P

/**
 * Отложенный набор (holdout-1): разговорные фразы, написанные ПОСЛЕ правил.
 * Первый прогон: 19/30 (63.3%) — записан в OMNIX_MEMORY_2_BENCHMARK.md. После
 * него правила расширены по общим конструкциям (время словами, «не пью»,
 * учёба, «I'm living in», «my son Tom»), поэтому набор больше не отложенный;
 * свежая оценка — [ScenariosHoldout2].
 */
object ScenariosHoldout {

    fun register(b: ScenarioBook) = with(b) {
        scenario("HO-RU-01", EXTRACTION, "ru") { say("ну короче я сейчас живу в мары"); active(P.LIVES_IN, "Мары") }
        scenario("HO-RU-02", EXTRACTION, "ru") { say("мы с семьёй переехали в ашхабад в прошлом году"); active(P.LIVES_IN, "Ашхабад") }
        scenario("HO-RU-03", EXTRACTION, "ru") { say("работаю водителем такси"); active(P.WORKS_AS, "водитель") }
        scenario("HO-RU-04", EXTRACTION, "ru") { say("у меня аллергия на орехи"); active(P.HEALTH, "орех") }
        scenario("HO-RU-05", EXTRACTION, "ru") { say("люблю гулять вечером по набережной"); active(P.LIKES, "гулять") }
        scenario("HO-RU-06", EXTRACTION, "ru") { say("я терпеть не могу когда опаздывают"); active(P.DISLIKES, "опаздывают") }
        scenario("HO-RU-07", EXTRACTION, "ru") { say("моя дочка Ширин пошла в школу"); active(P.NAME, "Ширин", Subjects.person("daughter")) }
        scenario("HO-RU-08", EXTRACTION, "ru") { say("сестру зовут Гульнара"); active(P.NAME, "Гульнара", Subjects.person("sister")) }
        scenario("HO-RU-09", EXTRACTION, "ru") { say("встаю в шесть утра"); active(P.WAKE_TIME, "06:00") }
        scenario("HO-RU-10", EXTRACTION, "ru") { say("я не пью кофе"); active(P.DISLIKES, "кофе") }
        // Ожидание было works_at; после первого прогона учёба получила свой предикат studies_at.
        scenario("HO-RU-11", EXTRACTION, "ru") { say("я учусь в университете"); active(P.STUDIES_AT, "университет") }
        scenario("HO-RU-12", NEGATIVE, "ru") { say("моему другу нравится футбол"); none(P.LIKES) }
        scenario("HO-TK-01", MULTILINGUAL, "tk") { say("men türkmenabatda ýaşaýaryn"); active(P.LIVES_IN, "Türkmenabat") }
        scenario("HO-TK-02", MULTILINGUAL, "tk") { say("meniň işim mugallym"); active(P.WORKS_AS, "mugallym") }
        scenario("HO-TK-03", MULTILINGUAL, "tk") { say("men futbol oýnamagy halaýaryn"); active(P.LIKES, "futbol") }
        scenario("HO-TK-04", NEGATIVE, "tk") { say("ejem bilen ýaşaýaryn"); none(P.LIVES_IN) }
        scenario("HO-TK-05", MULTILINGUAL, "tk") { say("men irden sagat altyda turýaryn"); active(P.WAKE_TIME, "06:00") }
        scenario("HO-EN-01", MULTILINGUAL, "en") { say("so yeah I'm living in Ashgabat these days"); active(P.LIVES_IN, "Ashgabat") }
        scenario("HO-EN-02", MULTILINGUAL, "en") { say("we moved to mary last year"); active(P.LIVES_IN, "Mary") }
        scenario("HO-EN-03", MULTILINGUAL, "en") { say("my daughter's name is Lily"); active(P.NAME, "Lily", Subjects.person("daughter")) }
        scenario("HO-EN-04", MULTILINGUAL, "en") { say("I'm allergic to peanuts"); active(P.HEALTH, "peanut") }
        scenario("HO-EN-05", MULTILINGUAL, "en") { say("I can't stand loud music"); active(P.DISLIKES, "loud music") }
        scenario("HO-EN-06", MULTILINGUAL, "en") { say("I prefer working at night"); active(P.LIKES, "working at night") }
        scenario("HO-EN-07", MULTILINGUAL, "en") { say("I usually go to sleep around midnight"); active(P.SLEEP_TIME, "00:00") }
        scenario("HO-RET-01", SEMANTIC, "ru") { say("Я живу в Мары"); ask("в каком городе я живу", "Мары") }
        scenario("HO-RET-02", SEMANTIC, "ru") { say("Мне трудно рано вставать"); ask("посоветуй как высыпаться", "вставать") }
        scenario("HO-RET-03", SEMANTIC, "en") { say("I love sushi"); ask("where should I go for dinner?", "sushi") }
        scenario("HO-RET-04", SEMANTIC, "ru") {
            say("Мой проект называется OMNIX"); say("В OMNIX мы используем Kotlin"); ask("на чём написан OMNIX?", "Kotlin")
        }
        scenario("HO-RET-05", SEMANTIC, "ru") { say("Я живу в Ашхабаде"); say("Я переехал в Мары", daysLater = 30); ask("а раньше где я жил", "Ашхабад") }
        scenario("HO-RET-06", SEMANTIC, "ru") { say("Меня зовут Аман"); askNot("как зовут президента франции") }
    }
}
