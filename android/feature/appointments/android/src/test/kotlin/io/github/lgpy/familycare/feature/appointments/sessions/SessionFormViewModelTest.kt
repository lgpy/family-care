package io.github.lgpy.familycare.feature.appointments.sessions

import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.session.SessionPlan
import io.github.lgpy.familycare.core.domain.session.SessionTimetable
import io.github.lgpy.familycare.feature.appointments.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.appointments.FakePatientRepository
import io.github.lgpy.familycare.feature.appointments.FakeSessionRepository
import io.github.lgpy.familycare.feature.appointments.dialysis
import io.github.lgpy.familycare.feature.appointments.grandmaId
import io.github.lgpy.familycare.feature.appointments.grandpaId
import io.github.lgpy.familycare.feature.appointments.patient
import io.github.lgpy.familycare.feature.appointments.testNow
import io.github.lgpy.familycare.feature.appointments.testToday
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Setting up regular sessions and changing them. Today is Wednesday 18 November 2026. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionFormViewModelTest {

    private val sessions = FakeSessionRepository()
    private val patients = FakePatientRepository()
    private val circles = FakeCareCircleRepository()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(seriesId: String? = null) = SessionFormViewModel(
        seriesId = seriesId,
        sessionRepository = sessions,
        patientRepository = patients,
        careCircleRepository = circles,
        zone = ZoneId.of("Europe/Lisbon"),
        now = { testNow },
        newId = { "new" },
    )

    @Test
    fun `new sessions are saved as entered`() {
        val form = viewModel()
        form.onName(" Dialysis ")
        form.onPlace("Clinic")
        form.onDayToggled(MONDAY)
        form.onDayToggled(FRIDAY)
        form.onLength(longer = false)
        form.save()

        assertTrue(form.uiState.value.saved)
        val series = sessions.plans.value.single().series
        assertEquals("Dialysis", series.name)
        assertEquals("Clinic", series.place)
        assertEquals(grandpaId, series.patientId)
        val one = LocalTime.of(13, 0)
        assertEquals(listOf(SessionTimetable(testToday, mapOf(MONDAY to one, FRIDAY to one), 225)), series.timetables)
    }

    @Test
    fun `a person, a name and a day are needed`() {
        patients.patientsFlow.value = listOf(patient(), patient(grandmaId, "Grandma"))
        val form = viewModel()
        assertNull("with two people, someone has to choose", form.uiState.value.patientId)

        form.onName("Dialysis")
        form.onDayToggled(MONDAY)
        assertFalse(form.uiState.value.canSave)
        form.onPatient(grandmaId.value)
        assertTrue(form.uiState.value.canSave)
        form.onDayToggled(MONDAY)
        assertFalse(form.uiState.value.canSave)
        form.onDayToggled(MONDAY)
        form.onName(" ")
        assertFalse(form.uiState.value.canSave)
    }

    @Test
    fun `the first session is the first chosen day from the start date`() {
        val form = viewModel()
        assertNull(form.uiState.value.firstSession)

        form.onDayToggled(MONDAY)
        form.onDayToggled(FRIDAY)
        assertEquals("2026-11-20T13:00", form.uiState.value.firstSession.toString())

        form.onFrom(testToday.plusDays(3))
        assertEquals("2026-11-23T13:00", form.uiState.value.firstSession.toString())
    }

    @Test
    fun `days can have their own times, and one time again`() {
        val form = viewModel()
        form.onDayToggled(MONDAY)
        form.onDayToggled(FRIDAY)
        form.onTimePerDay(true)
        form.onTime(LocalTime.of(8, 0), FRIDAY)
        assertEquals(
            mapOf(MONDAY to LocalTime.of(13, 0), FRIDAY to LocalTime.of(8, 0)),
            form.uiState.value.timetable.days,
        )

        form.onTimePerDay(false)
        assertEquals(setOf(LocalTime.of(13, 0)), form.uiState.value.timetable.days.values.toSet())
    }

    @Test
    fun `a change starts from the current days and keeps the past`() {
        sessions.plans.value = listOf(SessionPlan(dialysis()))
        val form = viewModel(dialysis().id)
        val before = form.uiState.value
        assertTrue(before.isChange)
        assertEquals("Dialysis", before.name)
        assertEquals(3, before.days.size)
        assertEquals(testToday, before.from)

        before.days.forEach(form::onDayToggled)
        form.onDayToggled(TUESDAY)
        form.onFrom(testToday.plusDays(5))
        form.save()

        val timetables = sessions.plans.value.single().series.timetables
        assertEquals(dialysis().timetables.single(), timetables.first())
        assertEquals(setOf(TUESDAY), timetables.last().days.keys)
        assertEquals(testToday.plusDays(5), timetables.last().from)
    }

    @Test
    fun `stopped sessions start again only when days are chosen, at their usual time`() {
        val eight = LocalTime.of(8, 0)
        val early = dialysis().withTimetable(SessionTimetable(testToday.minusDays(9), mapOf(MONDAY to eight), 180))
        sessions.plans.value = listOf(SessionPlan(early.stoppedFrom(testToday.minusDays(1))))
        val form = viewModel(early.id)

        assertFalse(form.uiState.value.canSave)
        assertEquals(eight, form.uiState.value.time)
        assertEquals(180, form.uiState.value.minutes)
        form.onDayToggled(FRIDAY)
        assertEquals(setOf(eight), form.uiState.value.timetable.days.values.toSet())
        assertTrue(form.uiState.value.canSave)
    }
    @Test
    fun `sessions that are not on this phone are missing, and a viewer cannot save`() {
        assertTrue(viewModel("gone").uiState.value.missing)

        circles.roleFlow.value = MemberRole.VIEWER
        val form = viewModel()
        form.onName("Dialysis")
        form.onDayToggled(MONDAY)
        assertFalse(form.uiState.value.canSave)
    }

    @Test
    fun `a failed save keeps the form open`() {
        sessions.fail = true
        val form = viewModel()
        form.onName("Dialysis")
        form.onDayToggled(MONDAY)
        form.save()

        assertTrue(form.uiState.value.failed)
        assertFalse(form.uiState.value.saved)
    }
}
