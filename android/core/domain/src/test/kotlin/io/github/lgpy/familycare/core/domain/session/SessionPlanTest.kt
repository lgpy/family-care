package io.github.lgpy.familycare.core.domain.session

import io.github.lgpy.familycare.core.domain.circle.PatientId
import java.time.DayOfWeek
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionPlanTest {

    private val lisbon = ZoneId.of("Europe/Lisbon")

    // 28 December 2026 is a Monday.
    private val monday = LocalDate.of(2026, 12, 28)
    private val friday = monday.plusDays(4)

    private fun timetable(from: LocalDate, vararg days: DayOfWeek, time: String = "13:00", minutes: Int = 240) =
        SessionTimetable(from, days.associateWith { LocalTime.parse(time) }, minutes)

    private fun series(vararg timetables: SessionTimetable) =
        SessionSeries("series-1", PatientId("patient-1"), "Dialysis", null, lisbon, timetables.toList())

    private val regular = series(timetable(monday, MONDAY, WEDNESDAY, FRIDAY))

    private fun change(day: LocalDate, movedTo: String? = null, cancelled: Boolean = false) = SessionChange(
        id = sessionId("series-1", day),
        originalLocal = day.atTime(13, 0),
        movedTo = movedTo?.let(LocalDateTime::parse),
        cancelled = cancelled,
    )

    private fun SessionPlan.starts(from: LocalDate, to: LocalDate) = sessions(from, to).map { it.start.toString() }

    @Test
    fun `sessions fall on the chosen days, from the first day on`() {
        assertEquals(
            listOf("2026-12-28T13:00", "2026-12-30T13:00", "2027-01-01T13:00"),
            SessionPlan(regular).starts(monday.minusDays(7), monday.plusDays(6)),
        )
    }

    @Test
    fun `each day can have its own time`() {
        val mixed = series(
            SessionTimetable(monday, mapOf(MONDAY to LocalTime.of(13, 0), FRIDAY to LocalTime.of(8, 0)), 240),
        )
        assertEquals(listOf("2026-12-28T13:00", "2027-01-01T08:00"), SessionPlan(mixed).starts(monday, friday))
    }

    @Test
    fun `a moved session appears only on its new day and keeps its identity`() {
        val plan = SessionPlan(regular, listOf(change(friday, movedTo = "2026-12-31T08:00")))

        val moved = plan.sessions(monday, friday).last()
        assertEquals("2026-12-31T08:00", moved.start.toString())
        assertEquals("2027-01-01T13:00", moved.original.toString())
        assertEquals(sessionId("series-1", friday), moved.id)
        assertTrue(moved.isMoved)
        assertEquals(emptyList<Session>(), plan.sessions(friday, friday))
    }

    @Test
    fun `a session moved into the range from far outside it is found`() {
        val plan = SessionPlan(regular, listOf(change(friday, movedTo = "2027-01-19T09:00")))

        assertEquals(
            listOf("2027-01-18T13:00", "2027-01-19T09:00"),
            plan.starts(LocalDate.of(2027, 1, 18), LocalDate.of(2027, 1, 19)),
        )
    }

    @Test
    fun `a session moved onto a session day gives two sessions that day`() {
        val plan = SessionPlan(regular, listOf(change(friday, movedTo = "2027-01-04T08:00")))

        assertEquals(
            listOf("2027-01-04T08:00", "2027-01-04T13:00"),
            plan.starts(LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 4)),
        )
    }

    @Test
    fun `a session that is not happening stays, marked, where it was moved to`() {
        val plan = SessionPlan(regular, listOf(change(friday, movedTo = "2026-12-31T08:00", cancelled = true)))

        val session = plan.sessions(monday, friday).last()
        assertTrue(session.cancelled)
        assertEquals("2026-12-31T08:00", session.start.toString())
    }

    @Test
    fun `an extra session is added, and disappears when it is not happening`() {
        val extra = SessionChange("extra-1", LocalDateTime.parse("2027-01-02T10:00"), extra = true)

        val shown = SessionPlan(regular, listOf(extra)).sessions(friday, friday.plusDays(1)).last()
        assertTrue(shown.extra)
        assertEquals(240, shown.minutes)
        assertEquals(
            listOf("2027-01-01T13:00"),
            SessionPlan(regular, listOf(extra.copy(cancelled = true))).starts(friday, friday.plusDays(1)),
        )
    }

    @Test
    fun `an extra session on a regular day does not replace the regular one`() {
        val extra = SessionChange("extra-1", friday.atTime(8, 0), extra = true)

        assertEquals(
            listOf("2027-01-01T08:00", "2027-01-01T13:00"),
            SessionPlan(regular, listOf(extra)).starts(friday, friday),
        )
    }

    @Test
    fun `new days apply from the chosen date and leave the past as it was`() {
        val changed = regular.withTimetable(timetable(LocalDate.of(2027, 1, 4), TUESDAY, THURSDAY, SATURDAY, minutes = 180))

        assertEquals(
            listOf("2026-12-28T13:00", "2026-12-30T13:00", "2027-01-01T13:00", "2027-01-05T13:00", "2027-01-07T13:00"),
            SessionPlan(changed).starts(monday, LocalDate.of(2027, 1, 8)),
        )
        assertEquals(listOf(240, 180), changed.timetables.map { it.minutes })
    }

    @Test
    fun `new days replace a change that had not started yet`() {
        val later = regular.withTimetable(timetable(LocalDate.of(2027, 2, 1), TUESDAY))
        val sooner = later.withTimetable(timetable(LocalDate.of(2027, 1, 4), SATURDAY))

        assertEquals(listOf(monday, LocalDate.of(2027, 1, 4)), sooner.timetables.map { it.from })
    }

    @Test
    fun `a change to a day the new timetable no longer has is ignored`() {
        val plan = SessionPlan(
            regular.withTimetable(timetable(friday, TUESDAY)),
            listOf(change(friday, movedTo = "2027-01-02T08:00")),
        )

        assertEquals(emptyList<String>(), plan.starts(friday, friday.plusDays(3)))
    }

    @Test
    fun `a timetable without days stops the sessions`() {
        val stopped = regular.withTimetable(SessionTimetable(friday, emptyMap(), 240))

        assertEquals(
            listOf("2026-12-28T13:00", "2026-12-30T13:00"),
            SessionPlan(stopped).starts(monday, monday.plusDays(60)),
        )
        assertTrue(stopped.isValid)
    }

    @Test
    fun `stopping ends the sessions from a date and keeps the ones before it`() {
        val stopped = regular.stoppedFrom(friday)

        assertEquals(
            listOf("2026-12-28T13:00", "2026-12-30T13:00"),
            SessionPlan(stopped).starts(monday, monday.plusDays(60)),
        )
        assertEquals(friday, stopped.stopsFrom)
        assertEquals(setOf(MONDAY, WEDNESDAY, FRIDAY), stopped.lastRegular?.days?.keys)
        assertTrue(stopped.isValid)
        assertTrue(stopped.runsAfter(friday.minusDays(1)))
        assertFalse(stopped.runsAfter(friday))
        assertEquals(null, regular.stopsFrom)
        assertTrue(regular.runsAfter(friday))
    }

    @Test
    fun `a planned stop can be put off, brought forward or replaced by new days`() {
        val stopped = regular.stoppedFrom(friday)

        assertEquals(regular.stoppedFrom(friday.plusDays(7)), stopped.stoppedFrom(friday.plusDays(7)))
        assertEquals(regular.stoppedFrom(monday.plusDays(1)), stopped.stoppedFrom(monday.plusDays(1)))
        assertEquals(null, stopped.withTimetable(timetable(friday.plusDays(7), TUESDAY)).stopsFrom)
    }

    @Test
    fun `the last session of stopped ones is the last that still happens`() {
        val stop = monday.plusDays(7)
        val stopped = regular.stoppedFrom(stop)

        assertEquals(null, SessionPlan(regular).lastSession())
        assertEquals(friday, SessionPlan(stopped).lastSession()?.date)
        assertEquals(
            friday.minusDays(2),
            SessionPlan(stopped, listOf(change(friday, cancelled = true))).lastSession()?.date,
        )
        val extra = SessionChange("extra-1", stop.plusDays(2).atTime(10, 0), extra = true)
        assertEquals(stop.plusDays(2), SessionPlan(stopped, listOf(extra)).lastSession()?.date)
        assertEquals(null, SessionPlan(regular.stoppedFrom(monday)).lastSession())
    }
    @Test
    fun `a session over a clock change lasts its real length`() {
        // Portugal moves from 01:00 to 02:00 on 28 March 2027.
        val night = series(timetable(LocalDate.of(2027, 3, 1), SATURDAY, time = "22:00", minutes = 240))
        val session = SessionPlan(night).sessions(LocalDate.of(2027, 3, 27), LocalDate.of(2027, 3, 27)).single()

        assertEquals("2027-03-28T03:00", session.endLocal().toString())
    }

    @Test
    fun `a session moved across a clock change keeps its wall-clock time`() {
        val plan = SessionPlan(
            series(timetable(LocalDate.of(2027, 3, 1), SATURDAY)),
            listOf(change(LocalDate.of(2027, 3, 27), movedTo = "2027-03-29T13:00")),
        )
        val session = plan.sessions(LocalDate.of(2027, 3, 29), LocalDate.of(2027, 3, 29)).single()

        assertEquals("2027-03-29T12:00:00Z", session.startInstant().toString())
        assertEquals("2027-03-27T13:00:00Z", session.original.atZone(lisbon).toInstant().toString())
    }

    @Test
    fun `upcoming keeps a session until it ends`() {
        val plan = SessionPlan(regular)
        fun at(time: String) = LocalDateTime.parse("2026-12-28T$time").atZone(lisbon).toInstant()

        assertEquals("2026-12-28T13:00", plan.upcoming(at("16:59"), 14).first().start.toString())
        assertEquals("2026-12-30T13:00", plan.upcoming(at("17:00"), 14).first().start.toString())
    }

    @Test
    fun `upcoming limits regular sessions but not changed ones`() {
        val now = monday.atTime(9, 0).atZone(lisbon).toInstant()
        val plan = SessionPlan(regular, listOf(change(friday, movedTo = "2027-02-10T13:00")))

        val upcoming = plan.upcoming(now, 14)
        assertEquals("2027-02-10T13:00", upcoming.last().start.toString())
        assertEquals("2027-01-11T13:00", upcoming.dropLast(1).last().start.toString())
    }

    @Test
    fun `the id depends on the sessions and the day, not on the time`() {
        assertEquals(sessionId("series-1", friday), sessionId("series-1", friday))
        assertNotEquals(sessionId("series-1", friday), sessionId("series-1", monday))
        assertNotEquals(sessionId("series-1", friday), sessionId("series-2", friday))
    }

    @Test
    fun `a name is required and lengths are limited`() {
        assertTrue(regular.isValid)
        assertFalse(regular.copy(name = " ").isValid)
        assertFalse(regular.copy(name = "x".repeat(81)).isValid)
        assertFalse(regular.copy(place = "x".repeat(201)).isValid)
        assertFalse(series(timetable(monday, SUNDAY, minutes = 0)).isValid)
        assertFalse(series().isValid)
    }
}
