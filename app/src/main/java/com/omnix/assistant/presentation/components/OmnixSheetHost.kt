package com.omnix.assistant.presentation.components

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.omnix.assistant.R
import com.omnix.assistant.presentation.design.OmnixMotionTokens
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Место, где живут нижние шторки: над всем приложением и в том же окне.
 *
 * Экран показывает шторку обычным `if (…) OmnixSheet(…)` и так же её убирает. Стандартная шторка
 * исчезала бы вместе с этим `if` за один кадр; здесь её держит хозяин, и она успевает уехать.
 * В одном окне с приложением возможно и второе движение: экран под шторкой отступает вглубь.
 */
@Composable
fun OmnixSheetHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val sheets = remember { OmnixSheets() }
    val covered = sheets.open.any { it.visible }
    StatusIconsOverSheet(covered)
    Box(modifier.drawBehind { if (sheets.depth > 0f) drawRect(Color.Black) }, propagateMinConstraints = true) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val depth = sheets.depth
                    clip = depth > 0f
                    if (!clip) return@graphicsLayer
                    val scale = 1f - RECEDE * depth
                    scaleX = scale
                    scaleY = scale
                    shape = RoundedCornerShape(RECEDED_CORNER * depth)
                }
                // Под шторкой ничего не нажать: TalkBack не должен туда заходить.
                .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier),
            propagateMinConstraints = true
        ) {
            CompositionLocalProvider(LocalOmnixSheets provides sheets, content = content)
        }
        sheets.open.forEach { sheet ->
            key(sheet) { SheetLayer(sheet, onGone = { sheets.open.remove(sheet) }) }
        }
    }
}

/** Под шторкой верх экрана чёрный: тёмные часы и заряд светлой темы на нём пропали бы. */
@Composable
private fun StatusIconsOverSheet(covered: Boolean) {
    val view = LocalView.current
    val lightTheme = OmnixTheme.colors.background.luminance() > 0.5f
    val window = (view.context as? Activity)?.window
    if (!lightTheme || window == null) return
    LaunchedEffect(window, covered) {
        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !covered
    }
}

/** Шторка без разметки внутри: заголовки и отступы даёт [OmnixSheet] или окно подтверждения. */
@Composable
internal fun OmnixSheetSurface(onDismiss: () -> Unit, title: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val sheets = LocalOmnixSheets.current
    if (sheets == null) {
        // Вне приложения (проверка отдельного экрана): шторка открывается прямо на своём месте.
        OmnixSheetHost(Modifier.fillMaxSize()) { OmnixSheetSurface(onDismiss, title, modifier, content) }
        return
    }
    val sheet = remember(sheets) { SheetEntry() }
    val locals = currentCompositionLocalContext
    SideEffect {
        sheet.onDismiss = onDismiss
        sheet.title = title
        sheet.modifier = modifier
        sheet.locals = locals
        sheet.content = content
    }
    DisposableEffect(sheet) {
        sheets.open += sheet
        onDispose { sheet.visible = false }
    }
}

private val LocalOmnixSheets = staticCompositionLocalOf<OmnixSheets?> { null }

@Stable
private class OmnixSheets {
    val open = mutableStateListOf<SheetEntry>()

    /** Насколько приложение отступило вглубь: 0 — на месте, 1 — шторка открыта полностью. */
    val depth: Float get() = (open.maxOfOrNull { it.presence } ?: 0f).coerceIn(0f, 1f)
}

@Stable
private class SheetEntry {
    var onDismiss by mutableStateOf<() -> Unit>({})
    var title by mutableStateOf<String?>(null)
    var modifier by mutableStateOf<Modifier>(Modifier)
    var locals by mutableStateOf<CompositionLocalContext?>(null)
    var content by mutableStateOf<@Composable () -> Unit>({})

    /** false — экран шторку убрал: она доигрывает уход и исчезает. */
    var visible by mutableStateOf(true)
    val shown = Animatable(0f)

    /** На сколько пикселей шторку стянули пальцем вниз от её места. */
    var drag by mutableFloatStateOf(0f)
    var height by mutableFloatStateOf(0f)
    private var settling: Job? = null
    private var throwVelocity = 0f

    val presence: Float get() = shown.value * (1f - if (height > 0f) (drag / height).coerceIn(0f, 1f) else 0f)

    fun pull(delta: Float) {
        settling?.cancel()
        // Выше своего места шторка идёт туго, как резинка.
        drag += if (drag + delta < 0f) delta * RUBBER else delta
    }

    /** Палец отпустили: шторка либо уходит с той же скоростью, либо возвращается. */
    fun release(velocity: Float, scope: CoroutineScope, motion: OmnixMotionTokens) {
        settling?.cancel()
        settling = scope.launch {
            if (sheetShouldClose(drag, height, velocity)) {
                throwVelocity = velocity
                onDismiss()
                val taken = withTimeoutOrNull(OWNER_ANSWER_MS) { snapshotFlow { visible }.first { !it } }
                // Экран оставил шторку открытой: она возвращается на место.
                if (taken != null) return@launch
            }
            animate(drag, 0f, velocity, motion.snappy.spec()) { value, _ -> drag = value }
        }
    }

    suspend fun move(motion: OmnixMotionTokens) {
        if (visible) {
            shown.animateTo(1f, motion.sheet.spec())
        } else {
            val speed = if (height > 0f) -throwVelocity / height else 0f
            shown.animateTo(0f, motion.sheet.spec(SHEET_GONE), speed)
        }
    }
}

/**
 * Закрывать ли шторку, когда палец отпустили. Решает не место пальца, а то, куда шторка долетела бы
 * по инерции: короткий резкий смахивающий жест закрывает, медленное подглядывание возвращает.
 */
internal fun sheetShouldClose(drag: Float, height: Float, velocity: Float): Boolean =
    drag > 0f && height > 0f && drag + velocity * GLIDE_S > height * CLOSE_FRACTION

@Composable
private fun SheetLayer(sheet: SheetEntry, onGone: () -> Unit) {
    val colors = OmnixTheme.colors
    val motion = OmnixTheme.motion
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val closeLabel = stringResource(R.string.omnix_home_error_dismiss)
    LaunchedEffect(sheet.visible) {
        // Клавиатура чата осталась бы поверх шторки; своё поле шторка фокусирует сама.
        if (sheet.visible) focus.clearFocus()
        sheet.move(motion)
        if (!sheet.visible) onGone()
    }
    BackHandler(enabled = sheet.visible) { sheet.onDismiss() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(colors.scrim, alpha = sheet.presence.coerceIn(0f, 1f)) }
                .then(
                    if (sheet.visible) {
                        Modifier
                            .clickable(remember { MutableInteractionSource() }, indication = null) { sheet.onDismiss() }
                            .semantics { contentDescription = closeLabel }
                    } else {
                        Modifier
                    }
                )
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.BottomCenter
        ) {
            SheetPanel(sheet, scope, motion)
        }
    }
}

@Composable
private fun SheetPanel(sheet: SheetEntry, scope: CoroutineScope, motion: OmnixMotionTokens) {
    val colors = OmnixTheme.colors
    val corner = OmnixTheme.radius.large
    val scroll = remember(sheet, scope, motion) { SheetScroll(sheet, scope, motion) }
    Column(
        modifier = Modifier
            .widthIn(max = MAX_WIDTH)
            .fillMaxWidth()
            .onSizeChanged { sheet.height = it.height.toFloat() }
            .graphicsLayer { translationY = (1f - sheet.shown.value) * size.height + sheet.drag }
            // Пружина и «резинка» приподнимают шторку: под ней тот же цвет, а не просвет.
            .drawBehind { drawRect(colors.surfaceElevated, Offset(0f, size.height), Size(size.width, TAIL.toPx())) }
            .clip(RoundedCornerShape(topStart = corner, topEnd = corner))
            .background(colors.surfaceElevated)
            .nestedScroll(scroll)
            .draggable(
                state = rememberDraggableState { sheet.pull(it) },
                orientation = Orientation.Vertical,
                enabled = sheet.visible,
                onDragStopped = { velocity -> sheet.release(velocity, scope, motion) }
            )
            .deafWhen { !sheet.visible }
            .then(
                if (sheet.visible) {
                    Modifier.semantics {
                        sheet.title?.let { paneTitle = it }
                        dismiss { sheet.onDismiss(); true }
                    }
                } else {
                    Modifier.clearAndSetSemantics {}
                }
            )
            .then(sheet.modifier),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .padding(top = 12.dp, bottom = 4.dp)
                .width(36.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(colors.textDisabled)
        )
        sheet.locals?.let { locals ->
            CompositionLocalProvider(locals) {
                CompositionLocalProvider(LocalContentColor provides colors.textPrimary, content = sheet.content)
            }
        }
    }
}

/** Список внутри шторки прокручен до начала — дальше палец тянет саму шторку; обратно — сначала шторка, потом список. */
private class SheetScroll(
    private val sheet: SheetEntry,
    private val scope: CoroutineScope,
    private val motion: OmnixMotionTokens
) : NestedScrollConnection {

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (sheet.drag <= 0f || available.y >= 0f) return Offset.Zero
        val taken = maxOf(available.y, -sheet.drag)
        sheet.pull(taken)
        return Offset(0f, taken)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.Drag || available.y <= 0f) return Offset.Zero
        sheet.pull(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (sheet.drag <= 0f) return Velocity.Zero
        sheet.release(available.y, scope, motion)
        return available
    }
}

/** Уезжающая шторка не принимает нажатия: второе касание «Удалить» не должно сработать ещё раз. */
private fun Modifier.deafWhen(closed: () -> Boolean): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (closed()) event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

private const val RECEDE = 0.05f
private const val RUBBER = 0.2f
private const val GLIDE_S = 0.18f
private const val CLOSE_FRACTION = 0.4f
private const val OWNER_ANSWER_MS = 400L

/** Меньше этой доли высоты шторки за краем экрана уже не видно. */
private const val SHEET_GONE = 0.002f
private val RECEDED_CORNER = 28.dp
private val MAX_WIDTH = 640.dp
private val TAIL = 160.dp
