package io.github.lgpy.familycare.feature.appointments.sessions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PatientAvatar
import io.github.lgpy.familycare.feature.appointments.form.AppointmentDateDialog
import io.github.lgpy.familycare.feature.appointments.form.AppointmentTimeDialog
import io.github.lgpy.familycare.feature.appointments.ui.FieldError
import io.github.lgpy.familycare.feature.appointments.ui.formatAppointmentTime
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** Sets up regular sessions, or changes their days and times from a date on (D43). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionFormScreen(
    seriesId: String?,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<SessionFormViewModel>(parameters = { parametersOf(seriesId.orEmpty()) })
    val state by viewModel.uiState.collectAsState()

    LaunchedEffect(state.saved) { if (state.saved) onSaved() }

    var choosingDate by remember { mutableStateOf(false) }
    var choosingTime by remember { mutableStateOf<TimeTarget?>(null) }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        bottomBar = { if (state.loaded && !state.missing) SaveBar(state, viewModel::save) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(FcIcons.Close, contentDescription = stringResource(R.string.close))
                }
                Text(
                    text = stringResource(
                        if (state.isChange) R.string.sessions_form_change_title else R.string.sessions_form_title,
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            when {
                !state.loaded -> CircularProgressIndicator()
                state.missing -> Text(stringResource(R.string.sessions_missing))
                else -> {
                    Who(state, viewModel::onPatient)
                    OutlinedTextField(
                        value = state.name,
                        onValueChange = viewModel::onName,
                        label = { Text(stringResource(R.string.sessions_name)) },
                        placeholder = { Text(stringResource(R.string.sessions_name_example)) },
                        singleLine = true,
                        isError = state.nameTooLong,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FieldError(visible = state.nameTooLong, message = R.string.sessions_name_too_long)

                    Heading(R.string.sessions_which_days)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DayOfWeek.entries.forEach { day ->
                            DayToggle(day, chosen = day in state.days, onToggle = { viewModel.onDayToggled(day) })
                        }
                    }

                    Heading(R.string.sessions_what_time)
                    if (state.timePerDay) {
                        state.days.sorted().forEach { day ->
                            ValueButton(
                                label = day.getDisplayName(TextStyle.FULL, currentLocale()),
                                value = formatAppointmentTime(state.timeOn(day)),
                                onClick = { choosingTime = TimeTarget(day, state.timeOn(day)) },
                            )
                        }
                    } else {
                        ValueButton(
                            label = stringResource(R.string.sessions_starts_at),
                            value = formatAppointmentTime(state.time),
                            onClick = { choosingTime = TimeTarget(null, state.time) },
                        )
                    }
                    TextButton(onClick = { viewModel.onTimePerDay(!state.timePerDay) }) {
                        Text(
                            stringResource(
                                if (state.timePerDay) R.string.sessions_times_same else R.string.sessions_times_differ,
                            ),
                        )
                    }

                    Heading(R.string.sessions_how_long)
                    Length(state.minutes, viewModel::onLength)

                    ValueButton(
                        label = stringResource(R.string.sessions_from),
                        value = fullDay(state.from),
                        onClick = { choosingDate = true },
                    )
                    OutlinedTextField(
                        value = state.place,
                        onValueChange = viewModel::onPlace,
                        label = { Text(stringResource(R.string.sessions_place)) },
                        singleLine = true,
                        isError = state.placeTooLong,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FieldError(visible = state.placeTooLong, message = R.string.appointments_error_place)

                    FormSummary(state)
                }
            }
        }
    }

    if (choosingDate) {
        AppointmentDateDialog(
            initial = state.from,
            // Sessions that already happened are never rewritten.
            earliest = state.today.takeIf { state.isChange },
            onDismiss = { choosingDate = false },
            onConfirm = {
                choosingDate = false
                viewModel.onFrom(it)
            },
        )
    }
    choosingTime?.let { target ->
        AppointmentTimeDialog(
            initial = target.time,
            onDismiss = { choosingTime = null },
            onConfirm = {
                choosingTime = null
                viewModel.onTime(it, target.day)
            },
        )
    }
}

/** Whose time the picker is choosing: one day's, or every day's when [day] is null. */
private data class TimeTarget(val day: DayOfWeek?, val time: LocalTime)

@Composable
private fun Heading(text: Int) = Text(
    text = stringResource(text),
    style = MaterialTheme.typography.titleMedium,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(top = 4.dp),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Who(state: SessionFormUiState, onPatient: (String) -> Unit) {
    Heading(R.string.appointments_section_who)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.patients.filter { !state.isChange || it.id == state.patientId }.forEach { patient ->
            FilterChip(
                selected = patient.id == state.patientId,
                onClick = { if (!state.isChange) onPatient(patient.id) },
                label = { Text(patient.name) },
                leadingIcon = { PatientAvatar(PatientId(patient.id), patient.name, size = 24.dp) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

/**
 * A value that opens a picker: its name on the left, what is chosen on the
 * right, or below it when both do not fit, as with large text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ValueButton(label: String, value: String, onClick: () -> Unit) = OutlinedButton(
    onClick = onClick,
    shape = RoundedCornerShape(12.dp),
    modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp),
) {
    FlowRow(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.weight(1f)) {
        Text(label, modifier = Modifier.padding(end = 12.dp))
        Text(value, fontWeight = FontWeight.Bold)
    }
}

/** One weekday to switch on or off, narrow enough for the week to fit in a row. */
@Composable
private fun DayToggle(day: DayOfWeek, chosen: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val full = day.getDisplayName(TextStyle.FULL, currentLocale())
    Surface(
        checked = chosen,
        onCheckedChange = { onToggle() },
        shape = RoundedCornerShape(12.dp),
        color = if (chosen) scheme.primary else scheme.surface,
        contentColor = if (chosen) scheme.onPrimary else scheme.onSurface,
        border = if (chosen) null else BorderStroke(1.dp, scheme.outline),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = full },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(
                text = day.getDisplayName(TextStyle.SHORT, currentLocale()),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

@Composable
private fun Length(minutes: Int, onLength: (longer: Boolean) -> Unit) = Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier = Modifier.fillMaxWidth(),
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(6.dp)) {
        FilledTonalIconButton(onClick = { onLength(false) }) {
            Icon(FcIcons.Remove, contentDescription = stringResource(R.string.sessions_shorter))
        }
        Text(
            text = lengthText(minutes),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        FilledTonalIconButton(onClick = { onLength(true) }) {
            Icon(FcIcons.Add, contentDescription = stringResource(R.string.sessions_longer))
        }
    }
}

/** "4 h", "3 h 45 min" or "45 min". */
@Composable
private fun lengthText(minutes: Int): String {
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours == 0 -> stringResource(R.string.sessions_length_minutes, rest)
        rest == 0 -> stringResource(R.string.sessions_length_hours, hours)
        else -> stringResource(R.string.sessions_length_both, hours, rest)
    }
}

@Composable
private fun FormSummary(state: SessionFormUiState) {
    val first = state.firstSession
    if (first == null) {
        Summary(stringResource(R.string.sessions_choose_day), null)
        return
    }
    val times = if (state.timetable.days.values.distinct().size == 1) {
        hours(first, first.plusMinutes(state.minutes.toLong()))
    } else {
        stringResource(R.string.sessions_own_times)
    }
    val start = stringResource(R.string.sessions_first, fullDay(first.toLocalDate()))
    val past = if (state.isChange) "\n" + stringResource(R.string.sessions_change_note) else ""
    Summary(everyDays(state.days), "$times\n$start$past")
}

@Composable
private fun SaveBar(state: SessionFormUiState, onSave: () -> Unit) = Surface(tonalElevation = 3.dp) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        val problem = when {
            state.failed -> R.string.appointments_error_unknown
            !state.canWrite -> R.string.appointments_error_not_allowed
            else -> null
        }
        FieldError(visible = problem != null, message = problem ?: R.string.appointments_error_unknown)
        Button(
            onClick = onSave,
            enabled = state.canSave && !state.saving,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(if (state.isChange) R.string.sessions_save_change else R.string.sessions_save))
        }
    }
}
