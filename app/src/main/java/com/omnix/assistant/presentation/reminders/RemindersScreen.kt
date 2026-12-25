package com.omnix.assistant.presentation.reminders

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.reminder.ReminderAccess
import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.agent.reminder.ReminderManager
import com.omnix.assistant.agent.reminder.ReminderStatus
import com.omnix.assistant.agent.reminder.ReminderTimeFormat
import com.omnix.assistant.presentation.components.OmnixAlarmLineIcon
import com.omnix.assistant.presentation.components.OmnixBellLineIcon
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixChevronLineIcon
import com.omnix.assistant.presentation.components.OmnixClockLineIcon
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixMorph
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixRollingText
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.components.omnixListSize
import com.omnix.assistant.presentation.components.omnixPressScale
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.components.pop
import com.omnix.assistant.presentation.components.unpop
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.OmnixGroupDivider
import com.omnix.assistant.presentation.settings.OmnixSettingRow
import com.omnix.assistant.presentation.settings.OmnixSettingsGroup
import com.omnix.assistant.presentation.settings.OmnixSettingsSectionHeader
import com.omnix.assistant.presentation.settings.SectionScaffold
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as JavaTextStyle
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Чего Android не разрешил напоминаниям: экран показывает это одной строкой с кнопкой. */
data class ReminderAccessState(val exact: Boolean = true, val notifications: Boolean = true)

@HiltViewModel
class RemindersViewModel @Inject constructor(
    private val manager: ReminderManager,
    private val access: ReminderAccess
) : ViewModel() {

    /** null — список ещё читается. Отменённые не показываются. */
    val reminders: StateFlow<List<ReminderEntity>?> = manager.all
        .map { ReminderCalendar.visible(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    private val _access = MutableStateFlow(ReminderAccessState())
    val accessState: StateFlow<ReminderAccessState> = _access.asStateFlow()

    /** Разрешения могли поменять в настройках, пока экран был свёрнут: перечитываем при возврате. */
    fun refreshAccess() {
        _access.value = ReminderAccessState(access.canScheduleExact(), access.notificationsEnabled())
    }

    fun fixAccess() {
        if (!_access.value.exact) access.openExactAlarmSettings() else access.openNotificationSettings()
    }

    /** [id] null — новое напоминание. */
    fun save(id: Long?, text: String, triggerAt: Long) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            if (id == null) manager.create(clean, triggerAt) else manager.update(id, clean, triggerAt)
            refreshAccess()
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch { manager.delete(id) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/** Что открыто в шторке редактора: новое напоминание на дату или правка существующего. */
private sealed interface EditorTarget {
    data class New(val date: LocalDate) : EditorTarget
    data class Edit(val reminder: ReminderEntity) : EditorTarget
}

/**
 * Экран «Напоминания» — календарь: день, неделя или месяц, точки на днях с напоминаниями,
 * список выбранного дня, «+» и правка по нажатию (ТЗ владельца 13.12 вместо простого списка).
 */
@Composable
fun RemindersScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: RemindersViewModel = hiltViewModel()
) {
    val reminders by viewModel.reminders.collectAsStateWithLifecycle()
    val accessState by viewModel.accessState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshAccess() }

    val zone = remember { ZoneId.systemDefault() }
    val locale = Locale.getDefault()
    var modeName by rememberSaveable { mutableStateOf(CalendarMode.MONTH.name) }
    val mode = CalendarMode.valueOf(modeName)
    var selectedEpochDay by rememberSaveable { mutableStateOf(LocalDate.now(zone).toEpochDay()) }
    val selected = LocalDate.ofEpochDay(selectedEpochDay)
    var editor by remember { mutableStateOf<EditorTarget?>(null) }

    val byDate = remember(reminders) { ReminderCalendar.byDate(reminders.orEmpty(), zone) }
    val dayItems = byDate[selected].orEmpty()

    SectionScaffold(stringResource(R.string.omnix_reminders_title), modifier, onBack) {
        OmnixPresence(accessState.takeIf { !it.exact || !it.notifications }) { access ->
            Column {
                AccessWarning(access, onFix = viewModel::fixAccess)
                Spacer(Modifier.height(OmnixTheme.spacing.md))
            }
        }
        OmnixSegments(
            options = listOf(
                CalendarMode.DAY to stringResource(R.string.omnix_reminders_mode_day),
                CalendarMode.WEEK to stringResource(R.string.omnix_reminders_mode_week),
                CalendarMode.MONTH to stringResource(R.string.omnix_reminders_mode_month)
            ),
            selected = mode,
            onSelect = { modeName = it.name }
        )
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        CalendarCard(
            mode = mode,
            selected = selected,
            byDate = byDate,
            locale = locale,
            onSelect = { selectedEpochDay = it.toEpochDay() },
            onToday = { selectedEpochDay = LocalDate.now(zone).toEpochDay() }
        )
        OmnixMorph(selected to dayItems, key = { it.first }) { (date, items) ->
            Column(Modifier.omnixListSize()) {
                DayList(
                    date = date,
                    items = items,
                    loading = reminders == null,
                    nothingAtAll = reminders?.isEmpty() == true,
                    locale = locale,
                    onOpen = { editor = EditorTarget.Edit(it) }
                )
            }
        }
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_reminders_add),
            onClick = { editor = EditorTarget.New(selected) },
            modifier = Modifier.fillMaxWidth()
        )
    }

    editor?.let { target ->
        ReminderEditor(
            target = target,
            zone = zone,
            onDismiss = { editor = null },
            onSave = { id, text, at ->
                viewModel.save(id, text, at)
                selectedEpochDay = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()
                editor = null
            },
            onDelete = { id ->
                viewModel.delete(id)
                editor = null
            }
        )
    }
}

private fun periodTitle(mode: CalendarMode, date: LocalDate, locale: Locale): String {
    val raw = when (mode) {
        CalendarMode.MONTH -> DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(date)
        CalendarMode.WEEK -> {
            val week = ReminderCalendar.weekOf(date, ReminderCalendar.firstDayOfWeek(locale))
            val short = DateTimeFormatter.ofPattern("d MMM", locale)
            short.format(week.first()) + " – " + short.format(week.last())
        }
        CalendarMode.DAY -> DateTimeFormatter.ofPattern("EEEE, d MMMM", locale).format(date)
    }
    return raw.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
}

/** Период с листанием и сеткой дней; в режиме «День» остаётся только строка с датой. */
@Composable
private fun CalendarCard(
    mode: CalendarMode,
    selected: LocalDate,
    byDate: Map<LocalDate, List<ReminderEntity>>,
    locale: Locale,
    onSelect: (LocalDate) -> Unit,
    onToday: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .omnixCard()
            .padding(horizontal = 8.dp, vertical = 8.dp)
    ) {
        PeriodHeader(
            title = periodTitle(mode, selected, locale),
            onPrev = { onSelect(ReminderCalendar.shift(selected, mode, -1)) },
            onNext = { onSelect(ReminderCalendar.shift(selected, mode, 1)) },
            // На сегодняшнем дне кнопка «Сегодня» ничего бы не меняла.
            onToday = onToday.takeIf { selected != LocalDate.now() }
        )
        val firstDay = ReminderCalendar.firstDayOfWeek(locale)
        val motion = OmnixTheme.motion
        val slide = motion.smooth.spec(IntOffset.VisibilityThreshold)
        // Следующий месяц приезжает справа, прошлый — слева; внутри месяца сетка стоит на месте.
        AnimatedContent(
            targetState = CalendarPage(mode, selected),
            contentKey = { it.period(firstDay) },
            transitionSpec = {
                val side = targetState.sideOf(initialState)
                fadeIn(tween(motion.contentFadeMs)) + slideInHorizontally(slide) { it * side } togetherWith
                    fadeOut(tween(motion.contentFadeMs)) + slideOutHorizontally(slide) { -it * side } using
                    SizeTransform { _, _ -> motion.smooth.spec(IntSize.VisibilityThreshold) }
            },
            label = "calendarPage"
        ) { page ->
            Column(Modifier.fillMaxWidth()) {
                when (page.mode) {
                    CalendarMode.MONTH -> MonthGrid(
                        days = ReminderCalendar.monthGrid(page.day, firstDay),
                        month = page.day.monthValue,
                        selected = page.day,
                        counts = byDate,
                        locale = locale,
                        onSelect = onSelect
                    )
                    CalendarMode.WEEK -> WeekStrip(
                        days = ReminderCalendar.weekOf(page.day, firstDay),
                        selected = page.day,
                        counts = byDate,
                        locale = locale,
                        onSelect = onSelect
                    )
                    CalendarMode.DAY -> Unit
                }
            }
        }
    }
}

/** Что показывает сетка: по [period] видно, листнули календарь или только выбрали другой день. */
internal data class CalendarPage(val mode: CalendarMode, val day: LocalDate) {
    fun period(firstDay: DayOfWeek): Any = when (mode) {
        CalendarMode.MONTH -> YearMonth.from(day)
        CalendarMode.WEEK -> ReminderCalendar.weekOf(day, firstDay).first()
        CalendarMode.DAY -> mode
    }

    /** 1 — страница приезжает справа, -1 — слева, 0 — сменился вид, а не дата. */
    fun sideOf(previous: CalendarPage): Int = if (mode != previous.mode) 0 else day.compareTo(previous.day).coerceIn(-1, 1)
}

@Composable
private fun PeriodHeader(title: String, onPrev: () -> Unit, onNext: () -> Unit, onToday: (() -> Unit)?) {
    val colors = OmnixTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        OmnixRollingText(
            text = title,
            style = OmnixTheme.typography.headline,
            color = colors.textPrimary,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        AnimatedVisibility(onToday != null, enter = OmnixTheme.motion.pop(), exit = OmnixTheme.motion.unpop()) {
            OmnixPill(text = stringResource(R.string.omnix_reminders_today), onClick = onToday ?: {})
        }
        OmnixIconButton(onClick = onPrev, contentDescription = stringResource(R.string.omnix_reminders_prev)) {
            Icon(OmnixChevronLineIcon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(20.dp).rotate(180f))
        }
        OmnixIconButton(onClick = onNext, contentDescription = stringResource(R.string.omnix_reminders_next)) {
            Icon(OmnixChevronLineIcon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun WeekdayHeader(days: List<LocalDate>, locale: Locale) {
    Row(Modifier.fillMaxWidth()) {
        days.take(ReminderCalendar.DAYS_IN_WEEK).forEach { day ->
            Text(
                text = day.dayOfWeek.getDisplayName(JavaTextStyle.SHORT_STANDALONE, locale),
                style = OmnixTheme.typography.caption2,
                color = OmnixTheme.colors.textTertiary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun MonthGrid(
    days: List<LocalDate>,
    month: Int,
    selected: LocalDate,
    counts: Map<LocalDate, List<ReminderEntity>>,
    locale: Locale,
    onSelect: (LocalDate) -> Unit
) {
    WeekdayHeader(days, locale)
    Spacer(Modifier.height(4.dp))
    days.chunked(ReminderCalendar.DAYS_IN_WEEK).forEach { week ->
        Row(Modifier.fillMaxWidth()) {
            week.forEach { day ->
                DayCell(
                    day = day,
                    selected = day == selected,
                    inPeriod = day.monthValue == month,
                    count = counts[day]?.size ?: 0,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelect(day) }
                )
            }
        }
    }
}

@Composable
private fun WeekStrip(
    days: List<LocalDate>,
    selected: LocalDate,
    counts: Map<LocalDate, List<ReminderEntity>>,
    locale: Locale,
    onSelect: (LocalDate) -> Unit
) {
    WeekdayHeader(days, locale)
    Spacer(Modifier.height(4.dp))
    Row(Modifier.fillMaxWidth()) {
        days.forEach { day ->
            DayCell(
                day = day,
                selected = day == selected,
                inPeriod = true,
                count = counts[day]?.size ?: 0,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(day) }
            )
        }
    }
}

@Composable
private fun DayCell(
    day: LocalDate,
    selected: Boolean,
    inPeriod: Boolean,
    count: Int,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val colors = OmnixTheme.colors
    val today = day == LocalDate.now()
    val motion = OmnixTheme.motion
    val touch = remember { MutableInteractionSource() }
    // Заливка выбранного дня вырастает из центра клетки.
    val fill = animateFloatAsState(if (selected) 1f else 0f, motion.snappy.spec(), label = "dayFill")
    val ink by animateColorAsState(
        when {
            selected -> colors.onActionPrimary
            inPeriod -> colors.textPrimary
            else -> colors.textDisabled
        },
        tween(motion.contentFadeMs),
        label = "dayInk"
    )
    Column(
        modifier = modifier
            .omnixPressScale(touch, 0.9f)
            .aspectRatio(1f)
            .padding(2.dp)
            .clip(RoundedCornerShape(10.dp))
            .drawBehind {
                val grown = fill.value
                if (grown <= 0f) return@drawBehind
                val side = size * (DAY_FROM + (1f - DAY_FROM) * grown)
                drawRoundRect(
                    color = colors.actionPrimary,
                    topLeft = Offset((size.width - side.width) / 2, (size.height - side.height) / 2),
                    size = side,
                    cornerRadius = CornerRadius(10.dp.toPx()),
                    alpha = grown.coerceIn(0f, 1f)
                )
            }
            .border(
                BorderStroke(1.dp, if (today && !selected) colors.textSecondary else Color.Transparent),
                RoundedCornerShape(10.dp)
            )
            .selectable(selected, touch, indication = null, role = Role.Button, onClick = onClick)
            .semantics { if (count > 0) stateDescription = count.toString() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = day.dayOfMonth.toString(),
            style = TextStyle(
                fontFamily = OmnixSans,
                fontSize = 15.sp,
                fontWeight = if (today || selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = ink
        )
        Box(
            modifier = Modifier
                .padding(top = 3.dp)
                .size(5.dp)
                .clip(CircleShape)
                .background(
                    when {
                        count == 0 -> Color.Transparent
                        selected -> colors.onActionPrimary
                        else -> colors.accentBrand
                    }
                )
        )
    }
}

@Composable
private fun AccessWarning(state: ReminderAccessState, onFix: () -> Unit) {
    val lines = buildList {
        if (!state.exact) add(stringResource(R.string.omnix_reminder_warn_inexact))
        if (!state.notifications) add(stringResource(R.string.omnix_reminder_warn_notifications))
    }
    OmnixStatusCard(
        icon = OmnixBellLineIcon,
        title = stringResource(R.string.omnix_reminders_access_title),
        body = lines.joinToString("\n") { line -> line.replaceFirstChar { it.uppercase() } + "." },
        tone = OmnixTone.PROBLEM
    ) {
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_reminders_allow),
            onClick = onFix,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun DayList(
    date: LocalDate,
    items: List<ReminderEntity>,
    loading: Boolean,
    nothingAtAll: Boolean,
    locale: Locale,
    onOpen: (ReminderEntity) -> Unit
) {
    OmnixSettingsSectionHeader(
        text = DateTimeFormatter.ofPattern("EEEE, d MMMM", locale).format(date)
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    )
    if (!loading && items.isEmpty()) {
        OmnixSettingsGroup {
            OmnixSettingRow(
                // Совсем пусто — подсказываем, как создать голосом; иначе — что на этот день ничего нет.
                title = stringResource(if (nothingAtAll) R.string.omnix_reminders_empty else R.string.omnix_reminders_day_empty),
                icon = if (nothingAtAll) OmnixVoiceLineIcon else OmnixAlarmLineIcon
            )
        }
    }
    if (items.isNotEmpty()) {
        val now = System.currentTimeMillis()
        OmnixSettingsGroup {
            items.forEachIndexed { index, reminder ->
                if (index > 0) OmnixGroupDivider()
                ReminderRow(reminder = reminder, past = reminder.triggerAt < now, onClick = { onOpen(reminder) })
            }
        }
    }
}

@Composable
private fun ReminderRow(reminder: ReminderEntity, past: Boolean, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val finished = reminder.status == ReminderStatus.DONE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = ReminderTimeFormat.clock(reminder.triggerAt),
            style = OmnixTheme.typography.headline,
            color = if (finished || past) colors.textTertiary else colors.textPrimary
        )
        Text(
            text = reminder.text,
            style = OmnixTheme.typography.callout.copy(textDecoration = if (finished) TextDecoration.LineThrough else null),
            color = if (finished || past) colors.textSecondary else colors.textPrimary,
            modifier = Modifier.weight(1f)
        )
        if (finished) {
            Icon(
                OmnixCheckLineIcon,
                contentDescription = stringResource(R.string.omnix_reminder_done),
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ReminderEditor(
    target: EditorTarget,
    zone: ZoneId,
    onDismiss: () -> Unit,
    onSave: (Long?, String, Long) -> Unit,
    onDelete: (Long) -> Unit
) {
    val context = LocalContext.current
    val colors = OmnixTheme.colors
    val existing = (target as? EditorTarget.Edit)?.reminder
    val start = existing?.let { java.time.Instant.ofEpochMilli(it.triggerAt).atZone(zone) }
    var text by remember(target) { mutableStateOf(existing?.text.orEmpty()) }
    var date by remember(target) {
        mutableStateOf(start?.toLocalDate() ?: (target as EditorTarget.New).date)
    }
    var time by remember(target) {
        mutableStateOf(
            start?.toLocalTime()?.withSecond(0)?.withNano(0)
                ?: ReminderCalendar.defaultTime(date, ZonedDateTime.now(zone))
        )
    }
    val locale = Locale.getDefault()
    val at = ReminderCalendar.epochMillis(date, time, zone)
    val inPast = at <= System.currentTimeMillis()

    OmnixSheet(
        onDismiss = onDismiss,
        title = stringResource(
            if (existing == null) R.string.omnix_reminders_new_title else R.string.omnix_reminders_edit_title
        )
    ) {
        val shape = RoundedCornerShape(14.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface)
                .border(BorderStroke(1.dp, colors.border), shape)
                .padding(14.dp)
        ) {
            if (text.isEmpty()) {
                Text(
                    text = stringResource(R.string.omnix_reminders_text_hint),
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 16.sp),
                    color = colors.textTertiary
                )
            }
            BasicTextField(
                value = text,
                onValueChange = { text = it.take(MAX_TEXT) },
                textStyle = TextStyle(fontFamily = OmnixSans, fontSize = 16.sp, color = colors.textPrimary),
                cursorBrush = SolidColor(colors.textPrimary),
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            PickerField(
                icon = OmnixAlarmLineIcon,
                label = stringResource(R.string.omnix_reminders_date),
                value = DateTimeFormatter.ofPattern("d MMM yyyy", locale).format(date),
                modifier = Modifier.weight(1f),
                onClick = {
                    DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d) },
                        date.year, date.monthValue - 1, date.dayOfMonth).show()
                }
            )
            PickerField(
                icon = OmnixClockLineIcon,
                label = stringResource(R.string.omnix_reminders_time),
                value = String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute),
                modifier = Modifier.weight(1f),
                onClick = {
                    TimePickerDialog(context, { _, h, min -> time = LocalTime.of(h, min) },
                        time.hour, time.minute, DateFormat.is24HourFormat(context)).show()
                }
            )
        }
        if (inPast) {
            Text(
                text = stringResource(R.string.omnix_reminders_past_hint),
                style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp, lineHeight = 18.sp),
                color = colors.stateWarning,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_reminders_save),
            onClick = { onSave(existing?.id, text, at) },
            // Новое напоминание в прошлое не сохраняем: оно прозвенело бы сразу.
            enabled = text.isNotBlank() && !(inPast && existing == null),
            modifier = Modifier.fillMaxWidth()
        )
        if (existing != null) {
            Spacer(Modifier.height(4.dp))
            OmnixSheetAction(
                text = stringResource(R.string.omnix_reminder_delete),
                onClick = { onDelete(existing.id) },
                danger = true,
                icon = OmnixTrashLineIcon
            )
        }
    }
}

@Composable
private fun PickerField(icon: ImageVector, label: String, value: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .omnixTap(shape, pressedScale = 0.97f, role = Role.Button, onClick = onClick)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), shape)
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        Column {
            Text(text = label, style = OmnixTheme.typography.caption2, color = colors.textSecondary)
            Text(
                text = value,
                style = OmnixTheme.typography.callout,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private const val DAY_FROM = 0.6f
private const val MAX_TEXT = 300
