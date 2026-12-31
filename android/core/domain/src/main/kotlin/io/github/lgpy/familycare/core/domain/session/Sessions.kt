package io.github.lgpy.familycare.core.domain.session

import io.github.lgpy.familycare.core.domain.circle.CoreResult
import io.github.lgpy.familycare.core.domain.circle.CoreUnitResult
import io.github.lgpy.familycare.core.domain.circle.PatientId
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/** The days and times of regular sessions from [from] until the next timetable starts. */
data class SessionTimetable(
    val from: LocalDate,
    /** The start on each session day. Empty means there are no sessions from [from] on. */
    val days: Map<DayOfWeek, LocalTime>,
    /** How long a session usually takes. */
    val minutes: Int,
)

/**
 * Sessions that repeat every week for one patient, such as dialysis (D43).
 *
 * It lives in the core because the Agenda shows them and medicines will follow
 * them, and feature modules may not depend on each other (D5).
 *
 * @param timetables Oldest first, never empty. A new one never rewrites the
 *   sessions before it.
 */
data class SessionSeries(
    val id: String,
    val patientId: PatientId,
    val name: String,
    val place: String?,
    val zone: ZoneId,
    val timetables: List<SessionTimetable>,
) {
    /** The timetable that applies on [date], or null before the first one. */
    fun timetableOn(date: LocalDate): SessionTimetable? = timetables.lastOrNull { !it.from.isAfter(date) }

    /** The newest timetable: what "every Monday and Friday" describes. */
    val latest: SessionTimetable get() = timetables.last()

    /** The same sessions with [timetable] from its first day on; earlier days are untouched. */
    fun withTimetable(timetable: SessionTimetable): SessionSeries =
        copy(timetables = timetables.filter { it.from.isBefore(timetable.from) } + timetable)

    /** The newest timetable that has session days, or null if there never was one. */
    val lastRegular: SessionTimetable? get() = timetables.lastOrNull { it.days.isNotEmpty() }

    /** The first day without regular sessions, once they were stopped. It can be ahead. */
    val stopsFrom: LocalDate? get() = latest.takeIf { it.days.isEmpty() }?.from

    /** Whether regular sessions are still planned after [day]: not stopped, or only later. */
    fun runsAfter(day: LocalDate): Boolean = stopsFrom?.isAfter(day) ?: true

    /** The same sessions, ending before [from]. It replaces a stop planned for another day. */
    fun stoppedFrom(from: LocalDate): SessionSeries =
        copy(timetables = timetables.dropLastWhile { it.days.isEmpty() })
            .withTimetable(SessionTimetable(from, emptyMap(), latest.minutes))
    /** Whether the name, place and timetables are within what the server accepts. */
    val isValid: Boolean
        get() = name.isNotBlank() && name.trim().length <= MAX_NAME &&
            (place == null || place.length <= MAX_PLACE) &&
            timetables.isNotEmpty() && timetables.size <= MAX_TIMETABLES &&
            timetables.zipWithNext().all { (a, b) -> a.from.isBefore(b.from) } &&
            timetables.all { it.minutes in 1..MAX_MINUTES }

    companion object {
        const val MAX_NAME: Int = 80
        const val MAX_PLACE: Int = 200
        const val MAX_MINUTES: Int = 1440
        private const val MAX_TIMETABLES = 200
    }
}

/** What differs from the plan for one session: moved, not happening, or extra. */
data class SessionChange(
    val id: String,
    /** When it was planned to start. It never changes, so a moved session keeps its identity. */
    val originalLocal: LocalDateTime,
    val movedTo: LocalDateTime? = null,
    val cancelled: Boolean = false,
    /** Added outside the weekly timetable. */
    val extra: Boolean = false,
)

/** One session as it stands now. */
data class Session(
    /** The id of its change row, whether or not one exists yet. */
    val id: String,
    val series: SessionSeries,
    /** When it was planned to start. */
    val original: LocalDateTime,
    /** When it starts now. */
    val start: LocalDateTime,
    val minutes: Int,
    val cancelled: Boolean = false,
    val extra: Boolean = false,
) {
    val isMoved: Boolean get() = start != original

    /** Whether it differs from the regular timetable. */
    val isChanged: Boolean get() = isMoved || cancelled || extra

    val date: LocalDate get() = start.toLocalDate()

    fun startInstant(): Instant = start.atZone(series.zone).toInstant()

    /** When it usually ends: real time after the start, so a clock change does not shorten it. */
    fun endInstant(): Instant = startInstant().plusSeconds(minutes * 60L)

    fun endLocal(): LocalDateTime = LocalDateTime.ofInstant(endInstant(), series.zone)
}

/** Regular sessions and every change to them. */
data class SessionPlan(
    val series: SessionSeries,
    val changes: List<SessionChange> = emptyList(),
) {
    /**
     * The sessions that now start between [from] and [to], both included, in order.
     *
     * A session moved to another day appears only on its new day. A cancelled
     * one stays, marked. An extra one that was cancelled disappears: it was
     * never part of the plan. A change to a day that a later timetable no longer
     * has is ignored.
     */
    fun sessions(from: LocalDate, to: LocalDate): List<Session> {
        val byDate = changes.filterNot { it.extra }.associateBy { it.originalLocal.toLocalDate() }
        val days = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toSet() + byDate.keys
        val planned = days.mapNotNull { day -> plannedOn(day, byDate[day]) }
        val extras = changes.filter { it.extra && !it.cancelled }.map { extra ->
            Session(
                id = extra.id,
                series = series,
                original = extra.originalLocal,
                start = extra.movedTo ?: extra.originalLocal,
                minutes = (series.timetableOn(extra.originalLocal.toLocalDate()) ?: series.timetables.first()).minutes,
                extra = true,
            )
        }
        return (planned + extras)
            .filter { !it.date.isBefore(from) && !it.date.isAfter(to) }
            .sortedWith(SESSION_ORDER)
    }

    /**
     * What a list shows from [now] on: regular sessions for [regularDays] days,
     * and changed ones however far ahead they are. A session stays until it ends.
     */
    fun upcoming(now: Instant, regularDays: Long): List<Session> {
        val today = now.atZone(series.zone).toLocalDate()
        val lastRegular = today.plusDays(regularDays)
        val last = changes.maxOfOrNull { (it.movedTo ?: it.originalLocal).toLocalDate() }
            ?.takeIf { it.isAfter(lastRegular) } ?: lastRegular
        return sessions(today.minusDays(1), last).filter {
            it.endInstant().isAfter(now) && (it.isChanged || !it.date.isAfter(lastRegular))
        }
    }

    /** The last session that happens, or null when they go on or none is left. */
    fun lastSession(): Session? {
        val stop = series.stopsFrom ?: return null
        val dates = changes.map { (it.movedTo ?: it.originalLocal).toLocalDate() } + series.timetables.first().from + stop
        return sessions(dates.min(), dates.max()).lastOrNull { !it.cancelled }
    }
    private fun plannedOn(day: LocalDate, change: SessionChange?): Session? {
        val timetable = series.timetableOn(day) ?: return null
        val original = day.atTime(timetable.days[day.dayOfWeek] ?: return null)
        return Session(
            id = sessionId(series.id, day),
            series = series,
            original = original,
            start = change?.movedTo ?: original,
            minutes = timetable.minutes,
            cancelled = change?.cancelled ?: false,
        )
    }
}

/** Earliest first; the id breaks ties. */
val SESSION_ORDER: Comparator<Session> = compareBy({ it.startInstant() }, { it.id })

/**
 * The change row of the session planned for [day]. Two phones that change the
 * same session offline write the same row, so the last write wins.
 */
fun sessionId(seriesId: String, day: LocalDate): String =
    UUID.nameUUIDFromBytes("$seriesId:$day".toByteArray()).toString()

/** The circle's regular sessions. Writes are local and sync later; viewers are refused. */
interface SessionRepository {

    /** Every plan of the current circle, archived patients included. */
    val plans: Flow<List<SessionPlan>>

    /** Adds [series], or replaces its name, place and timetables. */
    suspend fun save(series: SessionSeries): CoreUnitResult

    /**
     * Moves [session] to [start]; its original start puts it back. This also
     * undoes "not happening".
     */
    suspend fun move(session: Session, start: LocalDateTime): CoreUnitResult

    /** Marks [session] as not happening, or undoes that. A moved one keeps its new time. */
    suspend fun setCancelled(session: Session, cancelled: Boolean): CoreUnitResult

    /** Adds one session outside the timetable. */
    suspend fun addExtra(series: SessionSeries, start: LocalDateTime): CoreResult<Session>
}
