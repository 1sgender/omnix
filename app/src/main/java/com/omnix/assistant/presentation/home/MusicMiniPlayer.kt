package com.omnix.assistant.presentation.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.media.hinlen.HinlenPlayer
import com.omnix.assistant.agent.media.hinlen.HlPlayerState
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixNextLineIcon
import com.omnix.assistant.presentation.components.OmnixPauseLineIcon
import com.omnix.assistant.presentation.components.OmnixPlayLineIcon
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

    fun stop() {
        viewModelScope.launch { player.stop() }
    }
}

/**
 * Мини-плеер внизу главного экрана, пока играет музыка Hiňlen: название, исполнитель,
 * «пауза / играть», «дальше», «стоп». Полный экран плеера не нужен: включают голосом,
 * а уведомление и экран блокировки управляются системной MediaSession.
 */
@Composable
fun MusicMiniPlayer(
    state: HlPlayerState,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = OmnixTheme.colors
    val track = state.track
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track?.title ?: stringResource(R.string.music_notif_loading),
                fontFamily = OmnixSans,
                fontSize = 15.sp,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val second = when {
                state.loading -> stringResource(R.string.music_notif_loading)
                else -> track?.artistLine.orEmpty()
            }
            if (second.isNotEmpty()) {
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
        MiniButton(
            icon = if (state.playing) OmnixPauseLineIcon else OmnixPlayLineIcon,
            label = stringResource(if (state.playing) R.string.music_action_pause else R.string.music_action_play),
            onClick = onToggle
        )
        MiniButton(OmnixNextLineIcon, stringResource(R.string.music_action_next), onNext)
        MiniButton(OmnixCloseLineIcon, stringResource(R.string.music_action_stop), onStop)
    }
}

@Composable
private fun MiniButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = OmnixTheme.colors.textPrimary,
            modifier = Modifier.size(24.dp)
        )
    }
}
