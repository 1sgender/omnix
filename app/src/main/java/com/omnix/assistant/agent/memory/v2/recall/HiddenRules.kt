package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.MemoryText

/** Реплика с просьбой к памяти. */
data class MemoryAsk(
    val turn: SaidTurn,
    /** Предложения с самой просьбой. */
    val sentences: List<String>,
    /** Просьба и предложение перед ней — то, что видит ИИ. */
    val wording: String
) {
    /** О чём просьба, без слов «забудь», «пожалуйста», «про»: по ним ищутся похожие реплики. */
    val topic: String get() = OfflineResolver.withoutRequestWords(wording).ifEmpty { wording }

    /** «Забудь это», «не запоминай ничего из этого»: предмет не назван, речь о самой реплике или о прошлой. */
    val namesNothing: Boolean get() = OfflineResolver.withoutRequestWords(sentences.joinToString(" ")).isEmpty()

    /** Кроме просьбы в реплике есть что-то ещё. */
    val hasMore: Boolean get() = turn.text.length > sentences.sumOf { it.length } + MORE_THAN_REQUEST

    companion object {
        private const val MORE_THAN_REQUEST = 12

        fun of(turn: SaidTurn): MemoryAsk? {
            val asked = MemoryRequestGate.sentences(turn.text)
            return if (asked.isEmpty()) null else MemoryAsk(turn, asked, MemoryRequestGate.wording(turn.text))
        }
    }
}

/** Что становится скрытым после просьбы. Одно и то же правило на телефоне и в замере. */
object HiddenRules {
    /**
     * Поправки к ответу ИИ, которые телефон знает точно: какую реплику накрывает просьба без предмета
     * и что скрыть, если предмет назван, а слов ИИ не нашёл.
     */
    fun settle(resolved: ResolvedRequest, ask: MemoryAsk, before: List<SaidTurn>, found: List<FoundSegment>): ResolvedRequest {
        val kind = resolved.kind ?: return resolved
        if (kind == RequestKind.RELEASE) return resolved
        val wholeTurn = resolved.hide.singleOrNull()?.takeIf { it.second.isEmpty() }?.first
        val previous = before.filter { it.byUser }.maxWithOrNull(compareBy({ it.atMs }, { it.id }))
        return when {
            OfflineResolver.coversTalk(ask) ->
                resolved.copy(hide = before.filter { it.byUser && it.conversationId == ask.turn.conversationId }.map { it.id to "" } + (ask.turn.id to ""), values = emptyList())
            // «Не запоминай ничего из этого» — вся реплика, даже если ИИ выписал из неё только числа.
            ask.namesNothing && kind == RequestKind.DO_NOT_KEEP && ask.hasMore -> resolved.copy(hide = listOf(ask.turn.id to ""), values = emptyList())
            // В реплике одна просьба: «забудь это» — о том, что было перед ней.
            !ask.hasMore && previous != null && (wholeTurn == ask.turn.id || ask.namesNothing) ->
                resolved.copy(hide = listOf(previous.id to ""), values = emptyList())
            resolved.hide.isEmpty() -> resolved.copy(hide = OfflineResolver.matching(found, ask.topic))
            else -> resolved
        }
    }

    fun apply(spans: List<HiddenSpan>, ask: MemoryAsk, resolved: ResolvedRequest, rough: Boolean = false): List<HiddenSpan> {
        // Повторный разбор той же просьбы заменяет прежний.
        val others = spans.filterNot { it.requestTurnId == ask.turn.id }
        val kind = resolved.kind ?: return others
        if (kind == RequestKind.RELEASE) {
            return others.map { span ->
                val chosen = resolved.release.isEmpty() || span.requestTurnId in resolved.release
                if (span.kind == RequestKind.HOLD && span.active && chosen) span.copy(releasedAt = ask.turn.atMs) else span
            }
        }
        // Сама просьба называет скрытое («забудь про мою зарплату») — её тоже не вспоминаем.
        val places = (ask.sentences.map { ask.turn.id to it } + resolved.hide).distinct()
        var id = others.maxOfOrNull { it.id } ?: 0L
        return others + places.map { (turnId, quote) ->
            HiddenSpan(++id, kind, turnId, quote, ask.wording, ask.turn.atMs, requestTurnId = ask.turn.id, rough = rough)
        }
    }
}

/**
 * Разбор просьбы без ИИ: нет интернета, ИИ не ответил или спрашивать не о чем.
 * Скрывает с запасом (целыми предложениями); когда ИИ станет доступен, просьба разбирается заново.
 */
object OfflineResolver {
    private const val B = "(?<![\\p{L}\\p{N}])"
    private const val E = "(?![\\p{L}\\p{N}])"
    private fun re(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private val RELEASE = re("$B(?:снова|опять|again|[ýy]ene(?:-de)?)$E")
    private val HOLD = re("$B(?:пока|временно|на время|отложи(?:те)?|for now|for a while|for the time being|aside|on hold|hold off|park|h[äa]zirlik[çc]e)$E")
    private val DO_NOT_KEEP = re(
        "$B(?:не (?:надо |нужно )?(?:запомина|сохраня|записыва)\\p{L}*|сделай вид|будто|между нами|" +
            "(?:do not|don['’]t|not|no need to) (?:\\p{L}+ ){0,2}?(?:remember|store|save|keep|record)|pretend|act (?:like|as if)|" +
            "(?:[ýy]at(?:da|y[ňn]da) (?:sakla|tut)|[ýy]azyp sakla)ma\\p{L}*)$E"
    )
    private val FORGET = re("$B(?:забудь(?:те)?|forget|unut\\p{L}*|[ýy]atdan [çc]ykar\\p{L}*)$E")

    /** «Удали», «сотри» — о памяти, только если это сказано прямо; иначе это будильник или файл. */
    private val ERASE_SAID = re(
        "$B(?:удали|сотри|убери|выкинь|delete|erase|wipe|remove)(?:те)?$E.*(?:памят|говорил|рассказ|сказал|знаешь|помнишь|memory|told|said|you know)"
    )
    private val DO_NOT_USE = re("$B(?:не (?:использ|упомина|учитыва|вспомина|напомина)\\p{L}*|(?:do not|don['’]t|stop) (?:us|mention|bring)\\p{L}*)$E")

    private val LAST = re("$B(?:последн\\p{L}+|только что|last message|just (?:said|told)|scratch that|indi aýdanymy)$E")

    /** «Забудь всё, что я тебе сейчас рассказал», «забудь этот разговор». */
    private val TALK = re(
        "$B(?:(?:вс[её],? что (?:я )?(?:тебе )?(?:только что |сейчас |тут )(?:тебе )?(?:сказал|рассказал|говорил|наговорил)\\p{L}*)|" +
            "(?:вс[её] ?|весь )?(?:этот|наш) (?:весь )?(?:разговор|чат)|everything (?:i|i['’]ve|we) (?:have )?just (?:told|said|discussed)\\p{L}*(?: you)?|" +
            "(?:this|our) (?:whole |entire )?(?:conversation|chat|session)|şu gürrüňi)$E"
    )

    fun coversTalk(ask: MemoryAsk): Boolean = ask.sentences.any { TALK.containsMatchIn(it) }

    /** Слова самой просьбы: по ним искать нечего. */
    private val REQUEST_WORDS = re(
        "$B(?:омни|omni|пожалуйста|please|ладно|кстати|слушай|подожди|забудь(?:те)?|forget\\p{L}*|unut\\p{L}*|удали|сотри|убери|отложи|выкинь|" +
            "delete|erase|wipe|remove|scratch|clear|ignore|disregard|пока|временно|" +
            "не|надо|нужно|можешь|запомина\\p{L}*|сохраня\\p{L}*|записыва\\p{L}*|использ\\p{L}*|упомина\\p{L}*|учитыва\\p{L}*|вспомина\\p{L}*|" +
            "про|о|об|обо|что|всё|все|ничего|никогда|это|этого|этом|эту|этот|эти|из|памяти|память|потом|больше|я|мне|мой|моя|моё|мое|мои|мою|моего|моей|моих|тебе|ты|" +
            "сейчас|только|сказал|сказала|говорил|говорила|сообщение|последнее|прошлое|" +
            "do|not|don['’]t|didn['’]t|never|remember|store|save|keep|record|use|using|used|mention|about|the|my|i|i['’]d|i['’]ll|me|you|it|its|this|that|these|those|" +
            "all|any|anything|nothing|everything|for|now|a|an|of|from|to|on|in|into|until|say|so|said|told|just|only|here|back|last|previous|message|turn|answer|" +
            "ever|actually|wait|oh|btw|by|way|though|hmm|never|mind|can|could|would|rather|like|want|need|and|or|please|hold|park|put|set|aside|off|" +
            "bu|muny|ony|muny[ňn]|meni[ňn]|men|hakda|zat|h[äa]zirlik[çc]e)$E"
    )

    fun resolve(ask: MemoryAsk, history: List<SaidTurn>, found: List<FoundSegment>): ResolvedRequest {
        val said = ask.wording
        val kind = when {
            RELEASE.containsMatchIn(said) && !FORGET.containsMatchIn(said) -> RequestKind.RELEASE
            HOLD.containsMatchIn(said) -> RequestKind.HOLD
            DO_NOT_KEEP.containsMatchIn(said) -> RequestKind.DO_NOT_KEEP
            FORGET.containsMatchIn(said) || ERASE_SAID.containsMatchIn(said) || DO_NOT_USE.containsMatchIn(said) -> RequestKind.FORGET
            else -> return ResolvedRequest(kind = null)
        }
        if (kind == RequestKind.RELEASE) return ResolvedRequest(kind)
        val topic = withoutRequestWords(ask.sentences.joinToString(" "))
        val previous = history.filter { it.byUser }.maxByOrNull { it.atMs }
        val hide = when {
            kind == RequestKind.DO_NOT_KEEP && ask.hasMore -> listOf(ask.turn.id to "")
            LAST.containsMatchIn(said) || topic.length < SHORTEST_TOPIC -> listOfNotNull(previous?.let { it.id to "" })
            else -> matching(found, topic)
        }
        return ResolvedRequest(kind, hide)
    }

    fun withoutRequestWords(text: String): String = text.replace(REQUEST_WORDS, " ").filter { it.isLetterOrDigit() || it.isWhitespace() }.trim()

    /** Предложения, которые явно о том же: их слов в просьбе достаточно. */
    fun matching(found: List<FoundSegment>, topic: String): List<Pair<Long, String>> {
        val wanted = MemoryText.stems(topic).toSet()
        return found.filter { it.relevance >= SURELY_ABOUT_IT }
            .flatMap { hit -> about(hit.segment.text, wanted).map { hit.segment.turn.id to it } }
            .distinct()
    }

    /** Кусок может состоять из нескольких коротких предложений: «Собаку зовут Рекс. Живу я в Мары». */
    private fun about(text: String, wanted: Set<String>): List<String> {
        val same = text.split(SENTENCE).filter { sentence -> MemoryText.stems(sentence).any { it in wanted } }
        return same.ifEmpty { listOf(text) }
    }

    private val SENTENCE = Regex("(?<=[.!?…;])\\s+")
    private const val SHORTEST_TOPIC = 3
    private const val SURELY_ABOUT_IT = 0.6f
}
