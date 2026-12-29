package io.github.lgpy.familycare.feature.appointments.agenda

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.core.domain.session.SessionPlan
import io.github.lgpy.familycare.core.domain.session.SessionRepository
import io.github.lgpy.familycare.feature.appointments.data.AppointmentEntry
import io.github.lgpy.familycare.feature.appointments.data.AppointmentRepository
import io.github.lgpy.familycare.feature.appointments.sessions.SessionEntry
import io.github.lgpy.familycare.feature.appointments.sessions.pastEntries
import io.github.lgpy.familycare.feature.appointments.sessions.upcomingEntries
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * The Agenda tab (docs/domain/appointments.md "Screens"): every patient's
 * appointments grouped by day, a filter per patient and a "Show past" toggle.
 *
 * The split between upcoming and past uses each appointment's own instant (its
 * local start in its own zone), not the phone's wall clock, so an appointment
 * abroad is past when it is past there. Grouping uses the appointment's local
 * date for the same reason.
 *
 * The ViewModel knows nothing about Android: the screen turns [AgendaDay.date]
 * into "Today", "Tomorrow" or a localized weekday.
 */
class AgendaViewModel(
    appointmentRepository: AppointmentRepository,
    sessionRepository: SessionRepository,
    patientRepository: PatientRepository,
    careCircleRepository: CareCircleRepository,
    private val clock: () -> Instant = { Instant.now() },
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {

    private val local = MutableStateFlow(LocalState())

    val uiState: StateFlow<AgendaUiState> = combine(
        appointmentRepository.observeAgenda(includeCancelled = true),
        patientRepository.patients,
        careCircleRepository.myRole,
        sessionRepository.plans,
        local,
    ) { entries, patients, role, allPlans, state ->
        val now = clock()
        val visible = entries.filter { entry ->
            state.patientId == null || entry.appointment.patientId.value == state.patientId
        }
        val upcoming = visible.filter { !it.appointment.startInstant().isBefore(now) }
        val past = visible.filter { it.appointment.startInstant().isBefore(now) }

        // Archived people have no name here, so their sessions are left out.
        val names = patients.associate { it.id to it.displayName }
        val plans = allPlans.filter { plan ->
            plan.series.patientId in names &&
                (state.patientId == null || plan.series.patientId.value == state.patientId)
        }

        AgendaUiState(
            loaded = true,
            canWrite = role.canWrite,
            today = now.atZone(zone).toLocalDate(),
            patients = patients.map { PatientFilter(id = it.id.value, name = it.displayName) },
            selectedPatientId = state.patientId,
            showPast = state.showPast,
            upcomingDays = upcoming.groupByDay(ascending = true, plans.upcomingEntries(now, names)),
            pastDays = if (state.showPast) {
                past.groupByDay(ascending = false, plans.pastEntries(now, names))
            } else {
                emptyList()
            },
            extraFor = plans.filter { it.series.runsAfter(now.atZone(it.series.zone).toLocalDate()) },
            names = names.mapKeys { it.key.value },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AgendaUiState(),
    )

    /** Filters the list to one patient, or back to every patient with null. */
    fun selectPatient(patientId: String?) {
        local.update { it.copy(patientId = patientId) }
    }

    /** Shows or hides the past appointments below the upcoming ones. */
    fun togglePast() {
        local.update { it.copy(showPast = !it.showPast) }
    }

    private data class LocalState(
        val patientId: String? = null,
        val showPast: Boolean = false,
    )
}

/** One day of the agenda: its local date, that day's appointments and its regular sessions. */
data class AgendaDay(
    val date: LocalDate,
    val entries: List<AppointmentEntry>,
    val sessions: List<SessionEntry> = emptyList(),
) {
    /** Both together, in the order they start. */
    val rows: List<AgendaRow>
        get() = (entries.map { AgendaRow.Visit(it) } + sessions.map { AgendaRow.Regular(it) })
            .sortedWith(compareBy({ it.time }, { it.key }))
}

/** One row of a day. */
sealed interface AgendaRow {
    val time: LocalTime

    /** Unique in the whole list. */
    val key: String

    data class Visit(val entry: AppointmentEntry) : AgendaRow {
        override val time: LocalTime get() = entry.appointment.localTime
        override val key: String get() = "appointment-${entry.appointment.id.value}"
    }

    data class Regular(val entry: SessionEntry) : AgendaRow {
        override val time: LocalTime get() = entry.session.start.toLocalTime()
        override val key: String get() = "session-${entry.session.id}"
    }
}

/** One chip of the patient filter. */
data class PatientFilter(val id: String, val name: String)

/** What the Agenda shows. */
data class AgendaUiState(
    val loaded: Boolean = false,
    /** Whether the signed-in role may create and edit (owner or caregiver). */
    val canWrite: Boolean = false,
    /** "Today" in the phone's zone, so the screen can label the first groups. */
    val today: LocalDate = LocalDate.MIN,
    val patients: List<PatientFilter> = emptyList(),
    val selectedPatientId: String? = null,
    val showPast: Boolean = false,
    val upcomingDays: List<AgendaDay> = emptyList(),
    val pastDays: List<AgendaDay> = emptyList(),
    /** The regular sessions an extra one can be added to. */
    val extraFor: List<SessionPlan> = emptyList(),
    /** Names by patient id. */
    val names: Map<String, String> = emptyMap(),
) {
    /** Whether there is nothing to show at all. */
    val isEmpty: Boolean get() = loaded && upcomingDays.isEmpty() && pastDays.isEmpty()
}

/** Groups entries by their local date, earliest day first (or latest, for past). */
internal fun List<AppointmentEntry>.groupByDay(
    ascending: Boolean,
    sessions: List<SessionEntry> = emptyList(),
): List<AgendaDay> {
    val byDate = groupBy { it.appointment.localDate }
    val sessionsByDate = sessions.groupBy { it.session.date }
    val days = (byDate.keys + sessionsByDate.keys).map { date ->
        AgendaDay(
            date = date,
            entries = byDate[date].orEmpty().sortedWith(
                compareBy({ it.appointment.localTime }, { it.appointment.id.value }),
            ),
            sessions = sessionsByDate[date].orEmpty(),
        )
    }
    return if (ascending) days.sortedBy { it.date } else days.sortedByDescending { it.date }
}
