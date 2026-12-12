package com.omnix.assistant.agent.messages

/**
 * Реплика после «Мама в Telegram: «Ты где?». Ответить?»:
 *  - «да», «ответь» → спросить текст;
 *  - «нет», «потом» → не отвечать;
 *  - другая команда («позвони маме») → диалог забыт, команда выполняется;
 *  - всё остальное («скоро буду») — сам текст ответа (перед отправкой — подтверждение).
 */
object MessengerReplyDialog {

    enum class Kind { AGREE, CANCEL, OTHER_COMMAND, TEXT }

    private val AGREE = setOf(
        "да", "ага", "давай", "ответь", "ответить", "конечно", "хочу",
        "yes", "yeah", "sure", "reply", "hawa", "howa", "bolýar", "boljak", "jogap ber", "evet", "ha", "иә"
    )
    private val CANCEL = setOf(
        "нет", "не надо", "не нужно", "не отвечай", "потом", "позже", "не сейчас", "отмена", "стоп", "забудь",
        "no", "nope", "later", "not now", "cancel", "stop", "ýok", "yok", "soňra", "gerek däl", "hayır", "жоқ"
    )

    fun classify(text: String, isOtherCommand: Boolean): Kind {
        val q = text.lowercase().trim().trimEnd('.', '!', '?', ',').trim()
        if (q in CANCEL) return Kind.CANCEL
        if (q in AGREE) return Kind.AGREE
        if (isOtherCommand) return Kind.OTHER_COMMAND
        return Kind.TEXT
    }
}
