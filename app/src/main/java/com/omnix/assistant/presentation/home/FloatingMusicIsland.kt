package com.omnix.assistant.presentation.home

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.media.player.MusicScreenRequest
import com.omnix.assistant.presentation.components.omnixPressScale
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Мини-плеер «остров» поверх всех экранов (владелец 13.12, вариант В): капсулу можно
 * таскать пальцем куда угодно; отпустил у края экрана — она сворачивается в пузырь
 * с обложкой и кольцом прогресса и ничего не закрывает; вытянул пузырь от края —
 * снова капсула. Высота, сторона и свёрнутость запоминаются. Нажатие — полноэкранный плеер.
 */
@Composable
fun FloatingMusicIsland() {
    val viewModel: MusicMiniPlayerViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val fullScreen by MusicScreenRequest.open.collectAsState()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val motion = OmnixTheme.motion

    var collapsed by remember { mutableStateOf(prefs.getBoolean(KEY_COLLAPSED, false)) }
    var onRight by remember { mutableStateOf(prefs.getBoolean(KEY_RIGHT, true)) }

    AnimatedVisibility(
        visible = state.active && !fullScreen,
        enter = fadeIn(tween(motion.contentFadeMs)) + slideInVertically(motion.arrive.spec(IntOffset.VisibilityThreshold)) { it / RISES_FROM },
        exit = fadeOut(tween(motion.contentFadeMs)) + slideOutVertically(motion.smooth.spec(IntOffset.VisibilityThreshold)) { it / RISES_FROM }
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = SIDE_GAP, vertical = 8.dp)
        ) {
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val capsulePx = with(density) { PANEL_HEIGHT.toPx() }
            val bubblePx = with(density) { BUBBLE.toPx() }
            val islandHeightPx = if (collapsed) bubblePx else capsulePx
            val islandWidthPx = if (collapsed) bubblePx else widthPx
            // По умолчанию — над нижней панелью вкладок.
            val defaultY = heightPx - capsulePx - with(density) { DEFAULT_BOTTOM.toPx() }
            val x = remember { Animatable(0f) }
            val y = remember { Animatable(prefs.getFloat(KEY_Y, -1f).takeIf { it >= 0f } ?: defaultY) }

            fun restX(collapsedNow: Boolean, right: Boolean): Float =
                if (!collapsedNow) 0f else if (right) widthPx - bubblePx else 0f

            LaunchedEffect(widthPx, collapsed, onRight) {
                x.animateTo(restX(collapsed, onRight), motion.bouncy.spec())
            }

            fun settle() {
                val centerX = x.value + islandWidthPx / 2f
                // Капсулу отвели в сторону — пузырь у этого края; пузырь вытянули к середине — снова капсула.
                val nowCollapsed = if (collapsed) {
                    !(centerX > widthPx * EXPAND_ZONE_START && centerX < widthPx * (1f - EXPAND_ZONE_START))
                } else {
                    kotlin.math.abs(x.value) > widthPx * COLLAPSE_SHIFT
                }
                val right = if (collapsed) centerX > widthPx / 2f else x.value >= 0f
                val maxY = heightPx - (if (nowCollapsed) bubblePx else capsulePx)
                collapsed = nowCollapsed
                onRight = right
                scope.launch {
                    x.animateTo(restX(nowCollapsed, right), motion.bouncy.spec())
                }
                scope.launch {
                    y.animateTo(y.value.coerceIn(0f, maxY), motion.snappy.spec())
                    prefs.edit()
                        .putFloat(KEY_Y, y.value)
                        .putBoolean(KEY_COLLAPSED, nowCollapsed)
                        .putBoolean(KEY_RIGHT, right)
                        .apply()
                }
            }

            val width by animateDpAsState(if (collapsed) BUBBLE else maxWidth, motion.snappy.spec(Dp.VisibilityThreshold), label = "islandWidth")
            val height by animateDpAsState(if (collapsed) BUBBLE else PANEL_HEIGHT, motion.snappy.spec(Dp.VisibilityThreshold), label = "islandHeight")
            Box(
                modifier = Modifier
                    .offset { IntOffset(x.value.roundToInt(), y.value.roundToInt()) }
                    .width(width)
                    .height(height)
                    .pointerInput(collapsed, widthPx, heightPx) {
                        detectDragGestures(
                            onDragEnd = { settle() },
                            onDragCancel = { settle() },
                            onDrag = { change, drag ->
                                change.consume()
                                scope.launch {
                                    x.snapTo((x.value + drag.x).coerceIn(-islandWidthPx * 0.3f, widthPx - islandWidthPx * 0.7f))
                                    y.snapTo((y.value + drag.y).coerceIn(0f, heightPx - islandHeightPx))
                                }
                            }
                        )
                    }
            ) {
                Crossfade(collapsed, animationSpec = tween(motion.contentFadeMs), label = "islandShape") { bubble ->
                    if (bubble) {
                        MusicBubble(
                            cover = remember(state.cover) { state.cover?.asImageBitmap() },
                            playing = state.playing,
                            durationMs = state.durationMs,
                            positionMs = viewModel::positionMs,
                            trackKey = state.track?.id,
                            onTap = viewModel::expand
                        )
                    } else {
                        MusicMiniPlayer(
                            state = state,
                            onToggle = viewModel::toggle,
                            onNext = viewModel::next,
                            onStop = viewModel::stop,
                            onPrevious = viewModel::previous,
                            onExpand = viewModel::expand
                        )
                    }
                }
            }
        }
    }
}

/** Пузырь: круглая обложка, по краю — кольцо прогресса трека; на паузе кольцо бледнеет. */
@Composable
private fun MusicBubble(
    cover: ImageBitmap?,
    playing: Boolean,
    durationMs: Long,
    positionMs: () -> Long,
    trackKey: String?,
    onTap: () -> Unit
) {
    val colors = OmnixTheme.colors
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(trackKey, playing, durationMs) {
        while (true) {
            progress = if (durationMs > 0) (positionMs().toFloat() / durationMs).coerceIn(0f, 1f) else 0f
            delay(1_000L)
        }
    }
    val label = stringResource(R.string.music_now_playing_label)
    val touch = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .omnixPressScale(touch, 0.9f)
            .size(BUBBLE)
            .shadow(16.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(CircleShape)
            .background(colors.surfaceElevated)
            .clickable(touch, LocalIndication.current, role = Role.Button, onClickLabel = label, onClick = onTap),
        contentAlignment = Alignment.Center
    ) {
        val inner = BUBBLE - RING * 2 - 3.dp
        Box(
            Modifier
                .size(inner)
                .clip(CircleShape)
                .background(colors.accentBrandSoft),
            contentAlignment = Alignment.Center
        ) {
            if (cover != null) {
                Image(bitmap = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        val track = colors.textPrimary.copy(alpha = 0.16f)
        val fill = if (playing) colors.textPrimary else colors.textSecondary
        Canvas(Modifier.fillMaxSize()) {
            val stroke = RING.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            drawArc(fill, -90f, 360f * progress, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}

private val BUBBLE = 60.dp
private val RING = 3.dp
private val SIDE_GAP = 12.dp
private val DEFAULT_BOTTOM = 96.dp
private const val RISES_FROM = 8
private const val COLLAPSE_SHIFT = 0.16f
private const val EXPAND_ZONE_START = 0.3f
private const val PREFS = "omnix_music_island"
private const val KEY_Y = "y"
private const val KEY_COLLAPSED = "collapsed"
private const val KEY_RIGHT = "right"
