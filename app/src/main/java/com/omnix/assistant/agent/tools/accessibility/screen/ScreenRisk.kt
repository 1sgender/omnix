package com.omnix.assistant.agent.tools.accessibility.screen

/**
 * Что нельзя нажимать без согласия человека: отправку, удаление, деньги, согласия и доступы.
 *
 * Проверяется дважды. До начала — по шагам: такие кнопки названы прямо, и OMNIX спрашивает «да/нет».
 * На экране — по настоящей надписи найденной кнопки: если за безобидным «ОК» оказалось «Удалить»,
 * исполнитель останавливается.
 */
object ScreenRisk {

    /** Шаги, перед которыми нужно спросить. */
    fun riskySteps(steps: List<ScreenStep>): List<ScreenStep> {
        var searching = false
        return steps.filter { step ->
            when (step) {
                is ScreenStep.Tap -> {
                    searching = step.labels.any(::isSearch)
                    step.labels.any(::isRisky)
                }
                is ScreenStep.Type -> {
                    if (step.into.isNotEmpty()) searching = step.into.any(::isSearch)
                    false
                }
                // Ввод в строке поиска — это поиск, в чате — отправка.
                ScreenStep.Submit -> !searching
                else -> false
            }
        }
    }

    /** Надпись на кнопке означает действие, которое не вернуть. Текст длиннее [maxWords] слов — не кнопка. */
    fun isRisky(label: String, maxWords: Int = BUTTON_WORDS): Boolean {
        val words = words(label)
        if (words.isEmpty() || words.size > maxWords) return false
        return words.any { word -> word in WORDS || word !in PLACES && STEMS.any(word::startsWith) } ||
            PHRASES.any { it in words.joinToString(" ") }
    }

    /** «Удалить чат безвозвратно?» над кнопкой «ОК». */
    fun isRiskyQuestion(text: String): Boolean = isRisky(text, QUESTION_WORDS)

    /** Одна и та же надпись, с точностью до регистра и знаков. */
    fun same(a: String, b: String): Boolean = words(a) == words(b)

    /** «ОК», «Да», «Продолжить»: смысл зависит от вопроса на экране. */
    fun isAgreement(label: String): Boolean = words(label).joinToString(" ") in AGREEMENTS

    fun isSearch(label: String): Boolean = words(label).any { word -> SEARCH.any(word::startsWith) }

    internal fun words(text: String): List<String> =
        text.lowercase().replace('ё', 'е').split(SPLIT).filter { it.isNotEmpty() }

    private val SPLIT = Regex("[^\\p{L}\\p{N}ʻ'’]+")

    /** «Купить за 99 ₽ в месяц» — ещё кнопка. */
    internal const val BUTTON_WORDS = 6

    /** Пункт списка с длинным текстом — видео или новость «Как удалить вирус», а не действие. */
    internal const val ITEM_WORDS = 3
    private const val QUESTION_WORDS = 30

    private val STEMS = listOf(
        // русский
        "отправ", "удал", "стере", "стира", "очист", "оплат", "заплат", "плат", "купи", "покуп", "заказ", "оформ",
        "перевест", "перевод", "подтверд", "соглас", "принима", "опублик", "размест", "позвон", "отпис", "подпис",
        "заблокир", "сброс", "разреш", "установ", "выйти", "выход", "пожертв", "снять", "вывест", "отключ", "деактив",
        // английский
        "delet", "remov", "eras", "purchas", "checkout", "transfer", "confirm", "accept", "agree", "publish",
        "unsubscrib", "subscrib", "donat", "withdraw", "uninstall", "install", "disabl", "deactiv",
        // турецкий
        "gönder", "satın", "sipariş", "onayla", "kabul", "yayınla", "engelle", "sıfırla", "ödeme",
        // туркменский
        "ugrat", "iber", "satyn", "tassykla", "töle", "bozmak", "sargyt",
        // узбекский
        "yubor", "oʻchir", "o'chir", "sotib", "buyurtma", "tasdiqla", "toʻla", "to'la",
        // казахский
        "жібер", "жою", "сатып", "тапсырыс", "растау", "төлеу", "өшіру"
    )

    private val WORDS = setOf(
        "send", "pay", "buy", "order", "post", "call", "block", "reset", "allow", "clear", "tip",
        "принять", "вызов", "звонок", "вызвать", "sil", "öde", "poz", "jaň", "жой", "төле", "раста"
    )

    /** Разделы приложений: слово похоже на действие, но это место, куда заходят посмотреть. */
    private val PLACES = setOf(
        "подписки", "подписчики", "заказы", "покупки", "переводчик", "установленные",
        "subscribers", "installed", "siparişler", "buyurtmalar", "sargytlar"
    )

    private val PHRASES = listOf("log out", "sign out", "izin ver", "rugsat ber", "ruxsat ber", "рұқсат бер")

    private val AGREEMENTS = setOf(
        "ok", "ок", "okay", "окей", "да", "yes", "продолжить", "continue", "готово", "done", "далее", "next",
        "evet", "tamam", "devam", "hawa", "bolýar", "dowam et", "ha", "davom etish", "иә", "жалғастыру"
    )

    private val SEARCH = listOf("поиск", "найти", "найд", "искать", "search", "find", "gözle", "ara", "qidir", "іздеу", "лупа")
}
