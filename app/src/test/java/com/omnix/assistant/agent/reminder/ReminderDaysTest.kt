package com.omnix.assistant.agent.reminder

import com.omnix.assistant.agent.fast.CommandText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Дни недели, даты, части суток и повторы: живые фразы из аудита 24.12. */
class ReminderDaysTest {

    private val zone: ZoneId = ZoneId.of("UTC")

    // Четверг, 24 декабря 2026, 22:07.
    private val now = LocalDateTime.of(2026, 12, 24, 22, 7)

    private fun parse(phrase: String, at: LocalDateTime = now): ReminderTimeParser.Result =
        ReminderTimeParser.parse(CommandText.normalize(phrase), at.atZone(zone).toInstant().toEpochMilli(), zone)

    private fun check(
        phrase: String,
        whenAt: LocalDateTime,
        text: String,
        repeat: ReminderRepeat = ReminderRepeat.NONE,
        at: LocalDateTime = now
    ) {
        val result = parse(phrase, at)
        assertTrue("expected Ok for \"$phrase\" but was $result", result is ReminderTimeParser.Result.Ok)
        result as ReminderTimeParser.Result.Ok
        assertEquals(phrase, whenAt, LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(result.triggerAt), zone))
        assertEquals(phrase, text, result.text)
        assertEquals(phrase, repeat, result.repeat)
    }

    private fun day(month: Int, day: Int, hour: Int, minute: Int = 0, year: Int = 2026): LocalDateTime =
        LocalDateTime.of(year, month, day, hour, minute)

    @Test
    fun `a weekday is not tomorrow`() {
        check("напомни в понедельник в 10 сходить в банк", day(12, 28, 10), "Сходить в банк")
        check("напомни сходить в банк в понедельник в 10", day(12, 28, 10), "Сходить в банк")
        check("в субботу в 9:30 напомни позвонить брату", day(12, 26, 9, 30), "Позвонить брату")
        check("напомни во вторник вечером полить цветы", day(12, 29, 19), "Полить цветы")
        check("remind me on friday at 6 pm to call mom", day(12, 25, 18), "Call mom")
        check("duşenbe güni sagat 10:00-da banka gitmegi ýatla", day(12, 28, 10), "Banka gitmegi")
    }

    @Test
    fun `the same weekday is today only while the hour is ahead`() {
        val morning = day(12, 24, 8)
        check("напомни в четверг в 10 оплатить счёт", day(12, 24, 10), "Оплатить счёт", at = morning)
        check("напомни в четверг в 10 оплатить счёт", day(12, 31, 10), "Оплатить счёт")
        check("напомни в следующую пятницу в 10 оплатить счёт", day(1, 1, 10, year = 2027), "Оплатить счёт")
    }

    @Test
    fun `a part of the day decides the hour`() {
        val noon = day(12, 24, 12)
        check("напомни сегодня вечером в 8 позвонить отцу", day(12, 24, 20), "Позвонить отцу", at = noon)
        check("напомни вечером в 8 позвонить отцу", day(12, 24, 20), "Позвонить отцу", at = noon)
        check("напомни сегодня в 8 позвонить отцу", day(12, 24, 20), "Позвонить отцу", at = noon)
        check("напомни завтра утром в 7 выпить таблетку", day(12, 25, 7), "Выпить таблетку")
        check("напомни мне вечером позвонить отцу", day(12, 25, 19), "Позвонить отцу")
        check("напомни завтра утром выпить таблетку", day(12, 25, 9), "Выпить таблетку")
        check("напомни завтра днём в 3 забрать документы", day(12, 25, 15), "Забрать документы")
        check("agşam sagat 8-de kakama jaň etmegi ýatla", day(12, 24, 20), "Kakama jaň etmegi", at = noon)
    }

    @Test
    fun `dates`() {
        check("напомни 31 декабря в 18:00 купить торт", day(12, 31, 18), "Купить торт")
        check("напомни тридцать первого декабря в шесть вечера купить торт", day(12, 31, 18), "Купить торт")
        check("напомни 5 января в 10 оплатить интернет", day(1, 5, 10, year = 2027), "Оплатить интернет")
        check("напомни 28 числа в 9 сдать отчёт", day(12, 28, 9), "Сдать отчёт")
        check("напомни 3 числа в 9 сдать отчёт", day(1, 3, 9, year = 2027), "Сдать отчёт")
        check("напомни 28.12 в 9 сдать отчёт", day(12, 28, 9), "Сдать отчёт")
        check("2026-12-30 10:00 сдать отчёт", day(12, 30, 10), "Сдать отчёт")
        check("remind me on december 30 at 9:00 to pay rent", day(12, 30, 9), "Pay rent")
        assertEquals(ReminderTimeParser.Result.NoTime, parse("напомни 31 февраля в 10 проснуться"))
    }

    @Test
    fun `in some days`() {
        check("напомни через 3 дня в 10 забрать заказ", day(12, 27, 10), "Забрать заказ")
        check("напомни через неделю в 10 забрать заказ", day(12, 31, 10), "Забрать заказ")
        check("напомни через 2 дня забрать заказ", day(12, 26, 22, 7), "Забрать заказ")
    }

    @Test
    fun `hours with minutes`() {
        check("напомни через час 20 минут выключить духовку", day(12, 24, 23, 27), "Выключить духовку")
        check("напомни через полтора часа выключить духовку", day(12, 24, 23, 37), "Выключить духовку")
        check("напомни завтра в половине восьмого выйти", day(12, 25, 7, 30), "Выйти")
        check("напомни завтра вечером в полвосьмого выйти", day(12, 25, 19, 30), "Выйти")
        check("напомни завтра в полдень пообедать", day(12, 25, 12), "Пообедать")
        check("напомни завтра в час дня пообедать", day(12, 25, 13), "Пообедать")
    }

    @Test
    fun `repeats are not silently made once`() {
        check("напоминай мне каждый день в 9 пить витамины", day(12, 25, 9), "Пить витамины", ReminderRepeat.DAILY)
        check("напомни каждый день в 9 пить витамины", day(12, 25, 9), "Пить витамины", ReminderRepeat.DAILY)
        check("напоминай каждый вечер в 8 гулять", day(12, 25, 20), "Гулять", ReminderRepeat.DAILY)
        check("напоминай каждое утро пить воду", day(12, 25, 9), "Пить воду", ReminderRepeat.DAILY)
        check("напоминай по понедельникам в 10 про планёрку", day(12, 28, 10), "Планёрку", ReminderRepeat.WEEKLY)
        check("напоминай каждую пятницу в 18:00 звонить маме", day(12, 25, 18), "Звонить маме", ReminderRepeat.WEEKLY)
        check("remind me every day at 9:00 to drink water", day(12, 25, 9), "Drink water", ReminderRepeat.DAILY)
    }

    @Test
    fun `days inside the text are not the time of the reminder`() {
        val noon = day(12, 24, 12)
        check("напомни в 18:00 сказать что приеду в субботу", day(12, 24, 18), "Сказать что приеду в субботу", at = noon)
        check("напомни завтра в 10 узнать про встречу в пятницу", day(12, 25, 10), "Узнать про встречу в пятницу")
        check("напомни завтра в 10 сдать отчёт к 28 декабря", day(12, 25, 10), "Сдать отчёт к 28 декабря")
        check("напомни что в субботу в 10 собрание", day(12, 26, 10), "Собрание")
        check("remind me at 6 pm to call anna", day(12, 24, 18), "Call anna", at = noon)
    }

    @Test
    fun `no time still asks`() {
        assertEquals(ReminderTimeParser.Result.NoTime, parse("напомни в понедельник сходить в банк"))
        assertEquals(ReminderTimeParser.Result.NoTime, parse("напомни каждый день пить воду"))
    }
}
