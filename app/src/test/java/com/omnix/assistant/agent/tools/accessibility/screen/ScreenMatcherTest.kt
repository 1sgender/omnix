package com.omnix.assistant.agent.tools.accessibility.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMatcherTest {

    private var number = 0
    private fun button(text: String = "", description: String = "", id: String = "", clickable: Boolean = true, top: Int = 0) =
        ScreenElement(number++, text = text, description = description, id = id, clickable = clickable, box = ScreenBox(0, top, 200, top + 50))

    private fun found(vararg labels: String, on: List<ScreenElement>) = ScreenMatcher.find(on, labels.toList())?.let { it.text + it.description + it.id }

    @Test
    fun `exact label wins over a longer one`() {
        val screen = listOf(button("Отправить контакт"), button("Отправить"))
        assertEquals("Отправить", found("отправить", on = screen))
    }

    @Test
    fun `labels in several languages endings and typos`() {
        assertEquals("Search", found("Поиск", "Search", on = listOf(button("Home"), button(description = "Search"))))
        assertEquals("Комментарии", found("комментарий", on = listOf(button("Комментарии"), button("Поделиться"))))
        assertEquals("Подписки", found("подпески", on = listOf(button("Главная"), button("Подписки"))))
    }

    @Test
    fun `icon without a label is found by its name in the app`() {
        assertEquals("menu_search", found("search", on = listOf(button(id = "menu_search"), button(id = "menu_more"))))
        assertEquals("searchButton", found("search", on = listOf(button(id = "searchButton"))))
    }

    @Test
    fun `button wins over the same word in plain text`() {
        val screen = listOf(button("Войти", clickable = false), button("Войти в аккаунт", top = 100))
        assertEquals("Войти в аккаунт", found("войти в аккаунт", on = screen))
        assertNull(found("войти", on = listOf(button("Чтобы войти, введите номер телефона и дождитесь кода из сообщения", clickable = false))))
    }

    @Test
    fun `nothing similar means nothing`() {
        assertNull(found("Профиль", on = listOf(button("Главная"), button("Поиск"))))
        assertNull(found("да", on = listOf(button("Дата"))))
    }

    @Test
    fun `list items skip filters ads and buttons inside`() {
        fun item(text: String, top: Int, width: Int = 1000, inside: Boolean = false) = ScreenElement(
            number++, text = text, clickable = true, insideClickable = inside, list = 7, box = ScreenBox(0, top, width, top + 200)
        )
        val ad = item("", 400)
        val mark = ScreenElement(number++, text = "Реклама", list = 7, insideClickable = true, box = ScreenBox(10, 410, 200, 440))
        val screen = listOf(item("Все", 0, width = 120), item("Второе", 800), ad, mark, item("Первое", 600), item("Ещё", 610, inside = true))
        assertEquals(listOf("Первое", "Второе"), ScreenMatcher.items(screen).map { it.text })
    }

    @Test
    fun `risky words are recognised in different languages`() {
        listOf("Отправить", "Удалить чат", "Купить за 99 ₽ в месяц", "Send", "Delete", "Ugrat", "Satın al", "Разрешить", "Отключить защиту", "Log out")
            .forEach { assertTrue(it, ScreenRisk.isRisky(it)) }
        listOf("Поиск", "Далее", "Комментарии", "Настройки", "Воспроизвести", "Главная", "Search", "Home", "Подписки", "Заказы")
            .forEach { assertFalse(it, ScreenRisk.isRisky(it)) }
    }

    @Test
    fun `long title is not a button`() {
        assertFalse(ScreenRisk.isRisky("Как удалить вирус с телефона", ScreenRisk.ITEM_WORDS))
        assertTrue(ScreenRisk.isRisky("Удалить аккаунт", ScreenRisk.ITEM_WORDS))
        assertFalse(ScreenRisk.isRisky("Как быстро удалить вирус со старого телефона самому"))
    }

    @Test
    fun `enter is risky in a chat and harmless in search`() {
        val chat = listOf(ScreenStep.Open("Telegram"), ScreenStep.Type("привет"), ScreenStep.Submit)
        assertEquals(listOf(ScreenStep.Submit), ScreenRisk.riskySteps(chat))
        val search = listOf(ScreenStep.Type("коты", listOf("Поиск", "Search")), ScreenStep.Submit)
        assertEquals(emptyList<ScreenStep>(), ScreenRisk.riskySteps(search))
        val afterTap = listOf(ScreenStep.Tap(listOf("Поиск")), ScreenStep.Type("коты"), ScreenStep.Submit)
        assertEquals(emptyList<ScreenStep>(), ScreenRisk.riskySteps(afterTap))
    }
}
