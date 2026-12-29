package io.github.lgpy.familycare.feature.appointments.sessions

import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.session.Session
import io.github.lgpy.familycare.core.domain.session.SessionPlan
import java.time.Instant

/** One session and the name of the person it is for. */
data class SessionEntry(val session: Session, val patientName: String)

/** How far ahead lists show regular sessions (D43). Changed ones show however far they are. */
const val REGULAR_SESSION_DAYS: Long = 14

/** How far back "Past" shows sessions. */
private const val PAST_SESSION_DAYS: Long = 90

/** The sessions still to come (or under way) of the people in [names]. */
internal fun List<SessionPlan>.upcomingEntries(now: Instant, names: Map<PatientId, String>): List<SessionEntry> =
    entries(names) { it.upcoming(now, REGULAR_SESSION_DAYS) }

/** The sessions that ended recently, of the people in [names]. */
internal fun List<SessionPlan>.pastEntries(now: Instant, names: Map<PatientId, String>): List<SessionEntry> =
    entries(names) { plan ->
        val today = now.atZone(plan.series.zone).toLocalDate()
        plan.sessions(today.minusDays(PAST_SESSION_DAYS), today).filterNot { it.endInstant().isAfter(now) }
    }

private fun List<SessionPlan>.entries(
    names: Map<PatientId, String>,
    sessions: (SessionPlan) -> List<Session>,
): List<SessionEntry> = flatMap { plan ->
    val name = names[plan.series.patientId] ?: return@flatMap emptyList()
    sessions(plan).map { SessionEntry(it, name) }
}
