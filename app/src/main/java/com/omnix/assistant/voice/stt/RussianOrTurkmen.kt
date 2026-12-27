package com.omnix.assistant.voice.stt

import com.omnix.assistant.core.locale.LetterTriples

/**
 * Русский и туркменский на слух. Определитель языка по звуку туркменского не знает (26.12: из 60
 * туркменских записей не назвал его ни разу), а русская модель на туркменской речи молчит — и OMNIX
 * решал, что человек ничего не сказал. Поэтому фразу читают обе модели на телефоне, а язык виден
 * по тексту: чужой язык даёт обрывки и нескладные слова.
 *
 * Замер 26.12 при русском интерфейсе: русских фраз, принятых за туркменские, — 0 из 167,
 * туркменских, принятых за русские, — 3 из 151 (все короче полутора секунд). Стук и гул туркменская
 * модель записывает как «eeeee» или «m m m»; такой текст словами не считается (0 из 67 записей шума).
 */
internal class RussianOrTurkmen(private val recognize: suspend (samples: ShortArray, language: String) -> String?) {

    /**
     * [sure] false — текст не похож ни на один из двух языков: возможно, говорили на третьем.
     * Пустой [text] — слов не было.
     */
    data class Phrase(val text: String, val language: String, val sure: Boolean)

    /** Прочитать законченную фразу; [expected] — язык интерфейса, он побеждает при равенстве. */
    suspend fun read(samples: ShortArray, expected: String): Phrase {
        val russian = recognize(samples, RU).orEmpty().trim()
        if (isClearlyRussian(russian, spokenMs(samples))) return Phrase(russian, RU, sure = true)
        return choose(russian, recognize(samples, TK).orEmpty().trim(), expected)
    }

    /**
     * Прочитать начало фразы, пока человек говорит: вторая модель втрое медленнее, и ради слов на
     * экране она нужна, только если на русский это совсем не похоже.
     */
    suspend fun readSoFar(samples: ShortArray, expected: String): Phrase? {
        val russian = recognize(samples, RU).orEmpty().trim()
        if (LetterTriples.share(russian, LetterTriples.RUSSIAN) >= LIKELY) return Phrase(russian, RU, sure = true)
        if (spokenMs(samples) < ENOUGH_TO_TELL_MS) return null
        return choose(russian, recognize(samples, TK).orEmpty().trim(), expected).takeIf { it.text.isNotEmpty() }
    }

    companion object {
        private const val RU = RecognitionRouting.LANG_RU
        private const val TK = RecognitionRouting.LANG_ON_DEVICE_ONLY

        /** Столько похожих троек букв бывает только у настоящего русского текста. */
        private const val CLEAR = 0.8
        private const val CLEAR_LETTERS = 4
        private const val CLEAR_LETTERS_PER_SECOND = 6
        private const val LIKELY = 0.6
        private const val SURELY_TURKMEN = 0.9

        /** Меньше разных букв и складности — шум, а не слова. */
        private const val SPEECH_LETTERS = 3
        private const val SPEECH_VARIETY = 0.5
        private const val SPEECH_SHARE = 0.5

        /** Перевес языка интерфейса. */
        private const val EXPECTED_BONUS = 0.05
        private const val ENOUGH_TO_TELL_MS = 1_000L

        /** Тишина до и после слов, которую оставляет нарезка на фразы. */
        private const val EDGES_MS = 500L
        private const val SAMPLES_PER_MS = 16

        fun isClearlyRussian(text: String, spokenMs: Long): Boolean {
            val letters = letters(text)
            return letters >= CLEAR_LETTERS && letters * 1_000L >= spokenMs * CLEAR_LETTERS_PER_SECOND &&
                LetterTriples.share(text, LetterTriples.RUSSIAN) >= CLEAR
        }

        fun choose(russian: String, heardAsTurkmen: String, expected: String): Phrase {
            val turkmen = heardAsTurkmen.takeIf { isSpeech(it, alone = russian.isEmpty()) }.orEmpty()
            if (russian.isEmpty() && turkmen.isEmpty()) return Phrase("", expected, sure = false)
            // Модель чужого языка слышит меньше: полнота текста важна не меньше похожести.
            val longest = maxOf(letters(russian), letters(turkmen), 1)
            val ru = LetterTriples.share(russian, LetterTriples.RUSSIAN) * letters(russian) / longest
            val tk = LetterTriples.share(turkmen, LetterTriples.TURKMEN) * letters(turkmen) / longest
            val isTurkmen = if (expected == TK) tk + EXPECTED_BONUS >= ru else tk > ru + EXPECTED_BONUS
            return if (isTurkmen) Phrase(turkmen, TK, tk >= SURELY_TURKMEN) else Phrase(russian, RU, ru >= LIKELY)
        }

        /** [alone] — русская модель не услышала ничего: тогда и туркменский текст должен быть складным. */
        private fun isSpeech(turkmen: String, alone: Boolean): Boolean =
            turkmen.lowercase().filter { it.isLetter() }.toSet().size >= SPEECH_LETTERS &&
                LetterTriples.variety(turkmen) >= SPEECH_VARIETY &&
                (!alone || LetterTriples.share(turkmen, LetterTriples.TURKMEN) >= SPEECH_SHARE)

        private fun letters(text: String): Int = text.count { it.isLetter() }

        private fun spokenMs(samples: ShortArray): Long = (samples.size / SAMPLES_PER_MS - EDGES_MS).coerceAtLeast(0)
    }
}
