package com.omnix.assistant.screen

import android.app.UiAutomation
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.WindowInsets
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.omnix.assistant.OmnixApplication
import com.omnix.assistant.agent.apps.AppResolver
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import com.omnix.assistant.agent.tools.accessibility.screen.AccessibilityScreenPort
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenHands
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.agent.tools.device.OpenAppTool
import com.omnix.assistant.core.permission.OmnixOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Руки OMNIX на экране: тот же состав, что собирает Hilt. */
internal fun screenHands(app: OmnixApplication): ScreenHands {
    val openApp = OpenAppTool(app, AppResolver(app, SemanticTextMatcher()))
    return ScreenHands(app, AccessibilityScreenPort(openApp), app.screenProgress)
}

/**
 * OMNIX поверх другого приложения по-настоящему: служба специальных возможностей включена, рядом стоит
 * чужое приложение ([DemoAppActivity]), капсула рисуется над ним.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class OverAppsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OmnixApplication
    private val hands = screenHands(app)

    /** Без этого флага проверка сама выключает все службы специальных возможностей. */
    private val automation: UiAutomation
        get() = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    /** Папка, которую Gradle сам забирает с устройства после прогона. */
    private val output: File? = InstrumentationRegistry.getArguments()
        .getString("additionalTestOutputDir")
        ?.let { File(it, "screens").apply { mkdirs() } }

    @Before
    fun turnServiceOn() {
        val service = ComponentName(app, OmnixAccessibilityService::class.java).flattenToString()
        shell("settings put secure enabled_accessibility_services $service")
        shell("settings put secure accessibility_enabled 1")
        waitFor("служба не включилась") { OmnixAccessibilityService.isServiceRunning() }
        goHome()
    }

    @After
    fun turnServiceOff() {
        goHome()
        shell("settings delete secure enabled_accessibility_services")
        shell("settings put secure accessibility_enabled 0")
        waitFor("служба не выключилась") { !OmnixAccessibilityService.isServiceRunning() }
    }

    @Test
    fun findsAndPlaysInAnotherAppUnderTheCapsule() = runBlocking {
        val run = async(Dispatchers.Default) {
            hands.run(listOf(ScreenStep.Open(DEMO, "коты"), ScreenStep.Pick(1)))
        }
        // Только капсула: пока проверка читает чужой экран, OMNIX успевает пройти оба шага.
        var capsule: Rect? = null
        waitFor("капсула не появилась") { OmnixOverlay.bounds.also { capsule = it } != null }
        assertTrue("капсула закрыла часы", (capsule?.top ?: 0) >= statusBarHeight())
        delay(OPENING_MS)
        save("44_over_app_working")

        val result = run.await()

        assertEquals(result.summary, ToolExecutionStatus.SUCCESS, result.status)
        waitFor("открылось не первое видео") { sees("Играет: коты, видео 1") }
        waitFor("капсула осталась на экране") { OmnixOverlay.bounds == null }
        save("45_over_app_done")
        output?.let { File(it, "over_apps.txt").writeText("${result.summary} ${result.data}\n") }
        Unit
    }

    /** «Меню» нарисовано без роли кнопки, а капсула стоит прямо над ним: нажать нужно пальцем и не в себя. */
    @Test
    fun pressesADrawnButtonUnderItsOwnCapsule() = runBlocking {
        val result = hands.run(listOf(ScreenStep.Open(DEMO), ScreenStep.Tap(listOf("Меню"))))

        assertEquals(result.summary, ToolExecutionStatus.SUCCESS, result.status)
        waitFor("меню не открылось") { sees("Меню открыто") }
    }

    @Test
    fun leavesHiddenDeletionToThePerson() = runBlocking {
        val result = hands.run(listOf(ScreenStep.Open(DEMO), ScreenStep.Tap(listOf("Продолжить"))))

        assertEquals(result.summary, ToolExecutionStatus.USER_ACTION_REQUIRED, result.status)
        assertEquals("SCREEN_NEEDS_PERSON", result.error)
        // Окно приложения становится активным чуть позже, чем OMNIX его прочитал.
        waitFor("приложения нет на экране") { sees("Главная") || sees("Удалено") }
        assertFalse("удаление нажато", sees("Удалено"))
    }

    @Test
    fun stopsAsSoonAsTheScreenIsTouched() = runBlocking {
        val screen = touchscreen()
        assumeTrue("до сенсора не добраться", screen != null)
        val run = async(Dispatchers.Default) {
            hands.run(listOf(ScreenStep.Open(DEMO), ScreenStep.Tap(listOf("Погода"))))
        }
        waitFor("капсула не появилась") { OmnixOverlay.bounds != null && sees("Главная") }

        screen?.touchMiddle()

        assertEquals("STOPPED_BY_USER", run.await().error)
    }

    /** Сенсор эмулятора: касание через него для Android — палец, а `input tap` — программа. */
    private inner class Touchscreen(private val path: String, private val width: Int, private val height: Int) {
        fun touchMiddle() {
            send(ABS, "47 0", "57 7", "53 ${width / 2}", "54 ${height / 2}", "58 100")
            send(KEY, "330 1")
            send(SYNC, "0 0")
            send(ABS, "57 $NOTHING")
            send(KEY, "330 0")
            send(SYNC, "0 0")
        }

        private fun send(type: Int, vararg events: String) = events.forEach { shell("su 0 sendevent $path $type $it") }
    }

    private fun touchscreen(): Touchscreen? {
        val device = runCatching { shell("su 0 getevent -lp") }.getOrDefault("")
            .split("add device").firstOrNull { "multi_touch_1\"" in it } ?: return null
        fun find(pattern: String) = Regex(pattern).find(device)?.groupValues?.last()
        return Touchscreen(
            path = find("/dev/input/event\\d+") ?: return null,
            width = find("ABS_MT_POSITION_X.*max (\\d+)")?.toInt() ?: return null,
            height = find("ABS_MT_POSITION_Y.*max (\\d+)")?.toInt() ?: return null
        )
    }

    /**
     * Не кнопкой «Домой»: её Android разбирает уже после ответа, и главный экран закрывал приложение,
     * которое OMNIX успел открыть. Здесь к ответу главный экран уже поставлен наверх.
     */
    private fun goHome() {
        shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")
    }

    private fun statusBarHeight(): Int = app.getSystemService(WindowManager::class.java)
        .currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top

    private fun sees(text: String): Boolean =
        automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty().isNotEmpty()

    private fun waitFor(problem: String, done: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        while (!done()) {
            assertTrue(problem, SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(POLL_MS)
        }
    }

    /** Возвращается, когда команда закончилась, а не когда началась. */
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun save(name: String) {
        val dir = output ?: return
        val shot = automation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        /** Название приложения из манифеста тестов. */
        const val DEMO = "Пробный каталог"

        /** Капсула появляется раньше приложения; для снимка нужны оба. */
        const val OPENING_MS = 900L
        const val POLL_MS = 50L
        const val WAIT_MS = 15_000L

        /** Виды событий сенсора в Linux; [NOTHING] — палец убран (−1). */
        const val SYNC = 0
        const val KEY = 1
        const val ABS = 3
        const val NOTHING = 4_294_967_295L
    }
}
