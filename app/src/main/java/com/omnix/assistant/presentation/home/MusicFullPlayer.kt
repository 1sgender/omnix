package com.omnix.assistant.presentation.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.media.hinlen.HlPlayerState
import com.omnix.assistant.agent.media.hinlen.HlTrack
import com.omnix.assistant.agent.media.hinlen.MusicScreenRequest
import com.omnix.assistant.presentation.components.OmnixChevronDownLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixNextFilledIcon
import com.omnix.assistant.presentation.components.OmnixPauseFilledIcon
import com.omnix.assistant.presentation.components.OmnixPlayFilledIcon
import com.omnix.assistant.presentation.components.OmnixPreviousFilledIcon
import com.omnix.assistant.presentation.design.OmnixMono
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Полноэкранный плеер поверх всего приложения (владелец 13.12: «нажимаешь на панель —
 * плеер на весь экран, максимально красиво»). Открывается из мини-плеера, уведомления и
 * карточки плеера в шторке ([MusicScreenRequest]); закрывается шевроном, «назад» или
 * свайпом вниз. Сам плеер тот же — [MusicMiniPlayerViewModel] → HinlenPlayer.
 */
@Composable
fun MusicFullPlayerHost() {
    val viewModel: MusicMiniPlayerViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val requested by MusicScreenRequest.open.collectAsState()
    // Музыку остановили — экран закрывается сам, иначе остался бы пустой плеер.
    LaunchedEffect(state.active) { if (!state.active) MusicScreenRequest.dismiss() }
    val visible = requested && state.active
    BackHandler(enabled = visible) { MusicScreenRequest.dismiss() }
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)) { it } +
            fadeIn(tween(OmnixTheme.motion.contentFadeMs)),
        exit = slideOutVertically(tween(280)) { it } + fadeOut(tween(OmnixTheme.motion.contentFadeMs))
    ) {
        MusicFullPlayer(
            state = state,
            positionMs = viewModel::positionMs,
            onToggle = viewModel::toggle,
            onNext = viewModel::next,
            onPrevious = viewModel::previous,
            onSeek = viewModel::seekTo,
            onPlayAt = viewModel::playAt,
            onStop = viewModel::stop,
            onCollapse = MusicScreenRequest::dismiss
        )
    }
}

@Composable
fun MusicFullPlayer(
    state: HlPlayerState,
    positionMs: () -> Long,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onPlayAt: (Int) -> Unit,
    onStop: () -> Unit,
    onCollapse: () -> Unit
) {
    val colors = OmnixTheme.colors
    val cover = remember(state.cover) { state.cover?.asImageBitmap() }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // Свайп вниз уводит экран вслед за пальцем; отпустили ниже порога — плеер сворачивается.
    val dragOffset = remember { Animatable(0f) }
    val dismissPx = with(density) { DISMISS_DRAG.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dragOffset.value.roundToInt()) }
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(colors.background)
            // Касания не проходят сквозь плеер к экрану под ним.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta ->
                    scope.launch { dragOffset.snapTo((dragOffset.value + delta).coerceAtLeast(0f)) }
                },
                onDragStopped = {
                    if (dragOffset.value > dismissPx) {
                        onCollapse()
                        dragOffset.snapTo(0f)
                    } else {
                        dragOffset.animateTo(0f, spring(dampingRatio = 0.8f))
                    }
                }
            )
    ) {
        PlayerBackdrop(cover = cover)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 28.dp)
        ) {
            // Обложка — самая крупная вещь экрана, но оставляет место очереди на высоких телефонах.
            val coverSize = minOf(maxWidth, maxHeight * 0.44f)
            val upNext = state.queue.drop(state.index + 1).take(if (maxHeight > 720.dp) 3 else if (maxHeight > 640.dp) 2 else 0)
            Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                TopBar(paused = !state.playing && !state.loading, onCollapse = onCollapse, onStop = onStop)
                Spacer(Modifier.weight(0.6f))
                BigCover(cover = cover, playing = state.playing && !state.loading, size = coverSize)
                Spacer(Modifier.height(32.dp))
                TrackTitle(state = state)
                Spacer(Modifier.height(22.dp))
                SeekBar(state = state, positionMs = positionMs, onSeek = onSeek)
                Spacer(Modifier.height(18.dp))
                Transport(playing = state.playing, onPrevious = onPrevious, onToggle = onToggle, onNext = onNext)
                Spacer(Modifier.weight(1f))
                // Играет — следующие треки; на паузе — подсказка, как свернуть (макет 13.12).
                if (upNext.isNotEmpty() && state.playing) {
                    UpNext(tracks = upNext, firstIndex = state.index + 1, onPlayAt = onPlayAt)
                    Spacer(Modifier.height(12.dp))
                } else {
                    SwipeHint()
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

/** Фон в цветах альбома: огромная размытая обложка под вуалью цвета экрана; без обложки — фирменное свечение. */
@Composable
private fun PlayerBackdrop(cover: ImageBitmap?) {
    val colors = OmnixTheme.colors
    Box(Modifier.fillMaxSize()) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .scale(1.3f)
                    .blur(90.dp)
                    .alpha(0.95f)
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.radialGradient(listOf(colors.accentBrandSoft, Color.Transparent), radius = 1400f))
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to colors.background.copy(alpha = 0.30f),
                        0.45f to colors.background.copy(alpha = 0.50f),
                        1f to colors.background.copy(alpha = 0.92f)
                    )
                )
        )
    }
}

@Composable
private fun TopBar(paused: Boolean, onCollapse: () -> Unit, onStop: () -> Unit) {
    val colors = OmnixTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassButton(OmnixChevronDownLineIcon, stringResource(R.string.music_collapse), onCollapse, iconSize = 22.dp)
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = stringResource(if (paused) R.string.music_paused_label else R.string.music_now_playing_label).uppercase(),
                fontFamily = OmnixMono,
                fontSize = 11.sp,
                letterSpacing = 1.6.sp,
                color = colors.textSecondary
            )
            Text(
                text = stringResource(R.string.music_player_title),
                fontFamily = OmnixSans,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = colors.textPrimary
            )
        }
        GlassButton(OmnixCloseLineIcon, stringResource(R.string.music_action_stop), onStop, iconSize = 16.dp)
    }
}

/** Обложка «дышит»: играет — во весь размер с глубокой тенью, на паузе — чуть отходит назад. */
@Composable
private fun BigCover(cover: ImageBitmap?, playing: Boolean, size: Dp) {
    val colors = OmnixTheme.colors
    val scale by animateFloatAsState(
        targetValue = if (playing || OmnixTheme.reducedMotion) 1f else 0.86f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessLow),
        label = "coverScale"
    )
    val elevation by animateDpAsState(if (playing) 36.dp else 14.dp, label = "coverShadow")
    val dim by animateFloatAsState(if (playing) 1f else 0.85f, label = "coverDim")
    Box(
        modifier = Modifier
            .size(size)
            .scale(scale)
            .alpha(dim)
            .shadow(elevation, BigCoverShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(BigCoverShape)
            .background(colors.surfaceElevated)
            .border(1.dp, Color.White.copy(alpha = 0.10f), BigCoverShape),
        contentAlignment = Alignment.Center
    ) {
        if (cover != null) {
            Image(bitmap = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(colors.accentBrandSoft, colors.surfaceElevated)))
            )
            Text("♪", fontSize = 72.sp, color = colors.textTertiary)
        }
    }
}

@Composable
private fun TrackTitle(state: HlPlayerState) {
    val colors = OmnixTheme.colors
    val track = state.track
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
    Column(modifier = Modifier.weight(1f)) {
        Text(
            text = track?.title ?: stringResource(R.string.music_notif_loading),
            fontFamily = OmnixSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 24.sp,
            lineHeight = 29.sp,
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (state.loading) stringResource(R.string.music_notif_loading) else track?.artistLine.orEmpty(),
            fontFamily = OmnixSans,
            fontSize = 16.sp,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
    if (state.playing && !state.loading && !OmnixTheme.reducedMotion) {
        Spacer(Modifier.width(12.dp))
        Equalizer(modifier = Modifier.padding(bottom = 4.dp))
    }
    }
}

/** Три столбика «эквалайзера» прыгают, пока играет музыка. */
@Composable
private fun Equalizer(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "eq")
    val color = OmnixTheme.colors.textPrimary
    Row(modifier = modifier.height(18.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
        EQ_PERIODS_MS.forEach { period ->
            val h by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(period), RepeatMode.Reverse),
                label = "eqBar"
            )
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight(h)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

/** Полоса перемотки: тонкая в покое, толще под пальцем; тап или протяжка — перемотать. */
@Composable
private fun SeekBar(state: HlPlayerState, positionMs: () -> Long, onSeek: (Long) -> Unit) {
    val colors = OmnixTheme.colors
    val duration = state.durationMs
    var position by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.track?.id, state.playing, state.loading) {
        while (true) {
            if (!dragging) position = positionMs()
            delay(POSITION_TICK_MS)
        }
    }
    val fraction = when {
        dragging -> dragFraction
        duration > 0 -> (position.toFloat() / duration).coerceIn(0f, 1f)
        else -> 0f
    }
    val barHeight by animateDpAsState(if (dragging) 8.dp else 4.dp, label = "seekBar")
    val thumb by animateDpAsState(if (dragging) 20.dp else 0.dp, label = "seekThumb")
    val enabled = duration > 0 && !state.loading
    Column(modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(enabled, duration) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        onSeek((offset.x / size.width * duration).toLong())
                    }
                }
                .pointerInput(enabled, duration) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            dragFraction = (offset.x / size.width).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            onSeek((dragFraction * duration).toLong())
                            position = (dragFraction * duration).toLong()
                            dragging = false
                        },
                        onDragCancel = { dragging = false },
                        onHorizontalDrag = { change, _ ->
                            dragFraction = (change.position.x / size.width).coerceIn(0f, 1f)
                        }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    .clip(CircleShape)
                    .background(colors.textPrimary.copy(alpha = 0.18f))
            )
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(barHeight)
                    .clip(CircleShape)
                    .background(colors.textPrimary)
            )
            if (thumb > 0.dp) {
                // Бегунок и пузырёк со временем над пальцем — видно, куда перематываешь.
                val trackWidth = maxWidth
                Box(
                    Modifier
                        .offset(x = trackWidth * fraction - thumb / 2)
                        .size(thumb)
                        .shadow(4.dp, CircleShape)
                        .clip(CircleShape)
                        .background(colors.textPrimary)
                )
                Text(
                    text = formatTime((dragFraction * duration).toLong()),
                    fontFamily = OmnixMono,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    color = colors.background,
                    modifier = Modifier
                        .offset(x = (trackWidth * fraction - BUBBLE_HALF).coerceIn(0.dp, trackWidth - BUBBLE_HALF * 2), y = (-34).dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.textPrimary)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            TimeLabel(if (dragging) (dragFraction * duration).toLong() else position)
            Spacer(Modifier.weight(1f))
            TimeLabel(duration, prefix = if (duration > 0) "" else "--:--")
        }
    }
}

@Composable
private fun TimeLabel(ms: Long, prefix: String = "") {
    Text(
        text = prefix.ifEmpty { formatTime(ms) },
        fontFamily = OmnixMono,
        fontSize = 12.sp,
        color = OmnixTheme.colors.textSecondary
    )
}

@Composable
private fun Transport(playing: Boolean, onPrevious: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit) {
    val colors = OmnixTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TransportButton(OmnixPreviousFilledIcon, stringResource(R.string.music_action_previous), onPrevious)
        val label = stringResource(if (playing) R.string.music_action_pause else R.string.music_action_play)
        Box(
            modifier = Modifier
                .size(84.dp)
                .shadow(18.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(CircleShape)
                .background(colors.textPrimary)
                .clickable(role = Role.Button, onClickLabel = label, onClick = onToggle),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (playing) OmnixPauseFilledIcon else OmnixPlayFilledIcon,
                contentDescription = label,
                tint = colors.background,
                modifier = Modifier.size(38.dp)
            )
        }
        TransportButton(OmnixNextFilledIcon, stringResource(R.string.music_action_next), onNext)
    }
}

@Composable
private fun TransportButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = OmnixTheme.colors.textPrimary, modifier = Modifier.size(34.dp))
    }
}

/** «Дальше в очереди»: следующие треки стеклянной карточкой, нажатие — сразу играть. */
@Composable
private fun UpNext(tracks: List<HlTrack>, firstIndex: Int, onPlayAt: (Int) -> Unit) {
    val colors = OmnixTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(UpNextShape)
            .background(colors.surface.copy(alpha = 0.42f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), UpNextShape)
            .padding(vertical = 8.dp)
    ) {
        Text(
            text = stringResource(R.string.music_up_next).uppercase(),
            fontFamily = OmnixMono,
            fontSize = 11.sp,
            letterSpacing = 1.4.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        tracks.forEachIndexed { i, track ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onPlayAt(firstIndex + i) }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.textPrimary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${i + 1}",
                        fontFamily = OmnixMono,
                        fontSize = 13.sp,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        fontFamily = OmnixSans,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (track.artists.isNotEmpty()) {
                        Text(
                            text = track.artistLine,
                            fontFamily = OmnixSans,
                            fontSize = 12.sp,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** Ручка и подсказка внизу: экран сворачивается свайпом вниз. */
@Composable
private fun SwipeHint() {
    val colors = OmnixTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 40.dp, height = 4.dp)
                .clip(CircleShape)
                .background(colors.textPrimary.copy(alpha = 0.35f))
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.music_swipe_to_collapse),
            fontFamily = OmnixSans,
            fontSize = 12.sp,
            color = colors.textSecondary
        )
    }
}

@Composable
private fun GlassButton(icon: ImageVector, label: String, onClick: () -> Unit, iconSize: Dp) {
    val colors = OmnixTheme.colors
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(colors.textPrimary.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = colors.textPrimary, modifier = Modifier.size(iconSize))
    }
}

internal fun formatTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private val BigCoverShape = RoundedCornerShape(28.dp)
private val UpNextShape = RoundedCornerShape(22.dp)
private val DISMISS_DRAG = 140.dp
private const val POSITION_TICK_MS = 500L
private val BUBBLE_HALF = 26.dp
private val EQ_PERIODS_MS = listOf(420, 560, 360)
