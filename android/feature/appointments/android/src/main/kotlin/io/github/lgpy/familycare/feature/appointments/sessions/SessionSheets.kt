package io.github.lgpy.familycare.feature.appointments.sessions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.session.Session
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.feature.appointments.form.AppointmentDateDialog
import io.github.lgpy.familycare.feature.appointments.form.AppointmentTimeDialog
import io.github.lgpy.familycare.feature.appointments.ui.formatAppointmentTime
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

/** The session menu, the "move" panel and the message with Undo, for any screen that lists sessions. */
@Composable
fun SessionSheets(
    viewModel: SessionActionsViewModel,
    snackbar: SnackbarHostState,
    patientName: (Session) -> String,
    onChangeRegular: (seriesId: String) -> Unit,
) {
    val state by viewModel.state.collectAsState()

    state.menu?.let { session ->
        SessionMenu(
            session = session,
            patientName = patientName(session),
            onMove = { viewModel.startMove(session) },
            onCancelled = { viewModel.setCancelled(session, it) },
            onStop = { viewModel.startStop(session) }.takeIf { viewModel.canStop(session) },
            onChangeRegular = {
                viewModel.close()
                onChangeRegular(session.series.id)
            },
            onDismiss = viewModel::close,
        )
    }
    state.picker?.let { picker -> PickerSheet(picker, viewModel) }
    state.stop?.let { stop -> StopSheet(stop, patientName(stop.session), viewModel) }

    state.notice?.let { notice ->
        val message = when (notice) {
                is SessionNotice.Moved -> stringResource(R.string.sessions_done_moved)
                is SessionNotice.Cancelled -> stringResource(R.string.sessions_done_cancelled)
                is SessionNotice.Restored -> stringResource(R.string.sessions_done_restored)
                is SessionNotice.ExtraAdded -> stringResource(R.string.sessions_done_extra)
                is SessionNotice.Stopped -> stringResource(R.string.sessions_done_stopped, fullDay(notice.from))
                SessionNotice.Failed -> stringResource(R.string.appointments_error_unknown)
        }
        val undo = stringResource(R.string.sessions_undo).takeIf { notice != SessionNotice.Failed }
        LaunchedEffect(notice) {
            val result = snackbar.showSnackbar(message, actionLabel = undo, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) viewModel.undo(notice)
            viewModel.noticeShown(notice)
        }
    }
}

@Composable
private fun SessionMenu(
    session: Session,
    patientName: String,
    onMove: () -> Unit,
    onCancelled: (Boolean) -> Unit,
    onChangeRegular: () -> Unit,
    /** Null once the regular sessions have stopped. */
    onStop: (() -> Unit)?,
    onDismiss: () -> Unit,
) = Sheet(onDismiss) {
    Column {
        SheetTitle(session.series.name)
        Text(text = fullDayTime(session.start), style = MaterialTheme.typography.bodyLarge)
        val days = if (onStop == null) emptySet() else session.series.lastRegular?.days?.keys.orEmpty()
        Text(
            text = if (days.isEmpty()) patientName else patientName + " · " + everyDays(days),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        sessionStatus(session)?.let { Box(Modifier.padding(top = 6.dp)) { SessionStatusChip(it) } }
    }
    if (session.cancelled) {
        SheetOption(
            stringResource(R.string.sessions_restore),
            stringResource(R.string.sessions_restore_hint),
        ) { onCancelled(false) }
    } else {
        SheetOption(stringResource(R.string.sessions_move), stringResource(R.string.sessions_move_hint), onClick = onMove)
        SheetOption(
            stringResource(R.string.sessions_cancel),
            stringResource(if (session.extra) R.string.sessions_cancel_extra_hint else R.string.sessions_cancel_hint),
        ) { onCancelled(true) }
    }
    SheetOption(
        title = stringResource(R.string.sessions_change),
        hint = stringResource(R.string.sessions_change_hint),
        onClick = onChangeRegular,
    )
    onStop?.let {
        SheetOption(
            title = stringResource(R.string.sessions_stop),
            hint = session.series.stopsFrom?.let { day -> stringResource(R.string.sessions_stop_planned, fullDay(day)) }
                ?: stringResource(R.string.sessions_stop_hint),
            titleColor = MaterialTheme.colorScheme.error,
            onClick = it,
        )
    }
    TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.close)) }
}

@Composable
private fun StopSheet(stop: SessionStop, patientName: String, viewModel: SessionActionsViewModel) =
    Sheet(viewModel::close) {
        var choosingDate by remember { mutableStateOf(false) }

        Column {
            SheetTitle(stringResource(R.string.sessions_stop_title))
            Text(
                text = patientName + " · " + stop.plan.series.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ValueButton(
            label = stringResource(R.string.sessions_stop_from),
            value = fullDay(stop.from),
            onClick = { choosingDate = true },
        )
        Summary(
            title = stop.last?.let { stringResource(R.string.sessions_stop_last, fullDay(it.date)) }
                ?: stringResource(R.string.sessions_stop_none_left),
            text = stringResource(if (stop.someRemain) R.string.sessions_stop_some_remain else R.string.sessions_stop_note),
        )
        Button(
            onClick = viewModel::confirmStop,
            enabled = !stop.saving,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.sessions_stop_confirm)) }
        TextButton(onClick = viewModel::close, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.sessions_stop_keep))
        }

        if (choosingDate) {
            AppointmentDateDialog(
                initial = stop.from,
                // Sessions that already happened are never rewritten.
                earliest = stop.today,
                onDismiss = { choosingDate = false },
                onConfirm = {
                    choosingDate = false
                    viewModel.pickStopDay(it)
                },
            )
        }
    }
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickerSheet(picker: SessionPicker, viewModel: SessionActionsViewModel) = Sheet(viewModel::close) {
    var choosingTime by remember { mutableStateOf(false) }

    Column {
        SheetTitle(stringResource(if (picker.session == null) R.string.sessions_extra_title else R.string.sessions_move))
        Text(
            text = picker.session?.let { stringResource(R.string.sessions_now, fullDayTime(it.start)) }
                ?: picker.plan.series.name,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Question(stringResource(if (picker.session == null) R.string.sessions_extra_day else R.string.sessions_to_which_day))
    if (picker.calendar) {
        SessionCalendar(picker, onPick = viewModel::pickDay)
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val busy = picker.busyDays(picker.days.first(), picker.days.last())
            val pattern = DateTimeFormatter.ofPattern("EEE d", currentLocale())
            picker.days.forEach { day ->
                DayButton(
                    label = day.format(pattern),
                    hint = when (day) {
                        picker.session?.date -> stringResource(R.string.sessions_same_day)
                        in busy -> stringResource(R.string.sessions_has_session)
                        else -> day.format(DateTimeFormatter.ofPattern("MMMM", currentLocale()))
                    },
                    selected = day == picker.day,
                    onClick = { viewModel.pickDay(day) },
                )
            }
            DayButton(
                label = stringResource(R.string.sessions_other),
                hint = stringResource(R.string.sessions_calendar),
                selected = false,
                onClick = viewModel::showCalendar,
            )
        }
    }

    Question(stringResource(R.string.sessions_what_time))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        picker.times.forEach { time ->
            FilterChip(
                selected = time == picker.time,
                onClick = { viewModel.pickTime(time) },
                label = { Text(formatAppointmentTime(time)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        FilterChip(
            selected = false,
            onClick = { choosingTime = true },
            label = { Text(stringResource(R.string.sessions_other)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
    }

    Summary(
        title = fullDayTime(picker.target),
        text = when {
            picker.isDouble -> stringResource(R.string.sessions_two_that_day)
            picker.session == null -> stringResource(R.string.sessions_extra_note)
            else -> stringResource(R.string.sessions_only_this)
        },
    )
    Button(
        onClick = viewModel::confirm,
        enabled = picker.canConfirm && !picker.saving,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(stringResource(if (picker.session == null) R.string.sessions_extra_add else R.string.sessions_move_it))
    }

    if (choosingTime) {
        AppointmentTimeDialog(
            initial = picker.time,
            onDismiss = { choosingTime = false },
            onConfirm = { time: LocalTime ->
                choosingTime = false
                viewModel.pickTime(time)
            },
        )
    }
}

/** A month with the days that have a session marked, and the one being moved outlined. */
@Composable
private fun SessionCalendar(picker: SessionPicker, onPick: (LocalDate) -> Unit) {
    var month by remember { mutableStateOf(YearMonth.from(picker.day)) }
    val locale = currentLocale()
    val scheme = MaterialTheme.colorScheme
    val busy = remember(month, picker.plan, picker.session) { picker.busyDays(month.atDay(1), month.atEndOfMonth()) }
    val hasSession = stringResource(R.string.sessions_has_session)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { month = month.minusMonths(1) }) {
                Icon(
                    FcIcons.ChevronRight,
                    contentDescription = stringResource(R.string.sessions_month_before),
                    modifier = Modifier.rotate(180f),
                )
            }
            Text(
                text = month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale)).replaceFirstChar { it.titlecase(locale) },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { month = month.plusMonths(1) }) {
                Icon(FcIcons.ChevronRight, contentDescription = stringResource(R.string.sessions_month_after))
            }
        }
        Row(Modifier.clearAndSetSemantics {}) {
            DayOfWeek.entries.forEach { day ->
                Text(
                    text = day.getDisplayName(TextStyle.NARROW, locale),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        val blanks = month.atDay(1).dayOfWeek.value - 1
        val cells = List<LocalDate?>(blanks) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
        cells.chunked(DayOfWeek.entries.size).forEach { week ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DayOfWeek.entries.indices.forEach { index ->
                    val day = week.getOrNull(index)
                    if (day == null) {
                        Box(Modifier.weight(1f))
                    } else {
                        val chosen = day == picker.day
                        val moving = day == picker.session?.date
                        val name = fullDay(day) + if (day in busy) ", $hasSession" else ""
                        Surface(
                            onClick = { onPick(day) },
                            shape = RoundedCornerShape(12.dp),
                            color = when {
                                chosen -> scheme.primary
                                day in busy -> scheme.primaryContainer
                                else -> scheme.surface
                            },
                            contentColor = when {
                                chosen -> scheme.onPrimary
                                day in busy -> scheme.onPrimaryContainer
                                else -> scheme.onSurface
                            },
                            border = if (moving) BorderStroke(2.dp, scheme.tertiary) else null,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = name
                                    selected = chosen
                                },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(day.dayOfMonth.toString(), Modifier.clearAndSetSemantics {}, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        Text(
            text = stringResource(
                if (picker.session == null) R.string.sessions_calendar_key_extra else R.string.sessions_calendar_key,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DayButton(label: String, hint: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) scheme.primary else scheme.surfaceContainerLow,
        contentColor = if (selected) scheme.onPrimary else scheme.onSurface,
        border = if (selected) null else BorderStroke(1.dp, scheme.outline),
        selected = selected,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            Text(hint, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The bottom sheet every session panel uses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { content() }
    }
}

@Composable
internal fun SheetTitle(text: String) =
    Text(text = text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

@Composable
private fun Question(text: String) =
    Text(text = text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

/** One choice of a sheet: what it does, and what that means. */
@Composable
internal fun SheetOption(
    title: String,
    hint: String,
    titleColor: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, color = titleColor)
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The green box that says what will be saved. */
@Composable
internal fun Summary(title: String, text: String?) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(scheme.primaryContainer, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            color = scheme.onPrimaryContainer,
        )
        text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.onPrimaryContainer) }
    }
}
