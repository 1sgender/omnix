package com.omnix.assistant.agent.fast

/**
 * Вторая попытка быстрых команд: исправляет опечатки в словах команд
 * («важрые» → «важные», «пазвони» → «позвони», «телеграмме» → «телеграме»).
 *
 * Зовётся, только если исходная фраза не разобралась ни одной быстрой командой:
 * правильная фраза идёт как есть, а текст сообщений («напиши маме почти дома»)
 * не трогается. Слово исправляется, если ровно одно слово словаря отличается
 * от него на одну букву (на две — у длинных слов). Настоящие слова, похожие
 * на команды («позвонил», «почти», «прошли»), не исправляются никогда.
 */
object CommandFuzzy {

    private const val MIN_WORD = 4
    private const val LONG_WORD = 8

    /** Слова команд во всех ходовых формах. Новые фразы — сюда, а не новый шаблон. */
    private val VOCAB: Set<String> = """
        важные важное важного важная важных важно важна важны
        сообщения сообщение сообщений сообщениях почта почту почте почты письмо письма писем письме
        пришли пришло пришел пришла новые новое нового новых новенькое
        прочитай прочти зачитай озвучь проверь посмотри покажи глянь напомни скажи расскажи
        телеграм телеграме телеграма телеграму ватсап ватсапе ватсапа вотсап инстаграм инстаграме
        вайбер вайбере директ
        позвони набери перезвони вызови звонок звонки пропущенные
        напиши отправь ответь
        включи выключи поставь запусти останови продолжи открой закрой
        музыку музыка песню песня следующую следующая предыдущую громче тише громкость яркость
        фонарик будильник разбуди напоминание напоминания переведи перевод
        погода погоду
    """.trim().split(Regex("\\s+")).toSet()

    /** Настоящие слова на расстоянии одной буквы от слов команд. */
    private val PROTECTED: Set<String> = """
        почти прошли пошли нашли ушли вошли сошли дошли
        позвонил позвонила позвонили позвоню звонил звонила звонили
        напишу написал написала написали ответил ответила ответили отправил отправила
        включил включила включу выключил выключила открыл открыла поставил поставила поставлю
        прислал прислала прислали пришлю скажу покажу проверю прочитал прочитала
        новый новая новую новом песни песен музыки тоже тише
    """.trim().split(Regex("\\s+")).toSet()

    private val WORD = Regex("\\p{L}+")

    /** Фраза с исправленными словами команд; без исправлений — та же строка. */
    fun correct(text: String): String = WORD.replace(text) { m -> fix(m.value) ?: m.value }

    private fun fix(word: String): String? {
        val w = word.lowercase().replace('ё', 'е')
        if (w.length < MIN_WORD || w in VOCAB || w in PROTECTED) return null
        val limit = if (w.length >= LONG_WORD) 2 else 1
        var best: String? = null
        var bestDistance = Int.MAX_VALUE
        var tie = false
        for (v in VOCAB) {
            if (kotlin.math.abs(v.length - w.length) > limit) continue
            val d = distance(w, v, limit)
            if (d > limit) continue
            when {
                d < bestDistance -> { best = v; bestDistance = d; tie = false }
                d == bestDistance && v != best -> tie = true
            }
        }
        return if (tie) null else best
    }

    /** Расстояние Дамерау — Левенштейна; больше [limit] не считаем точно. */
    internal fun distance(a: String, b: String, limit: Int = Int.MAX_VALUE): Int {
        val n = a.length
        val m = b.length
        var prev2 = IntArray(m + 1)
        var prev = IntArray(m + 1) { it }
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, prev2[j - 2] + 1)
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > limit) return limit + 1
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return prev[m]
    }
}
