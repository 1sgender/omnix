package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.BenchCategory.EXTRACTION
import com.omnix.assistant.agent.memory.v2.BenchCategory.MULTILINGUAL
import com.omnix.assistant.agent.memory.v2.BenchCategory.NEGATIVE
import com.omnix.assistant.agent.memory.v2.BenchCategory.PARAPHRASE
import com.omnix.assistant.agent.memory.v2.Predicates as P

/** Извлечение: явные факты RU/TK/EN, перефразирования, то, что запоминать нельзя. */
object ScenariosExtraction {

    fun register(b: ScenarioBook) = with(b) {
        // ---------------------------------------------------------------- RU
        scenario("EXT-RU-01", EXTRACTION, "ru") { say("Меня зовут Аман"); active(P.NAME, "Аман") }
        scenario("EXT-RU-02", EXTRACTION, "ru") { say("Кстати, меня зовут Аман, я из Ашхабада"); active(P.NAME, "Аман"); active(P.FROM, "Ашхабад") }
        scenario("EXT-RU-03", EXTRACTION, "ru") { say("Я живу в Мары"); active(P.LIVES_IN, "Мары") }
        scenario("EXT-RU-04", EXTRACTION, "ru") { say("Я живу в Ашхабаде"); active(P.LIVES_IN, "Ашхабад") }
        scenario("EXT-RU-05", EXTRACTION, "ru") { say("Маму зовут Айна"); active(P.NAME, "Айна", Subjects.person("mother")) }
        scenario("EXT-RU-06", EXTRACTION, "ru") { say("Мою жену зовут Огулджан"); active(P.NAME, "Огулджан", Subjects.person("wife")) }
        scenario("EXT-RU-07", EXTRACTION, "ru") { say("Папу зовут Мурад"); active(P.NAME, "Мурад", Subjects.person("father")) }
        scenario("EXT-RU-08", EXTRACTION, "ru") { say("Я работаю программистом"); active(P.WORKS_AS, "программист") }
        scenario("EXT-RU-09", EXTRACTION, "ru") { say("Я работаю учителем"); active(P.WORKS_AS, "учитель") }
        scenario("EXT-RU-10", EXTRACTION, "ru") { say("Я работаю в компании Belet"); active(P.WORKS_AT, "Belet") }
        scenario("EXT-RU-11", EXTRACTION, "ru") { say("Я люблю плов"); active(P.LIKES, "плов") }
        scenario("EXT-RU-12", EXTRACTION, "ru") { say("Мне нравится чёрный чай"); active(P.LIKES, "чай") }
        scenario("EXT-RU-13", EXTRACTION, "ru") { say("Я не люблю холодную погоду"); active(P.DISLIKES, "погод") }
        scenario("EXT-RU-14", EXTRACTION, "ru") { say("Я просыпаюсь в 7"); active(P.WAKE_TIME, "07:00") }
        scenario("EXT-RU-15", EXTRACTION, "ru") { say("Обычно ложусь спать в 23:30"); active(P.SLEEP_TIME, "23:30") }
        scenario("EXT-RU-16", EXTRACTION, "ru") { say("Мне тяжело просыпаться утром"); active(P.STRUGGLES_WITH, "просыпаться") }
        scenario("EXT-RU-17", EXTRACTION, "ru") { say("Каждое утро я бегаю в парке"); active(P.HABIT, "бегаю") }
        scenario("EXT-RU-18", EXTRACTION, "ru") { say("Хочу выучить английский"); active(P.GOAL, "английский") }
        scenario("EXT-RU-19", EXTRACTION, "ru") { say("Моя цель — запустить OMNIX весной"); active(P.GOAL, "запустить") }
        scenario("EXT-RU-20", EXTRACTION, "ru") { say("Хочу купить новую машину"); active(P.WANTS, "машин") }
        scenario("EXT-RU-21", EXTRACTION, "ru") { say("У меня есть собака Рекс"); active(P.OWNS, "собака") }
        scenario("EXT-RU-22", EXTRACTION, "ru") { say("Мой день рождения 5 мая"); active(P.BIRTHDAY, "5 мая") }
        scenario("EXT-RU-23", EXTRACTION, "ru") { say("Я родом из Туркменабата"); active(P.FROM, "Туркменабат") }
        scenario("EXT-RU-24", EXTRACTION, "ru") {
            say("Меня зовут Аман, я живу в Мары и работаю программистом")
            active(P.NAME, "Аман"); active(P.LIVES_IN, "Мары"); active(P.WORKS_AS, "программист")
        }
        scenario("EXT-RU-25", EXTRACTION, "ru") { say("Запомни, что мой любимый цвет синий"); active(P.LIKES, "синий") }
        scenario("EXT-RU-26", EXTRACTION, "ru") { say("Запомни: ключи от гаража лежат в верхнем ящике"); active(P.NOTE, "ключи от гаража") }
        scenario("EXT-RU-27", EXTRACTION, "ru") { say("Мой проект называется FreelanceTM"); active(P.IS_A, "FreelanceTM", Subjects.project("FreelanceTM")) }
        scenario("EXT-RU-28", EXTRACTION, "ru") { say("Я решил переехать в Ашхабад в следующем году"); active(P.DECISION, "переехать") }
        scenario("EXT-RU-29", EXTRACTION, "ru") { say("У меня проблемы с концентрацией"); active(P.STRUGGLES_WITH, "концентрац") }
        scenario("EXT-RU-30", EXTRACTION, "ru") { say("Имя моей мамы — Айна"); active(P.NAME, "Айна", Subjects.person("mother")) }
        scenario("EXT-RU-31", EXTRACTION, "ru") { say("Моего сына зовут Мерген"); active(P.NAME, "Мерген", Subjects.person("son")) }
        scenario("EXT-RU-32", EXTRACTION, "ru") { say("Я по профессии врач"); active(P.WORKS_AS, "врач") }
        scenario("EXT-RU-33", EXTRACTION, "ru") { say("Я студент"); active(P.WORKS_AS, "студент") }
        scenario("EXT-RU-34", EXTRACTION, "ru") { say("Мой любимый фильм — Интерстеллар"); active(P.LIKES, "Интерстеллар") }
        scenario("EXT-RU-35", EXTRACTION, "ru") { say("Я планирую открыть кафе"); active(P.GOAL, "кафе") }
        scenario("EXT-RU-36", EXTRACTION, "ru") { say("По выходным я играю в футбол"); active(P.HABIT, "футбол") }
        scenario("EXT-RU-37", EXTRACTION, "ru") { say("Я плохо сплю"); active(P.STRUGGLES_WITH, "плохо сплю") }
        scenario("EXT-RU-38", EXTRACTION, "ru") { say("В проекте OMNIX мы используем Kotlin"); active(P.USES, "Kotlin", Subjects.project("OMNIX")) }

        // ------------------------------------------------------ RU перефразирования
        scenario("PAR-RU-01", PARAPHRASE, "ru") { say("Мой дом находится в Мары"); active(P.LIVES_IN, "Мары") }
        scenario("PAR-RU-02", PARAPHRASE, "ru") { say("Я проживаю в Ашхабаде"); active(P.LIVES_IN, "Ашхабад") }
        scenario("PAR-RU-03", PARAPHRASE, "ru") { say("Мой город — Дашогуз"); active(P.LIVES_IN, "Дашогуз") }
        scenario("PAR-RU-04", PARAPHRASE, "ru") { say("Обожаю зелёный чай"); active(P.LIKES, "чай") }
        scenario("PAR-RU-05", PARAPHRASE, "ru") { say("Терпеть не могу пробки"); active(P.DISLIKES, "пробки") }
        scenario("PAR-RU-06", PARAPHRASE, "ru") { say("Встаю обычно в 6:30"); active(P.WAKE_TIME, "06:30") }
        scenario("PAR-RU-07", PARAPHRASE, "ru") { say("Мне трудно уснуть по ночам"); active(P.STRUGGLES_WITH, "уснуть") }
        scenario("PAR-RU-08", PARAPHRASE, "ru") { say("Зови меня Ама"); active(P.NAME, "Ама") }
        scenario("PAR-RU-09", PARAPHRASE, "ru") { say("Моё имя Сердар"); active(P.NAME, "Сердар") }
        scenario("PAR-RU-10", PARAPHRASE, "ru") { say("Сейчас я живу в Мары"); active(P.LIVES_IN, "Мары") }
        scenario("PAR-RU-11", PARAPHRASE, "ru") { say("Я переехал в Мары"); active(P.LIVES_IN, "Мары") }
        scenario("PAR-RU-12", PARAPHRASE, "ru") { say("Мне не нравятся шумные места"); active(P.DISLIKES, "шумные места") }
        scenario("PAR-RU-13", PARAPHRASE, "ru") { say("Я предпочитаю работать по утрам"); active(P.LIKES, "работать по утрам") }
        scenario("PAR-RU-14", PARAPHRASE, "ru") { say("Наш стартап называется Zyro"); active(P.IS_A, "Zyro", Subjects.project("Zyro")) }
        scenario("PAR-RU-15", PARAPHRASE, "ru") { say("Я сейчас работаю дизайнером"); active(P.WORKS_AS, "дизайнер") }

        // ---------------------------------------------------------------- TK
        scenario("EXT-TK-01", MULTILINGUAL, "tk") { say("Men Maryda ýaşaýaryn"); active(P.LIVES_IN, "Mary") }
        scenario("EXT-TK-02", MULTILINGUAL, "tk") { say("Meniň adym Aman"); active(P.NAME, "Aman") }
        scenario("EXT-TK-03", MULTILINGUAL, "tk") { say("Aşgabatda ýaşaýaryn"); active(P.LIVES_IN, "Aşgabat") }
        scenario("EXT-TK-04", MULTILINGUAL, "tk") { say("Men programmist bolup işleýärin"); active(P.WORKS_AS, "programmist") }
        scenario("EXT-TK-05", MULTILINGUAL, "tk") { say("Ejemiň ady Aýna"); active(P.NAME, "Aýna", Subjects.person("mother")) }
        scenario("EXT-TK-06", MULTILINGUAL, "tk") { say("Men palow halaýaryn"); active(P.LIKES, "palow") }
        scenario("EXT-TK-07", MULTILINGUAL, "tk") { say("Men kofeni halamok"); active(P.DISLIKES, "kofe") }
        scenario("EXT-TK-08", MULTILINGUAL, "tk") { say("Sagat 7-de turýaryn"); active(P.WAKE_TIME, "07:00") }
        scenario("EXT-TK-09", MULTILINGUAL, "tk") { say("Iňlis dilini öwrenmek isleýärin"); active(P.GOAL, "öwrenmek") }
        scenario("EXT-TK-10", MULTILINGUAL, "tk") { say("Maňa irden turmak kyn"); active(P.STRUGGLES_WITH, "turmak") }
        scenario("EXT-TK-11", MULTILINGUAL, "tk") { say("Meniň taslamam FreelanceTM"); active(P.IS_A, "FreelanceTM", Subjects.project("FreelanceTM")) }
        scenario("EXT-TK-12", MULTILINGUAL, "tk") { say("men maryda yasayaryn"); active(P.LIVES_IN, "Mary") }
        scenario("EXT-TK-13", MULTILINGUAL, "tk") { say("Kakamyň ady Myrat"); active(P.NAME, "Myrat", Subjects.person("father")) }
        scenario("EXT-TK-14", MULTILINGUAL, "tk") { say("Aýalymyň ady Ogulgerek"); active(P.NAME, "Ogulgerek", Subjects.person("wife")) }
        scenario("EXT-TK-15", MULTILINGUAL, "tk") { say("Men Bankda işleýärin"); active(P.WORKS_AT, "Bank") }
        scenario("EXT-TK-16", MULTILINGUAL, "tk") { say("Her gün irden ylgaýaryn"); active(P.HABIT, "ylga") }
        scenario("EXT-TK-17", MULTILINGUAL, "tk") { say("Maksadym öz kompaniýamy açmak"); active(P.GOAL, "kompani") }
        scenario("EXT-TK-18", MULTILINGUAL, "tk") { say("Mende diabet bar"); active(P.HEALTH, "diabet") }
        scenario("EXT-TK-19", MULTILINGUAL, "tk") { say("Öýüm Aşgabatda"); active(P.LIVES_IN, "Aşgabat") }
        scenario("EXT-TK-20", MULTILINGUAL, "tk") { say("Men çaý halaýaryn"); active(P.LIKES, "çaý") }
        scenario("EXT-TK-21", MULTILINGUAL, "tk") { say("Ýatda sakla, meniň adym Serdar"); active(P.NAME, "Serdar") }
        scenario("EXT-TK-22", MULTILINGUAL, "tk") { say("Men Aşgabatdan Mara göçdüm"); active(P.LIVES_IN, "Mary"); past(P.LIVES_IN, "Aşgabat") }
        scenario("EXT-TK-23", MULTILINGUAL, "tk") { say("Oglumyň ady Merdan"); active(P.NAME, "Merdan", Subjects.person("son")) }
        scenario("EXT-TK-24", MULTILINGUAL, "tk") { say("Men mugallym bolup işleýärin"); active(P.WORKS_AS, "mugallym") }
        scenario("EXT-TK-25", MULTILINGUAL, "tk") { say("Men gyzyl çaýy gowy görýärin"); active(P.LIKES, "çaý") }

        // ---------------------------------------------------------------- EN
        scenario("EXT-EN-01", MULTILINGUAL, "en") { say("My name is John"); active(P.NAME, "John") }
        scenario("EXT-EN-02", MULTILINGUAL, "en") { say("I live in Mary"); active(P.LIVES_IN, "Mary") }
        scenario("EXT-EN-03", MULTILINGUAL, "en") { say("My home is in Ashgabat"); active(P.LIVES_IN, "Ashgabat") }
        scenario("EXT-EN-04", MULTILINGUAL, "en") { say("I work as a software engineer"); active(P.WORKS_AS, "software engineer") }
        scenario("EXT-EN-05", MULTILINGUAL, "en") { say("I work at Google"); active(P.WORKS_AT, "Google") }
        scenario("EXT-EN-06", MULTILINGUAL, "en") { say("My wife's name is Sarah"); active(P.NAME, "Sarah", Subjects.person("wife")) }
        scenario("EXT-EN-07", MULTILINGUAL, "en") { say("I love green tea"); active(P.LIKES, "green tea") }
        scenario("EXT-EN-08", MULTILINGUAL, "en") { say("I hate traffic jams"); active(P.DISLIKES, "traffic") }
        scenario("EXT-EN-09", MULTILINGUAL, "en") { say("I usually wake up at 6:30"); active(P.WAKE_TIME, "06:30") }
        scenario("EXT-EN-10", MULTILINGUAL, "en") { say("I go to bed at 11 pm"); active(P.SLEEP_TIME, "23:00") }
        scenario("EXT-EN-11", MULTILINGUAL, "en") { say("It's hard for me to wake up in the morning"); active(P.STRUGGLES_WITH, "wake up") }
        scenario("EXT-EN-12", MULTILINGUAL, "en") { say("Every morning I go running"); active(P.HABIT, "running") }
        scenario("EXT-EN-13", MULTILINGUAL, "en") { say("I want to learn Spanish"); active(P.GOAL, "Spanish") }
        scenario("EXT-EN-14", MULTILINGUAL, "en") { say("My goal is to run a marathon"); active(P.GOAL, "marathon") }
        scenario("EXT-EN-15", MULTILINGUAL, "en") { say("I have a dog named Rex"); active(P.OWNS, "dog") }
        scenario("EXT-EN-16", MULTILINGUAL, "en") { say("My birthday is May 5"); active(P.BIRTHDAY, "may 5") }
        scenario("EXT-EN-17", MULTILINGUAL, "en") { say("I'm from Turkmenabat"); active(P.FROM, "Turkmenabat") }
        scenario("EXT-EN-18", MULTILINGUAL, "en") { say("My project is called FreelanceTM"); active(P.IS_A, "FreelanceTM", Subjects.project("FreelanceTM")) }
        scenario("EXT-EN-19", MULTILINGUAL, "en") { say("Remember that my favorite color is blue"); active(P.LIKES, "blue") }
        scenario("EXT-EN-20", MULTILINGUAL, "en") { say("Call me Aman"); active(P.NAME, "Aman") }
        scenario("EXT-EN-21", MULTILINGUAL, "en") { say("I want to buy a new laptop"); active(P.WANTS, "laptop") }
        scenario("EXT-EN-22", MULTILINGUAL, "en") { say("I'm a teacher"); active(P.WORKS_AS, "teacher") }
        scenario("EXT-EN-23", MULTILINGUAL, "en") { say("I have diabetes"); active(P.HEALTH, "diabetes") }
        scenario("EXT-EN-24", MULTILINGUAL, "en") { say("My name is Aman, I live in Mary and I work as a developer"); active(P.NAME, "Aman"); active(P.LIVES_IN, "Mary"); active(P.WORKS_AS, "developer") }
        scenario("EXT-EN-25", MULTILINGUAL, "en") { say("I really enjoy hiking"); active(P.LIKES, "hiking") }
        scenario("EXT-EN-26", MULTILINGUAL, "en") { say("I struggle with procrastination"); active(P.STRUGGLES_WITH, "procrastination") }
        scenario("EXT-EN-27", MULTILINGUAL, "en") { say("In OMNIX we use Kotlin"); active(P.USES, "Kotlin", Subjects.project("OMNIX")) }

        // ------------------------------------------------------- одно значение, три языка
        scenario("MIX-01", MULTILINGUAL, "mix") { say("Я живу в Мары"); say("I live in Mary"); say("Men Maryda ýaşaýaryn"); count(P.LIVES_IN, 1) }
        scenario("MIX-02", MULTILINGUAL, "mix") { say("Я живу в Ашхабаде"); say("Men Aşgabatda ýaşaýaryn"); count(P.LIVES_IN, 1) }
        scenario("MIX-03", MULTILINGUAL, "mix") { say("Мой дом находится в Мары"); say("My home is in Mary"); count(P.LIVES_IN, 1) }

        // ---------------------------------------------------------- не запоминать
        scenario("NEG-RU-01", NEGATIVE, "ru") { say("Как меня зовут?"); none() }
        scenario("NEG-RU-02", NEGATIVE, "ru") { say("Где я живу"); none() }
        scenario("NEG-RU-03", NEGATIVE, "ru") { say("Включи фонарик"); none() }
        scenario("NEG-RU-04", NEGATIVE, "ru") { say("Какая погода в Мары?"); none() }
        scenario("NEG-RU-05", NEGATIVE, "ru") { say("Если бы я жил в Москве, я бы работал больше"); none(P.LIVES_IN) }
        scenario("NEG-RU-06", NEGATIVE, "ru") { say("Что такое фотосинтез"); none() }
        scenario("NEG-RU-07", NEGATIVE, "ru") { say("Позвони маме"); none() }
        scenario("NEG-RU-08", NEGATIVE, "ru") { say("Я люблю тебя"); none() }
        scenario("NEG-RU-09", NEGATIVE, "ru") { say("Мой брат живёт в Москве"); none(P.LIVES_IN) }
        scenario("NEG-RU-10", NEGATIVE, "ru") { say("Сегодня хорошая погода"); none() }
        scenario("NEG-RU-11", NEGATIVE, "ru") { say("Я купил хлеб"); none() }
        scenario("NEG-RU-12", NEGATIVE, "ru") { say("Сколько будет два плюс два"); none() }
        scenario("NEG-RU-13", NEGATIVE, "ru") { say("Ты помнишь, где я живу?"); none() }
        scenario("NEG-EN-01", NEGATIVE, "en") { say("What is my name?"); none() }
        scenario("NEG-EN-02", NEGATIVE, "en") { say("If I lived in London I would be happy"); none(P.LIVES_IN) }
        scenario("NEG-EN-03", NEGATIVE, "en") { say("Turn on the flashlight"); none() }
        scenario("NEG-EN-04", NEGATIVE, "en") { say("I think so"); none() }
        scenario("NEG-EN-05", NEGATIVE, "en") { say("Where do I live?"); none() }
        scenario("NEG-TK-01", NEGATIVE, "tk") { say("Meniň adym näme?"); none() }
        scenario("NEG-TK-02", NEGATIVE, "tk") { say("Howa nähili?"); none() }
        scenario("NEG-TK-03", NEGATIVE, "tk") { say("Men nirede ýaşaýaryn?"); none() }
    }
}
