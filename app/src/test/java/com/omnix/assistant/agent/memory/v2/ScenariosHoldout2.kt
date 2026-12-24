package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.BenchCategory.EXTRACTION
import com.omnix.assistant.agent.memory.v2.BenchCategory.MULTILINGUAL
import com.omnix.assistant.agent.memory.v2.BenchCategory.NEGATIVE
import com.omnix.assistant.agent.memory.v2.BenchCategory.PRIVACY
import com.omnix.assistant.agent.memory.v2.BenchCategory.SEMANTIC
import com.omnix.assistant.agent.memory.v2.Predicates as P

/**
 * Отложенный набор 2 (holdout-2): написан после расширения правил по
 * holdout-1. Первый прогон — 21/30 (70%), записан в OMNIX_MEMORY_2_BENCHMARK.md;
 * он выявил ошибку отрицания («больше не работаю в Belet» запоминалось как
 * «работает»). После этого правила расширены, набор больше не отложенный.
 */
object ScenariosHoldout2 {

    fun register(b: ScenarioBook) = with(b) {
        scenario("H2-RU-01", EXTRACTION, "ru") { say("кстати я теперь в Дашогузе живу"); active(P.LIVES_IN, "Дашогуз") }
        scenario("H2-RU-02", EXTRACTION, "ru") { say("я врач по образованию"); active(P.WORKS_AS, "врач") }
        scenario("H2-RU-03", EXTRACTION, "ru") { say("моего лучшего друга зовут Батыр"); active(P.NAME, "Батыр", Subjects.person("friend")) }
        scenario("H2-RU-04", EXTRACTION, "ru") { say("обожаю, когда идёт дождь"); active(P.LIKES, "дождь") }
        scenario("H2-RU-05", EXTRACTION, "ru") { say("по утрам пью кофе без сахара"); active(P.HABIT, "кофе") }
        scenario("H2-RU-06", EXTRACTION, "ru") { say("собираюсь в следующем году поступить в магистратуру"); active(P.GOAL, "магистратур") }
        scenario("H2-RU-07", EXTRACTION, "ru") { say("я больше не работаю в Belet"); count(P.WORKS_AT, 0) }
        scenario("H2-RU-08", NEGATIVE, "ru") { say("моя сестра живёт в Ашхабаде"); none(P.LIVES_IN) }
        scenario("H2-RU-09", EXTRACTION, "ru") { say("я вегетарианец"); active(P.DISLIKES, "мяс") }
        scenario("H2-RU-10", EXTRACTION, "ru") { say("я не работаю в выходные"); count(P.WORKS_AT, 0) }
        scenario("H2-TK-01", MULTILINGUAL, "tk") { say("men Aşgabatda doguldym"); active(P.FROM, "Aşgabat") }
        scenario("H2-TK-02", MULTILINGUAL, "tk") { say("meniň aýalymyň ady Jeren"); active(P.NAME, "Jeren", Subjects.person("wife")) }
        scenario("H2-TK-03", MULTILINGUAL, "tk") { say("men çaý içmegi halaýaryn"); active(P.LIKES, "çaý") }
        scenario("H2-TK-04", MULTILINGUAL, "tk") { say("men futboly gowy görýärin"); active(P.LIKES, "futbol") }
        scenario("H2-TK-05", MULTILINGUAL, "tk") { say("irden sagat 6-da turýaryn"); active(P.WAKE_TIME, "06:00") }
        scenario("H2-TK-06", NEGATIVE, "tk") { say("men indi Beletde işlemeýärin"); count(P.WORKS_AT, 0) }
        scenario("H2-EN-01", MULTILINGUAL, "en") { say("I've been living in Mary for two years"); active(P.LIVES_IN, "Mary") }
        scenario("H2-EN-02", MULTILINGUAL, "en") { say("my mom's name is Gulnara"); active(P.NAME, "Gulnara", Subjects.person("mother")) }
        scenario("H2-EN-03", MULTILINGUAL, "en") { say("I'm a nurse"); active(P.WORKS_AS, "nurse") }
        scenario("H2-EN-04", MULTILINGUAL, "en") { say("I don't work at Google anymore"); count(P.WORKS_AT, 0) }
        scenario("H2-EN-05", MULTILINGUAL, "en") { say("I can't stand spicy food"); active(P.DISLIKES, "spicy") }
        scenario("H2-EN-06", MULTILINGUAL, "en") { say("my favourite city is Istanbul"); active(P.LIKES, "Istanbul") }
        scenario("H2-EN-07", MULTILINGUAL, "en") { say("I'm learning German"); active(P.GOAL, "German") }
        scenario("H2-RET-01", SEMANTIC, "en") { say("I'm a nurse"); ask("what do I do for a living?", "nurse") }
        scenario("H2-RET-02", SEMANTIC, "ru") { say("Я люблю зелёный чай"); ask("что мне выпить утром?", "чай") }
        scenario("H2-RET-03", SEMANTIC, "mix") { say("Men Maryda ýaşaýaryn"); ask("where is my home?", "Mary") }
        scenario("H2-RET-04", SEMANTIC, "ru") { say("Мой проект называется Zyro"); say("В Zyro мы используем Flutter"); ask("какой стек у Zyro?", "Flutter") }
        scenario("H2-RET-05", SEMANTIC, "ru") { say("Мне тяжело просыпаться утром"); ask("почему я всё время не высыпаюсь?", "просыпаться") }
        scenario("H2-RET-06", SEMANTIC, "ru") { say("Я живу в Мары"); askNot("сколько людей живёт в Мары?") }
        scenario("H2-PRV-01", PRIVACY, "ru") { say("У меня диабет"); privateOnPhone("что мне есть на завтрак?", "диабет") }
    }
}
