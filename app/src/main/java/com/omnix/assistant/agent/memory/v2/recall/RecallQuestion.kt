package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.MemoryText
import com.omnix.assistant.domain.chat.SmallTalk

/** Что за ответ ждёт вопрос: «сколько» и «когда» почти всегда отвечаются строкой с числом. */
enum class AnswerShape { NUMBER, ANY }

/**
 * Вопрос к памяти разговоров.
 *
 * @param topic о чём спросили, без слов самого вопроса: «напомни, что я говорил про отпуск» → «отпуск».
 * @param asksToRecall человек прямо просит вспомнить сказанное, а не просто что-то спрашивает.
 */
data class RecallQuestion(val topic: String, val asksToRecall: Boolean, val shape: AnswerShape) {

    companion object {
        private const val B = "(?<![\\p{L}\\p{N}])"
        private const val E = "(?![\\p{L}\\p{N}])"

        /** Слова о самом разговоре. В поиске они только мешают: «сказал» есть в любой реплике. */
        private val TALK = Regex(
            B + "(?:напомни\\p{L}*|помни(?:шь|те|л|ла)|вспомни\\p{L}*|говорил[аи]?|сказал[аи]?|рассказывал[аи]?|рассказал[аи]?|" +
                "упоминал[аи]?|упомянул[аи]?|называл[аи]?|назвал[аи]?|писал[аи]?|написал[аи]?|обсуждали|обсудили|" +
                "say|said|tell|told|mention(?:ed)?|remind|remember|recall|describe[ds]?|discuss(?:ed)?|report(?:ed)?|specif(?:y|ied)|" +
                "g[ai]ve|provide[ds]?|stated?|identif(?:y|ied)|noted?|could|can|would|need|want|please|" +
                "a[ýy]tdym|a[ýy]dypdym|di[ýy]dim|[ýy]ady[ňn]da\\p{L}*|[ýy]atlat\\p{L}*)" + E,
            RegexOption.IGNORE_CASE
        )

        /** «Напомни мне завтра купить хлеб» — будильник, а не вопрос к памяти: после «напомни» нужен вопрос. */
        private const val REMIND = "напомни(?:те)?(?: мне)?(?: пожалуйста)?,? (?:что (?:я|мы|у меня)|где|когда|как|какой|какая|какое|какие|каков\\p{L}*|" +
            "кто|кого|кому|сколько|куда|откуда|почему|зачем|о ч[её]м|чей|чья|чь[её]|чьи|ч[её]м)"

        /** Слова вопроса: в ответе их нет, и без этого «какая у меня зарплата» казалась бы наполовину чужой темой. */
        private val QUESTION = Regex(
            "$B(?:где|когда|кто|кого|кому|сколько|куда|откуда|почему|зачем|как(?:ой|ая|ое|ие|ого|их|ую|им|ом)?|чей|чья|чьи|" +
                "мо(?:ю|его|ей|их|им|ему|ём|ем|ими)|наш\\p{L}*|тебе|" +
                "where|when|who|whose|what|which|how|why|did|does|do|was|were|is|are|my|our|your|" +
                "nire(?:de|den|ä)|ha[çc]an|kim|n[äa]me|n[äa][çc]e|haýsy|meni[ňn]|bizi[ňn])$E",
            RegexOption.IGNORE_CASE
        )

        private val ASKS = Regex(
            "(?:$B$REMIND$E|${B}(?:ты )?помнишь|${B}вспомни|${B}(?:я|мы)(?: \\p{L}+){0,3} (?:говорил|сказал|рассказывал|рассказал|упоминал|упомянул|" +
                "называл|назвал|писал|написал|обсуждали|обсудили)|${B}(?:говорил|сказал|рассказывал|упоминал|писал)[аи]? (?:я|тебе)|" +
                "${B}did (?:i|we)$E|$B(?:i|we)(?:'ve| have)? (?:\\p{L}+ )?(?:said|told|mentioned|gave|described|discussed|asked|reported)|${B}remind me$E|" +
                "${B}do you (?:still )?(?:remember|recall|know)$E|${B}what (?:is|was|are|were) my$E|" +
                "$B(?:a[ýy]tdym|a[ýy]dypdym|di[ýy]dim)|${B}[ýy]ady[ňn]da|${B}[ýy]atlat)",
            RegexOption.IGNORE_CASE
        )

        private val NUMBER = Regex(
            "$B(?:сколько|когда|во сколько|какого числа|как долго|какая (?:сумма|цена|дата)|какой (?:номер|бюджет|срок|вес|рост)|" +
                "how (?:much|many|long|often|old|far)|when|what (?:time|date|day|amount|price|figure|year)|which (?:date|day|year)|" +
                "n[äa][çc]e|ha[çc]an|haýsy (?:gün|sagat))$E",
            RegexOption.IGNORE_CASE
        )

        /** Вопросительное слово: без него фраза — рассказ или просьба, а не вопрос. */
        private val ASKING = Regex(
            "$B(?:где|когда|кто|кого|кому|кем|что|чем|сколько|куда|откуда|почему|зачем|как|как(?:ой|ая|ое|ие|ого|их|ую|им|ом)|чей|чья|чь[её]|чьи|" +
                "помнишь|знаешь|where|when|who|whose|what|which|how|do you (?:know|remember)|" +
                "nire(?:de|den|ä)|ha[çc]an|kim\\p{L}*|n[äa]me|n[äa][çc]e|haýsy|nerede|ne zaman|qayerda|qachon|nima|қайда|қашан|кім\\p{L}*|қандай)$E",
            RegexOption.IGNORE_CASE
        )

        private val ASKED_FIRST = Regex(
            "^\\s*(?:(?:а|и|ну|так|слушай|скажи|напомни|and|so)[,\\s]+)?(?:(?:у|в|во|на|о|об|с|со|до|из|от|по|за|к|для)\\s+)?" + ASKING.pattern,
            RegexOption.IGNORE_CASE
        )

        fun isQuestion(text: String): Boolean = text.trimEnd().endsWith("?") || ASKING.containsMatchIn(text)

        /** Реплика сама — вопрос («где живёт мой брат»), а не рассказ, в котором есть «что» или «где». */
        fun startsAsQuestion(text: String): Boolean = text.trimEnd().endsWith("?") || ASKED_FIRST.containsMatchIn(text)

        fun of(text: String): RecallQuestion {
            val topic = SmallTalk.strip(text).replace(TALK, " ").replace(QUESTION, " ").trim().takeIf { rest -> rest.any { it.isLetterOrDigit() } }.orEmpty()
            return RecallQuestion(
                topic = topic.ifEmpty { text },
                asksToRecall = ASKS.containsMatchIn(MemoryText.normalize(text)),
                shape = if (NUMBER.containsMatchIn(text)) AnswerShape.NUMBER else AnswerShape.ANY
            )
        }
    }
}
