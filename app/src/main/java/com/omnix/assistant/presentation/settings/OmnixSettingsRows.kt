package com.omnix.assistant.presentation.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixChevronRightIcon
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixIconTile
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPillLabel
import com.omnix.assistant.presentation.components.OmnixPlusLineIcon
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixRadius
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * The settings row vocabulary (§25, §42).
 *
 * Four shapes only — navigation, toggle, choice and slider. Because every
 * settings screen is built from these, Settings shares one visual language
 * with the rest of the product instead of drifting into a stock preference
 * list.
 *
 * Each row states a human concept and, where useful, one line of plain
 * explanation. Permission identifiers, service names and provider names never
 * appear (§4).
 *
 * Press feedback is the iOS row highlight, not a ripple and not a scale: the
 * tapped row briefly fills with the elevated surface colour.
 *
 * @param action  what a tap does, shown as a pill on the right: «Включить».
 * @param chevron true for rows that open another page. Opt-in: an action or
 *                choice row must never promise navigation.
 * @param titleColor optional title tint for live status rows (mock
 *                2026-09-25: the Bluetooth-off title reads as a warning
 *                instead of a silent dot).
 * @param verticalAlignment row content alignment; multi-line rows pass
 *                [Alignment.Top] so the chevron and the icon sit at the
 *                top edge instead of floating mid-block (mock 2026-09-25).
 * @param icon topic icon in a tile, the same as in the lists of «Я».
 * @param leading optional slot before the title when an icon is not enough.
 * @param trailing optional slot after the value (a checkmark, a badge).
 */
@Composable
fun OmnixSettingRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null,
    chevron: Boolean = false,
    action: String? = null,
    titleColor: Color? = null,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    icon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = OmnixTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val stackValue = value != null && value.length > 18
    // Длинная кнопка сжимала название в узкий столбик: ей место под текстом.
    val stackAction = action != null && action.length > MAX_SIDE_ACTION
    val rowBackground by animateColorAsState(
        targetValue = if (pressed && enabled) colors.surfaceElevated else Color.Transparent,
        animationSpec = tween(120),
        label = "omnixRowHighlight"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null && enabled) {
                    Modifier
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onClick
                        )
                        .background(rowBackground)
                        .semantics {
                            // A spoken label describes the destination, not
                            // just the row's visible title.
                            if (contentDescription != null) {
                                this.contentDescription = contentDescription
                            }
                        }
                } else {
                    Modifier
                }
            )
            .defaultMinSize(minHeight = ROW_HEIGHT)
            .padding(horizontal = ROW_GUTTER, vertical = ROW_PADDING),
        horizontalArrangement = Arrangement.spacedBy(ROW_GUTTER),
        verticalAlignment = verticalAlignment
    ) {
        icon?.let { OmnixIconTile(it, tint = titleColor ?: if (enabled) colors.textPrimary else colors.textDisabled) }
        leading?.let {
            it()
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = OmnixTheme.typography.callout,
                color = titleColor ?: if (enabled) colors.textPrimary else colors.textDisabled
            )
            subtitle?.let {
                Text(
                    text = it,
                    style = OmnixTheme.typography.caption,
                    color = colors.textSecondary
                )
            }
            // Длинное значение идёт строкой под названием на всю ширину:
            // справа оно отнимало ширину у названия, и то рвалось по буквам.
            if (stackValue && value != null) {
                Text(
                    text = value,
                    style = OmnixTheme.typography.caption,
                    color = colors.textSecondary
                )
            }
            if (stackAction && action != null) {
                OmnixPillLabel(action, Modifier.padding(top = OmnixTheme.spacing.xs), enabled = enabled)
            }
        }
        if (!stackValue && value != null) {
            Text(
                text = value,
                style = OmnixTheme.typography.subheadline,
                color = colors.textSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.widthIn(max = 150.dp)
            )
        }
        action?.takeUnless { stackAction }?.let { OmnixPillLabel(it, enabled = enabled) }
        trailing?.let {
            it()
        }
        if (chevron && onClick != null && enabled) {
            OmnixChevronRightIcon(color = colors.textTertiary)
        }
    }
}

@Composable
fun OmnixToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null
) {
    val colors = OmnixTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            // Переключает вся строка, а не только маленький переключатель справа.
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .defaultMinSize(minHeight = ROW_HEIGHT)
            .padding(horizontal = ROW_GUTTER, vertical = ROW_PADDING),
        horizontalArrangement = Arrangement.spacedBy(ROW_GUTTER),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon?.let { OmnixIconTile(it, tint = if (enabled) colors.textPrimary else colors.textDisabled) }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = OmnixTheme.typography.callout,
                color = if (enabled) colors.textPrimary else colors.textDisabled
            )
            subtitle?.let {
                Text(
                    text = it,
                    style = OmnixTheme.typography.caption,
                    color = colors.textSecondary
                )
            }
        }
        OmnixSwitch(checked = checked, enabled = enabled)
    }
}

/** Переключатель в цветах OMNIX. Без [onCheckedChange] только показывает состояние: нажимается строка. */
@Composable
fun OmnixSwitch(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onCheckedChange: ((Boolean) -> Unit)? = null) {
    val colors = OmnixTheme.colors
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = colors.background,
            checkedTrackColor = colors.actionPrimary,
            checkedBorderColor = colors.actionPrimary,
            uncheckedThumbColor = colors.textTertiary,
            uncheckedTrackColor = colors.surfaceElevated,
            uncheckedBorderColor = colors.textTertiary
        )
    )
}

/** Один вариант из списка: кружок слева показывает, что выбрать можно только один. */
@Composable
fun OmnixChoiceRow(title: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier, subtitle: String? = null) {
    val colors = OmnixTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .defaultMinSize(minHeight = ROW_HEIGHT)
            .padding(horizontal = ROW_GUTTER, vertical = ROW_PADDING),
        horizontalArrangement = Arrangement.spacedBy(ROW_GUTTER),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .background(if (selected) colors.actionPrimary else Color.Transparent, CircleShape)
                .border(BorderStroke(1.5.dp, if (selected) colors.actionPrimary else colors.textTertiary), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selected) Icon(OmnixCheckLineIcon, null, tint = colors.onActionPrimary, modifier = Modifier.size(14.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = OmnixTheme.typography.callout, color = colors.textPrimary)
            subtitle?.let { Text(it, style = OmnixTheme.typography.caption, color = colors.textSecondary) }
        }
    }
}

/**
 * A slider for a genuinely continuous quantity, such as speaking speed.
 *
 * The numeric value is shown as a human label supplied by the caller
 * ("Normal", "Faster") rather than as a raw float.
 */
@Composable
fun OmnixSliderRow(
    title: String,
    value: Float,
    valueLabel: String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0.5f..2.0f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    /** Что означают края шкалы: слово вместо догадки. */
    ends: Pair<String, String>? = null
) {
    val colors = OmnixTheme.colors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ROW_GUTTER, vertical = ROW_PADDING)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ROW_GUTTER),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon?.let { OmnixIconTile(it, tint = if (enabled) colors.textPrimary else colors.textDisabled) }
            Text(
                text = title,
                style = OmnixTheme.typography.callout,
                color = if (enabled) colors.textPrimary else colors.textDisabled,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = valueLabel,
                style = OmnixTheme.typography.subheadline,
                color = if (enabled) colors.textSecondary else colors.textDisabled
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = colors.actionPrimary,
                activeTrackColor = colors.actionPrimary,
                inactiveTrackColor = colors.surfaceFilled
            )
        )
        ends?.let { (low, high) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(low, style = OmnixTheme.typography.caption, color = colors.textTertiary)
                Text(high, style = OmnixTheme.typography.caption, color = colors.textTertiary)
            }
        }
    }
}

/** A section heading inside a settings screen. */
@Composable
fun OmnixSettingsSectionHeader(
    text: String,
    modifier: Modifier = Modifier
) {
    // «Трафарет»: метки разделов — моноширинным шрифтом, как на всём экране «Я».
    Text(
        text = text.uppercase(java.util.Locale.getDefault()),
        style = com.omnix.assistant.presentation.design.OmnixMonoLabelStyle,
        color = OmnixTheme.colors.textTertiary,
        modifier = modifier
            .padding(start = OmnixTheme.spacing.xxs, top = OmnixTheme.spacing.xl, bottom = OmnixTheme.spacing.xs)
            .semantics { heading() }
    )
}

/**
 * A row that holds an editable value (§42).
 *
 * Used for the few settings that are genuinely free text — the access token
 * and the assistant's instructions. It keeps the same left-aligned label and
 * caption as every other row, so an editable setting does not look like a
 * foreign control.
 */
@Composable
fun OmnixTextFieldRow(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    placeholder: String? = null,
    isError: Boolean = false,
    errorText: String? = null,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: @Composable (() -> Unit)? = null
) {
    val spacing = OmnixTheme.spacing
    val colors = OmnixTheme.colors

    Column(modifier = modifier.fillMaxWidth().padding(vertical = spacing.sm)) {
        Text(
            text = title,
            style = OmnixTheme.typography.callout,
            color = colors.textPrimary
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = OmnixTheme.typography.caption,
                color = colors.textSecondary
            )
        }

        Spacer(Modifier.height(spacing.xs))

        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 3,
            isError = isError,
            textStyle = OmnixTheme.typography.body,
            visualTransformation = visualTransformation,
            placeholder = placeholder?.let {
                {
                    Text(
                        text = it,
                        style = OmnixTheme.typography.body,
                        color = colors.textDisabled
                    )
                }
            },
            trailingIcon = trailing,
            shape = RoundedCornerShape(OmnixRadius.medium),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                focusedBorderColor = colors.stateIdle,
                unfocusedBorderColor = colors.border,
                errorBorderColor = colors.stateError,
                cursorColor = colors.stateIdle,
                focusedContainerColor = colors.surfaceElevated,
                unfocusedContainerColor = colors.surfaceElevated,
                errorContainerColor = colors.surfaceElevated
            )
        )

        if (isError && errorText != null) {
            Text(
                text = errorText,
                style = OmnixTheme.typography.caption,
                color = colors.stateError,
                modifier = Modifier.padding(top = spacing.xxs)
            )
        }
    }
}

/**
 * Строка «добавить»: поле и кнопка. После добавления поле очищается, а запись
 * сразу появляется в списке выше — отдельного «Сохранить» нет.
 */
@Composable
internal fun AddRow(fieldHint: String, addLabel: String, onAdd: (String) -> Unit) {
    val colors = OmnixTheme.colors
    var text by remember { mutableStateOf("") }
    val commit = {
        if (text.isNotBlank()) {
            onAdd(text)
            text = ""
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = ROW_HEIGHT)
            .padding(horizontal = ROW_GUTTER),
        horizontalArrangement = Arrangement.spacedBy(ROW_GUTTER),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OmnixIconTile(OmnixPlusLineIcon)
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            textStyle = OmnixTheme.typography.callout.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.textPrimary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() }),
            decorationBox = { innerField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        Text(fieldHint, style = OmnixTheme.typography.callout, color = colors.textTertiary)
                    }
                    innerField()
                }
            },
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = ROW_HEIGHT)
        )
        OmnixPill(text = addLabel, onClick = commit, enabled = text.isNotBlank())
    }
}

/**
 * A grouped settings card (§42): rows live inside one rounded surface, with
 * hairline insets between them supplied by the caller. This is the OMNIX
 * reading of the iOS grouped table — surface on background, one radius and
 * one hairline for every sub-screen ([omnixCard]), no shadows.
 *
 * Rows align their content to the card gutters while the tap target and the
 * press highlight run full-bleed to the card edges.
 */
@Composable
fun OmnixSettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(modifier.omnixCard()) {
        content()
    }
}

/**
 * The hairline between rows inside an [OmnixSettingsGroup]: inset to the
 * text start, the way the iOS grouped table separates entries — never a
 * full-bleed line. [afterIcon] — for rows with an icon tile: the line starts
 * under the text, not under the icon.
 */
@Composable
fun OmnixGroupDivider(modifier: Modifier = Modifier, afterIcon: Boolean = false) {
    Box(
        modifier = modifier
            .padding(start = if (afterIcon) ICON_ROW_TEXT_START else ROW_GUTTER)
            .fillMaxWidth()
            .height(OmnixHairline)
            .background(OmnixTheme.colors.border)
    )
}

/** Сколько букв помещается в кнопку справа от названия. */
private const val MAX_SIDE_ACTION = 14

private val ROW_GUTTER = 14.dp
private val ROW_PADDING = 10.dp
private val ROW_HEIGHT = 56.dp

/** Отступ, плитка 34dp и промежуток: здесь начинается текст строки с иконкой. */
private val ICON_ROW_TEXT_START = 62.dp
