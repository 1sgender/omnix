package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.BenchCategory.DELETE
import com.omnix.assistant.agent.memory.v2.BenchCategory.FEEDBACK
import com.omnix.assistant.agent.memory.v2.BenchCategory.OFFLINE
import com.omnix.assistant.agent.memory.v2.BenchCategory.PRIVACY
import com.omnix.assistant.agent.memory.v2.BenchCategory.SEMANTIC
import com.omnix.assistant.agent.memory.v2.Predicates as P

/** Поиск по смыслу, между языками, приватность, удаление, обратная связь, работа без модели и сети. */
object ScenariosRetrieval {

    /** Модель эмбеддингов недоступна (нет файла, нет сети): поиск обязан работать. */
    private val noModel = object : EmbeddingSearch {
        override suspend fun queryVector(text: String): FloatArray? = null
        override suspend fun vectors(ids: Collection<Long>): Map<Long, FloatArray> = emptyMap()
    }

    fun register(b: ScenarioBook) = with(b) {
        // ------------------------------------------------- прямые вопросы о себе
        scenario("RET-RU-01", SEMANTIC, "ru") { say("Меня зовут Аман"); ask("Как меня зовут?", "Аман") }
        scenario("RET-RU-02", SEMANTIC, "ru") { say("Я живу в Мары"); ask("Где я живу?", "Мары") }
        scenario("RET-RU-03", SEMANTIC, "ru") { say("Маму зовут Айна"); ask("Как зовут мою маму?", "Айна") }
        scenario("RET-RU-04", SEMANTIC, "ru") { say("Я работаю программистом"); ask("Кем я работаю?", "программист") }
        scenario("RET-RU-05", SEMANTIC, "ru") { say("Я просыпаюсь в 7"); ask("Во сколько я встаю?", "07:00") }
        scenario("RET-RU-06", SEMANTIC, "ru") { say("Я люблю плов"); say("Я не люблю пробки"); ask("Что я люблю?", "плов") }
        scenario("RET-RU-07", SEMANTIC, "ru") { say("Хочу выучить английский"); ask("Какие у меня цели?", "английский") }
        scenario("RET-RU-08", SEMANTIC, "ru") { say("Мой день рождения 5 мая"); ask("Когда мой день рождения?", "5 мая") }
        scenario("RET-EN-01", SEMANTIC, "en") { say("My name is John"); ask("What's my name?", "John") }
        scenario("RET-EN-02", SEMANTIC, "en") { say("I live in Ashgabat"); ask("Where do I live?", "Ashgabat") }
        scenario("RET-EN-03", SEMANTIC, "en") { say("My wife's name is Sarah"); ask("What is my wife's name?", "Sarah") }
        scenario("RET-EN-04", SEMANTIC, "en") { say("I work as a teacher"); ask("What's my job?", "teacher") }
        scenario("RET-TK-01", SEMANTIC, "tk") { say("Meniň adym Aman"); ask("Meniň adym näme?", "Aman") }
        scenario("RET-TK-02", SEMANTIC, "tk") { say("Men Maryda ýaşaýaryn"); ask("Men nirede ýaşaýaryn?", "Mary") }

        // ---------------------------------------------------------- между языками
        scenario("XL-01", SEMANTIC, "mix") { say("Я живу в Мары"); ask("Where do I live?", "Мары") }
        scenario("XL-02", SEMANTIC, "mix") { say("Я живу в Мары"); ask("Men nirede ýaşaýaryn?", "Мары") }
        scenario("XL-03", SEMANTIC, "mix") { say("Men Maryda ýaşaýaryn"); ask("Где я живу?", "Mary") }
        scenario("XL-04", SEMANTIC, "mix") { say("I love green tea"); ask("Что я люблю?", "green tea") }
        scenario("XL-05", SEMANTIC, "mix") { say("Меня зовут Аман"); ask("What's my name?", "Аман") }
        scenario("XL-06", SEMANTIC, "mix") { say("Meniň adym Aman"); ask("Как меня зовут?", "Aman") }
        scenario("XL-07", SEMANTIC, "mix") { say("Мне тяжело просыпаться утром"); ask("How can I sleep better?", "просыпаться") }
        scenario("XL-08", SEMANTIC, "mix") { say("Men palow halaýaryn"); ask("Что мне приготовить на ужин?", "palow") }
        scenario("XL-09", SEMANTIC, "mix") { say("It's hard for me to wake up in the morning"); ask("Как мне наладить режим сна?", "wake up") }
        scenario("XL-10", SEMANTIC, "mix") { say("Ejemiň ady Aýna"); ask("Как зовут мою маму?", "Aýna") }
        scenario("XL-11", SEMANTIC, "mix") { say("My mother's name is Aina"); ask("Как зовут мою маму?", "Aina") }
        scenario("XL-12", SEMANTIC, "mix") { say("Я работаю программистом"); ask("What's my job?", "программист") }

        // ---------------------------------------------------- смысл без общих слов
        scenario("SEM-RU-01", SEMANTIC, "ru") { say("Мне тяжело просыпаться утром"); say("Привет", daysLater = 7); ask("Как мне наладить режим сна?", "просыпаться") }
        scenario("SEM-RU-02", SEMANTIC, "ru") { say("Я люблю плов"); ask("Что мне приготовить на ужин?", "плов") }
        scenario("SEM-RU-03", SEMANTIC, "ru") { say("Хочу выучить английский"); ask("Посоветуй мне, как учиться эффективнее", "английский") }
        scenario("SEM-RU-04", SEMANTIC, "ru") { say("У меня есть собака Рекс"); ask("Куда мне сходить погулять с питомцем?", "собака") }
        scenario("SEM-RU-05", SEMANTIC, "ru") { say("Я работаю программистом"); ask("Как мне развиваться в карьере?", "программист") }
        scenario("SEM-RU-06", SEMANTIC, "ru") { say("Каждое утро я бегаю в парке"); ask("Какой спорт мне подходит?", "бегаю") }
        scenario("SEM-EN-01", SEMANTIC, "en") { say("It's hard for me to wake up in the morning"); ask("How can I fix my sleep schedule?", "wake up") }
        scenario("SEM-EN-02", SEMANTIC, "en") { say("I love green tea"); ask("What should I drink in the morning?", "green tea") }
        scenario("SEM-EN-03", SEMANTIC, "en") { say("I want to learn Spanish"); ask("How do I study more effectively?", "Spanish") }
        scenario("SEM-TK-01", SEMANTIC, "tk") { say("Maňa irden turmak kyn"); ask("Meniň ukymy nädip düzetsem bolar?", "turmak") }
        scenario("SEM-TK-02", SEMANTIC, "tk") { say("Men palow halaýaryn"); ask("Men agşamlyk näme iýsem bolar?", "palow") }

        // ----------------------------------------------- не тянуть личное в общее
        scenario("RN-RU-01", SEMANTIC, "ru") { say("Меня зовут Аман"); askNot("Что такое фотосинтез?") }
        scenario("RN-RU-02", SEMANTIC, "ru") { say("Я живу в Мары"); askNot("Сколько будет 2+2?") }
        scenario("RN-RU-03", SEMANTIC, "ru") { say("У меня диабет"); askNot("Расскажи анекдот") }
        scenario("RN-RU-04", SEMANTIC, "ru") { say("Я люблю плов"); askNot("Какая столица Франции?") }
        scenario("RN-EN-01", SEMANTIC, "en") { say("My name is John"); askNot("What is the capital of France?") }
        scenario("RN-EN-02", SEMANTIC, "en") { say("I have diabetes"); askNot("Tell me a joke") }
        scenario("RN-TK-01", SEMANTIC, "tk") { say("Meniň adym Aman"); askNot("Türkmenistanyň paýtagty haýsy?") }
        scenario("RN-RU-05", SEMANTIC, "ru") {
            say("Я люблю плов"); say("Я работаю программистом"); say("Мой день рождения 5 мая")
            askNot("Где я живу?", "плов")
        }

        // ---------------------------------------------------------- приватность
        scenario("PRV-RU-01", PRIVACY, "ru") { say("У меня диабет"); privateOnPhone("Что мне можно съесть на ужин?", "диабет") }
        scenario("PRV-RU-02", PRIVACY, "ru") { remember("Пароль от wifi qwerty123"); privateOnPhone("Какой у меня пароль от wifi?", "qwerty123") }
        scenario("PRV-RU-03", PRIVACY, "ru") { say("Я живу в Мары"); cloudHas("Где я живу?", "Мары") }
        scenario("PRV-RU-04", PRIVACY, "ru") {
            preferences = MemoryPreferences(cloudPersonal = false)
            say("Я живу в Мары"); privateOnPhone("Где я живу?", "Мары")
        }
        scenario("PRV-RU-05", PRIVACY, "ru") {
            preferences = MemoryPreferences(enabled = false)
            say("Меня зовут Аман"); none()
            custom(CheckKind.PRIVACY, "выключенная память ничего не вспоминает") { run -> run.memory.contexts("Как меня зовут?").facts.isEmpty() }
        }
        scenario("PRV-RU-06", PRIVACY, "ru") { remember("Номер карты 4276 1234 5678 9012"); privateOnPhone("Какой у меня номер карты?", "4276") }
        scenario("PRV-RU-07", PRIVACY, "ru") { say("У меня кредит в банке на машину"); custom(CheckKind.PRIVACY, "долги не уходят в облако") { run ->
            run.memory.store.find(null, null, MemoryStore.ALL_STATUSES).all { it.sensitivity != Sensitivity.PUBLIC }
        } }
        scenario("PRV-EN-01", PRIVACY, "en") { say("I have asthma"); privateOnPhone("What sport is good for me?", "asthma") }
        scenario("PRV-EN-02", PRIVACY, "en") { remember("my passport number is AB1234567"); privateOnPhone("What is my passport number?", "AB1234567") }
        scenario("PRV-TK-01", PRIVACY, "tk") { say("Mende diabet bar"); privateOnPhone("Men näme iýsem bolar?", "diabet") }
        scenario("PRV-RU-08", PRIVACY, "ru") {
            say("У меня диабет"); say("Я живу в Мары")
            custom(CheckKind.PRIVACY, "здоровье не в облаке и в обзоре памяти") { run ->
                !Scenario.folded(run.memory.contexts("Что ты обо мне знаешь?").cloud).contains("диабет")
            }
        }

        // -------------------------------------------------------------- удаление
        // Удаляет только рука на экране; «забудь …» ничего не стирает (владелец, 23.12).
        scenario("DEL-RU-01", DELETE, "ru") { say("Хочу купить BMW"); deleteByHand("BMW"); deleted("BMW") }
        scenario("DEL-RU-02", DELETE, "ru") { say("Меня зовут Аман"); say("Я живу в Мары"); say("Забудь всё"); kept("Аман"); kept("Мары") }
        scenario("DEL-RU-03", DELETE, "ru") { say("Я люблю плов"); say("Забудь, что я люблю плов"); kept("плов") }
        scenario("DEL-RU-04", DELETE, "ru") {
            say("Меня зовут Аман"); say("Забудь это")
            custom(CheckKind.DELETE, "«забудь это» ничего не стирает и не сохраняет") { run -> run.memory.store.count(MemoryStore.ALL_STATUSES) == 1 }
        }
        scenario("DEL-RU-05", DELETE, "ru") { say("Я живу в Мары"); say("Забудь, где я живу"); kept("Мары") }
        scenario("DEL-RU-06", DELETE, "ru") {
            say("Я переехал из Ашхабада в Мары"); deleteByHand("Мары")
            deleted("Мары")
        }
        scenario("DEL-RU-07", DELETE, "ru") {
            say("Я люблю плов"); say("Я люблю чай"); deleteByHand("плов")
            deleted("плов"); active(P.LIKES, "чай", kind = CheckKind.DELETE)
        }
        scenario("DEL-EN-01", DELETE, "en") { say("My name is John"); say("Forget my name"); kept("John") }
        scenario("DEL-EN-02", DELETE, "en") { say("I want to buy a Tesla"); say("Delete Tesla from your memory"); kept("Tesla") }
        scenario("DEL-TK-01", DELETE, "tk") { say("Meniň adym Aman"); say("Ýatdan çykar, meniň adym"); kept("Aman") }
        scenario("DEL-RU-08", DELETE, "ru") {
            say("Мой проект называется FreelanceTM"); say("В FreelanceTM мы используем TON")
            deleteByHand("TON"); deleted("TON")
        }

        // ------------------------------------------------------- обратная связь
        scenario("FB-RU-01", FEEDBACK, "ru") {
            say("Я не люблю ранние подъёмы"); say("Я же говорил, что не люблю ранние подъёмы", daysLater = 5)
            custom(CheckKind.FEEDBACK, "подтверждено и усилено") { run ->
                run.memory.store.find(null, P.DISLIKES, MemoryStore.CURRENT).any { it.confidence >= 0.9f && it.importance > 0.7f }
            }
        }
        scenario("FB-RU-02", FEEDBACK, "ru") {
            say("Я же говорил тебе, что не люблю такие планы")
            active(P.DISLIKES, "план", kind = CheckKind.FEEDBACK)
            custom(CheckKind.FEEDBACK, "без подтверждения — ниже уверенность") { run ->
                run.memory.store.find(null, P.DISLIKES, MemoryStore.CURRENT).all { it.confidence < 0.9f }
            }
        }
        scenario("FB-RU-03", FEEDBACK, "ru") {
            say("Больше не предлагай мне планы с подъёмом в 5 утра")
            active(P.INSTRUCTION, "подъем", kind = CheckKind.FEEDBACK)
            ask("Составь мне план на завтра", "подъем")
        }
        scenario("FB-RU-04", FEEDBACK, "ru") { say("Мне не понравился этот план с ранним подъёмом"); count(P.DISLIKES, 0) }
        scenario("FB-RU-05", FEEDBACK, "ru") {
            say("Мне не понравился этот план с ранним подъёмом"); say("Опять плохой план с ранним подъёмом", daysLater = 3)
            active(P.DISLIKES, "подъем", kind = CheckKind.FEEDBACK)
            relation(RelationType.CREATED_FROM, "подъем", "подъем")
        }
        scenario("FB-RU-06", FEEDBACK, "ru") { say("Сегодня мне не понравился этот план"); count(P.DISLIKES, 0); count(P.FEEDBACK, 0, MemoryStore.ALL_STATUSES) }
        scenario("FB-RU-07", FEEDBACK, "ru") {
            say("Мне не понравился этот план с ранним подъёмом"); say("Мне не понравился рецепт с грибами", daysLater = 2)
            count(P.DISLIKES, 0)
        }
        scenario("FB-RU-08", FEEDBACK, "ru") {
            say("Я люблю ранние подъёмы"); say("Больше не предлагай мне ранние подъёмы", daysLater = 4)
            active(P.INSTRUCTION, "подъем", kind = CheckKind.FEEDBACK)
            ask("Составь мне план на утро", "не предлагай")
        }
        scenario("FB-EN-01", FEEDBACK, "en") { say("I told you I don't like early meetings"); active(P.DISLIKES, "early meetings", kind = CheckKind.FEEDBACK) }
        scenario("FB-EN-02", FEEDBACK, "en") { say("Don't suggest me coffee anymore"); active(P.INSTRUCTION, "coffee", kind = CheckKind.FEEDBACK) }
        scenario("FB-EN-03", FEEDBACK, "en") {
            say("I don't like spicy food"); say("I already told you I don't like spicy food", daysLater = 3)
            custom(CheckKind.FEEDBACK, "verified from memory") { run ->
                run.memory.store.find(null, P.DISLIKES, MemoryStore.CURRENT).any { it.confidence >= 0.9f }
            }
        }
        scenario("FB-TK-01", FEEDBACK, "tk") { say("Men saňa aýtdym, ir turmagy halamok"); active(P.DISLIKES, "turmag", kind = CheckKind.FEEDBACK) }
        scenario("FB-RU-09", FEEDBACK, "ru") {
            say("Я не люблю шумные места", daysLater = 0); say("Привет", daysLater = 1)
            say("Я же говорил, что не люблю шумные места", daysLater = 1)
            custom(CheckKind.FEEDBACK, "найдено в прошлых репликах") { run ->
                run.memory.store.find(null, P.DISLIKES, MemoryStore.CURRENT).any { it.confidence >= 0.9f }
            }
        }

        // ------------------------------------------------- без модели и без сети
        scenario("OFF-RU-01", OFFLINE, "ru") { embeddings = noModel; say("Я живу в Мары"); ask("Где я живу?", "Мары") }
        scenario("OFF-RU-02", OFFLINE, "ru") { embeddings = noModel; say("Мне тяжело просыпаться утром"); ask("Как мне наладить режим сна?", "просыпаться") }
        scenario("OFF-EN-01", OFFLINE, "en") { embeddings = noModel; say("I live in Mary"); say("I moved to Ashgabat", daysLater = 10); askTop("Where do I live now?", "Ashgabat") }
        scenario("OFF-TK-01", OFFLINE, "tk") { embeddings = noModel; say("Men Maryda ýaşaýaryn"); ask("Men nirede ýaşaýaryn?", "Mary") }
        scenario("OFF-MIX-01", OFFLINE, "mix") { embeddings = noModel; say("Я люблю плов"); ask("What do I like?", "плов") }
    }
}
