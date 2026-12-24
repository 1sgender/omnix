package com.omnix.assistant.agent.memory.v2.embed

import java.text.Normalizer

/**
 * Токенизатор XLM-RoBERTa (SentencePiece Unigram) для multilingual-e5-small —
 * без нативных библиотек: словарь читается из `tokenizer.json` модели, разбор —
 * алгоритмом Витерби по весам кусков.
 *
 * Нормализация: NFKC и схлопывание пробелов (как Precompiled-нормализатор
 * XLM-R для обычного текста), пробел → «▁», «▁» в начале (Metaspace).
 * Совпадение id с эталонным `tokenizers` проверено на наборе RU/TK/EN фраз
 * (`MemoryEmbeddingParityTest`, локально — файл модели в репозиторий не входит).
 */
class XlmRobertaTokenizer(
    private val pieces: Map<String, Int>,
    private val scores: FloatArray,
    private val unkId: Int = UNK_ID
) {
    private val maxPieceLength: Int = pieces.keys.maxOfOrNull { it.length }?.coerceAtMost(MAX_PIECE) ?: 1
    private val unkScore: Float = (scores.minOrNull() ?: 0f) - UNK_PENALTY

    /** id токенов с <s> … </s>, не длиннее [maxTokens]. */
    fun encode(text: String, maxTokens: Int = DEFAULT_MAX_TOKENS): IntArray {
        val body = tokenize(text)
        val n = minOf(body.size, maxTokens - 2)
        val out = IntArray(n + 2)
        out[0] = BOS_ID
        for (i in 0 until n) out[i + 1] = body[i]
        out[n + 1] = EOS_ID
        return out
    }

    fun tokenize(text: String): IntArray {
        val collapsed = SPACES.replace(Normalizer.normalize(text, Normalizer.Form.NFKC), " ").trimStart()
        val normalized = collapsed.trimEnd()
        if (normalized.isEmpty()) return IntArray(0)
        // Metaspace(split=true): каждое слово с «▁» впереди разбирается отдельно.
        val out = ArrayList<Int>()
        for (word in normalized.split(' ')) {
            if (word.isNotEmpty()) out += viterbi(SPACE_MARK + word).asList()
        }
        // Пробел в конце эталон кодирует отдельным «▁».
        if (collapsed.length > normalized.length) pieces[SPACE_MARK.toString()]?.let { out += it }
        return out.toIntArray()
    }

    private fun viterbi(s: String): IntArray {
        val n = s.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1) { -1 }
        val tokenAt = IntArray(n + 1) { -1 }
        best[0] = 0f
        for (end in 1..n) {
            val startMin = maxOf(0, end - maxPieceLength)
            for (start in end - 1 downTo startMin) {
                if (best[start] == Float.NEGATIVE_INFINITY) continue
                val id = pieces[s.substring(start, end)] ?: continue
                val score = best[start] + scores[id]
                if (score > best[end]) {
                    best[end] = score
                    from[end] = start
                    tokenAt[end] = id
                }
            }
            // Символа нет в словаре: один <unk> на символ, как у SentencePiece.
            if (best[end] == Float.NEGATIVE_INFINITY && best[end - 1] != Float.NEGATIVE_INFINITY) {
                best[end] = best[end - 1] + unkScore
                from[end] = end - 1
                tokenAt[end] = unkId
            }
        }
        val ids = ArrayList<Int>()
        var pos = n
        while (pos > 0) {
            ids += tokenAt[pos]
            pos = from[pos]
        }
        ids.reverse()
        // Подряд идущие <unk> сливаются в один.
        val merged = ArrayList<Int>(ids.size)
        for (id in ids) if (!(id == unkId && merged.lastOrNull() == unkId)) merged += id
        return merged.toIntArray()
    }

    companion object {
        const val BOS_ID = 0
        const val PAD_ID = 1
        const val EOS_ID = 2
        const val UNK_ID = 3
        const val DEFAULT_MAX_TOKENS = 128
        private const val SPACE_MARK = '▁'
        private const val MAX_PIECE = 24
        private const val UNK_PENALTY = 10f
        private val SPACES = Regex("\\s+")

        fun normalize(text: String): String =
            SPACES.replace(Normalizer.normalize(text, Normalizer.Form.NFKC), " ").trim()

        /**
         * Словарь Unigram из `tokenizer.json`: массив `model.vocab` пар
         * [кусок, вес], индекс — id. Разбор потоковый по строке, без JSON-библиотеки.
         */
        fun fromTokenizerJson(json: String): XlmRobertaTokenizer {
            val modelAt = json.indexOf("\"model\"")
            require(modelAt >= 0) { "tokenizer.json: no model" }
            val vocabAt = json.indexOf("\"vocab\"", modelAt)
            require(vocabAt >= 0) { "tokenizer.json: no vocab" }
            var i = json.indexOf('[', vocabAt) + 1
            val pieces = HashMap<String, Int>(VOCAB_CAPACITY)
            val scores = ArrayList<Float>(VOCAB_CAPACITY)
            val sb = StringBuilder()
            while (i < json.length) {
                while (i < json.length && json[i].isWhitespace() || i < json.length && json[i] == ',') i++
                if (json[i] == ']') break
                require(json[i] == '[') { "tokenizer.json: bad vocab entry at $i" }
                i = json.indexOf('"', i) + 1
                sb.setLength(0)
                while (json[i] != '"') {
                    if (json[i] == '\\') {
                        val c = json[i + 1]
                        when (c) {
                            'u' -> {
                                sb.append(json.substring(i + 2, i + 6).toInt(16).toChar())
                                i += 6
                                continue
                            }
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            else -> sb.append(c)
                        }
                        i += 2
                    } else {
                        sb.append(json[i])
                        i++
                    }
                }
                i++ // закрывающая кавычка
                val comma = json.indexOf(',', i)
                val close = json.indexOf(']', comma)
                val score = json.substring(comma + 1, close).trim().toFloat()
                pieces.putIfAbsent(sb.toString(), scores.size)
                scores += score
                i = close + 1
            }
            val unk = Regex("\"unk_id\"\\s*:\\s*(\\d+)").find(json, modelAt)?.groupValues?.get(1)?.toIntOrNull() ?: UNK_ID
            return XlmRobertaTokenizer(pieces, scores.toFloatArray(), unk)
        }

        private const val VOCAB_CAPACITY = 262_144
    }
}
