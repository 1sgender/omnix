package com.omnix.assistant.presentation.translator

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.agent.translator.LiveTranslatorEngine
import com.omnix.assistant.agent.translator.SupportedLanguage
import com.omnix.assistant.presentation.chat.FreshMessages
import com.omnix.assistant.presentation.components.OmnixChevronDownLineIcon
import com.omnix.assistant.presentation.components.OmnixChevronLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixDownloadLineIcon
import com.omnix.assistant.presentation.components.OmnixGlobeLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixHintRow
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPauseLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixRollingText
import com.omnix.assistant.presentation.components.OmnixScreenHeader
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixSwapIcon
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.components.omnixArrive
import com.omnix.assistant.presentation.components.omnixPressScale
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.components.pop
import com.omnix.assistant.presentation.components.unpop
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.OmnixChoiceRow
import com.omnix.assistant.voice.conversation.ConversationLine
import com.omnix.assistant.voice.conversation.ConversationProblem
import com.omnix.assistant.voice.conversation.ConversationState
import com.omnix.assistant.voice.conversation.Speaker
import com.omnix.assistant.voice.conversation.SpeechPacks

/**
 * Переводчик «один наушник» (17.12: перевод на два наушника без прошивки работает плохо).
 * Наушник у владельца: речь собеседника переводится ему в наушник, слова владельца
 * телефон произносит вслух.
 *
 * Сверху — язык владельца и язык собеседника («Определю сам» — по его первой
 * фразе). Ниже разговор: мои
 * реплики справа, собеседника слева; у каждой — оригинал и перевод. Внизу —
 * куда звучит перевод, «Начать/Пауза» и «Завершить».
 *
 * Плашка ONLINE/OFFLINE честная: распознавание и перевод идут через сервер.
 */
@Composable
fun TranslatorScreen(
    state: ConversationState,
    isOnline: Boolean,
    outputToPhone: Boolean,
    languages: List<SupportedLanguage>,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onMyLanguage: (String) -> Unit = {},
    onTheirLanguage: (String?) -> Unit = {},
    onOutputToPhone: (Boolean) -> Unit = {},
    onToggle: () -> Unit = {},
    onEnd: () -> Unit = {},
    onDownloadPack: () -> Unit = {}
) {
    Column(modifier = modifier.fillMaxSize()) {
        OmnixScreenHeader(
            title = stringResource(R.string.omnix_translator_title),
            onBack = onBack,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = OmnixTheme.spacing.sm)
        ) { ConnectionBadge(isOnline) }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, top = 8.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LanguageButton(
                label = stringResource(R.string.omnix_translator_partner),
                selected = state.theirLanguage,
                languages = languages.filter { it.code != state.myLanguage },
                allowAuto = true,
                onPick = onTheirLanguage,
                modifier = Modifier.weight(1f)
            )
            // Направление перевода: речь собеседника превращается в мой язык.
            Icon(
                OmnixChevronLineIcon,
                contentDescription = null,
                tint = OmnixTheme.colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
            LanguageButton(
                label = stringResource(R.string.omnix_translator_i_speak),
                selected = state.myLanguage,
                languages = languages,
                allowAuto = false,
                onPick = { it?.let(onMyLanguage) },
                modifier = Modifier.weight(1f)
            )
        }

        OmnixPresence(state.pack) { pack ->
            PackCard(
                pack = pack,
                languageName = languages.firstOrNull { it.code == pack.language }?.displayName ?: pack.language,
                onDownload = onDownloadPack,
                modifier = Modifier.padding(start = 20.dp, top = 12.dp, end = 20.dp)
            )
        }

        Conversation(
            state = state,
            languages = languages,
            modifier = Modifier
                .weight(1f)
                .padding(start = 20.dp, top = 16.dp, end = 20.dp)
        )

        OmnixSegments(
            options = listOf(
                false to stringResource(R.string.omnix_translator_to_ears),
                true to stringResource(R.string.omnix_translator_to_phone)
            ),
            selected = outputToPhone,
            onSelect = onOutputToPhone,
            modifier = Modifier.padding(start = 20.dp, top = 12.dp, end = 20.dp)
        )

        Controls(
            running = state.running,
            canEnd = state.running || state.lines.isNotEmpty(),
            onToggle = onToggle,
            onEnd = onEnd
        )
    }
}

/**
 * «Скачайте язык» (17.12, просьба владельца: приложение само просит и объясняет). Одна кнопка
 * качает язык прямо отсюда; не вышло — коротко, по шагам, как через настройки, и кнопка туда.
 */
@Composable
private fun PackCard(
    pack: com.omnix.assistant.voice.conversation.SpeechPackUi,
    languageName: String,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val openSettings = {
        runCatching { context.startActivity(SpeechPacks.settingsIntent()) }
        Unit
    }
    OmnixStatusCard(
        icon = OmnixDownloadLineIcon,
        title = when {
            !pack.downloading -> stringResource(R.string.omnix_translator_pack_title, languageName)
            pack.progress != null -> stringResource(R.string.omnix_translator_pack_progress, languageName, pack.progress)
            else -> stringResource(R.string.omnix_translator_pack_downloading, languageName)
        },
        modifier = modifier,
        body = when {
            // Система держит загрузку в очереди (бывает без Wi-Fi или VPN) — путь вручную всегда виден.
            pack.downloading -> stringResource(R.string.omnix_translator_pack_slow)
            pack.failed -> stringResource(R.string.omnix_translator_pack_manual, languageName)
            else -> stringResource(R.string.omnix_translator_pack_why)
        },
        tone = if (pack.failed && !pack.downloading) OmnixTone.PROBLEM else OmnixTone.WAITING,
        progress = if (pack.downloading) (pack.progress ?: 0) / 100f else null
    ) {
        if (pack.downloading || pack.failed) {
            OmnixSecondaryButton(
                text = stringResource(R.string.omnix_translator_pack_settings),
                onClick = openSettings,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_translator_pack_download),
                onClick = onDownload,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** Есть ли связь: от неё зависит, понимает ли OMNIX языки, которых нет на телефоне. */
@Composable
private fun ConnectionBadge(isOnline: Boolean) {
    val colors = OmnixTheme.colors
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            if (isOnline) OmnixGlobeLineIcon else OmnixOnDeviceLineIcon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = stringResource(
                if (isOnline) R.string.omnix_translator_status_online else R.string.omnix_translator_status_offline
            ),
            style = OmnixTheme.typography.caption,
            color = colors.textSecondary
        )
    }
}

/** Язык одной стороны; у собеседника есть «Определю сам». */
@Composable
private fun LanguageButton(
    label: String,
    selected: String?,
    languages: List<SupportedLanguage>,
    allowAuto: Boolean,
    onPick: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = OmnixTheme.colors
    var expanded by remember { mutableStateOf(false) }
    val autoLabel = stringResource(R.string.omnix_translator_auto_detect)
    val name = languages.firstOrNull { it.code == selected }?.displayName
        ?: LiveTranslatorEngine.SUPPORTED_LANGUAGES.firstOrNull { it.code == selected }?.displayName
        ?: autoLabel
    Row(
        modifier = modifier
            .omnixTap(LanguageShape, pressedScale = 0.97f, role = Role.Button) { expanded = true }
            .heightIn(min = 60.dp)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), LanguageShape)
            .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = label, style = OmnixTheme.typography.caption, color = colors.textSecondary)
            OmnixRollingText(text = name, style = OmnixTheme.typography.callout, color = colors.textPrimary)
        }
        Icon(OmnixChevronDownLineIcon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(16.dp))
    }
    if (expanded) {
        OmnixSheet(onDismiss = { expanded = false }, title = label) {
            Column(Modifier.selectableGroup()) {
                if (allowAuto) {
                    OmnixChoiceRow(title = autoLabel, selected = selected == null, onSelect = {
                        expanded = false
                        onPick(null)
                    })
                }
                languages.forEach { option ->
                    OmnixChoiceRow(title = option.displayName, selected = option.code == selected, onSelect = {
                        expanded = false
                        onPick(option.code)
                    })
                }
            }
        }
    }
}

/** Разговор: свежие реплики внизу, мои — справа, собеседника — слева. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Conversation(state: ConversationState, languages: List<SupportedLanguage>, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val slide = OmnixTheme.motion.smooth.spec(IntOffset.VisibilityThreshold)
    val fresh = remember { FreshMessages() }
    fresh.observe(state.lines.firstOrNull()?.id, state.lines.lastOrNull()?.id ?: 0L, sending = state.running)
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "status") { StatusLine(state) }
        // Потоковый режим: собеседник ещё говорит — его слова видны по ходу речи.
        state.partial?.takeIf { state.running }?.let { live ->
            item(key = "live") {
                Text(text = "$live…", style = OriginalStyle, color = colors.textSecondary)
            }
        }
        val latestId = state.lines.lastOrNull()?.id
        items(state.lines.asReversed(), key = { it.id }) { line ->
            val arrived = remember { fresh.claim(line.id) }
            LineEntry(
                line = line,
                languages = languages,
                latest = line.id == latestId,
                modifier = Modifier
                    .animateItemPlacement(slide)
                    .omnixArrive(arrived)
            )
        }
        // Подсказка остаётся и после «Начать», пока никто ничего не сказал.
        if (state.lines.isEmpty()) {
            item(key = "hint") {
                Column(modifier = Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    OmnixHintRow(OmnixMicLineIcon, stringResource(R.string.omnix_translator_hint_listen))
                    OmnixHintRow(OmnixHeadphonesLineIcon, stringResource(R.string.omnix_translator_hint_output))
                    OmnixHintRow(OmnixVoiceLineIcon, stringResource(R.string.omnix_translator_hint_stop))
                }
            }
        }
    }
}

@Composable
private fun StatusLine(state: ConversationState) {
    val colors = OmnixTheme.colors
    val text = when {
        state.problem == ConversationProblem.MICROPHONE -> stringResource(R.string.omnix_translator_problem_mic)
        state.problem == ConversationProblem.PERMISSION -> stringResource(R.string.omnix_translator_problem_permission)
        state.problem == ConversationProblem.RECOGNITION ->
            stringResource(R.string.omnix_translator_problem_recognition, state.problemDetail.orEmpty())
        !state.running -> null
        state.working -> stringResource(R.string.omnix_translator_working)
        state.hearing -> stringResource(R.string.omnix_translator_hearing)
        state.theirLanguage == null -> stringResource(R.string.omnix_translator_waiting)
        // Идёт разговор, но тихо: видно, что OMNIX готов и можно говорить.
        else -> stringResource(R.string.omnix_translator_ready)
    } ?: return
    Text(
        text = text,
        style = OmnixTheme.typography.subheadline,
        color = if (state.problem != null) colors.stateError else colors.textSecondary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}

/**
 * Реплика карточкой (дизайн «Трафарет»): мои — в рамке, собеседника — на
 * поверхности со сдвигом, последняя — инверсией и крупнее, чтобы её было
 * видно с расстояния вытянутой руки.
 */
@Composable
private fun LineEntry(line: ConversationLine, languages: List<SupportedLanguage>, latest: Boolean, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val mine = line.speaker == Speaker.ME
    val who = stringResource(if (mine) R.string.omnix_translator_me else R.string.omnix_translator_them)
    val lang = languages.firstOrNull { it.code == line.sourceLang }?.displayName
        ?: LiveTranslatorEngine.SUPPORTED_LANGUAGES.firstOrNull { it.code == line.sourceLang }?.displayName
        ?: line.sourceLang
    val ink = if (latest) colors.onActionPrimary else colors.textPrimary
    val muted = if (latest) colors.onActionPrimary.copy(alpha = 0.6f) else colors.textSecondary
    val card = when {
        latest -> Modifier.background(colors.actionPrimary, LineShape)
        mine -> Modifier.border(BorderStroke(1.dp, colors.border), LineShape)
        else -> Modifier.background(colors.surface, LineShape)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = if (mine || latest) 0.dp else THEIR_INDENT, end = if (mine && !latest) THEIR_INDENT else 0.dp)
            .then(card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "$who · $lang",
            style = OmnixTheme.typography.caption,
            color = muted
        )
        Text(text = line.original, style = OriginalStyle, color = muted)
        if (line.translated.isNotBlank()) {
            Text(
                text = line.translated,
                style = if (latest) LatestTranslationStyle else TranslationStyle,
                // Неудачный перевод несёт причину, а не перевод.
                color = if (line.translatedOk) ink else muted
            )
        }
        if (line.translatedOk && !line.spoken) {
            Text(
                text = stringResource(R.string.omnix_translator_no_voice),
                style = TextStyle(fontFamily = OmnixSans, fontSize = 12.sp),
                color = muted
            )
        }
    }
}

@Composable
private fun Controls(running: Boolean, canEnd: Boolean, onToggle: () -> Unit, onEnd: () -> Unit) {
    val colors = OmnixTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.Top
    ) {
        // Пустое место слева держит главную кнопку по центру.
        Box(Modifier.width(SIDE_BUTTON_WIDTH))
        RoundButton(
            icon = if (running) OmnixPauseLineIcon else OmnixMicLineIcon,
            label = stringResource(if (running) R.string.omnix_translator_pause else R.string.omnix_translator_speak),
            size = 84.dp,
            iconSize = 30.dp,
            background = if (running) colors.surface else colors.actionPrimary,
            iconTint = if (running) colors.textPrimary else colors.onActionPrimary,
            border = if (running) colors.border else null,
            onClick = onToggle
        )
        // Завершать нечего — место остаётся пустым, главная кнопка не сдвигается.
        Box(Modifier.width(SIDE_BUTTON_WIDTH)) {
            EndButton(visible = canEnd, onEnd = onEnd)
        }
    }
}

@Composable
private fun EndButton(visible: Boolean, onEnd: () -> Unit) {
    val colors = OmnixTheme.colors
    AnimatedVisibility(visible, enter = OmnixTheme.motion.pop(), exit = OmnixTheme.motion.unpop()) {
        RoundButton(
            icon = OmnixCloseLineIcon,
            label = stringResource(R.string.omnix_translator_end),
            width = SIDE_BUTTON_WIDTH,
            topPadding = 16.dp,
            size = 52.dp,
            iconSize = 18.dp,
            background = colors.surface,
            iconTint = colors.textPrimary,
            border = colors.border,
            onClick = onEnd
        )
    }
}

/** Круглая кнопка с подписью: по одной иконке не видно, что крестик ещё и очищает разговор. */
@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    size: Dp,
    iconSize: Dp,
    background: Color,
    iconTint: Color,
    border: Color?,
    onClick: () -> Unit,
    width: Dp = MAIN_BUTTON_WIDTH,
    topPadding: Dp = 0.dp
) {
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(background, tween(OmnixTheme.motion.contentFadeMs), label = "roundButton")
    Column(
        modifier = Modifier
            .width(width)
            .padding(top = topPadding)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .omnixPressScale(interaction, 0.92f)
                .clip(CircleShape)
                .drawBehind { drawRect(fill) }
                .then(if (border != null) Modifier.border(BorderStroke(1.dp, border), CircleShape) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            OmnixSwapIcon(icon, tint = iconTint, size = iconSize)
        }
        Text(
            text = label,
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary,
            textAlign = TextAlign.Center
        )
    }
}

private val MAIN_BUTTON_WIDTH = 108.dp
private val SIDE_BUTTON_WIDTH = 88.dp
private val OriginalStyle = TextStyle(fontFamily = OmnixSans, fontSize = 15.sp, lineHeight = 22.sp)
private val TranslationStyle = TextStyle(
    fontFamily = OmnixSans,
    fontWeight = FontWeight.Medium,
    fontSize = 20.sp,
    lineHeight = 27.sp
)
private val LatestTranslationStyle = TranslationStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp)
private val LineShape = RoundedCornerShape(20.dp)
private val THEIR_INDENT = 28.dp
private val LanguageShape = RoundedCornerShape(16.dp)
