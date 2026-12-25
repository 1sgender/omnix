package com.omnix.assistant.agent.tools.accessibility.screen

import com.omnix.assistant.agent.tools.accessibility.BlockedReason
import com.omnix.assistant.agent.tools.accessibility.PolicyDecision
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenRunResult.Reason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TreeMap

/** Приложение на экране, где всё происходит с задержкой, как на настоящем телефоне. */
private class FakePhone(vararg start: ScreenElement) : ScreenPort {
    var now = 0L
    var view: ScreenView = ScreenView.Ready(start.toList())
    val done = mutableListOf<String>()
    var onTap: (ScreenElement) -> Boolean = { true }
    var onType: (String) -> Unit = {}
    var onSubmit: () -> Unit = {}
    var onScroll: (Boolean) -> Boolean = { false }
    var opening: Opening = Opening.Opened(searched = false)
    var whileWaiting: () -> Unit = {}
    private val later = TreeMap<Long, ScreenView>()

    fun after(ms: Long, vararg elements: ScreenElement) {
        later[now + ms] = ScreenView.Ready(elements.toList())
    }

    override fun look(): ScreenView = view

    override suspend fun tap(element: ScreenElement): Boolean {
        val taken = onTap(element)
        if (taken) done += "tap ${element.label}"
        return taken
    }

    override fun type(element: ScreenElement, text: String): Boolean {
        done += "type $text > ${element.hint}"
        onType(text)
        return true
    }

    override fun submit(element: ScreenElement): Boolean {
        done += "enter"
        onSubmit()
        return true
    }

    override fun scroll(down: Boolean): Boolean = onScroll(down)

    override fun press(step: ScreenStep): Boolean {
        done += step.toString()
        return true
    }

    override suspend fun open(step: ScreenStep.Open): Opening {
        done += "open ${step.app}"
        return opening
    }

    override suspend fun awaitChange(maxMs: Long) {
        whileWaiting()
        val next = later.firstEntry()
        if (next != null && next.key <= now + maxMs) {
            now = next.key
            view = next.value
            later.pollFirstEntry()
        } else {
            now += maxMs
        }
    }
}

private var number = 0

private fun button(text: String, top: Int = 0, description: String = "") =
    ScreenElement(index = number++, text = text, description = description, clickable = true, box = ScreenBox(0, top, 300, top + 80))

private fun words(text: String, top: Int = 0) =
    ScreenElement(index = number++, text = text, box = ScreenBox(20, top + 10, 280, top + 40))

private fun field(hint: String, focused: Boolean = false, password: Boolean = false) =
    ScreenElement(index = number++, hint = hint, clickable = true, editable = true, focused = focused, password = password, box = ScreenBox(0, 0, 900, 90))

private fun item(text: String, top: Int, list: Int = 1) =
    ScreenElement(index = number++, text = text, clickable = true, list = list, box = ScreenBox(0, top, 1000, top + 200))

class ScreenRunnerTest {
    private val progress = ScreenProgress()

    private fun FakePhone.run(vararg steps: ScreenStep): ScreenRunResult =
        runBlocking { ScreenRunner(this@run, progress) { now }.run(steps.toList()) }

    private fun ScreenRunResult.reason(): Reason = (this as ScreenRunResult.Stopped).reason

    @Test
    fun `search link opens the app and the first video is tapped as soon as the list is still`() {
        val phone = FakePhone(button("Сообщения"))
        phone.opening = Opening.Opened(searched = true)
        phone.after(700, item("Реклама", 100), item("Коты падают", 300), item("Котята", 500))

        val result = phone.run(ScreenStep.Open("YouTube", "смешные коты"), ScreenStep.Pick(1))

        assertTrue(result is ScreenRunResult.Done)
        assertEquals(listOf("open YouTube", "tap Коты падают"), phone.done)
        assertTrue("долго: ${phone.now}", phone.now <= 700 + 400 + 600)
    }

    @Test
    fun `app without a search link is searched through its own search field`() {
        val phone = FakePhone(button("Главная"), button("", description = "Поиск"))
        phone.onTap = { phone.after(300, field("Найти музыку", focused = true)); true }

        val result = phone.run(ScreenStep.Open("Spotify", "queen"))

        assertTrue(result is ScreenRunResult.Done)
        assertEquals(listOf("open Spotify", "tap Поиск", "type queen > Найти музыку", "enter"), phone.done)
    }

    @Test
    fun `a drawn search box behind the magnifier is opened too`() {
        val phone = FakePhone(button("Поиск", top = 900))
        phone.onTap = { tapped ->
            if (tapped.box.top == 900) phone.after(200, button("Поиск", top = 900), button("Поиск музыки", top = 100))
            else phone.after(200, field("Исполнитель или трек", focused = true))
            true
        }

        val result = phone.run(ScreenStep.Type("queen", listOf("Поиск")), ScreenStep.Submit)

        assertTrue("$result", result is ScreenRunResult.Done)
        assertEquals(listOf("tap Поиск", "tap Поиск музыки", "type queen > Исполнитель или трек", "enter"), phone.done)
    }

    @Test
    fun `suggestions left on screen are not mistaken for results`() {
        val suggestions = arrayOf(item("коты приколы", 100, list = 5), item("коты 2026", 300, list = 5))
        val phone = FakePhone(field("Поиск", focused = true))
        phone.onType = { phone.after(100, field("Поиск", focused = true), *suggestions) }
        phone.onSubmit = { phone.after(900, item("Видео про котов", 100), item("Ещё видео", 300)) }

        phone.run(ScreenStep.Type("коты", listOf("Поиск")), ScreenStep.Submit, ScreenStep.Pick(1))

        assertEquals("tap Видео про котов", phone.done.last())
    }

    @Test
    fun `query meant for search is never typed into an open chat`() {
        val phone = FakePhone(field("Сообщение", focused = true), button("", description = "Отправить"))

        val result = phone.run(ScreenStep.Type("ufc", listOf("Поиск", "Search")), ScreenStep.Submit)

        assertEquals(Reason.NoField, result.reason())
        assertEquals(emptyList<String>(), phone.done)
    }

    @Test
    fun `harmless request stops when the real button deletes`() {
        val phone = FakePhone(button("Продолжить", description = "Удалить аккаунт"))

        val result = phone.run(ScreenStep.Tap(listOf("Продолжить")))

        assertEquals(Reason.NeedsPerson("Удалить аккаунт"), result.reason())
        assertEquals(emptyList<String>(), phone.done)
    }

    @Test
    fun `ok under a dangerous question is left to the person`() {
        val phone = FakePhone(words("Удалить чат безвозвратно?"), button("ОК", top = 200))
        assertEquals(Reason.NeedsPerson("ОК"), phone.run(ScreenStep.Tap(listOf("ОК"))).reason())

        val calm = FakePhone(words("Готово, всё сохранено"), button("ОК", top = 200))
        assertTrue(calm.run(ScreenStep.Tap(listOf("ОК"))) is ScreenRunResult.Done)
    }

    @Test
    fun `agreed button is tapped but a button with a price is not`() {
        val agreed = FakePhone(button("Купить"))
        assertTrue(agreed.run(ScreenStep.Tap(listOf("Купить"))) is ScreenRunResult.Done)

        val priced = FakePhone(button("Купить за 990 ₽"))
        assertEquals(Reason.NeedsPerson("Купить за 990 ₽"), priced.run(ScreenStep.Tap(listOf("Купить"))).reason())
    }

    @Test
    fun `password field is left to the person`() {
        val phone = FakePhone(field("Пароль", focused = true, password = true))
        assertEquals(Reason.Password, phone.run(ScreenStep.Type("1234")).reason())
        assertEquals(emptyList<String>(), phone.done)
    }

    @Test
    fun `touch of the person stops the work`() {
        val phone = FakePhone(button("Настройки"))
        phone.onTap = { phone.whileWaiting = progress::onUserTouch; true }

        val result = phone.run(ScreenStep.Tap(listOf("Настройки")), ScreenStep.Tap(listOf("Звук")), ScreenStep.Back)

        assertEquals(ScreenRunResult.Stopped(1, Reason.Interrupted), result)
        assertEquals(listOf("tap Настройки"), phone.done)
        assertEquals(null, progress.step.value)
    }

    @Test
    fun `protected app is not touched`() {
        val phone = FakePhone()
        val blocked = PolicyDecision.Blocked(BlockedReason.SENSITIVE_CATEGORY, "com.bank")
        phone.view = ScreenView.Blocked(blocked)
        assertEquals(Reason.Private(blocked), phone.run(ScreenStep.Tap(listOf("Войти"))).reason())
    }

    @Test
    fun `button below the fold is found by scrolling`() {
        val phone = FakePhone(button("Аккаунт"))
        phone.onScroll = { phone.after(100, button("О приложении")); true }
        assertTrue(phone.run(ScreenStep.Tap(listOf("О приложении"))) is ScreenRunResult.Done)
        assertEquals(listOf("tap О приложении"), phone.done)
    }

    @Test
    fun `scrolling to the end is not an error but an unscrollable screen is`() {
        var left = 2
        val phone = FakePhone()
        phone.onScroll = { left-- > 0 }
        assertTrue(phone.run(ScreenStep.Scroll(down = true, times = 5)) is ScreenRunResult.Done)
        assertEquals(Reason.NothingToScroll, FakePhone().run(ScreenStep.Scroll(down = true)).reason())
    }

    @Test
    fun `button redrawn right before the tap is found again`() {
        val phone = FakePhone(button("Далее"))
        var attempts = 0
        phone.onTap = { ++attempts == 2 }
        assertTrue(phone.run(ScreenStep.Tap(listOf("Далее"))) is ScreenRunResult.Done)
        assertEquals(2, attempts)
    }

    @Test
    fun `missing button is reported quickly and by name`() {
        val phone = FakePhone(button("Главная"))
        assertEquals(Reason.NotFound("Профиль"), phone.run(ScreenStep.Tap(listOf("Профиль", "Profile"))).reason())
        assertTrue(phone.now <= 1_500)
        assertEquals(Reason.NoItem(3), FakePhone(item("Один", 0)).run(ScreenStep.Pick(3)).reason())
    }
}
