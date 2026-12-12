package com.omnix.assistant.agent.messages

/**
 * Кому и что ответить по фразе после «ответь»:
 *  - «маме скоро буду» → чат, где писала мама, текст «Скоро буду»;
 *  - «ей что опоздаю» / «ок» → последний озвученный чат;
 *  - «маме» без текста → спросить, что ответить.
 *
 * Имя считается именем, только если такой отправитель или группа есть среди чатов,
 * на которые можно ответить: иначе «ответь скоро буду» потеряло бы слово «скоро».
 */
class MessengerReplyPlanner(private val store: IncomingMessageStore) {

    sealed interface Plan {
        data class Send(val target: ReplyTarget, val message: String) : Plan
        data class AskText(val target: ReplyTarget) : Plan
        data object NoTarget : Plan
    }

    fun plan(phrase: String, app: MessengerApp?, explicitRecipient: String? = null): Plan {
        val words = phrase.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        var target: ReplyTarget? = null
        var rest = words

        if (!explicitRecipient.isNullOrBlank()) {
            target = store.findTarget(explicitRecipient, app)
        } else if (words.isNotEmpty() && words.first().lowercase().trim(',', ':') in PRONOUNS) {
            rest = words.drop(1)
        } else {
            for (n in minOf(MAX_NAME_WORDS, words.size) downTo 1) {
                val candidate = words.take(n).joinToString(" ").trim(',', ':', ' ')
                if (candidate.length < MIN_NAME_CHARS || !store.knowsName(candidate)) continue
                val found = store.findTarget(candidate, app) ?: continue
                target = found
                rest = words.drop(n)
                break
            }
        }
        if (target == null) target = if (explicitRecipient.isNullOrBlank()) store.findTarget(null, app) else null
        target ?: return Plan.NoTarget

        val message = cleanMessage(rest.joinToString(" "))
        return if (message.isEmpty()) Plan.AskText(target) else Plan.Send(target, message)
    }

    companion object {
        private const val MAX_NAME_WORDS = 3
        private const val MIN_NAME_CHARS = 3

        private val PRONOUNS = setOf("ему", "ей", "им", "him", "her", "them", "oňa", "ona", "olara")
        private val LEADING = Regex("^(что|чтобы|мол|типа|that|say|diýip|diyip)(?![\\p{L}\\p{N}])[\\s,:—-]*", RegexOption.IGNORE_CASE)
        private val PUNCT = Regex("^[\\s,:;—-]+")

        /** «что скоро буду» → «Скоро буду». */
        fun cleanMessage(raw: String): String {
            var text = raw.trim().replace(PUNCT, "")
            text = text.replace(LEADING, "").replace(PUNCT, "").trim()
            if (text.isEmpty()) return ""
            return text.replaceFirstChar { it.uppercaseChar() }
        }
    }
}
