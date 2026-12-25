package com.omnix.assistant.agent.fast

import org.junit.Assert.assertEquals
import org.junit.Test

class CompoundCommandTest {

    private val router = FastCommandRouter()

    private fun parts(text: String): List<String> = CompoundCommand.split(text) { part ->
        (router.route(part) as? FastRouteResult.HandledLocally)?.toolCall?.toolId
    }

    @Test
    fun `every command of the phrase is kept`() {
        assertEquals(listOf("включи фонарик", "поставь громкость на 0"), parts("включи фонарик и поставь громкость на 0"))
        assertEquals(listOf("останови музыку", "расскажи анекдот"), parts("останови музыку, а потом расскажи анекдот"))
        assertEquals(
            listOf("выключи фонарик", "сделай громче", "напомни в 8 купить хлеб и молоко"),
            parts("выключи фонарик, сделай громче и напомни в 8 купить хлеб и молоко")
        )
    }

    @Test
    fun `free text is never cut`() {
        listOf(
            "напомни в 8 купить хлеб и позвони маме",
            "напиши маме что я еду и включи фонарик",
            "открой телеграм и напиши маме привет",
            "запомни что я люблю чай и кофе",
            "включи песню огонь и лёд",
            "громкость и яркость экрана что это",
            "включи фонарик"
        ).forEach { assertEquals(it, listOf(it), parts(it)) }
    }
}
