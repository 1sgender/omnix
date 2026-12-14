package com.omnix.assistant.presentation.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.media.hinlen.HinlenPlayer
import com.omnix.assistant.agent.media.hinlen.HlPlayerState
import com.omnix.assistant.agent.media.hinlen.MusicScreenRequest
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixNextLineIcon
import com.omnix.assistant.presentation.components.OmnixPauseLineIcon
import com.omnix.assistant.presentation.components.OmnixPlayLineIcon
import com.omnix.assistant.presentation.components.OmnixPreviousLineIcon
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Состояние и кнопки мини-плеера главного экрана: тот же [HinlenPlayer], что играет по голосовой команде. */
@HiltViewModel
class MusicMiniPlayerViewModel @Inject constructor(
    private val player: HinlenPlayer
) : ViewModel() {
    val state: StateFlow<HlPlayerState> = player.state

    fun toggle() {
        viewModelScope.launch { player.togglePlayPause() }
    }

    fun next() {
        viewModelScope.launch { player.next() }
    }

    fun previous() {
        viewModelScope.launch { player.previous() }
    }

    fun seekTo(positionMs: Long) {
        viewModelScope.launch { player.seekTo(positionMs) }
    }

    fun playAt(index: Int) {
        viewModelScope.launch { player.playAt(index) }
    }

    fun positionMs(): Long = player.positionMs()

    /** Нажатие на панель: плеер на весь экран. */
    fun expand() = MusicScreenRequest.request()

    fun stop() {
        viewModelScope.launch { player.stop() }
    }
}

/**
 * Мини-плеер — плавающая стеклянная панель над низом главного экрана (владелец 13.12:
 * «всплывающая, полупрозрачная, красивая»). Фон — размытая обложка трека под
 * полупрозрачной вуалью цвета экрана, поэтому панель окрашивается в цвета альбома;
 * без обложки — дымчатое стекло. Слева обложка, под названием — живой эквалайзер,
 * справа «назад», крупная «пауза / играть», «дальше» и маленький «стоп». Нажатие на панель
 * открывает плеер на весь экран.
 */
@Composable
fun MusicMiniPlayer(
    state: HlPlayerState,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    onPrevious: () -> Unit = {},
    onExpand: () -> Unit = {}
) {
    val colors = OmnixTheme.colors
    val track = state.track
    val cover = remember(state.cover) { state.cover?.asImageBitmap() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(PANEL_HEIGHT)
            .shadow(elevation = 24.dp, shape = PanelShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(PanelShape)
            .background(colors.surface.copy(alpha = 0.55f))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.music_now_playing_label), onClick = onExpand)
    ) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .blur(36.dp)
            )
        }
        // Вуаль: текст читается на любой обложке, а цвет альбома просвечивает.
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        listOf(colors.background.copy(alpha = 0.62f), colors.background.copy(alpha = 0.78f))
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.03f))),
                    shape = PanelShape
                )
        )
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CoverThumb(cover = cover)
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = track?.title ?: stringResource(R.string.music_notif_loading),
                    fontFamily = OmnixSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EqualizerBars(playing = state.playing && !state.loading)
                    val second = when {
                        state.loading -> stringResource(R.string.music_notif_loading)
                        else -> track?.artistLine.orEmpty()
                    }
                    Text(
                        text = second,
                        fontFamily = OmnixSans,
                        fontSize = 13.sp,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            MiniButton(OmnixPreviousLineIcon, stringResource(R.string.music_action_previous), onPrevious, iconSize = 20.dp)
            PlayButton(playing = state.playing, onClick = onToggle)
            MiniButton(OmnixNextLineIcon, stringResource(R.string.music_action_next), onNext, iconSize = 20.dp)
            MiniButton(OmnixCloseLineIcon, stringResource(R.string.music_action_stop), onStop, iconSize = 14.dp, dim = true, size = 32.dp)
        }
    }
}

/** Обложка 48 dp со скруглением; пока не скачалась — стеклянная плашка с эквалайзером. */
@Composable
private fun CoverThumb(cover: androidx.compose.ui.graphics.ImageBitmap?) {
    val colors = OmnixTheme.colors
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CoverShape)
            .background(colors.textPrimary.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), CoverShape),
        contentAlignment = Alignment.Center
    ) {
        if (cover != null) {
            Image(bitmap = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else {
            EqualizerBars(playing = false, barHeight = 18.dp)
        }
    }
}

/** Три столбика: пляшут, пока играет музыка; на паузе и при «меньше движения» — стоят. */
@Composable
private fun EqualizerBars(playing: Boolean, barHeight: Dp = 11.dp) {
    val colors = OmnixTheme.colors
    val animate = playing && !OmnixTheme.reducedMotion
    val transition = rememberInfiniteTransition(label = "eq")
    val levels = BAR_PERIODS.mapIndexed { i, period ->
        val level by transition.animateFloat(
            initialValue = BAR_REST[i],
            targetValue = if (animate) 1f else BAR_REST[i],
            animationSpec = infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Reverse),
            label = "eq$i"
        )
        level
    }
    Row(
        modifier = Modifier.height(barHeight),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        levels.forEach { level ->
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight(level.coerceIn(0.2f, 1f))
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(if (playing) colors.textPrimary else colors.textTertiary)
            )
        }
    }
}

/** Главная кнопка: светлый круг с тёмным значком — её видно сразу. */
@Composable
private fun PlayButton(playing: Boolean, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val label = stringResource(if (playing) R.string.music_action_pause else R.string.music_action_play)
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(colors.textPrimary),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (playing) OmnixPauseLineIcon else OmnixPlayLineIcon,
                contentDescription = label,
                tint = colors.background,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun MiniButton(icon: ImageVector, label: String, onClick: () -> Unit, iconSize: Dp, dim: Boolean = false, size: Dp = 38.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (dim) OmnixTheme.colors.textSecondary else OmnixTheme.colors.textPrimary,
            modifier = Modifier.size(iconSize)
        )
    }
}

/** Высота панели: по ней главный экран оставляет место, чтобы панель не закрывала блоки. */
internal val PANEL_HEIGHT = 68.dp
private val PanelShape = RoundedCornerShape(24.dp)
private val CoverShape = RoundedCornerShape(14.dp)
private val BAR_PERIODS = listOf(420, 560, 360)
private val BAR_REST = listOf(0.35f, 0.7f, 0.5f)
