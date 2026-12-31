package io.github.lgpy.familycare.feature.appointments.profile

import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.patient.PatientSummaryIcon
import io.github.lgpy.familycare.core.ui.patient.PatientSummaryItem
import io.github.lgpy.familycare.core.ui.patient.PatientSummarySource
import io.github.lgpy.familycare.core.ui.patient.PatientSummaryText
import io.github.lgpy.familycare.feature.appointments.data.AppointmentRepository
import io.github.lgpy.familycare.feature.appointments.domain.Appointment
import io.github.lgpy.familycare.feature.appointments.minutes
import io.github.lgpy.familycare.feature.appointments.sessions.formatted
import io.github.lgpy.familycare.feature.appointments.ui.labelRes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * The appointments module's line on the Patients list: the next upcoming
 * appointment, as "Tomorrow · Blood test".
 *
 * A weekday is used only for the next six days, when it can mean one day only;
 * after that it is a date.
 *
 * Cancelled and past appointments are skipped, so the row never advertises a
 * visit that is not going to happen. The day and the title are localized
 * here, through [text] and the phone's [locale], so the app's Patients tab needs
 * to know nothing about appointments (D5).
 *
 * [now], [zone], [locale] and [format] are injected so the days are testable.
 */
class AppointmentsPatientSummarySource(
    private val appointmentRepository: AppointmentRepository,
    private val text: PatientSummaryText,
    private val now: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val locale: () -> Locale = Locale::getDefault,
    private val format: (LocalDate, skeleton: String, Locale) -> String = LocalDate::formatted,
) : PatientSummarySource {

    /** After medications' summary (10). */
    override val order: Int = ORDER

    override fun summary(patientId: PatientId): Flow<List<PatientSummaryItem>> =
        combine(appointmentRepository.observeForPatient(patientId), minutes(now)) { appointments, _ ->
            val instant = now()
            appointments
                .filter { !it.isCancelled && !it.isPast(instant) }
                .minByOrNull { it.startInstant() }
                ?.let { listOf(nextAppointmentItem(it, instant.atZone(zone).toLocalDate())) }
                .orEmpty()
        }

    private fun nextAppointmentItem(appointment: Appointment, today: LocalDate): PatientSummaryItem =
        PatientSummaryItem(
            icon = PatientSummaryIcon.EVENT,
            text = text.get(
                R.string.patients_summary_next_appointment,
                day(appointment.localDate, today),
                appointment.title ?: text.get(appointment.kind.labelRes()),
            ),
        )

    private fun day(date: LocalDate, today: LocalDate): String = when {
        date == today -> text.get(R.string.appointments_today)
        date == today.plusDays(1) -> text.get(R.string.appointments_tomorrow)
        date > today && date < today.plusDays(7) -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale())
        date < today.plusMonths(11) -> format(date, "MMMd", locale())
        else -> format(date, "yMMMd", locale())
    }

    companion object {

        /** After medications' summary (10), before patient info's (30). */
        const val ORDER: Int = 20
    }
}
