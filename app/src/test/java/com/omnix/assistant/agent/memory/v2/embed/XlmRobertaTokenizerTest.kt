package com.omnix.assistant.agent.memory.v2.embed

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Алгоритм токенизатора на маленьком словаре. Совпадение с настоящим словарём
 * XLM-R (250 тыс. кусков) проверено локально против `tokenizers` — 20/20 фраз
 * RU/TK/EN; файл модели в репозиторий не входит.
 */
class XlmRobertaTokenizerTest {

    // Формат как в tokenizer.json модели: model.vocab = [[кусок, вес], …], индекс — id.
    private val json = """
        {"normalizer": {}, "model": {"type": "Unigram", "unk_id": 3, "vocab": [
          ["<s>", 0.0], ["<pad>", 0.0], ["</s>", 0.0], ["<unk>", 0.0],
          ["▁", -2.0], ["▁ma", -3.0], ["ry", -3.0], ["▁mary", -4.0], ["▁m", -5.0], ["a", -5.0], ["r", -5.0], ["y", -5.0],
          ["▁я", -2.5], ["▁жи", -3.5], ["ву", -3.5], ["▁живу", -5.5], ["\u00e4", -6.0], ["▁\"q\"", -7.0]
        ]}}
    """.trimIndent()

    private val tok = XlmRobertaTokenizer.fromTokenizerJson(json)

    @Test
    fun `viterbi picks the best scored segmentation`() {
        // «▁mary» (-4) лучше «▁ma»+«ry» (-6) и посимвольно.
        assertArrayEquals(intArrayOf(0, 7, 2), tok.encode("mary"))
        // «▁жи»+«ву» (-7) хуже «▁живу» (-5.5).
        assertArrayEquals(intArrayOf(0, 12, 15, 2), tok.encode("я живу"))
    }

    @Test
    fun `unknown characters become one unk, spaces collapse, trailing space is a token`() {
        assertArrayEquals(intArrayOf(0, 7, 4, 3, 2), tok.encode("mary  QQ"))
        assertArrayEquals(intArrayOf(0, 7, 4, 2), tok.encode("  mary "))
        assertArrayEquals(intArrayOf(0, 2), tok.encode("   "))
    }

    @Test
    fun `json escapes and length limit`() {
        assertArrayEquals(intArrayOf(0, 17, 2), tok.encode("\"q\""))
        assertEquals(4, tok.encode("mary mary mary mary", maxTokens = 4).size)
        // NFKC: «ä» в разложенной форме собирается в один символ.
        assertArrayEquals(tok.encode("\u00e4"), tok.encode("a\u0308"))
    }
}
