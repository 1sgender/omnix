package com.omnix.assistant.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.omnix.assistant.agent.media.player.MusicPlayerState
import com.omnix.assistant.agent.media.player.MusicTrack
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.presentation.chat.ChatUiState
import com.omnix.assistant.presentation.chat.DictationControls
import com.omnix.assistant.presentation.chat.DictationPhase
import com.omnix.assistant.presentation.chat.OmnixChatScreen
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetHost
import com.omnix.assistant.presentation.design.LocalOmnixMotion
import com.omnix.assistant.presentation.design.LocalReducedMotion
import com.omnix.assistant.presentation.design.OmnixAppearance
import com.omnix.assistant.presentation.design.OmnixMotion
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.home.HomeNotice
import com.omnix.assistant.presentation.home.HomeScreen
import com.omnix.assistant.presentation.home.MusicFullPlayer
import com.omnix.assistant.presentation.navigation.OmnixDestination
import com.omnix.assistant.presentation.navigation.OmnixNavigationBar
import com.omnix.assistant.presentation.navigation.enter
import com.omnix.assistant.presentation.navigation.exit
import com.omnix.assistant.presentation.navigation.screenMove
import com.omnix.assistant.presentation.settings.OmnixToggleRow
import com.omnix.assistant.presentation.state.OmnixUiState
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Снимает движения приложения по кадрам: лента кадров каждого движения лежит в артефакте CI
 * android-api34-instrumentation, папка motion. Часы ведёт тест, поэтому кадры не зависят от
 * скорости эмулятора.
 *
 * Проверяется, что движение есть (между началом и концом стоят промежуточные кадры), а при
 * «Убрать анимацию» в настройках телефона его нет.
 */
@RunWith(AndroidJUnit4::class)
class MotionFilmTest {

    @get:Rule
    val compose = createComposeRule()

    private val output: File? = InstrumentationRegistry.getArguments()
        .getString("additionalTestOutputDir")
        ?.let { File(it, "motion").apply { mkdirs() } }

    private val now = System.currentTimeMillis()

    @Test
    fun sheetRisesOverTheScreenAndGoesDown() {
        var open by mutableStateOf(false)
        show { SheetScene(open) }
        film("sheet_open") { open = true }
        film("sheet_close") { open = false }
    }

    @Test
    fun screensSlideInTheDirectionOfTheWay() {
        var route by mutableStateOf(OmnixDestination.Me.route)
        var pop by mutableStateOf(false)
        show { ScreensScene(route, pop) }
        film("screen_push") { route = OmnixDestination.Reminders.route }
        film("screen_back") {
            pop = true
            route = OmnixDestination.Me.route
        }
    }

    @Test
    fun tabIndicatorSlides() {
        var tab by mutableStateOf<OmnixDestination>(OmnixDestination.Home)
        show {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                OmnixNavigationBar(currentTab = tab, onNavigate = {})
            }
        }
        film("tabs") { tab = OmnixDestination.Me }
    }

    @Test
    fun messagesArriveInTheChat() {
        var state by mutableStateOf(ChatUiState(messages = history, currentConversationId = 1))
        show { Chat(state) }
        film("chat_question") {
            state = state.copy(
                messages = history + Message(id = 3, role = MessageRole.USER, text = "А что взять с собой?", timestamp = now),
                isSending = true,
                sendingConversationId = 1
            )
        }
        film("chat_answer") {
            val answer = "Лёгкую куртку: вечером станет прохладно, до двенадцати градусов."
            state = state.copy(
                messages = state.messages + Message(id = 4, role = MessageRole.ASSISTANT, text = answer, timestamp = now + 1),
                isSending = false,
                sendingConversationId = null
            )
        }
        film("chat_drawer") { state = state.copy(showHistory = true) }
    }

    @Test
    fun voiceFillsTheChatField() {
        var state by mutableStateOf(ChatUiState(messages = history, currentConversationId = 1))
        var moment = 0
        show { Chat(state, voice = { 0.5f * abs(sin(++moment * 0.3f)) }) }
        film("dictation_start") { state = state.copy(dictation = DictationPhase.LISTENING) }
        film("dictation_words") { state = state.copy(inputText = "Напомни завтра утром купить молоко и позвонить в аптеку") }
        film("dictation_done") { state = state.copy(dictation = DictationPhase.OFF) }
    }

    @Test
    fun switchAndNoticeMove() {
        var on by mutableStateOf(false)
        var notice by mutableStateOf<HomeNotice?>(null)
        show {
            Column(Modifier.fillMaxSize()) {
                OmnixToggleRow(title = "Слушать в фоне", checked = on, onCheckedChange = {})
                HomeScreen(state = OmnixUiState(), modifier = Modifier.weight(1f).padding(bottom = 80.dp), notice = notice)
            }
        }
        film("switch") { on = true }
        film("home_notice") { notice = HomeNotice("Верните память из копии.", "Вернуть", onAction = {}, onDismiss = {}) }
    }

    @Test
    fun nextTrackPushesTheCover() {
        val queue = List(4) { MusicTrack(id = "${it + 1}", title = "Песня ${it + 1}", artists = listOf("Артист"), durationMs = 200_000, coverUrl = null) }
        var state by mutableStateOf(MusicPlayerState(active = true, playing = true, track = queue[0], queue = queue, index = 0, durationMs = 200_000))
        show {
            MusicFullPlayer(
                state = state,
                positionMs = { 60_000 },
                onToggle = {},
                onNext = {},
                onPrevious = {},
                onSeek = {},
                onPlayAt = {},
                onStop = {},
                onCollapse = {}
            )
        }
        film("player_next") { state = state.copy(track = queue[1], index = 1) }
        film("player_pause") { state = state.copy(playing = false) }
    }

    @Test
    fun removedAnimationsShowTheResultAtOnce() {
        var open by mutableStateOf(false)
        show(reduced = true) { SheetScene(open) }
        val frames = shoot { open = true }
        assertTrue("Шторка движется при «Убрать анимацию»", frames[2].sameAs(frames.last()))
    }

    @Composable
    private fun SheetScene(open: Boolean) {
        Page("Напоминания")
        if (open) {
            OmnixSheet(onDismiss = {}, title = "Удалить напоминание?", message = "Позвонить в аптеку, завтра в 10:00") {
                OmnixToggleRow(title = "Больше не спрашивать", checked = false, onCheckedChange = {})
            }
        }
    }

    @Composable
    private fun ScreensScene(route: String, pop: Boolean) {
        val motion = OmnixTheme.motion
        AnimatedContent(
            targetState = route,
            transitionSpec = {
                val move = screenMove(initialState, targetState, pop)
                (move.enter(motion) togetherWith move.exit(motion)).apply { targetContentZIndex = if (pop) -1f else 0f }
            },
            label = "screens"
        ) { shown -> Page(if (shown == OmnixDestination.Me.route) "Я" else "Напоминания") }
    }

    @Composable
    private fun Page(title: String) {
        Column(Modifier.fillMaxSize().background(OmnixTheme.colors.background).padding(20.dp)) {
            repeat(ROWS) { OmnixToggleRow(title = "$title ${it + 1}", subtitle = "Строка экрана", checked = it % 2 == 0, onCheckedChange = {}) }
        }
    }

    @Composable
    private fun Chat(state: ChatUiState, voice: () -> Float = { 0f }) {
        OmnixChatScreen(
            state = state,
            isOnline = true,
            onInputChange = {},
            onSend = {},
            onConfirm = {},
            onCancel = {},
            onNewChat = {},
            onOpenHistory = {},
            onCloseHistory = {},
            onOpenConversation = {},
            onDeleteConversation = {},
            onAllowCloud = {},
            onKeepLocal = {},
            dictation = DictationControls(level = voice)
        )
    }

    private val history = listOf(
        Message(id = 1, role = MessageRole.USER, text = "Какая завтра погода?", timestamp = now - 2_000),
        Message(id = 2, role = MessageRole.ASSISTANT, text = "Днём до двадцати градусов, без дождя.", timestamp = now - 1_000)
    )

    /** На эмуляторе CI анимации выключены в настройках: движение здесь включается явно. */
    private fun show(reduced: Boolean = false, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            OmnixTheme(OmnixAppearance.Dark) {
                CompositionLocalProvider(
                    LocalOmnixMotion provides if (reduced) OmnixMotion.reduced() else OmnixMotion,
                    LocalReducedMotion provides reduced
                ) {
                    OmnixSheetHost(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().background(OmnixTheme.colors.background)) { content() }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(SETTLE_MS)
    }

    private fun film(name: String, act: () -> Unit) {
        val frames = shoot(act)
        save(name, frames)
        assertFalse("$name: экран не изменился", frames.first().sameAs(frames.last()))
        assertTrue("$name: нет промежуточных кадров", frames.drop(1).dropLast(1).any { !it.sameAs(frames.first()) && !it.sameAs(frames.last()) })
    }

    /** Кадр до действия, кадры по [TIMES_MS] после него и последний, когда всё встало. */
    private fun shoot(act: () -> Unit): List<Bitmap> {
        val frames = mutableListOf(frame())
        compose.runOnUiThread(act)
        compose.waitForIdle()
        var passed = 0L
        for (time in TIMES_MS) {
            compose.mainClock.advanceTimeBy(time - passed)
            passed = time
            frames += frame()
        }
        return frames
    }

    private fun frame(): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)

    private fun save(name: String, frames: List<Bitmap>) {
        val dir = output ?: return
        val height = frames.first().height * FRAME_WIDTH / frames.first().width
        val strip = Bitmap.createBitmap(frames.size * (FRAME_WIDTH + GAP), height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(strip)
        frames.forEachIndexed { index, frame ->
            val left = index * (FRAME_WIDTH + GAP)
            canvas.drawBitmap(frame, null, Rect(left, 0, left + FRAME_WIDTH, height), null)
        }
        File(dir, "$name.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val ROWS = 8
        const val SETTLE_MS = 1_500L
        const val FRAME_WIDTH = 300
        const val GAP = 12
        val TIMES_MS = listOf(48L, 96L, 160L, 240L, 340L, 480L, 2_000L)
    }
}
