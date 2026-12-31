package io.github.lgpy.familycare.core.data.integration

import com.powersync.db.crud.UpdateType
import io.github.lgpy.familycare.core.data.session.PowerSyncSessionRepository
import io.github.lgpy.familycare.core.data.sync.CoreSyncedTables
import io.github.lgpy.familycare.core.data.sync.SESSION_CHANGES_TABLE
import io.github.lgpy.familycare.core.data.sync.SESSION_SERIES_TABLE
import io.github.lgpy.familycare.core.data.sync.TableCatalog
import io.github.lgpy.familycare.core.data.sync.UploadColumnSet
import io.github.lgpy.familycare.core.data.sync.uploadRow
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.domain.circle.CoreError
import io.github.lgpy.familycare.core.domain.circle.CoreResult
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.session.SessionPlan
import io.github.lgpy.familycare.core.domain.session.SessionSeries
import io.github.lgpy.familycare.core.domain.session.SessionTimetable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** [PowerSyncSessionRepository] against a real PowerSync database. */
class LocalSessionRepositoryTest {

    private lateinit var local: LocalDatabase
    private lateinit var repository: PowerSyncSessionRepository
    private val authState = MutableStateFlow<AuthState>(AuthState.SignedOut)
    private val tables = TableCatalog(listOf(CoreSyncedTables))

    private val monday = LocalDate.of(2026, 12, 28)
    private val friday = LocalDate.of(2027, 1, 1)
    private val series = SessionSeries(
        id = "60000000-0000-4000-8000-000000000001",
        patientId = PatientId("patient-1"),
        name = " Dialysis ",
        place = " ",
        zone = ZoneId.of("Europe/Lisbon"),
        timetables = listOf(
            SessionTimetable(
                monday,
                mapOf(DayOfWeek.MONDAY to LocalTime.of(13, 0), DayOfWeek.FRIDAY to LocalTime.of(8, 0)),
                240,
            ),
        ),
    )

    @BeforeEach
    fun setUp() {
        local = LocalDatabase(LocalDatabase.testDirectory("sessions"))
        repository = PowerSyncSessionRepository(local.database, authState)
        authState.value = AuthState.SignedIn(local.userId, "ana@example.test")
    }

    @AfterEach
    fun tearDown() = local.close()

    private suspend fun seed(role: String = LocalDatabase.CAREGIVER, archivedAt: String? = null) {
        local.seedCircle()
        local.seedMembership(local.userId, role)
        local.seedPatient("patient-1", "Grandma", archivedAt = archivedAt)
        local.database.drainUploadQueue()
    }

    private suspend fun plan(): SessionPlan = withTimeout(15.seconds) { repository.plans.first() }.single()

    private suspend fun session(day: LocalDate) =
        plan().sessions(monday, monday.plusDays(30)).single { it.original.toLocalDate() == day }

    @Test
    fun `sessions are saved and read back as they were entered`() = runBlocking {
        seed()
        assertEquals(CoreResult.Success(Unit), repository.save(series))

        assertEquals(series.copy(name = "Dialysis", place = null), plan().series)
    }

    @Test
    fun `the upload carries the timetables as JSON, not as text`() = runBlocking {
        seed()
        repository.save(series)

        val entry = local.database.nextTransaction().crud.single()
        assertEquals(SESSION_SERIES_TABLE, entry.table)
        val row = uploadRow(tables, entry.table, UploadColumnSet.INSERT, entry.id, entry.opData!!.jsonValues)!!
        assertEquals(
            """[{"from":"2026-12-28","days":{"1":"13:00","5":"08:00"},"minutes":240}]""",
            row.getValue("timetables").toString(),
        )
    }

    @Test
    fun `moving, cancelling and undoing write one row`() = runBlocking {
        seed()
        repository.save(series)
        local.database.drainUploadQueue()

        repository.move(session(friday), LocalDateTime.parse("2026-12-31T08:00"))
        val insert = local.database.nextTransaction().crud.single()
        assertEquals(UpdateType.PUT, insert.op)
        assertEquals(SESSION_CHANGES_TABLE, insert.table)
        val row = uploadRow(tables, insert.table, UploadColumnSet.INSERT, insert.id, insert.opData!!.jsonValues)!!
        assertEquals("\"2027-01-01 08:00:00\"", row.getValue("original_local").toString())
        assertEquals("false", row.getValue("cancelled").toString())
        assertEquals("false", row.getValue("extra").toString())
        local.database.drainUploadQueue()

        repository.setCancelled(session(friday), true)
        val update = local.database.nextTransaction().crud.single()
        assertEquals(UpdateType.PATCH, update.op)
        assertEquals(insert.id, update.id)
        assertEquals("2026-12-31T08:00", session(friday).start.toString())

        repository.setCancelled(session(friday), false)
        assertFalse(session(friday).cancelled)
        assertTrue(session(friday).isMoved)

        repository.move(session(friday), session(friday).original)
        assertFalse(session(friday).isChanged)
        assertEquals(1, plan().changes.size)
    }

    @Test
    fun `an extra session is added with the usual length`() = runBlocking {
        seed()
        repository.save(series)
        val added = repository.addExtra(plan().series, LocalDateTime.parse("2027-01-02T10:00"))

        val extra = plan().sessions(friday, friday.plusDays(1)).last()
        assertEquals((added as CoreResult.Success).value, extra)
        assertEquals(240, extra.minutes)

        repository.setCancelled(extra, true)
        assertEquals(1, plan().sessions(friday, friday.plusDays(1)).size)
    }

    @Test
    fun `new days are kept beside the old ones`() = runBlocking {
        seed()
        repository.save(series)
        val changed = plan().series.withTimetable(
            SessionTimetable(friday, mapOf(DayOfWeek.TUESDAY to LocalTime.of(9, 0)), 180),
        )
        repository.save(changed)

        assertEquals(listOf(monday, friday), plan().series.timetables.map { it.from })
    }

    @Test
    fun `a viewer, an archived patient and a signed-out phone write nothing`() = runBlocking {
        seed(role = LocalDatabase.VIEWER)
        assertEquals(CoreResult.Failure(CoreError.NotAllowed), repository.save(series))

        local.seedPatient("patient-2", "Grandpa", archivedAt = "2026-12-01T00:00:00Z")
        local.database.execute("UPDATE memberships SET role = 'caregiver'")
        local.database.drainUploadQueue()
        assertEquals(
            CoreResult.Failure(CoreError.NotAllowed),
            repository.save(series.copy(patientId = PatientId("patient-2"))),
        )

        authState.value = AuthState.SignedOut
        assertEquals(CoreResult.Failure(CoreError.NotAllowed), repository.save(series))
        assertNull(local.database.getNextCrudTransaction())
    }

    @Test
    fun `an unreadable row is left out and the others stay`() = runBlocking {
        seed()
        repository.save(series)
        local.database.execute(
            "INSERT INTO session_series (id, patient_id, name, time_zone, timetables) VALUES (?, ?, ?, ?, ?)",
            listOf("broken", "patient-1", "Broken", "Europe/Lisbon", "[{}]"),
        )

        assertEquals("Dialysis", plan().series.name)
    }
}
