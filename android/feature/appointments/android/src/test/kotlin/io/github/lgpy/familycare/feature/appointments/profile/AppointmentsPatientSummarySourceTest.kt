package io.github.lgpy.familycare.feature.appointments.profile

import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.patient.PatientSummaryText
import io.github.lgpy.familycare.feature.appointments.FakeAppointmentRepository
import io.github.lgpy.familycare.feature.appointments.appointment
import io.github.lgpy.familycare.feature.appointments.grandpaId
import io.github.lgpy.familycare.feature.appointments.testNow
import io.github.lgpy.familycare.feature.appointments.testToday
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The day of the next appointment on the Patients list. Today is Wednesday 18 November 2026. */
class AppointmentsPatientSummarySourceTest {

    private val appointments = FakeAppointmentRepository()

    private val text = object : PatientSummaryText {
        override fun get(id: Int, vararg args: Any?): String = when (id) {
            R.string.appointments_today -> "Today"
            R.string.appointments_tomorrow -> "Tomorrow"
            else -> args.joinToString(" · ")
        }

        override fun quantity(id: Int, quantity: Int, vararg args: Any?): String = error("not used")
    }

    private suspend fun summary(vararg days: LocalDate): List<String> {
        appointments.setPatientAppointments(
            grandpaId,
            days.mapIndexed { index, day -> appointment(id = "a-$index", startsLocal = day.atTime(15, 0), title = "Exam") },
        )
        return AppointmentsPatientSummarySource(
            appointmentRepository = appointments,
            text = text,
            now = { testNow },
            zone = ZoneId.of("Europe/Lisbon"),
            locale = { Locale.UK },
            format = { date, skeleton, _ -> "$date as $skeleton" },
        ).summary(grandpaId).first().map { it.text }
    }

    @Test
    fun `today and tomorrow are named`() = runTest {
        assertEquals(listOf("Today · Exam"), summary(testToday))
        assertEquals(listOf("Tomorrow · Exam"), summary(testToday.plusDays(1)))
    }

    @Test
    fun `a weekday is used only while it can mean one day`() = runTest {
        assertEquals(listOf("Fri · Exam"), summary(testToday.plusDays(2)))
        assertEquals(listOf("Tue · Exam"), summary(testToday.plusDays(6)))
        assertEquals(listOf("2026-11-25 as MMMd · Exam"), summary(testToday.plusDays(7)))
    }

    @Test
    fun `a date far away has its year`() = runTest {
        assertEquals(listOf("2027-11-18 as yMMMd · Exam"), summary(testToday.plusYears(1)))
    }

    @Test
    fun `the soonest one that has not passed is shown`() = runTest {
        assertEquals(listOf("Tomorrow · Exam"), summary(testToday.plusDays(3), testToday.minusDays(1), testToday.plusDays(1)))
        assertEquals(emptyList<String>(), summary(testToday.minusDays(1)))
    }
}
