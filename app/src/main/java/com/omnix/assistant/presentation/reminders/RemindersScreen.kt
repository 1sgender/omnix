package com.omnix.assistant.presentation.reminders

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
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
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixMonoLabelStyle
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.SectionScaffold
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as JavaTextStyle
import java.util.Locale
import javax.inject.Inject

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
        ModeSwitch(mode = mode, onChange = { modeName = it.name })
        Spacer(Modifier.height(12.dp))
        PeriodHeader(
            title = periodTitle(mode, selected, locale),
            onPrev = { selectedEpochDay = ReminderCalendar.shift(selected, mode, -1).toEpochDay() },
            onNext = { selectedEpochDay = ReminderCalendar.shift(selected, mode, 1).toEpochDay() },
            onToday = { selectedEpochDay = LocalDate.now(zone).toEpochDay() }
        )
        Spacer(Modifier.height(8.dp))
        val firstDay = ReminderCalendar.firstDayOfWeek(locale)
        when (mode) {
            CalendarMode.MONTH -> MonthGrid(
                days = ReminderCalendar.monthGrid(selected, firstDay),
                month = selected.monthValue,
                selected = selected,
                counts = byDate,
                locale = locale,
                onSelect = { selectedEpochDay = it.toEpochDay() }
            )
            CalendarMode.WEEK -> WeekStrip(
                days = ReminderCalendar.weekOf(selected, firstDay),
                selected = selected,
                counts = byDate,
                locale = locale,
                onSelect = { selectedEpochDay = it.toEpochDay() }
            )
            CalendarMode.DAY -> Unit
        }
        if (!accessState.exact || !accessState.notifications) {
            Spacer(Modifier.height(12.dp))
            AccessWarning(accessState, onFix = viewModel::fixAccess)
        }
        Spacer(Modifier.height(16.dp))
        DayList(
            date = selected,
            items = dayItems,
            loading = reminders == null,
            nothingAtAll = reminders?.isEmpty() == true,
            locale = locale,
            onOpen = { editor = EditorTarget.Edit(it) }
        )
        Spacer(Modifier.height(12.dp))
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

@Composable
private fun ModeSwitch(mode: CalendarMode, onChange: (CalendarMode) -> Unit) {
    val colors = OmnixTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), shape)
            .padding(3.dp)
    ) {
        listOf(
            CalendarMode.DAY to R.string.omnix_reminders_mode_day,
            CalendarMode.WEEK to R.string.omnix_reminders_mode_week,
            CalendarMode.MONTH to R.string.omnix_reminders_mode_month
        ).forEach { (item, label) ->
            val active = item == mode
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) colors.surfaceFilled else colors.surface)
                    .clickable(role = Role.Tab) { onChange(item) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(label),
                    style = TextStyle(
                        fontFamily = OmnixSans,
                        fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (active) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PeriodHeader(title: String, onPrev: () -> Unit, onNext: () -> Unit, onToday: () -> Unit) {
    val colors = OmnixTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        ArrowButton(text = "‹", description = stringResource(R.string.omnix_reminders_prev), onClick = onPrev)
        Text(
            text = title,
            style = TextStyle(fontFamily = OmnixSans, fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        ArrowButton(text = "›", description = stringResource(R.string.omnix_reminders_next), onClick = onNext)
        OmnixTextButton(text = stringResource(R.string.omnix_reminders_today), onClick = onToday)
    }
}

@Composable
private fun ArrowButton(text: String, description: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, fontSize = 24.sp, color = OmnixTheme.colors.textPrimary)
    }
}

@Composable
private fun WeekdayHeader(days: List<LocalDate>, locale: Locale) {
    Row(Modifier.fillMaxWidth()) {
        days.take(ReminderCalendar.DAYS_IN_WEEK).forEach { day ->
            Text(
                text = day.dayOfWeek.getDisplayName(JavaTextStyle.SHORT_STANDALONE, locale),
                style = OmnixMonoLabelStyle.copy(fontSize = 10.sp),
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
    Column(
        modifier = modifier
            .aspectRatio(1f)
            .padding(2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.actionPrimary else colors.background)
            .border(
                BorderStroke(1.dp, if (today && !selected) colors.textSecondary else colors.background),
                RoundedCornerShape(10.dp)
            )
            .clickable(role = Role.Button, onClick = onClick),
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
            color = when {
                selected -> colors.onActionPrimary
                inPeriod -> colors.textPrimary
                else -> colors.textDisabled
            }
        )
        Box(
            modifier = Modifier
                .padding(top = 3.dp)
                .size(5.dp)
                .clip(CircleShape)
                .background(
                    when {
                        count == 0 -> colors.background.copy(alpha = 0f)
                        selected -> colors.onActionPrimary
                        else -> colors.accentBrand
                    }
                )
        )
    }
}

@Composable
private fun AccessWarning(state: ReminderAccessState, onFix: () -> Unit) {
    val colors = OmnixTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(BorderStroke(1.dp, colors.stateWarning), shape)
            .padding(start = 14.dp, top = 10.dp, end = 4.dp, bottom = 4.dp)
    ) {
        val lines = buildList {
            if (!state.exact) add(stringResource(R.string.omnix_reminder_warn_inexact))
            if (!state.notifications) add(stringResource(R.string.omnix_reminder_warn_notifications))
        }
        Text(
            text = lines.joinToString("\n") { line -> line.replaceFirstChar { it.uppercase() } },
            style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp, lineHeight = 18.sp),
            color = colors.textSecondary,
            modifier = Modifier.padding(end = 10.dp)
        )
        OmnixTextButton(text = stringResource(R.string.omnix_reminders_allow), onClick = onFix)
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
    val colors = OmnixTheme.colors
    Text(
        text = DateTimeFormatter.ofPattern("EEEE, d MMMM", locale).format(date).uppercase(locale),
        style = OmnixMonoLabelStyle.copy(fontSize = 11.sp),
        color = colors.textTertiary
    )
    Spacer(Modifier.height(8.dp))
    if (!loading && items.isEmpty()) {
        Text(
            // Совсем пусто — подсказываем, как создать голосом; иначе — что на этот день ничего нет.
            text = stringResource(if (nothingAtAll) R.string.omnix_reminders_empty else R.string.omnix_reminders_day_empty),
            style = TextStyle(fontFamily = OmnixSans, fontSize = 14.sp, lineHeight = 20.sp),
            color = colors.textSecondary
        )
    }
    val now = System.currentTimeMillis()
    items.forEach { reminder ->
        ReminderRow(reminder = reminder, past = reminder.triggerAt < now, onClick = { onOpen(reminder) })
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ReminderRow(reminder: ReminderEntity, past: Boolean, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val shape = RoundedCornerShape(16.dp)
    val finished = reminder.status == ReminderStatus.DONE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = ReminderTimeFormat.clock(reminder.triggerAt),
            style = OmnixMonoLabelStyle.copy(fontSize = 14.sp),
            color = if (finished || past) colors.textTertiary else colors.textPrimary
        )
        Text(
            text = reminder.text,
            style = TextStyle(
                fontFamily = OmnixSans,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                textDecoration = if (finished) TextDecoration.LineThrough else null
            ),
            color = if (finished || past) colors.textSecondary else colors.textPrimary,
            modifier = Modifier.weight(1f)
        )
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
                label = stringResource(R.string.omnix_reminders_date),
                value = DateTimeFormatter.ofPattern("d MMM yyyy", locale).format(date),
                modifier = Modifier.weight(1f),
                onClick = {
                    DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d) },
                        date.year, date.monthValue - 1, date.dayOfMonth).show()
                }
            )
            PickerField(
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
                danger = true
            )
        }
    }
}

@Composable
private fun PickerField(label: String, value: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(text = label.uppercase(Locale.getDefault()), style = OmnixMonoLabelStyle.copy(fontSize = 10.sp), color = colors.textTertiary)
        Text(
            text = value,
            style = TextStyle(fontFamily = OmnixSans, fontSize = 16.sp, fontWeight = FontWeight.Medium),
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private const val MAX_TEXT = 300
