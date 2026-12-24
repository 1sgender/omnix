package com.omnix.assistant.agent.fast

/**
 * «Включи фонарик и поставь громкость на 0» — две команды в одной фразе. Раньше выполнялась первая,
 * а вторая молча пропадала (аудит 24.12).
 *
 * Делим только там, где слева законченная команда телефону, а справа снова начинается команда:
 * «напомни купить хлеб и молоко» и «открой телеграм и напиши маме» остаются целыми.
 */
internal object CompoundCommand {

    private const val E = "(?!\\p{L})"

    private val JOINT = Regex(
        "\\s*,\\s*(?:(?:а|и|потом|затем|and|then)\\s+)*|" +
            "\\s+(?:(?:а|и|and)\\s+)?(?:и|потом|затем|and|then|we|hem|ve|va|және)\\s+",
        RegexOption.IGNORE_CASE
    )

    /** Команды без свободного текста: их конец виден сразу. */
    private val COMPLETE_TOOLS = setOf(
        "device.flashlight", "device.volume", "device.brightness", "device.dnd", "device.wifi",
        "device.bluetooth", "media.control", "system.battery", "system.time"
    )

    /** С этих слов начинается следующая команда или вопрос. */
    private val NEXT = Regex(
        "^(?:открой|запусти|включи|выключи|поставь|сделай|убавь|прибавь|увеличь|уменьши|останови|заведи|" +
            "позвони|набери|напиши|отправь|ответь|напомни|разбуди|запомни|запиши|создай|добавь|" +
            "найди|скажи|расскажи|прочитай|переведи|покажи|проверь|посчитай|" +
            "open|turn|set|call|send|text|remind|tell|play|stop|find|read|translate|show|wake)$E",
        RegexOption.IGNORE_CASE
    )

    /**
     * Части фразы по порядку; одна часть — фраза не составная.
     * @param toolOf какой командой телефона правила считают фразу; null — не командой.
     */
    fun split(text: String, toolOf: (String) -> String?): List<String> {
        for (joint in JOINT.findAll(text)) {
            val head = text.substring(0, joint.range.first).trim()
            val tail = text.substring(joint.range.last + 1).trim()
            if (head.isEmpty() || tail.isEmpty()) continue
            if (toolOf(head) in COMPLETE_TOOLS && (NEXT.containsMatchIn(tail) || toolOf(tail) in COMPLETE_TOOLS)) {
                return listOf(head) + split(tail, toolOf)
            }
        }
        return listOf(text)
    }
}
