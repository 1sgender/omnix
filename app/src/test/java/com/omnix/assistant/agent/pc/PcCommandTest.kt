package com.omnix.assistant.agent.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcCommandTest {

    private fun check(vararg cases: Pair<String, PcCommand?>) = cases.forEach { (text, expected) ->
        assertEquals(text, expected, PcCommand.parse(text))
    }

    @Test
    fun `programs and sites open on the computer`() = check(
        "открой хром на компьютере" to PcCommand.Open("хром"),
        "Открой на компьютере Photoshop." to PcCommand.Open("Photoshop"),
        "запусти на моём ноутбуке телеграм" to PcCommand.Open("телеграм"),
        "открой сайт youtube.com на пк" to PcCommand.Open("youtube.com"),
        "open spotify on my laptop" to PcCommand.Open("spotify"),
        "kompýuterde chrome aç" to PcCommand.Open("chrome"),
        "найди на компьютере погода Ашхабад" to PcCommand.Open("https://www.google.com/search?q=%D0%BF%D0%BE%D0%B3%D0%BE%D0%B4%D0%B0+%D0%90%D1%88%D1%85%D0%B0%D0%B1%D0%B0%D0%B4"),
        "включи на компьютере на ютубе lofi" to PcCommand.Open("https://www.youtube.com/results?search_query=lofi")
    )

    @Test
    fun `sound and player`() = check(
        "громкость на компьютере 30" to PcCommand.Volume(level = 30),
        "поставь громкость на компьютере на 45 процентов" to PcCommand.Volume(level = 45),
        "сделай на компьютере потише" to PcCommand.Volume(delta = -10),
        "громче на компе" to PcCommand.Volume(delta = 10),
        "Какая громкость на компьютере?" to PcCommand.Volume(),
        "громкость на компьютере" to PcCommand.Volume(),
        "какая сейчас громкость компьютера" to PcCommand.Volume(),
        "выключи звук на компьютере" to PcCommand.Volume(mute = true),
        "включи звук на ноутбуке" to PcCommand.Volume(mute = false),
        "поставь на паузу на компьютере" to PcCommand.Media("play"),
        "следующий трек на компьютере" to PcCommand.Media("next"),
        "включи предыдущую песню на компьютере" to PcCommand.Media("previous")
    )

    @Test
    fun `power, screen and clipboard`() = check(
        "заблокируй компьютер" to PcCommand.Power("lock"),
        "выключи компьютер" to PcCommand.Power(PcCommand.SHUTDOWN),
        "перезагрузи мой ноутбук" to PcCommand.Power(PcCommand.RESTART),
        "отмени выключение" to PcCommand.Power("cancel"),
        "что на экране компьютера?" to PcCommand.Screenshot,
        "сделай скриншот на компьютере" to PcCommand.Screenshot,
        "покажи экран компьютера" to PcCommand.Screenshot,
        "скопируй на компьютер: Привет, Мир" to PcCommand.Clipboard("Привет, Мир"),
        "компьютер на связи?" to PcCommand.Status
    )

    @Test
    fun `tasks for Claude Code keep the words of the person`() = check(
        "скажи Клоду, чтобы он починил тесты в OMNIX" to PcCommand.ClaudeStart("Починил тесты в OMNIX", fresh = false),
        "Попроси клод код проверить сборку" to PcCommand.ClaudeStart("Проверить сборку", fresh = false),
        "передай клоду: новый чат, сделай лендинг" to PcCommand.ClaudeStart("Сделай лендинг", fresh = true),
        "клод код, запусти тесты" to PcCommand.ClaudeStart("Запусти тесты", fresh = false),
        "ask Claude Code to fix the build" to PcCommand.ClaudeStart("Fix the build", fresh = false),
        "что там у Клода?" to PcCommand.ClaudeStatus,
        "Клод закончил?" to PcCommand.ClaudeStatus,
        "останови Клода" to PcCommand.ClaudeStop
    )

    @Test
    fun `other phrases are left alone`() = check(
        "открой хром" to null,
        "выключи музыку" to null,
        "как открыть порт на компьютере" to null,
        "какой компьютер купить для монтажа" to null,
        "Клод Моне — кто это" to null,
        "скажи маме, что я у компьютера" to null,
        "громкость 30" to null,
        "отмени" to null
    )

    @Test
    fun `a project is recognised by ear`() {
        val projects = listOf("omnix-fix-list", "claude edit", "BS Media")
        assertEquals("omnix-fix-list", PcCommand.projectIn("В проекте омникс почини тесты", projects))
        assertEquals("BS Media", PcCommand.projectIn("сделай обложку для проекта bs media", projects))
        assertNull(PcCommand.projectIn("в проекте замени цвет", projects))
        assertNull(PcCommand.projectIn("почини тесты", projects))
    }

    @Test
    fun `only home addresses are accepted`() {
        listOf("192.168.1.5", "10.0.0.2", "172.20.1.1").forEach { assertTrue(it, PcNetwork.isHomeAddress(it)) }
        listOf("8.8.8.8", "192.168.1", "192.168.1.500", "172.32.0.1", "example.com", "").forEach { assertFalse(it, PcNetwork.isHomeAddress(it)) }
    }
}
