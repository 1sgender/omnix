package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.fast.CommandPace.Readiness
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandPaceTest {

    private val pace = CommandPace(FastCommandRouter())

    private fun check(expected: Readiness, vararg phrases: String) =
        phrases.forEach { assertEquals(it, expected, pace.readiness(it)) }

    @Test
    fun `finished commands run almost at once`() = check(
        Readiness.COMPLETE,
        "выключи фонарик", "включи фонарик", "громче", "пауза", "следующий трек", "листай вниз", "вернись назад",
        "сделай скриншот", "сколько времени", "стоп", "включи фонарик и поставь громкость на 50"
    )

    @Test
    fun `commands people often continue wait a little`() = check(
        Readiness.LIKELY_COMPLETE,
        "открой ютуб", "поставь громкость на 5", "нажми на войти", "открой ютуб найди котиков и включи первое"
    )

    @Test
    fun `free text questions calls and messages keep the long pause`() = check(
        Readiness.OPEN,
        "напомни мне вечером позвонить отцу", "позвони маме", "напиши маме что я скоро буду", "найди на ютубе смешных котов",
        "какая столица Франции", "введи в поиске смешные коты", "включи фонарик и", "поставь громкость на", "", "расскажи сказку"
    )
}
