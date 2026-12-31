package io.github.lgpy.familycare.feature.appointments.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.session.Session
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.ReflowRow
import io.github.lgpy.familycare.core.ui.patient.PatientTab
import io.github.lgpy.familycare.core.ui.patient.PatientTabIcon
import io.github.lgpy.familycare.feature.appointments.AppointmentsRoutes
import io.github.lgpy.familycare.feature.appointments.agenda.AgendaDay
import io.github.lgpy.familycare.feature.appointments.agenda.AgendaRowLine
import io.github.lgpy.familycare.feature.appointments.sessions.SessionActionsViewModel
import io.github.lgpy.familycare.feature.appointments.sessions.SessionSheets
import io.github.lgpy.familycare.feature.appointments.ui.AppointmentDayHeader
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * The Appointments tab of the patient profile (D29, docs/ux/screens.md §3).
 *
 * The module contributes it to the profile's extension point, so the app shell
 * opens this tab without importing the appointments screens (D5). The content is
 * that patient's upcoming appointments, or the past ones after "Past", drawn as
 * the Agenda's rows without the patient line (this tab has only one patient); "New
 * appointment" appears for owners and caregivers, the same rule the repository
 * enforces.
 */
class AppointmentsPatientTab : PatientTab {

    override val id: String = ID

    /** After medications' tab (10). */
    override val order: Int = 20

    override val titleRes: Int = R.string.appointments_tab_title

    /** Visits get the event symbol; filled while selected. */
    override val icon: PatientTabIcon = PatientTabIcon.EVENT

    @Composable
    override fun Content(patientId: PatientId, onNavigate: (String) -> Unit) {
        PatientAppointmentsSection(
            patientId = patientId.value,
            onAdd = { onNavigate(AppointmentsRoutes.newAppointment(patientId.value)) },
            onOpenAppointment = { appointmentId ->
                onNavigate(AppointmentsRoutes.appointmentDetail(appointmentId))
            },
            onChangeSessions = { seriesId -> onNavigate(AppointmentsRoutes.changeSessions(seriesId)) },
        )
    }

    companion object {

        /** Stable id of the tab, unique across the contributions. */
        const val ID: String = "appointments"
    }
}

/**
 * The tab's content: "New appointment" and "Past", then the upcoming days or the
 * past ones, cancelled appointments marked. Back or "Upcoming" leaves the past. It has no Scaffold of its own — the
 * profile owns the screen.
 */
@Composable
fun PatientAppointmentsSection(
    patientId: String,
    onAdd: () -> Unit,
    onOpenAppointment: (String) -> Unit,
    onChangeSessions: (seriesId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<PatientAppointmentsViewModel>(
        parameters = { parametersOf(patientId) },
    )
    val uiState by viewModel.uiState.collectAsState()
    val sessionActions = koinViewModel<SessionActionsViewModel>()
    val snackbar = remember { SnackbarHostState() }
    val onOpenSession = if (uiState.canWrite) sessionActions::openMenu else null

    var showPast by rememberSaveable { mutableStateOf(false) }
    // Each of the two lists starts at its top.
    val listState = rememberSaveable(showPast, saver = LazyListState.Saver) { LazyListState() }
    val days = if (showPast) uiState.pastDays else uiState.upcomingDays

    BackHandler(enabled = showPast) { showPast = false }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (uiState.loaded && !uiState.patientMissing) {
                item {
                    TabTop(
                        showPast = showPast,
                        onAdd = if (uiState.canWrite) onAdd else null,
                        onTogglePast = { showPast = !showPast },
                    )
                }
            }

            when {
                !uiState.loaded -> item { CircularProgressIndicator() }
                uiState.patientMissing -> item {
                    Text(
                        text = stringResource(R.string.appointments_patient_not_available),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }

                else -> {
                    if (days.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(
                                    if (showPast) R.string.appointments_past_empty else R.string.appointments_empty,
                                ),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(top = 16.dp),
                            )
                        }
                    }
                    patientDayGroups(days, uiState.today, onOpenAppointment, onOpenSession)
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    SessionSheets(
        viewModel = sessionActions,
        snackbar = snackbar,
        patientName = { uiState.patientName.orEmpty() },
        onChangeRegular = onChangeSessions,
    )
}

/** "New appointment", or which list this is when there is nothing to add, and the button to the other list. */
@Composable
private fun TabTop(showPast: Boolean, onAdd: (() -> Unit)?, onTogglePast: () -> Unit) = ReflowRow(
    modifier = Modifier.fillMaxWidth(),
    spacing = 4.dp,
    content = {
        if (onAdd != null && !showPast) {
            // The box takes the width, so the button keeps its own.
            Box {
                FilledTonalButton(onClick = onAdd, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(imageVector = FcIcons.Add, contentDescription = null)
                    Text(
                        text = stringResource(R.string.appointments_new),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        } else {
            Text(
                text = stringResource(if (showPast) R.string.appointments_past else R.string.appointments_upcoming),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    },
    action = {
        TextButton(onClick = onTogglePast, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(
                imageVector = if (showPast) FcIcons.Event else FcIcons.History,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = stringResource(if (showPast) R.string.appointments_upcoming else R.string.appointments_past),
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    },
)

private fun androidx.compose.foundation.lazy.LazyListScope.patientDayGroups(
    days: List<AgendaDay>,
    today: java.time.LocalDate,
    onOpenAppointment: (String) -> Unit,
    onOpenSession: ((Session) -> Unit)?,
) {
    days.forEach { day ->
        item(key = "day-${day.date}") {
            Column(modifier = Modifier.fillMaxWidth()) {
                AppointmentDayHeader(date = day.date, today = today)
            }
        }
        items(day.rows, key = { it.key }) { row ->
            AgendaRowLine(
                row = row,
                showPatient = false,
                onOpenAppointment = onOpenAppointment,
                onOpenSession = onOpenSession,
            )
        }
    }
}
