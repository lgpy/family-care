package io.github.lgpy.familycare.feature.medications.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.ReflowRow
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * "For how long?": the same section on the new-medicine form and on "Change dose
 * or schedule".
 *
 * @param result What the number of days comes to, drawn under the stepper. It
 *   differs per screen: a new medicine shows its total, a running one what is left.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LengthSection(
    state: LengthFormState,
    enabled: Boolean,
    isError: Boolean,
    onChange: (LengthFormState) -> Unit,
    result: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MedsSectionTitle(icon = FcIcons.Event, title = stringResource(R.string.meds_length_title))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LengthMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.mode == mode,
                    onClick = { onChange(state.withMode(mode, LocalDate.now())) },
                    enabled = enabled,
                    label = { Text(text = stringResource(mode.labelRes())) },
                )
            }
        }

        when (state.mode) {
            LengthMode.NO_END -> Hint(stringResource(R.string.meds_length_no_end_hint))
            LengthMode.DAYS -> {
                QuantityField(
                    value = state.days,
                    onValueChange = { onChange(state.withDays(it)) },
                    onStep = { onChange(state.steppedDays(it)) },
                    unit = pluralStringResource(R.plurals.meds_length_day_unit, state.dayCount ?: 2),
                    enabled = enabled,
                    isError = isError || state.dayCount == null,
                    decreaseLabel = stringResource(R.string.meds_length_fewer_days),
                    increaseLabel = stringResource(R.string.meds_length_more_days),
                )
                result()
            }

            LengthMode.UNTIL_DATE -> {
                state.lastDay?.let { lastDay ->
                    DateCard(
                        label = stringResource(R.string.meds_stop_last_day),
                        date = lastDay,
                        enabled = enabled,
                        onPicked = { onChange(state.copy(lastDay = it)) },
                    )
                }
                Hint(stringResource(R.string.meds_length_date_hint))
            }

            LengthMode.NOT_SURE -> {
                state.reviewOn?.let { reviewOn ->
                    DateCard(
                        label = stringResource(R.string.meds_length_review_label),
                        date = reviewOn,
                        enabled = enabled,
                        onPicked = { onChange(state.copy(reviewOn = it)) },
                    )
                }
                Hint(stringResource(R.string.meds_length_review_hint))
            }
        }
        FieldError(visible = isError, message = R.string.meds_error_length)
    }
}

/** The total a new medicine comes to, with the number of doses adjustable. */
@Composable
fun NewCourseSummary(
    state: LengthFormState,
    preview: LengthPreview,
    enabled: Boolean,
    onChange: (LengthFormState) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    OutlinedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ReflowRow(
                modifier = Modifier.fillMaxWidth(),
                content = {
                    Text(
                        text = pluralStringResource(R.plurals.meds_length_total, preview.count, preview.count),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                },
                action = {
                    TextButton(
                        onClick = { editing = !editing },
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(if (editing) R.string.meds_length_done else R.string.meds_length_change))
                    }
                },
            )
            if (editing) {
                QuantityField(
                    value = preview.count.toString(),
                    onValueChange = { text -> text.trim().toIntOrNull()?.let { onChange(state.withDoses(it)) } },
                    onStep = { onChange(state.withDoses(preview.count + it)) },
                    unit = pluralStringResource(R.plurals.meds_unit_dose, preview.count),
                    enabled = enabled,
                    decreaseLabel = stringResource(R.string.meds_length_fewer_doses),
                    increaseLabel = stringResource(R.string.meds_length_more_doses),
                )
            }
            Hint(stringResource(R.string.meds_length_first, doseMoment(preview.first.scheduledLocal)))
            Hint(stringResource(R.string.meds_length_last, doseMoment(preview.last.scheduledLocal)))
        }
    }
}

/** Whether [stock] covers the [needed] doses: "Enough to finish, with 3 tablets left over". */
@Composable
fun enoughToFinishText(stock: BigDecimal, needed: BigDecimal, stockUnit: String): String {
    val spare = stock.max(BigDecimal.ZERO) - needed
    return when {
        needed.signum() == 0 -> stringResource(R.string.meds_length_stock_left_over)
        spare.signum() == 0 -> stringResource(R.string.meds_length_stock_enough)
        spare.signum() > 0 -> stringResource(R.string.meds_length_stock_spare, amountWithUnit(spare, stockUnit))
        else -> stringResource(R.string.meds_length_stock_short, amountWithUnit(spare.negate(), stockUnit))
    }
}

/** "Mon 4 Jan, 08:00", or "today, 16:00". */
@Composable
fun doseMoment(at: LocalDateTime): String {
    val time = formatTime(at.toLocalTime())
    return if (at.toLocalDate() == LocalDate.now()) {
        stringResource(R.string.meds_length_today_at, time)
    } else {
        stringResource(R.string.meds_length_date_at, localizedShortDate(at.toLocalDate()), time)
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A date shown in words that opens the calendar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateCard(label: String, date: LocalDate, enabled: Boolean, onPicked: (LocalDate) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    OutlinedCard(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button) { picking = true },
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = localizedWeekdayDate(date), style = MaterialTheme.typography.titleMedium)
        }
    }

    if (!picking) return
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    )
    DatePickerDialog(
        onDismissRequest = { picking = false },
        confirmButton = {
            val selected = picker.selectedDateMillis
            TextButton(
                onClick = {
                    if (selected != null) onPicked(Instant.ofEpochMilli(selected).atZone(ZoneOffset.UTC).toLocalDate())
                    picking = false
                },
                enabled = selected != null,
            ) { Text(text = stringResource(R.string.meds_dose_type_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { picking = false }) { Text(text = stringResource(R.string.cancel)) }
        },
    ) {
        DatePicker(state = picker)
    }
}

private fun LengthMode.labelRes(): Int = when (this) {
    LengthMode.NO_END -> R.string.meds_length_no_end
    LengthMode.DAYS -> R.string.meds_length_days
    LengthMode.UNTIL_DATE -> R.string.meds_length_until_date
    LengthMode.NOT_SURE -> R.string.meds_length_not_sure
}