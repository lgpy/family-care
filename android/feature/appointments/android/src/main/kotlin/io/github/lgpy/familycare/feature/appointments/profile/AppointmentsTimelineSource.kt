package io.github.lgpy.familycare.feature.appointments.profile

import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.session.Session
import io.github.lgpy.familycare.core.domain.session.SessionRepository
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.patient.TimelineEntry
import io.github.lgpy.familycare.core.ui.patient.TimelineKind
import io.github.lgpy.familycare.core.ui.patient.TimelineSource
import io.github.lgpy.familycare.core.ui.patient.TimelineText
import io.github.lgpy.familycare.feature.appointments.AppointmentsRoutes
import io.github.lgpy.familycare.feature.appointments.data.AppointmentRepository
import io.github.lgpy.familycare.feature.appointments.domain.Appointment
import io.github.lgpy.familycare.feature.appointments.sessions.movedFromDay
import io.github.lgpy.familycare.feature.appointments.ui.formatAppointmentTime
import io.github.lgpy.familycare.feature.appointments.ui.labelRes
import io.github.lgpy.familycare.feature.appointments.ui.timelineKind
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * The appointments module's contribution to the patient's History tab
 * (docs/domain/appointments.md "Screens"; D29): one entry per appointment, past
 * and upcoming, at its start instant.
 *
 * Text is localized here, through the [TimelineText] the app builds from its
 * `Resources`, so the shell's History tab needs to know nothing about
 * appointments (D5). The title is the appointment's own title, or the localized
 * kind when it has none; the detail is the place and doctor. A cancelled
 * appointment stays in the history, marked as cancelled, as the domain says.
 * Every entry opens the appointment's detail screen.
 */
class AppointmentsTimelineSource(
    private val appointmentRepository: AppointmentRepository,
    private val sessionRepository: SessionRepository,
    private val text: TimelineText,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val locale: () -> Locale = { Locale.getDefault() },
) : TimelineSource {

    override fun entries(patientId: PatientId): Flow<List<TimelineEntry>> =
        combine(
            appointmentRepository.observeForPatient(patientId),
            sessionRepository.plans,
        ) { appointments, plans ->
            val sessions = plans
                .filter { it.series.patientId == patientId }
                .flatMap { it.sessions(today().minusYears(HISTORY_YEARS), today().plusYears(1)) }
                .filter { it.isChanged }
            (appointments.map { entryFor(it) } + sessions.map { entryFor(it) }).sortedByDescending { it.at }
        }

    /** A session that was moved, did not happen or was extra; the usual ones are not events. */
    private fun entryFor(session: Session) = TimelineEntry(
        id = "session:${session.id}",
        at = session.startInstant(),
        title = session.series.name,
        detail = listOfNotNull(
            text.get(R.string.sessions_extra).takeIf { session.extra },
            text.get(
                R.string.sessions_moved_from_day,
                movedFromDay(session, locale()),
                formatAppointmentTime(session.original.toLocalTime()),
            ).takeIf { session.isMoved },
            text.get(R.string.sessions_not_happening).takeIf { session.cancelled },
        ).joinToString(DETAIL_SEPARATOR),
        kind = TimelineKind.APPOINTMENT_OTHER,
        route = AppointmentsRoutes.AGENDA,
    )

    private fun entryFor(appointment: Appointment): TimelineEntry {
        val title = appointment.title ?: text.get(appointment.kind.labelRes())
        val detail = listOfNotNull(
            appointment.place,
            appointment.doctor,
            appointment.cancelledAt?.let { text.get(R.string.appointments_cancelled) },
        )
            .takeIf { it.isNotEmpty() }
            ?.joinToString(DETAIL_SEPARATOR)

        return TimelineEntry(
            id = "appointment:${appointment.id.value}",
            at = appointment.startInstant(),
            title = title,
            detail = detail,
            kind = appointment.kind.timelineKind(),
            route = AppointmentsRoutes.appointmentDetail(appointment.id.value),
        )
    }

    private companion object {
        /** The separator the other timeline sources use between two facts. */
        const val DETAIL_SEPARATOR = " · "
        const val HISTORY_YEARS = 5L
    }
}
