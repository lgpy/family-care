package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Expected values are worked out by hand, like the shared vectors. */
class CourseRulesTest {

    /** Three times a day, added on Monday 28 December at 15:20: first dose at 16:00. */
    private val course = regimen(
        times = listOf("00:00", "08:00", "16:00"),
        firstDoseAt = Instant.parse("2026-12-28T15:20:00Z"),
    )

    @Test
    fun `seven days three times a day is 21 doses even when it starts in the afternoon`() {
        val ending = assertNotNull(CourseRules.lastingDays(course, 7))

        assertEquals(21, CourseRules.doses(ending)?.size)
        assertEquals(day("2027-01-04"), ending.endDate)
        assertEquals(Instant.parse("2027-01-04T08:00:00Z"), ending.lastDoseAt)
        assertEquals(7, CourseRules.daysOf(ending))
    }

    @Test
    fun `seven days once a day is 7 doses`() {
        val ending = assertNotNull(CourseRules.lastingDays(regimen(listOf("16:00")), 7))

        assertEquals(7, CourseRules.doses(ending)?.size)
        assertEquals(day("2027-01-03"), ending.endDate)
        assertEquals(7, CourseRules.daysOf(ending))
    }

    @Test
    fun `seven days on Monday Wednesday and Friday is 3 doses`() {
        val weekdays = regimen(listOf("18:00")).copy(
            scheduleType = ScheduleType.WEEKDAYS,
            weekdays = WeekdayMask.MONDAY or WeekdayMask.WEDNESDAY or WeekdayMask.FRIDAY,
        )

        val ending = assertNotNull(CourseRules.lastingDays(weekdays, 7))

        assertEquals(3, CourseRules.doses(ending)?.size)
        assertEquals(day("2027-01-01"), ending.endDate)
    }

    @Test
    fun `a course over the spring clock change keeps its number of doses`() {
        val spring = regimen(listOf("08:00", "20:00"), start = "2026-03-27")

        val ending = assertNotNull(CourseRules.lastingDays(spring, 7))

        assertEquals(14, CourseRules.doses(ending)?.size)
        assertEquals(Instant.parse("2026-04-02T19:00:00Z"), ending.lastDoseAt)
    }

    @Test
    fun `the number of doses can be chosen exactly`() {
        val twenty = assertNotNull(CourseRules.lastingDoses(course, 20))

        assertEquals(20, CourseRules.doses(twenty)?.size)
        assertEquals(Instant.parse("2027-01-04T00:00:00Z"), twenty.lastDoseAt)
        assertNull(CourseRules.lastingDoses(course, 0))
        assertNull(CourseRules.lastingDays(course, 0))
        assertNull(CourseRules.lastingDays(course, CourseRules.MAX_DAYS + 1))
    }

    @Test
    fun `two more days adds six doses after the last one`() {
        val ending = assertNotNull(CourseRules.lastingDays(course, 7))

        val longer = assertNotNull(CourseRules.extendedBy(ending, 2))

        assertEquals(27, CourseRules.doses(longer)?.size)
        assertEquals(Instant.parse("2027-01-06T08:00:00Z"), longer.lastDoseAt)
        assertEquals(ending.id, longer.id)
    }

    @Test
    fun `a treatment that ends on a date is extended by whole days`() {
        val longer = CourseRules.extendedBy(course.copy(endDate = day("2027-01-04")), 2)

        assertEquals(day("2027-01-06"), longer?.endDate)
        assertNull(longer?.lastDoseAt)
        assertNull(CourseRules.extendedBy(course, 2), "nothing to extend without an end")
    }

    @Test
    fun `a finished course starts again without inventing missed doses`() {
        val ending = assertNotNull(CourseRules.lastingDays(course, 7))

        val again = assertNotNull(
            CourseRules.startedAgain(ending, 2, Instant.parse("2027-01-07T10:00:00Z"), RegimenId("again")),
        )

        val doses = CourseRules.doses(again).orEmpty()
        assertEquals(6, doses.size)
        assertEquals(LocalDateTime.parse("2027-01-07T16:00"), doses.first().scheduledLocal)
        assertEquals(LocalDateTime.parse("2027-01-09T08:00"), doses.last().scheduledLocal)
        assertEquals(6, CourseRules.progress(listOf(ending, again), emptyList(), day("2027-01-07"))?.totalDoses)
    }

    @Test
    fun `progress counts what nobody has recorded yet`() {
        val ending = assertNotNull(CourseRules.lastingDays(course, 7))
        val taken = listOf("2026-12-31T00:00", "2026-12-31T08:00").map { taken(ending, it) }

        val progress = assertNotNull(CourseRules.progress(listOf(ending), taken, day("2026-12-31")))

        assertEquals(21, progress.totalDoses)
        assertEquals(12, progress.dosesLeft)
        assertEquals(LocalDateTime.parse("2027-01-04T08:00"), progress.lastDose.scheduledLocal)
        assertEquals(13, CourseRules.progress(listOf(ending), taken.take(1), day("2026-12-31"))?.dosesLeft)
    }

    @Test
    fun `a course is finished once its last dose is recorded or its last day is over`() {
        val ending = assertNotNull(CourseRules.lastingDays(course, 7))
        val lastDay = listOf("2027-01-04T00:00", "2027-01-04T08:00").map { taken(ending, it) }

        assertTrue(assertNotNull(CourseRules.progress(listOf(ending), lastDay, day("2027-01-04"))).isFinished)
        assertEquals(2, CourseRules.progress(listOf(ending), emptyList(), day("2027-01-04"))?.dosesLeft)
        assertTrue(assertNotNull(CourseRules.progress(listOf(ending), emptyList(), day("2027-01-05"))).isFinished)
        assertNull(CourseRules.progress(listOf(course), emptyList(), day("2026-12-31")))
    }

    @Test
    fun `a dose change keeps the days counted from the start of the course`() {
        val before = course.copy(endDate = day("2026-12-30"))
        val after = regimen(listOf("09:00"), start = "2026-12-31", id = "after")
        val start = CourseRules.firstDose(CourseRules.currentRun(listOf(after, before)).first())?.scheduledLocal

        val ending = assertNotNull(CourseRules.lastingDays(after, 7, from = start))

        assertEquals(LocalDateTime.parse("2026-12-28T16:00"), start)
        assertEquals(day("2027-01-04"), ending.endDate)
        assertEquals(7, CourseRules.daysOf(ending, from = start))
    }

    @Test
    fun `a last dose needs an end date`() {
        val broken = course.copy(lastDoseAt = Instant.parse("2027-01-04T08:00:00Z"))

        assertEquals(setOf(MedicationField.REGIMEN_END_DATE), broken.validate().errors)
    }

    private fun <T : Any> assertNotNull(value: T?): T = checkNotNull(value)

    private fun day(value: String): LocalDate = LocalDate.parse(value)

    private fun regimen(
        times: List<String>,
        start: String = "2026-12-28",
        id: String = "course",
        firstDoseAt: Instant? = null,
    ) = Regimen(
        id = RegimenId(id),
        medicationId = MedicationId("med"),
        scheduleType = ScheduleType.DAILY,
        startDate = day(start),
        timeZone = ZoneId.of("Europe/Lisbon"),
        times = times.map { DoseTime(LocalTime.parse(it), BigDecimal.ONE) },
        firstDoseAt = firstDoseAt,
    )

    private fun taken(regimen: Regimen, local: String) = DoseLogEntry(
        id = DoseLogEntryId("entry-$local"),
        regimenId = regimen.id,
        medicationId = regimen.medicationId,
        scheduledLocal = LocalDateTime.parse(local),
        outcome = DoseOutcome.TAKEN,
        actualAt = Instant.parse("$local:00Z"),
        confirmedBy = "me",
    )
}