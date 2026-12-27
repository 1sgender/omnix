package com.omnix.server.cost

import com.omnix.server.api.AiExecutionRequest
import com.omnix.server.api.ApiRequestSource

/**
 * Сложный ли вопрос: простые отвечает дешёвая модель, сложные — сильная.
 *
 * Решают слова самого вопроса, без модели: проверка бесплатная и не задерживает ответ. Длинная
 * переписка вопрос сложным не делает, иначе в любом долгом разговоре даже «спасибо» шло бы в дорогую
 * модель. Ошибка не страшна: простая модель тоже ответит, а человек может выбрать сильную сам.
 */
object QuestionDifficulty {

    fun isHard(request: AiExecutionRequest): Boolean {
        val enough = when (request.source) {
            ApiRequestSource.CHAT -> CHAT_POINTS
            // Голосом ждать дольше заметно, а длинный ответ на слух не нужен: порог выше.
            ApiRequestSource.VOICE -> VOICE_POINTS
            ApiRequestSource.TRANSLATE, ApiRequestSource.COMMAND, ApiRequestSource.MEMORY -> return false
        }
        val fileChars = request.attachments.sumOf { it.text.length } + request.documents.sumOf { it.fallbackText.length }
        return points(request.text, fileChars) >= enough
    }

    internal fun points(text: String, fileChars: Int = 0): Int {
        val tasks = TASK.findAll(text).map { it.value.lowercase() }.distinct().count()
        var points = when (tasks) {
            0 -> 0
            1 -> 2
            else -> 3
        }
        if (FORMULA.containsMatchIn(text)) points += 2
        if (DEPTH.containsMatchIn(text)) points += 1
        points += when {
            text.length >= LONG_CHARS -> 2
            text.length >= MEDIUM_CHARS -> 1
            else -> 0
        }
        if (text.count { it == '?' } >= MANY_QUESTIONS) points += 1
        if (fileChars >= FILE_CHARS) points += 1
        return points
    }

    private const val CHAT_POINTS = 2
    private const val VOICE_POINTS = 3
    private const val MEDIUM_CHARS = 300
    private const val LONG_CHARS = 1_000
    private const val MANY_QUESTIONS = 3
    private const val FILE_CHARS = 3_000

    /** Слово начинается и кончается здесь: «реши», но не «порешили». */
    private const val START = "(?<!\\p{L})"
    private const val END = "(?!\\p{L})"

    private fun words(vararg stems: String) = Regex("$START(?:${stems.joinToString("|")})", RegexOption.IGNORE_CASE)

    /**
     * Просьбы, где нужно думать: решить, доказать, сравнить, написать большой текст или код. Слова,
     * которые часто звучат в простых вопросах («анализ крови», «вероятность дождя», «мой договор»),
     * считаются только вместе с просьбой.
     */
    private val TASK = words(
        // русский
        "реши(?:те|ть)?$END", "докаж", "доказа", "сравни(?:те|ть)?$END", "сравнени", "проанализ", "рассчита", "обоснуй",
        "(?:сделай|проведи)\\p{L}* (?:\\p{L}+ )?анализ", "уравнен", "интеграл", "производн", "теорем", "алгоритм", "оптимизир",
        "сочинени", "эссе$END", "реферат", "курсов(?:ая|ую)$END", "бизнес-?план", "стратеги", "плюсы и минусы",
        "(?:состав|разработа|распиш|напиш)\\p{L}* (?:\\p{L}+ )?(?:план|договор|код|программ|скрипт|функци)",
        "найди\\p{L}* ошибк",
        // английский
        "solve", "prove$END", "compare", "analy[sz]e", "calculate", "equation", "integral", "derivative", "theorem",
        "algorithm", "optimi[sz]e", "essay", "strategy", "business plan", "pros and cons", "debug",
        "(?:write|draft) (?:\\p{L}+ )?(?:code|program|script|function|contract|plan)$END",
        // туркменский
        "çöz", "deňeşdir", "seljer", "hasapla", "subut et", "deňleme", "düzme ýaz", "algoritm", "artykmaçlyk",
        "(?:kod|programma|şertnama) (?:ýaz|düz)", "meýilnama düz",
        // турецкий
        "karşılaştır", "analiz et", "hesapla(?!r)", "kanıtla", "denklem", "kompozisyon", "strateji", "iş planı",
        "(?:kod|program|sözleşme) (?:yaz|hazırla)", "artıları",
        // узбекский
        "yechib ber", "yeching", "solishtir", "tahlil qil", "hisobla", "isbotla", "tenglama", "insho$END",
        "biznes.?reja", "(?:kod|dastur|shartnoma|reja) (?:yoz|tuz)",
        // казахский
        "шешіп бер", "есепті шеш", "салыстыр", "талда(?:п бер|ңыз)?$END", "есепте(?:п|ңіз)?$END", "дәлелде", "теңдеу",
        "(?:код|бағдарлама|келісімшарт|жоспар) (?:жаз|құр)"
    )

    /** Просят разобрать глубоко. */
    private val DEPTH = words(
        "подробн", "пошагов", "по шагам", "почему$END", "in detail", "step.by.step", "why$END",
        "jikme-jik", "ädimme-ädim", "näme üçin", "ayrıntılı", "adım adım", "neden$END",
        "batafsil", "bosqichma-bosqich", "nega$END", "толығырақ", "егжей-тегжейлі", "қадамдап", "неге$END"
    )

    /** Уравнение или кусок программы прямо в вопросе. Метры в квадрате («50 м²») — не уравнение. */
    private val FORMULA = Regex(
        "(?i:$START[a-ln-zа-лн-я]\\s*[\\^²³]|\\d\\s*[xyzabnху]\\s*[+\\-=]\\s*[\\dxyzabnху(])|[√∫∑]|" +
            "[{}]\\s*(?:\\n|$)|;\\s*\\n|\\b(?:def|fun|function) \\w+\\(|\\bclass [A-Z]\\w*\\s*[({:]|\\bSELECT .+ FROM "
    )
}
