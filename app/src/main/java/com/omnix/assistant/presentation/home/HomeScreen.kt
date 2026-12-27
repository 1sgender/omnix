package com.omnix.assistant.presentation.home

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.agent.decision.AiModelChoice
import com.omnix.assistant.presentation.chat.ChatModelPickerState
import com.omnix.assistant.presentation.chat.modelName
import com.omnix.assistant.presentation.components.OmnixAlarmLineIcon
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixRollingText
import com.omnix.assistant.presentation.components.OmnixSparkLineIcon
import com.omnix.assistant.presentation.components.OmnixTranslatorLineIcon
import com.omnix.assistant.presentation.components.SystemStateView
import com.omnix.assistant.presentation.components.clipDotColor
import com.omnix.assistant.presentation.components.clipLabel
import com.omnix.assistant.presentation.components.conceal
import com.omnix.assistant.presentation.components.omnixPressScale
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.components.rememberSystemMessage
import com.omnix.assistant.presentation.components.reveal
import com.omnix.assistant.presentation.design.OmnixMonoLabelStyle
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ActionPhrase
import com.omnix.assistant.presentation.state.AssistantPower
import com.omnix.assistant.presentation.state.AssistantPowerError
import com.omnix.assistant.presentation.state.ClipCapability
import com.omnix.assistant.presentation.state.ClipState
import com.omnix.assistant.presentation.state.OmnixPhase
import com.omnix.assistant.presentation.state.OmnixUiState
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Карточка на главной: что случилось и одна кнопка. */
class HomeNotice(val message: String, val action: String, val onAction: () -> Unit, val onDismiss: () -> Unit)

/**
 * Home — the OMNIX logo is the assistant's power switch.
 *
 * OFF: the logo, one line saying OMNIX is off and how to turn it on.
 * Nothing else competes with it.
 *
 * ON: the logo stays the centre, now lit; around it only what talking to
 * the assistant needs — the headphones it hears through, what it is doing,
 * a "Speak" button for a request without the wake word, and the offline
 * note when the phone has no network.
 *
 * The switch shows the real state of the voice service (from the
 * orchestrator), not the state of a button: while Android starts or stops
 * the service the logo says so, and a failed start is explained with the
 * action that fixes it.
 */
@Composable
fun HomeScreen(
    state: OmnixUiState,
    modifier: Modifier = Modifier,
    onLogoTap: () -> Unit = {},
    onClipTap: () -> Unit = {},
    onPowerErrorAction: (AssistantPowerError) -> Unit = {},
    onPowerErrorDismiss: () -> Unit = {},
    onTranslatorTap: () -> Unit = {},
    onRemindersTap: () -> Unit = {},
    onAutomationsTap: () -> Unit = {},
    onSystemStateAction: () -> Unit = {},
    modelPicker: ChatModelPickerState? = null,
    onOpenModelPicker: () -> Unit = {},
    microphoneSettingsNeeded: Boolean = false,
    backgroundRestricted: Boolean = false,
    onAllowBackground: () -> Unit = {},
    onDismissBackground: () -> Unit = {},
    notice: HomeNotice? = null
) {
    val motion = OmnixTheme.motion
    val on = state.assistantPower == AssistantPower.ON
    // Блоки видны, пока OMNIX выключен или ждёт «Омни» («Готов»). Большой
    // логотип без блоков — только пока он слушает, думает или отвечает.
    val showCards = state.assistantPower == AssistantPower.OFF ||
        state.assistantPower == AssistantPower.STOPPING ||
        (on && state.phase is OmnixPhase.Idle)
    // При включённом OMNIX над блоками ещё плашка наушников и выбор модели —
    // логотип уступает им место, чтобы всё влезло без прокрутки.
    val compactLogo = on && showCards
    // Карточка с сообщением берёт место у логотипа: плитки внизу остаются целиком.
    val message = showCards && (state.assistantPowerError != null || backgroundRestricted || notice != null)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // The logo gives up size on short screens before anything else.
        val targetLogo = when {
            message -> (maxHeight * 0.2f).coerceIn(LOGO_MESSAGE_MIN, LOGO_MESSAGE_MAX)
            compactLogo -> (maxHeight * 0.36f).coerceIn(LOGO_COMPACT_MIN, LOGO_COMPACT_MAX)
            else -> (maxHeight * 0.44f).coerceIn(LOGO_MIN, LOGO_MAX)
        }
        // Размеры читаются при раскладке, а не при сборке: иначе весь экран пересобирался на
        // каждый кадр, пока логотип растёт, — а растёт он как раз в момент вызова OMNIX.
        val logoSize = animateDpAsState(
            targetValue = targetLogo,
            animationSpec = motion.smooth.spec(Dp.VisibilityThreshold),
            label = "home_logo_size"
        )
        val messageGap = animateDpAsState(
            targetValue = if (message) 10.dp else 0.dp,
            animationSpec = motion.smooth.spec(Dp.VisibilityThreshold),
            label = "home_message_gap"
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = SCREEN_PADDING),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            HomeHeader(
                on = on,
                clip = state.clip,
                onClipTap = onClipTap,
                modelPicker = modelPicker,
                onOpenModelPicker = onOpenModelPicker
            )

            Spacer(Modifier.weight(1f))

            PowerLogo(state = state, size = { logoSize.value }, onTap = onLogoTap)

            Spacer(Modifier.height(12.dp))

            StatusText(state = state)

            OmnixPresence(state.assistantPowerError) { error ->
                Column {
                    Spacer(Modifier.height(20.dp))
                    PowerErrorCard(
                        error = error,
                        microphoneSettingsNeeded = microphoneSettingsNeeded,
                        onAction = { onPowerErrorAction(error) },
                        onDismiss = onPowerErrorDismiss
                    )
                }
            }

            // Нет исключения из оптимизации батареи — «Омни» может перестать
            // слышать при выключенном экране; одна кнопка это исправляет.
            val shownNotice = when {
                backgroundRestricted -> HomeNotice(
                    message = stringResource(R.string.omnix_home_background_restricted),
                    action = stringResource(R.string.omnix_voice_background_action),
                    onAction = onAllowBackground,
                    onDismiss = onDismissBackground
                )
                else -> notice.takeIf { showCards && state.assistantPowerError == null }
            }
            OmnixPresence(shownNotice) { card ->
                Column {
                    Spacer(Modifier.height(20.dp))
                    HomeNoticeCard(card.message, card.action, card.onAction, card.onDismiss)
                }
            }

            AnimatedVisibility(
                visible = on,
                enter = motion.reveal(),
                exit = motion.conceal()
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    AnimatedVisibility(!state.isOnline, enter = motion.reveal(), exit = motion.conceal()) {
                        Column {
                            Spacer(Modifier.height(16.dp))
                            OnDevicePill()
                        }
                    }
                    OmnixPresence(state.systemState) { systemState ->
                        Column {
                            Spacer(Modifier.height(16.dp))
                            SystemStateView(type = systemState, onAction = onSystemStateAction)
                        }
                    }
                }
            }

            Spacer(Modifier.weight(0.8f))
            Spacer(Modifier.layout { measurable, constraints ->
                val gap = measurable.measure(constraints)
                layout(gap.width, messageGap.value.roundToPx()) { gap.place(0, 0) }
            })

            AnimatedVisibility(
                visible = showCards,
                enter = motion.reveal(),
                exit = motion.conceal()
            ) {
                Column {
                    QuickActions(
                        onTranslatorTap = onTranslatorTap,
                        onRemindersTap = onRemindersTap,
                        onAutomationsTap = onAutomationsTap
                    )
                    Spacer(Modifier.height(SCREEN_PADDING))
                }
            }

        }

    }
}

/**
 * Date in mono and a greeting by the hour; while OMNIX is on, a row of two pills:
 * headphones on the left, the answering model on the right (владелец 13.12: чип модели
 * под логотипом выглядел чужим — теперь он в шапке, в том же стиле, что и наушники).
 */
@Composable
private fun HomeHeader(
    on: Boolean,
    clip: ClipState,
    onClipTap: () -> Unit,
    modelPicker: ChatModelPickerState?,
    onOpenModelPicker: () -> Unit
) {
    val colors = OmnixTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    // Главный открыт часами: время перечитываем раз в минуту, иначе ночью
    // висело бы «Доброе утро», а после полуночи — вчерашняя дата.
    val now by produceState(initialValue = LocalDateTime.now()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = LocalDateTime.now()
        }
    }
    val date = remember(locale, now.toLocalDate()) {
        now.format(DateTimeFormatter.ofPattern("EEE · d MMMM", locale)).uppercase(locale)
    }
    val greeting = stringResource(
        when (now.hour) {
            in 5..11 -> R.string.omnix_home_greeting_morning
            in 12..17 -> R.string.omnix_home_greeting_day
            in 18..22 -> R.string.omnix_home_greeting_evening
            else -> R.string.omnix_home_greeting_night
        }
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = SCREEN_PADDING),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(text = date, style = OmnixMonoLabelStyle, color = colors.textTertiary, maxLines = 1)
        Text(
            text = greeting,
            style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp),
            color = colors.textPrimary,
            maxLines = 2
        )
        // Плашка под приветствием: рядом она отнимала ширину, и «Добрый вечер» обрезалось до «Добрый».
        AnimatedVisibility(
            visible = on,
            enter = OmnixTheme.motion.reveal(),
            exit = OmnixTheme.motion.conceal()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ClipPill(clip = clip, onClick = onClipTap)
                if (modelPicker != null) {
                    ModelPill(
                        choice = modelPicker.choice,
                        checking = modelPicker.applying != null,
                        onClick = onOpenModelPicker
                    )
                }
            }
        }
    }
}

private val SILENCE: () -> Float = { 0f }

private val OmnixPhase.isHearing: Boolean
    get() = this is OmnixPhase.Listening || this is OmnixPhase.Recognizing

/**
 * The logo as a switch: the animated stencil mark on a disc ([OmnixMarkCore]).
 * Off — a dimmed, still mark. On — the mark plays the motion of what OMNIX
 * is doing: rays on the real microphone level while it listens, a wave of
 * dots and a breathing slit while it thinks or starts, liquid rings while it
 * speaks.
 */
@Composable
internal fun PowerLogo(state: OmnixUiState, size: () -> Dp, onTap: () -> Unit) {
    val colors = OmnixTheme.colors
    val motion = OmnixTheme.motion
    val reduced = OmnixTheme.reducedMotion
    val power = state.assistantPower
    val lit = power == AssistantPower.ON || power == AssistantPower.STARTING

    val markColor by animateColorAsState(
        targetValue = if (lit) colors.textPrimary else colors.textTertiary,
        animationSpec = tween(motion.stateTransitionMs),
        label = "logo_mark"
    )
    val busy = power == AssistantPower.STARTING || power == AssistantPower.STOPPING
    val mode = markMode(power, state.phase)
    val level = if (state.phase.isHearing) state.audioLevel else SILENCE

    val onLabel = stringResource(R.string.omnix_home_power_on_state)
    val offLabel = stringResource(R.string.omnix_home_power_off_state)
    val switchLabel = stringResource(R.string.omnix_home_power_a11y)
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .layout { measurable, _ ->
                val side = size().roundToPx()
                val logo = measurable.measure(Constraints.fixed(side, side))
                layout(side, side) { logo.place(0, 0) }
            }
            .omnixPressScale(interaction)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = !busy, onClick = onTap)
            .clearAndSetSemantics {
                contentDescription = switchLabel
                stateDescription = if (power == AssistantPower.ON) onLabel else offLabel
                role = Role.Switch
            },
        contentAlignment = Alignment.Center
    ) {
        OmnixMarkCore(
            mode = mode,
            level = level,
            markColor = markColor,
            discColor = colors.surface,
            modifier = Modifier.fillMaxSize(),
            reducedMotion = reduced
        )
    }
}

/** Which motion the home mark plays for the voice service state and phase. */
private fun markMode(power: AssistantPower, phase: OmnixPhase): MarkMode = when (power) {
    AssistantPower.OFF, AssistantPower.STOPPING -> MarkMode.IDLE
    AssistantPower.STARTING -> MarkMode.THINK
    AssistantPower.ON -> when (phase) {
        is OmnixPhase.Thinking, is OmnixPhase.Executing -> MarkMode.THINK
        is OmnixPhase.Speaking -> MarkMode.SPEAK
        // Ошибка — OMNIX сейчас не слушает, анимация «слушаю» была бы враньём.
        is OmnixPhase.Error -> MarkMode.IDLE
        else -> MarkMode.LISTEN
    }
}

/** Title and hint under the logo: a new state slides in, live words of the same state update in place. */
@Composable
private fun StatusText(state: OmnixUiState) {
    val colors = OmnixTheme.colors
    // Владелец 13.12: под логотипом только то, что сейчас важно. В ожидании («Готов»,
    // «Скажите «Омни»…») — ничего; выключен — одна короткая строка без подсказки.
    val title: String?
    val hint: String?
    when (state.assistantPower) {
        AssistantPower.OFF -> {
            title = stringResource(R.string.omnix_home_off_title)
            hint = null
        }
        AssistantPower.STARTING -> {
            title = stringResource(R.string.omnix_home_starting)
            hint = null
        }
        AssistantPower.STOPPING -> {
            title = stringResource(R.string.omnix_home_stopping)
            hint = null
        }
        AssistantPower.ON -> {
            title = if (state.phase is OmnixPhase.Idle) null else stateLabel(state)
            hint = when (val phase = state.phase) {
                // Что делать дальше; если ту же причину уже объясняет карточка
                // ниже, не повторяем её.
                is OmnixPhase.Error -> if (phase.systemState == state.systemState) {
                    null
                } else {
                    rememberSystemMessage(phase.systemState).description
                }
                else -> null
            }
        }
    }

    // transitionSpec runs outside composition: read the theme here.
    val motion = OmnixTheme.motion
    val slide = motion.smooth.spec(IntOffset.VisibilityThreshold)
    AnimatedContent(
        targetState = Triple(state.assistantPower to state.phase::class, title, hint),
        transitionSpec = {
            fadeIn(tween(motion.contentFadeMs)) + slideInVertically(slide) { it / 3 } togetherWith
                fadeOut(tween(motion.contentFadeMs)) + slideOutVertically(slide) { -it / 3 } using SizeTransform(clip = false)
        },
        contentKey = { it.first },
        label = "home_status"
    ) { (_, shownTitle, shownHint) ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (shownTitle != null) Text(
                text = shownTitle,
                style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                // Субтитр речи — одно предложение, ему нужно больше двух строк.
                maxLines = if (state.phase is OmnixPhase.Speaking) 4 else 2
            )
            if (shownHint != null) {
                Text(
                    text = shownHint,
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 15.sp, lineHeight = 22.sp),
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 280.dp)
                )
            }
        }
    }
}

/** Why OMNIX did not turn on, with the one action that fixes it. */
@Composable
private fun PowerErrorCard(
    error: AssistantPowerError,
    microphoneSettingsNeeded: Boolean,
    onAction: () -> Unit,
    onDismiss: () -> Unit
) {
    val message = stringResource(
        when (error) {
            AssistantPowerError.MICROPHONE_PERMISSION -> R.string.omnix_home_error_mic
            AssistantPowerError.START_REJECTED -> R.string.omnix_home_error_rejected
            AssistantPowerError.START_TIMEOUT -> R.string.omnix_home_error_timeout
        }
    )
    val action = stringResource(
        when {
            error != AssistantPowerError.MICROPHONE_PERMISSION -> R.string.omnix_home_error_retry
            microphoneSettingsNeeded -> R.string.omnix_home_error_mic_settings
            else -> R.string.omnix_home_error_mic_action
        }
    )
    HomeNoticeCard(message = message, action = action, onAction = onAction, onDismiss = onDismiss)
}

/** Карточка под логотипом: что не так и одна кнопка, которая это исправляет. */
@Composable
private fun HomeNoticeCard(
    message: String,
    action: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = OmnixTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = message,
            style = TextStyle(fontFamily = OmnixSans, fontSize = 15.sp, lineHeight = 22.sp),
            color = colors.textPrimary
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(text = action, filled = true, onClick = onAction)
            PillButton(text = stringResource(R.string.omnix_home_error_dismiss), filled = false, onClick = onDismiss)
        }
    }
}

@Composable
private fun PillButton(text: String, filled: Boolean, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    Box(
        modifier = Modifier
            .omnixTap(RoundedCornerShape(22.dp), pressedScale = 0.95f, role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp)
            .background(if (filled) colors.accentBrand else colors.background)
            .border(BorderStroke(1.dp, if (filled) colors.accentBrand else colors.textPrimary.copy(alpha = 0.12f)), RoundedCornerShape(22.dp))
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.Medium, fontSize = 14.sp),
            color = if (filled) colors.background else colors.textPrimary
        )
    }
}

/**
 * The headphones pill. The headset reports one battery value, so the pill
 * shows that one value — never an invented second number.
 */
@Composable
internal fun ClipPill(clip: ClipState, onClick: (() -> Unit)?) {
    // onClick = null: только показ состояния (первый запуск) — без «кнопки» для TalkBack и ripple.
    val colors = OmnixTheme.colors
    val battery = when (clip) {
        is ClipState.Connected -> (clip.battery as? ClipCapability.Available)?.value
        is ClipState.BatteryLow -> clip.percent
        else -> null
    }
    val text = battery?.let { stringResource(R.string.omnix_home_clip_battery, it) } ?: clipLabel(clip)
    val description = battery?.let { stringResource(R.string.omnix_home_clip_a11y_battery, it) }
        ?: clipLabel(clip)
    val dot by animateColorAsState(
        if (clip is ClipState.Connected) colors.accentBrand else clipDotColor(clip),
        tween(OmnixTheme.motion.colorTransitionMs),
        label = "home_clip_dot"
    )

    Row(
        modifier = Modifier
            .then(if (onClick != null) Modifier.omnixTap(PillShape, pressedScale = 0.95f, onClick = onClick) else Modifier.clip(PillShape))
            .height(36.dp)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), PillShape)
            .clearAndSetSemantics {
                contentDescription = description
                if (onClick != null) role = Role.Button
            }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(dot, CircleShape)
        )
        OmnixRollingText(text = text, style = OmnixMonoLabelStyle, color = colors.textPrimary)
    }
}

/** Кто отвечает: плашка в паре с наушниками — искра и название модели, тап открывает выбор. */
@Composable
private fun ModelPill(choice: AiModelChoice, checking: Boolean, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val name = modelName(choice)
    val description = stringResource(R.string.omnix_model_chip_cd, name)
    Row(
        modifier = Modifier
            .omnixTap(PillShape, pressedScale = 0.95f, onClick = onClick)
            .height(36.dp)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), PillShape)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = OmnixSparkLineIcon,
            contentDescription = null,
            tint = if (checking) colors.accentBrand else colors.textSecondary,
            modifier = Modifier.size(16.dp)
        )
        OmnixRollingText(text = name, style = OmnixMonoLabelStyle, color = colors.textPrimary)
    }
}

@Composable
private fun OnDevicePill() {
    val colors = OmnixTheme.colors
    Row(
        modifier = Modifier
            .height(28.dp)
            .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = OmnixOnDeviceLineIcon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = stringResource(R.string.omnix_home_offline_pill),
            style = OmnixMonoLabelStyle.copy(fontSize = 11.sp, letterSpacing = 0.04.em),
            color = colors.textSecondary
        )
    }
}

/**
 * Быстрые действия: три круглые «кнопки-знака» в ряд под логотипом. Тонкая
 * линейная иконка в контурном круге и короткая подпись; без карточек и
 * списков, чтобы не спорить с логотипом. Каждая зона нажатия не меньше 48dp.
 */
@Composable
private fun QuickActions(
    onTranslatorTap: () -> Unit,
    onRemindersTap: () -> Unit,
    onAutomationsTap: () -> Unit
) {
    val colors = OmnixTheme.colors
    val cards = buildList {
        add(QuickAction(OmnixTranslatorLineIcon, colors.accentBrand, R.string.omnix_home_card_translator, R.string.omnix_home_card_translator_sub, onTranslatorTap))
        add(QuickAction(OmnixAlarmLineIcon, colors.textPrimary, R.string.omnix_home_card_reminders, R.string.omnix_home_card_reminders_sub, onRemindersTap))
        add(QuickAction(OmnixBoltLineIcon, colors.textPrimary, R.string.omnix_home_card_automations, R.string.omnix_home_card_automations_sub, onAutomationsTap))
    }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        QuickActionTile(
            icon = cards[0].icon,
            iconTint = cards[0].tint,
            title = stringResource(cards[0].title),
            caption = stringResource(cards[0].subtitle),
            onClick = cards[0].onClick,
            modifier = Modifier.fillMaxWidth(),
            wide = true
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            cards.drop(1).forEach { card ->
                QuickActionTile(
                    icon = card.icon,
                    iconTint = card.tint,
                    title = stringResource(card.title),
                    caption = stringResource(card.subtitle),
                    onClick = card.onClick,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private class QuickAction(
    val icon: ImageVector,
    val tint: Color,
    @StringRes val title: Int,
    @StringRes val subtitle: Int,
    val onClick: () -> Unit
)

/** Плитка без заливки: тонкая рамка, иконка, название и моно-подпись. */
@Composable
private fun QuickActionTile(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    caption: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    wide: Boolean = false
) {
    val colors = OmnixTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(16.dp)
    val textBlock: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = caption.uppercase(),
                style = OmnixMonoLabelStyle.copy(fontSize = 10.sp, letterSpacing = 0.06.em),
                color = colors.textTertiary,
                maxLines = 1
            )
            Text(
                text = title,
                style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.Medium, fontSize = if (wide) 17.sp else 15.sp, lineHeight = 20.sp),
                color = colors.textPrimary,
                maxLines = 2
            )
        }
    }
    val base = modifier
        .omnixPressScale(interaction)
        .clip(shape)
        .border(BorderStroke(1.dp, colors.border), shape)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = "$title. $caption" }
        .padding(16.dp)
    if (wide) {
        Row(
            modifier = base.heightIn(min = 72.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            textBlock()
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(26.dp))
        }
    } else {
        Column(
            modifier = base.heightIn(min = 104.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
            textBlock()
        }
    }
}

/** Resolves the current phase into human copy. */
@Composable
fun stateLabel(state: OmnixUiState): String = when (val phase = state.phase) {
    is OmnixPhase.Idle -> stringResource(R.string.omnix_state_ready)
    is OmnixPhase.Listening -> stringResource(R.string.omnix_state_listening)
    // While recognising, the partial transcript is the feedback: showing the
    // user's own words is more reassuring than the word "Recognizing" (§17).
    is OmnixPhase.Recognizing -> phase.partialTranscript.ifBlank {
        stringResource(R.string.omnix_state_listening)
    }
    is OmnixPhase.Thinking -> stringResource(R.string.omnix_state_thinking)
    is OmnixPhase.Executing -> ActionPhrase.of(phase.action)
    is OmnixPhase.Speaking -> phase.text.ifBlank {
        stringResource(R.string.omnix_state_speaking)
    }
    is OmnixPhase.Success -> phase.message.ifBlank {
        stringResource(R.string.omnix_result_done)
    }
    // Честная причина вместо «Готов». Если ту же причину уже показывает
    // карточка системного состояния под логотипом, заголовок её не дублирует.
    is OmnixPhase.Error -> if (phase.systemState == state.systemState) {
        stringResource(R.string.omnix_state_ready)
    } else {
        rememberSystemMessage(phase.systemState).title
    }
}

private const val CLOCK_TICK_MS = 60_000L
private val SCREEN_PADDING = 16.dp
private val LOGO_MIN = 220.dp
private val LOGO_MAX = 340.dp
private val LOGO_COMPACT_MIN = 190.dp
private val LOGO_COMPACT_MAX = 300.dp
private val LOGO_MESSAGE_MIN = 110.dp
private val LOGO_MESSAGE_MAX = 190.dp
private val PillShape = RoundedCornerShape(16.dp)
