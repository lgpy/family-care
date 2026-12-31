package io.github.lgpy.familycare.core.data.session

import com.powersync.PowerSyncDatabase
import com.powersync.db.SqlCursor
import com.powersync.db.getLong
import com.powersync.db.getString
import com.powersync.db.getStringOptional
import io.github.lgpy.familycare.core.data.circle.circleAccess
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.domain.circle.CoreError
import io.github.lgpy.familycare.core.domain.circle.CoreResult
import io.github.lgpy.familycare.core.domain.circle.CoreUnitResult
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.core.domain.session.Session
import io.github.lgpy.familycare.core.domain.session.SessionChange
import io.github.lgpy.familycare.core.domain.session.SessionPlan
import io.github.lgpy.familycare.core.domain.session.SessionRepository
import io.github.lgpy.familycare.core.domain.session.SessionSeries
import io.github.lgpy.familycare.core.domain.session.SessionTimetable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * [SessionRepository] over the local, encrypted PowerSync database.
 *
 * Every write checks the signed-in role and that the patient is in the current
 * circle and not archived, so nothing the server would refuse is queued.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PowerSyncSessionRepository(
    private val database: PowerSyncDatabase,
    private val authState: StateFlow<AuthState>,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : SessionRepository {

    override val plans: Flow<List<SessionPlan>> = authState
        .map { (it as? AuthState.SignedIn)?.userId }
        .distinctUntilChanged()
        .flatMapLatest { userId ->
            if (userId == null) {
                flowOf(emptyList())
            } else {
                combine(
                    database.watch(SELECT_SESSION_SERIES, listOf(userId)) { listOfNotNull(it.toSeries()) },
                    database.watch(SELECT_SESSION_CHANGES) { listOfNotNull(it.toChange()) },
                ) { series, changes ->
                    val bySeries = changes.flatten().groupBy({ it.first }, { it.second })
                    series.flatten().map { SessionPlan(it, bySeries[it.id].orEmpty()) }
                }
            }
        }

    override suspend fun save(series: SessionSeries): CoreUnitResult {
        val clean = series.copy(
            name = series.name.trim(),
            place = series.place?.trim()?.takeIf { it.isNotEmpty() },
        )
        if (!clean.isValid) return CoreResult.Failure(CoreError.Invalid())
        return write(clean.patientId) { tx ->
            val timetables = formatTimetables(clean.timetables)
            val stored = tx.getOptional(SELECT_SESSION_SERIES_PRESENT, listOf(clean.id)) { it.getString("id") }
            if (stored == null) {
                tx.execute(
                    INSERT_SESSION_SERIES,
                    listOf(clean.id, clean.patientId.value, clean.name, clean.place, clean.zone.id, timetables),
                )
            } else {
                tx.execute(UPDATE_SESSION_SERIES, listOf(clean.name, clean.place, timetables, clean.id))
            }
        }
    }

    override suspend fun move(session: Session, start: LocalDateTime): CoreUnitResult =
        change(session, movedTo = start.takeIf { it != session.original }, cancelled = false)

    override suspend fun setCancelled(session: Session, cancelled: Boolean): CoreUnitResult =
        change(session, movedTo = session.start.takeIf { session.isMoved }, cancelled = cancelled)

    override suspend fun addExtra(series: SessionSeries, start: LocalDateTime): CoreResult<Session> {
        val timetable = series.timetableOn(start.toLocalDate()) ?: series.timetables.first()
        val session = Session(newId(), series, start, start, timetable.minutes, extra = true)
        return when (val result = change(session, movedTo = null, cancelled = false)) {
            is CoreResult.Success -> CoreResult.Success(session)
            is CoreResult.Failure -> result
        }
    }

    private suspend fun change(session: Session, movedTo: LocalDateTime?, cancelled: Boolean): CoreUnitResult =
        write(session.series.patientId) { tx ->
            val moved = movedTo?.let(::formatLocal)
            val flag = if (cancelled) 1 else 0
            val stored = tx.getOptional(SELECT_SESSION_CHANGE_PRESENT, listOf(session.id)) { it.getString("id") }
            if (stored == null) {
                tx.execute(
                    INSERT_SESSION_CHANGE,
                    listOf(
                        session.id,
                        session.series.id,
                        session.series.patientId.value,
                        formatLocal(session.original),
                        moved,
                        flag,
                        if (session.extra) 1 else 0,
                    ),
                )
            } else {
                tx.execute(UPDATE_SESSION_CHANGE, listOf(moved, flag, session.id))
            }
        }

    /** Runs [block] in one transaction, which is one upload, if this user may write the patient. */
    private suspend fun write(
        patientId: PatientId,
        block: (com.powersync.db.internal.PowerSyncTransaction) -> Unit,
    ): CoreUnitResult {
        val userId = (authState.value as? AuthState.SignedIn)?.userId
            ?: return CoreResult.Failure(CoreError.NotAllowed)
        return try {
            val access = database.circleAccess(userId) ?: return CoreResult.Failure(CoreError.NoCircle)
            val writable = access.role.canWrite && database.getOptional(
                SELECT_WRITABLE_PATIENT,
                listOf(patientId.value, access.circleId.value),
            ) { it.getString("id") } != null
            if (!writable) return CoreResult.Failure(CoreError.NotAllowed)
            database.writeTransaction { block(it) }
            CoreResult.Success(Unit)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            CoreResult.Failure(CoreError.Unknown)
        }
    }
}

// --- Rows: one that cannot be read is dropped, never a crash ------------------

private fun SqlCursor.toSeries(): SessionSeries? = runCatching {
    SessionSeries(
        id = getString("id"),
        patientId = PatientId(getString("patient_id")),
        name = getString("name"),
        place = getStringOptional("place"),
        zone = ZoneId.of(getString("time_zone")),
        timetables = parseTimetables(getString("timetables")),
    ).takeIf { it.timetables.isNotEmpty() }
}.getOrNull()

private fun SqlCursor.toChange(): Pair<String, SessionChange>? = runCatching {
    getString("series_id") to SessionChange(
        id = getString("id"),
        originalLocal = parseLocal(getString("original_local")),
        movedTo = getStringOptional("moved_to_local")?.let(::parseLocal),
        cancelled = getLong("cancelled") != 0L,
        extra = getLong("extra") != 0L,
    )
}.getOrNull()

internal fun formatTimetables(timetables: List<SessionTimetable>): String = JsonArray(
    timetables.map { timetable ->
        JsonObject(
            mapOf(
                "from" to JsonPrimitive(timetable.from.toString()),
                "days" to JsonObject(
                    timetable.days.entries.sortedBy { it.key }.associate { (day, time) ->
                        day.value.toString() to JsonPrimitive(time.format(TIME))
                    },
                ),
                "minutes" to JsonPrimitive(timetable.minutes),
            ),
        )
    },
).toString()

internal fun parseTimetables(json: String): List<SessionTimetable> =
    Json.parseToJsonElement(json).jsonArray.map { element ->
        val item = element.jsonObject
        SessionTimetable(
            from = LocalDate.parse(item.getValue("from").jsonPrimitive.content),
            days = item.getValue("days").jsonObject.entries.associate { (day, time) ->
                DayOfWeek.of(day.toInt()) to LocalTime.parse(time.jsonPrimitive.content)
            },
            minutes = item.getValue("minutes").jsonPrimitive.int,
        )
    }

/** The form Postgres sends a `timestamp` in, so a local row equals its synced one. */
private fun formatLocal(value: LocalDateTime): String = value.format(LOCAL)

private fun parseLocal(value: String): LocalDateTime =
    LocalDateTime.parse(value.replace(' ', 'T').removeSuffix("Z")).truncatedTo(ChronoUnit.MINUTES)

private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val LOCAL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

// --- SQL ------------------------------------------------------------------------

private const val SELECT_SESSION_SERIES = """
    SELECT s.id, s.patient_id, s.name, s.place, s.time_zone, s.timetables
    FROM session_series s
    JOIN patients p ON p.id = s.patient_id
    WHERE p.circle_id = (
        SELECT circle_id FROM memberships WHERE user_id = ? ORDER BY created_at ASC, id ASC LIMIT 1
    )
    ORDER BY s.name COLLATE NOCASE, s.id
"""

private const val SELECT_SESSION_CHANGES = """
    SELECT id, series_id, original_local, moved_to_local, cancelled, extra FROM session_changes
"""

private const val SELECT_SESSION_SERIES_PRESENT = "SELECT id FROM session_series WHERE id = ?"

private const val SELECT_SESSION_CHANGE_PRESENT = "SELECT id FROM session_changes WHERE id = ?"

private const val SELECT_WRITABLE_PATIENT = """
    SELECT id FROM patients WHERE id = ? AND circle_id = ? AND archived_at IS NULL
"""

private const val INSERT_SESSION_SERIES = """
    INSERT INTO session_series (id, patient_id, name, place, time_zone, timetables) VALUES (?, ?, ?, ?, ?, ?)
"""

private const val UPDATE_SESSION_SERIES = """
    UPDATE session_series SET name = ?, place = ?, timetables = ? WHERE id = ?
"""

private const val INSERT_SESSION_CHANGE = """
    INSERT INTO session_changes (id, series_id, patient_id, original_local, moved_to_local, cancelled, extra)
    VALUES (?, ?, ?, ?, ?, ?, ?)
"""

private const val UPDATE_SESSION_CHANGE = """
    UPDATE session_changes SET moved_to_local = ?, cancelled = ? WHERE id = ?
"""
