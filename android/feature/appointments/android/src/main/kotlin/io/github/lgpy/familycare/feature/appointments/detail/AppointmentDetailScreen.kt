package io.github.lgpy.familycare.feature.appointments.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.HeadlineSmallTitleTopPadding
import io.github.lgpy.familycare.core.ui.components.PatientAvatar
import io.github.lgpy.familycare.core.ui.components.SectionHeader
import io.github.lgpy.familycare.feature.appointments.domain.Appointment
import io.github.lgpy.familycare.feature.appointments.sessions.currentLocale
import io.github.lgpy.familycare.feature.appointments.sessions.fullDay
import io.github.lgpy.familycare.feature.appointments.ui.PreparationTags
import io.github.lgpy.familycare.feature.appointments.ui.dayLabel
import io.github.lgpy.familycare.feature.appointments.ui.formatAppointmentTime
import io.github.lgpy.familycare.feature.appointments.ui.icon
import io.github.lgpy.familycare.feature.appointments.ui.labelRes
import io.github.lgpy.familycare.feature.appointments.ui.messageRes
import java.time.LocalDate
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * One appointment (docs/domain/appointments.md "Screens"): every field, the
 * preparation highlighted, and the actions the role allows — edit, cancel and
 * "schedule follow-up" for owners and caregivers, delete for owners only.
 *
 * Both destructive actions ask first: cancelling keeps the history, deleting
 * does not.
 */
@Composable
fun AppointmentDetailScreen(
    appointmentId: String,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onFollowUp: (String) -> Unit,
    onDeleted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<AppointmentDetailViewModel>(
        parameters = { parametersOf(appointmentId) },
    )
    val uiState by viewModel.uiState.collectAsState()

    var confirmingCancel by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.deleted) {
        if (uiState.deleted) onDeleted()
    }

    Scaffold(modifier = modifier.fillMaxSize()) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            DetailTopBar(
                title = uiState.appointment?.let { it.title ?: stringResource(it.kind.labelRes()) }
                    ?: stringResource(R.string.appointments_agenda_title),
                state = uiState,
                onBack = onBack,
                onEdit = { onEdit(appointmentId) },
                onCancel = { confirmingCancel = true },
                onDelete = { confirmingDelete = true },
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    !uiState.loaded -> CircularProgressIndicator()
                    uiState.missing -> Text(
                        text = stringResource(R.string.appointments_not_found),
                        style = MaterialTheme.typography.bodyLarge,
                    )

                    uiState.appointment != null -> {
                        val appointment = uiState.appointment!!
                        AppointmentDetails(
                            appointment = appointment,
                            today = uiState.today,
                            patientName = uiState.patientName,
                            companionName = uiState.companionName,
                        )

                        uiState.actionError?.let { error ->
                            Text(
                                text = stringResource(error.messageRes()),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        if (uiState.canEdit) {
                            OutlinedButton(
                                onClick = { onFollowUp(appointmentId) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 16.dp)
                                    .heightIn(min = 48.dp),
                            ) {
                                Text(text = stringResource(R.string.appointments_schedule_follow_up))
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmingCancel) {
        ConfirmDialog(
            title = R.string.appointments_cancel_confirm_title,
            body = R.string.appointments_cancel_confirm_body,
            confirmLabel = R.string.appointments_cancel_appointment,
            onDismiss = { confirmingCancel = false },
            onConfirm = {
                confirmingCancel = false
                viewModel.cancel()
            },
        )
    }
    if (confirmingDelete) {
        ConfirmDialog(
            title = R.string.appointments_delete_confirm_title,
            body = R.string.appointments_delete_confirm_body,
            confirmLabel = R.string.appointments_delete,
            onDismiss = { confirmingDelete = false },
            onConfirm = {
                confirmingDelete = false
                viewModel.delete()
            },
        )
    }
}

/** Back, the appointment's name, Edit, and a menu with Cancel and Delete. */
@Composable
private fun DetailTopBar(
    title: String,
    state: AppointmentDetailUiState,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    // The same place and size as PushedScreenHeader, with actions at the end.
    Row(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        IconButton(onClick = onBack) {
            Icon(imageVector = FcIcons.ArrowBack, contentDescription = stringResource(R.string.back))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .weight(1f)
                .padding(top = HeadlineSmallTitleTopPadding, start = 4.dp),
        )
        if (state.canEdit) {
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = FcIcons.Edit,
                    contentDescription = stringResource(R.string.appointments_edit),
                )
            }
        }
        if (state.appointment != null && (state.canEdit || state.canDelete)) {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = FcIcons.MoreVert,
                        contentDescription = stringResource(R.string.appointments_actions),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (state.canEdit) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.appointments_cancel_appointment)) },
                            enabled = !state.cancelling,
                            onClick = {
                                menuOpen = false
                                onCancel()
                            },
                        )
                    }
                    if (state.canDelete) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.appointments_delete)) },
                            enabled = !state.deleting,
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** When it is first, then who, where and what to do before going. */
@Composable
private fun AppointmentDetails(
    appointment: Appointment,
    today: LocalDate,
    patientName: String?,
    companionName: String?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WhenCard(appointment, today)

        if (appointment.isCancelled) {
            Text(
                text = stringResource(R.string.appointments_cancelled_detail),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (patientName != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PatientAvatar(patientId = appointment.patientId, name = patientName, size = 36.dp)
                Text(
                    text = patientName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Without a title of its own, the kind is already the screen's title.
        if (appointment.title != null) {
            DetailRow(icon = appointment.kind.icon(), text = stringResource(appointment.kind.labelRes()))
        }
        appointment.place?.let { place ->
            DetailRow(
                icon = FcIcons.LocationOn,
                text = place,
                label = stringResource(R.string.appointments_field_place),
            )
        }
        appointment.doctor?.let { doctor ->
            DetailRow(
                icon = FcIcons.Stethoscope,
                text = doctor,
                label = stringResource(R.string.appointments_field_doctor),
            )
        }
        if (companionName != null) {
            DetailRow(
                icon = FcIcons.Group,
                text = stringResource(R.string.appointments_field_companion) + ": " + companionName,
            )
        }

        appointment.preparation?.let { preparation ->
            SectionHeader(
                title = stringResource(R.string.appointments_before_going),
                icon = FcIcons.Checklist,
                modifier = Modifier.padding(top = 8.dp),
            )
            PreparationTags(preparation)
        }

        appointment.notes?.let { notes ->
            SectionHeader(
                title = stringResource(R.string.appointments_field_notes),
                icon = FcIcons.StickyNote2,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(text = notes, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/**
 * "Tomorrow, 09:00" with the full date below. Any other day has its full date in
 * the large line, so nothing is said twice.
 */
@Composable
private fun WhenCard(appointment: Appointment, today: LocalDate) {
    val locale = currentLocale()
    val date = appointment.localDate
    val near = date == today || date == today.plusDays(1)
    val fullDate = fullDay(date, withYear = date.year != today.year)
    val below = listOfNotNull(
        fullDate.takeIf { near },
        appointment.durationMinutes?.let { stringResource(R.string.appointments_detail_duration, it) },
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(
                    R.string.appointments_card_when,
                    if (near) dayLabel(date, today) else fullDate.replaceFirstChar { it.titlecase(locale) },
                    formatAppointmentTime(appointment.localTime),
                ),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            if (below.isNotEmpty()) {
                Text(text = below.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * One fact with its icon. [label] is what TalkBack calls the icon, for a fact
 * whose text does not say what it is.
 */
@Composable
private fun DetailRow(icon: ImageVector, text: String, label: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Text(text = text, style = MaterialTheme.typography.bodyLarge)
    }
}
@Composable
private fun ConfirmDialog(
    title: Int,
    body: Int,
    confirmLabel: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(title)) },
        text = { Text(text = stringResource(body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(confirmLabel))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.cancel))
            }
        },
    )
}
