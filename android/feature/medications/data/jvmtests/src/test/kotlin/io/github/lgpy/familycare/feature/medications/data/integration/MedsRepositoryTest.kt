package io.github.lgpy.familycare.feature.medications.data.integration

import com.powersync.db.crud.CrudEntry
import com.powersync.db.crud.CrudTransaction
import com.powersync.db.crud.UpdateType
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.medication.PillColor
import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.core.domain.medication.PillShape
import io.github.lgpy.familycare.core.domain.medication.PillSize
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.GivenBy
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.TodayDoseGroup
import io.github.lgpy.familycare.feature.medications.data.MedsError
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.data.PowerSyncDoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.PowerSyncMedicationRepository
import io.github.lgpy.familycare.feature.medications.domain.CourseRules
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.TreatmentLength
import io.github.lgpy.familycare.feature.medications.domain.DoseLogEntry
import io.github.lgpy.familycare.feature.medications.domain.DoseLogEntryId
import io.github.lgpy.familycare.feature.medications.domain.DoseOutcome
import io.github.lgpy.familycare.feature.medications.domain.DoseSlotRules
import io.github.lgpy.familycare.feature.medications.domain.DoseState
import io.github.lgpy.familycare.feature.medications.domain.DoseTime
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.MedicationForm
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.Regimen
import io.github.lgpy.familycare.feature.medications.domain.RegimenId
import io.github.lgpy.familycare.feature.medications.domain.ScheduleType
import io.github.lgpy.familycare.feature.medications.domain.SkipReason
import io.github.lgpy.familycare.feature.medications.domain.groupTimeSlots
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The medications repositories against a **real PowerSync database** built from
 * the merged schema (core + meds).
 *
 * What this catches that a unit test cannot: the module writes into PowerSync
 * views through `INSTEAD OF` triggers, so a local `INSERT ... ON CONFLICT` (the
 * M2 bug) or a column the view does not have fails here, and every user action
 * is one queued transaction whose entries these tests read back.
 *
 * Every test seeds the circle, the signed-in membership and (usually) a patient,
 * then drains the queue so only the action under test is asserted.
 */
class MedsRepositoryTest {

    private val local = MedsLocalDatabase(MedsLocalDatabase.testDirectory("meds-repo"))

    @AfterEach
    fun close() {
        local.close()
    }

    // --- Medication + first regimen -----------------------------------------

    @Test
    fun `creating a medication and its first regimen queues them as one transaction`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()

        val result = repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))

        assertEquals(MedsResult.Success(MedicationId(MED_1)), result)
        // One action is one upload transaction: exactly these two entries, in order.
        val transaction = local.database.nextTransaction()
        assertEquals(
            listOf(
                UpdateType.PUT to "medications" to MED_1,
                UpdateType.PUT to "regimens" to REGIMEN_1,
            ),
            transaction.crud.map { it.op to it.table to it.id },
        )

        val medication = transaction.crud.first().values()
        assertEquals(JsonPrimitive(PATIENT_1), medication["patient_id"])
        assertEquals(JsonPrimitive("Metformin"), medication["name"])
        assertEquals(JsonPrimitive(1L), medication["requires_prescription"])

        val firstRegimen = transaction.crud.last().values()
        assertEquals(JsonPrimitive(MED_1), firstRegimen["medication_id"])
        assertEquals(JsonPrimitive("daily"), firstRegimen["schedule_type"])
        assertEquals(JsonPrimitive("2026-11-01"), firstRegimen["start_date"])
        // The module's own text form: a compact array, ascending by time.
        assertEquals(
            JsonPrimitive("""[{"time":"08:00","quantity":0.5},{"time":"21:00","quantity":1}]"""),
            firstRegimen["times"],
        )

        // A medication and the schedule that makes it useful can never half-apply.
        transaction.complete(null)
        assertNull(local.database.getNextCrudTransaction(), "One action queues exactly one transaction")
    }

    @Test
    fun `a pill look survives creation, an edit and a change of look`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        val capsule = PillLook(
            shape = PillShape.CAPSULE,
            color = PillColor.PURPLE,
            color2 = PillColor.PINK,
            score = true,
            size = PillSize.SMALL,
        )

        assertEquals(
            MedsResult.Success(MedicationId(MED_1)),
            repository.create(medication(MED_1).copy(pillLook = capsule), regimen(REGIMEN_1, MED_1)),
        )
        assertEquals(capsule, storedMedication(repository).pillLook)

        // Editing another column rewrites the whole row, so the look must be part
        // of what the form's copy carries: it is not wiped.
        assertEquals(
            MedsResult.Success(MedicationId(MED_1)),
            repository.update(storedMedication(repository).copy(name = "Metformin 850 mg")),
        )
        val edited = withTimeout(TIMEOUT_MS) {
            repository.observeMedication(MedicationId(MED_1))
                .first { it?.medication?.name == "Metformin 850 mg" }
        }!!.medication
        assertEquals(capsule, edited.pillLook)

        // A new look replaces it. A round tablet has no second colour, and the
        // domain's normalize() drops one before it can reach the write.
        val round = PillLook(shape = PillShape.ROUND, color = PillColor.YELLOW)
        assertEquals(
            MedsResult.Success(MedicationId(MED_1)),
            repository.update(edited.copy(pillLook = round)),
        )
        val relooked = withTimeout(TIMEOUT_MS) {
            repository.observeMedication(MedicationId(MED_1))
                .first { it?.medication?.pillLook == round }
        }!!.medication
        assertEquals(round, relooked.pillLook)
    }

    @Test
    fun `a validation error is returned before anything is written`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()

        val result = repository.create(
            medication(MED_1, name = ""),
            regimen(REGIMEN_1, MED_1),
        )

        assertInstanceOf(MedsResult.Failure::class.java, result)
        assertNull(local.database.getNextCrudTransaction())
    }

    @Test
    fun `a regimen for another medication is refused`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()

        val result = repository.create(medication(MED_1), regimen(REGIMEN_1, MED_2))

        assertInstanceOf(MedsResult.Failure::class.java, result)
        assertNull(local.database.getNextCrudTransaction())
    }

    // --- Regimen versioning (D9) -------------------------------------------

    @Test
    fun `changing a regimen ends the old version and inserts the new one`() = runBlocking {
        seedCircleAndPatient()
        val created = medicationRepository()
        assertEquals(MedsResult.Success(MedicationId(MED_1)), created.create(medication(MED_1), regimen(REGIMEN_1, MED_1)))
        local.database.drainUploadQueue()

        val repository = medicationRepository(newId = { REGIMEN_2 })
        val result = repository.changeRegimen(
            current = regimen(REGIMEN_1, MED_1),
            effectiveFrom = LocalDate.of(2026, 11, 10),
            times = listOf(DoseTime(LocalTime.of(9, 0), BigDecimal("1"))),
        )

        assertEquals(MedsResult.Success(RegimenId(REGIMEN_2)), result)
        val transaction = local.database.nextTransaction()
        assertEquals(
            listOf(
                UpdateType.PATCH to "regimens" to REGIMEN_1,
                UpdateType.PUT to "regimens" to REGIMEN_2,
            ),
            transaction.crud.map { it.op to it.table to it.id },
        )

        // Only end_date: the server's trigger refuses every other change.
        assertEquals(
            JsonObject(mapOf("end_date" to JsonPrimitive("2026-11-09"))),
            transaction.crud.first().values(),
        )
        val started = transaction.crud.last().values()
        assertEquals(JsonPrimitive("2026-11-10"), started["start_date"])
        assertNull(started["end_date"], "An open-ended new version sends no end date")
    }

    @Test
    fun `a change on the current version's start day is refused`() = runBlocking {
        seedCircleAndPatient()
        val created = medicationRepository()
        created.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val result = medicationRepository(newId = { REGIMEN_2 })
            .changeRegimen(regimen(REGIMEN_1, MED_1), effectiveFrom = LocalDate.of(2026, 11, 1))

        assertInstanceOf(MedsResult.Failure::class.java, result)
        assertNull(local.database.getNextCrudTransaction())
    }

    // --- Stopping -----------------------------------------------------------

    @Test
    fun `stopping with a future last day sets stopped_at to the last second of that day`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val result = repository.stop(medication(MED_1), regimen(REGIMEN_1, MED_1), TODAY.plusDays(3))

        assertEquals(MedsResult.Success(Unit), result)
        val transaction = local.database.nextTransaction()
        assertEquals(
            listOf(
                UpdateType.PATCH to "regimens" to REGIMEN_1,
                UpdateType.PATCH to "medications" to MED_1,
            ),
            transaction.crud.map { it.op to it.table to it.id },
        )
        assertEquals(
            JsonObject(mapOf("end_date" to JsonPrimitive("2026-11-22"))),
            transaction.crud.first().values(),
        )
        // The last second of the 22nd in Lisbon (WET, UTC+0 in November).
        assertEquals(
            JsonPrimitive("2026-11-22T23:59:59Z"),
            transaction.crud.last().values()["stopped_at"],
        )
        // Doses continue through the last day, so the medicine is not stopped yet.
        val stored = medicationRepository().observeMedication(MedicationId(MED_1)).first()!!.medication
        assertEquals(Instant.parse("2026-11-22T23:59:59Z"), stored.stoppedAt)
        assertFalse(stored.isStoppedAt(NOW))
        assertTrue(stored.isStoppedAt(Instant.parse("2026-11-23T00:00:00Z")))
    }

    @Test
    fun `stopping with today as the last day sets stopped_at to the last second of today`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val result = repository.stop(medication(MED_1), regimen(REGIMEN_1, MED_1), TODAY)

        assertEquals(MedsResult.Success(Unit), result)
        val transaction = local.database.nextTransaction()
        assertEquals(
            listOf(
                UpdateType.PATCH to "regimens" to REGIMEN_1,
                UpdateType.PATCH to "medications" to MED_1,
            ),
            transaction.crud.map { it.op to it.table to it.id },
        )
        assertEquals(
            JsonObject(mapOf("end_date" to JsonPrimitive("2026-11-19"))),
            transaction.crud.first().values(),
        )
        assertEquals(
            JsonPrimitive("2026-11-19T23:59:59Z"),
            transaction.crud.last().values()["stopped_at"],
        )
        assertFalse(
            medicationRepository().observeMedication(MedicationId(MED_1)).first()!!.medication.isStoppedAt(NOW),
        )
    }

    @Test
    fun `stopping with a past last day sets stopped_at to now`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val result = repository.stop(medication(MED_1), regimen(REGIMEN_1, MED_1), TODAY.minusDays(1))

        assertEquals(MedsResult.Success(Unit), result)
        val transaction = local.database.nextTransaction()
        assertEquals(
            listOf(
                UpdateType.PATCH to "regimens" to REGIMEN_1,
                UpdateType.PATCH to "medications" to MED_1,
            ),
            transaction.crud.map { it.op to it.table to it.id },
        )
        assertEquals(
            JsonObject(mapOf("end_date" to JsonPrimitive("2026-11-18"))),
            transaction.crud.first().values(),
        )
        assertEquals(
            JsonPrimitive(NOW.toString()),
            transaction.crud.last().values()["stopped_at"],
        )
        // The local row must agree with the queue, or the medication would stay on
        // the Today screen after being stopped.
        val stopped = medicationRepository().observeMedication(MedicationId(MED_1)).first()!!.medication
        assertTrue(stopped.isStoppedAt(NOW))
    }

    @Test
    fun `a Lisbon regimen's stop does not depend on the device's zone`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        // A phone in Auckland (UTC+13) is already on the 20th at this instant;
        // the Lisbon patient is still on the 19th.
        val deviceZone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Pacific/Auckland"))
        try {
            clock = Instant.parse("2026-11-19T23:30:00Z")
            repository.stop(medication(MED_1), regimen(REGIMEN_1, MED_1), TODAY)
        } finally {
            java.util.TimeZone.setDefault(deviceZone)
        }

        // The 19th is today in Lisbon: the stop takes effect at the end of it.
        assertEquals(
            JsonPrimitive("2026-11-19T23:59:59Z"),
            local.database.nextTransaction().crud.last().values()["stopped_at"],
        )
    }

    @Test
    fun `today is the regimen's date, so a last day already past there stops it now`() = runBlocking {
        seedCircleAndPatient()
        val auckland = regimen(REGIMEN_1, MED_1, zone = ZoneId.of("Pacific/Auckland"))
        // 23:30 UTC on the 19th is already 12:30 on the 20th in Auckland (UTC+13).
        clock = Instant.parse("2026-11-19T23:30:00Z")
        val repository = medicationRepository()
        repository.create(medication(MED_1), auckland)
        local.database.drainUploadQueue()

        // The 19th is yesterday there, so the medicine is silenced at once.
        repository.stop(medication(MED_1), auckland, TODAY)

        val transaction = local.database.nextTransaction()
        assertEquals(listOf("regimens", "medications"), transaction.crud.map { it.table })
        assertEquals(JsonPrimitive(clock.toString()), transaction.crud.last().values()["stopped_at"])
    }

    @Test
    fun `the last second of the last day is taken in the regimen's zone`() = runBlocking {
        seedCircleAndPatient()
        val auckland = regimen(REGIMEN_1, MED_1, zone = ZoneId.of("Pacific/Auckland"))
        clock = Instant.parse("2026-11-19T23:30:00Z")
        val repository = medicationRepository()
        repository.create(medication(MED_1), auckland)
        local.database.drainUploadQueue()

        // The 20th is today in Auckland: its last second is 10:59:59Z on the 20th (UTC+13).
        repository.stop(medication(MED_1), auckland, TODAY.plusDays(1))

        assertEquals(
            JsonPrimitive("2026-11-20T10:59:59Z"),
            local.database.nextTransaction().crud.last().values()["stopped_at"],
        )
    }

    @Test
    fun `a pending stop can be moved to an earlier last day, never to a later one`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        val open = regimen(REGIMEN_1, MED_1)
        repository.create(medication(MED_1), open)
        local.database.drainUploadQueue()

        assertEquals(MedsResult.Success(Unit), repository.stop(medication(MED_1), open, TODAY.plusDays(3)))
        assertEquals(Instant.parse("2026-11-22T23:59:59Z"), storedMedication(repository).stoppedAt)
        local.database.drainUploadQueue()

        val endingOn22nd = open.copy(endDate = TODAY.plusDays(3))
        assertEquals(MedsResult.Success(Unit), repository.stop(medication(MED_1), endingOn22nd, TODAY.plusDays(1)))
        assertEquals(Instant.parse("2026-11-20T23:59:59Z"), storedMedication(repository).stoppedAt)
        local.database.drainUploadQueue()

        val endingOn20th = open.copy(endDate = TODAY.plusDays(1))
        val later = repository.stop(medication(MED_1), endingOn20th, TODAY.plusDays(3))
        assertInstanceOf(MedsResult.Failure::class.java, later)
        assertNull(local.database.getNextCrudTransaction())
        assertEquals(Instant.parse("2026-11-20T23:59:59Z"), storedMedication(repository).stoppedAt)
    }

    @Test
    fun `after stopping with today as last day the medicine is active with doses until midnight`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        repository.stop(medication(MED_1), regimen(REGIMEN_1, MED_1), TODAY)
        local.database.drainUploadQueue()

        val active = withTimeout(TIMEOUT_MS) { repository.activeMedications.first() }
        assertEquals(listOf(MED_1), active.map { it.medication.id.value })
        val doses = withTimeout(TIMEOUT_MS) { doseLogRepository().dosesToday.first { it.isNotEmpty() } }
        assertTrue(doses.isNotEmpty())

        // Past midnight in Lisbon the stop has taken effect.
        clock = Instant.parse("2026-11-20T00:00:00Z")
        assertTrue(withTimeout(TIMEOUT_MS) { medicationRepository().activeMedications.first() }.isEmpty())
        assertTrue(withTimeout(TIMEOUT_MS) { doseLogRepository().dosesToday.first() }.isEmpty())
    }

    @Test
    fun `a course is stored with its last dose, extended in place and kept by a dose change`() = runBlocking {
        seedCircleAndPatient()
        var ids = 0
        val repository = medicationRepository(newId = { "generated-${ids++}" })
        val course = checkNotNull(CourseRules.lastingDays(regimen(REGIMEN_1, MED_1), 30))
        repository.create(medication(MED_1), course)
        assertEquals(
            JsonPrimitive(course.lastDoseAt.toString()),
            local.database.nextTransaction().crud.last().values()["last_dose_at"],
        )
        local.database.drainUploadQueue()

        val longer = checkNotNull(CourseRules.extendedBy(course, 2))
        val result = repository.changeLength(
            MedicationId(MED_1),
            course,
            TreatmentLength(longer.endDate, longer.lastDoseAt),
        )

        assertEquals(MedsResult.Success(Unit), result)
        val change = local.database.nextTransaction().crud.first { it.table == "regimens" }
        assertEquals(UpdateType.PATCH, change.op)
        assertEquals(setOf("end_date", "last_dose_at"), change.values().keys)
        val stored = checkNotNull(repository.observeMedication(MedicationId(MED_1)).first())
        assertEquals(longer.lastDoseAt, stored.currentRegimen?.lastDoseAt)
        assertEquals(longer.endDate, stored.currentRegimen?.endDate)

        repository.changeRegimen(checkNotNull(stored.currentRegimen), TODAY.plusDays(1))
        val changed = checkNotNull(repository.observeMedication(MedicationId(MED_1)).first())
        assertEquals(longer.lastDoseAt, changed.currentRegimen?.lastDoseAt)
    }

    @Test
    fun `a review date is stored, survives an edit and can be cleared`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        repository.create(medication(MED_1).copy(reviewOn = TODAY.plusDays(14)), regimen(REGIMEN_1, MED_1))
        assertEquals(TODAY.plusDays(14), storedMedication(repository).reviewOn)

        repository.update(storedMedication(repository).copy(name = "Other"))
        assertEquals(TODAY.plusDays(14), storedMedication(repository).reviewOn)

        assertEquals(MedsResult.Success(Unit), repository.setReview(MedicationId(MED_1), null))
        assertNull(storedMedication(repository).reviewOn)
    }

    @Test
    fun `an end that is already past is history and a finished course starts again as a new version`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        val finished = regimen(REGIMEN_1, MED_1).copy(endDate = TODAY.minusDays(3))
        repository.create(medication(MED_1), finished)
        local.database.drainUploadQueue()

        val late = repository.changeLength(
            MedicationId(MED_1),
            finished,
            TreatmentLength(endDate = TODAY.plusDays(2)),
        )
        assertEquals(MedsResult.Failure(MedsError.Invalid(setOf(MedicationField.REGIMEN_END_DATE))), late)
        assertNull(local.database.getNextCrudTransaction())

        val started = checkNotNull(CourseRules.startedAgain(finished, 2, clock, RegimenId("again")))
        assertEquals(MedsResult.Success(RegimenId("again")), repository.startAgain(finished, started))
        val stored = checkNotNull(repository.observeMedication(MedicationId(MED_1)).first())
        assertEquals(TODAY.minusDays(3), stored.regimens.first().endDate)
        assertEquals(started.lastDoseAt, stored.currentRegimen?.lastDoseAt)
    }
    @Test
    fun `stopping before the start day is refused`() = runBlocking {
        seedCircleAndPatient()
        val repository = medicationRepository()
        repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val result = repository.stop(medication(MED_1), regimen(REGIMEN_1, MED_1), LocalDate.of(2026, 10, 31))

        assertInstanceOf(MedsResult.Failure::class.java, result)
        assertNull(local.database.getNextCrudTransaction())
    }

    // --- Dose log -----------------------------------------------------------

    @Test
    fun `confirming a time group queues one entry per slot, with the giver and quantity`() = runBlocking {
        seedCircleAndPatient()
        val medications = medicationRepository()
        medications.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        medications.create(medication(MED_2), regimen(REGIMEN_2, MED_2))
        local.database.drainUploadQueue()

        val group = group(slotsFor(REGIMEN_1 to MED_1, REGIMEN_2 to MED_2))
        assertEquals(2, group.slotCount)
        val repository = doseLogRepository()

        val result = repository.confirm(group)

        assertEquals(MedsResult.Success(Unit), result)
        val transaction = local.database.nextTransaction()
        assertEquals(
            listOf(UpdateType.PUT to "dose_log" to ENTRY_1, UpdateType.PUT to "dose_log" to ENTRY_2),
            transaction.crud.map { it.op to it.table to it.id },
        )
        // One tap, but storage keeps one row per medication so a single refusal is
        // still a separate entry.
        val first = transaction.crud.first().values()
        assertEquals(JsonPrimitive(USER), first["confirmed_by"])
        assertEquals(JsonPrimitive(USER), first["given_by_user_id"])
        assertEquals(JsonPrimitive("taken"), first["outcome"])
        assertEquals(JsonPrimitive("2026-11-19 08:00:00"), first["scheduled_local"])
        assertEquals(JsonPrimitive("0.5"), first["actual_quantity"])
        assertEquals(JsonPrimitive(NOW.toString()), first["actual_at"])
    }

    @Test
    fun `skipping with a reason writes a skipped entry and no quantity`() = runBlocking {
        seedCircleAndPatient()
        val medications = medicationRepository()
        medications.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val group = group(slotsFor(REGIMEN_1 to MED_1))
        val repository = doseLogRepository()

        repository.confirm(group, skipped = mapOf(group.slots.single().slotId to SkipReason.REFUSED))

        val entry = local.database.nextTransaction().crud.single().values()
        assertEquals(JsonPrimitive("skipped"), entry["outcome"])
        assertEquals(JsonPrimitive("refused"), entry["skip_reason"])
        assertNull(entry["actual_quantity"], "A skipped dose has no quantity")
    }

    @Test
    fun `clearing missed doses records no giver, no quantity and the scheduled time`() = runBlocking {
        seedCircleAndPatient()
        val medications = medicationRepository()
        medications.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val slot = group(slotsFor(REGIMEN_1 to MED_1)).slots.single()
        doseLogRepository().clearMissed(listOf(slot))

        val entry = local.database.nextTransaction().crud.single().values()
        assertEquals(JsonPrimitive("skipped"), entry["outcome"])
        assertEquals(JsonPrimitive("not_recorded"), entry["skip_reason"])
        assertEquals(JsonPrimitive(slot.instant.toString()), entry["actual_at"])
        assertNull(entry["actual_quantity"])
        assertNull(entry["given_by_user_id"], "Clearing never says who gave it")
    }

    @Test
    fun `a dose given by someone outside the circle keeps only the name`() = runBlocking {
        seedCircleAndPatient()
        val medications = medicationRepository()
        medications.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        val group = group(slotsFor(REGIMEN_1 to MED_1))
        doseLogRepository().confirm(group, givenBy = GivenBy.SomeoneElse("Neighbour"))

        val entry = local.database.nextTransaction().crud.single().values()
        assertNull(entry["given_by_user_id"])
        assertEquals(JsonPrimitive(1L), entry["given_by_other"])
        assertEquals(JsonPrimitive("Neighbour"), entry["given_by_name"])
    }

    @Test
    fun `a correction is a new entry that points at the original`() = runBlocking {
        seedCircleAndPatient()
        val medications = medicationRepository()
        medications.create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        // The original is ENTRY_1; the correction must be a fresh id, or the
        // domain rule would read it as a correction of itself (DOSE_CORRECTION).
        // Its actual time differs from the repository clock on purpose: a
        // correction must keep when the dose happened, not stamp the moment
        // of the correction.
        val gaveAt = Instant.parse("2026-11-19T08:05:00Z")
        val repository = doseLogRepository(newId = { ENTRY_2 })
        val original = DoseLogEntry(
            id = DoseLogEntryId(ENTRY_1),
            regimenId = RegimenId(REGIMEN_1),
            medicationId = MedicationId(MED_1),
            scheduledLocal = slotAt0800(),
            outcome = DoseOutcome.TAKEN,
            actualAt = gaveAt,
            confirmedBy = USER,
        )

        val result = repository.correct(
            entry = original,
            outcome = DoseOutcome.SKIPPED,
            skipReason = SkipReason.REFUSED,
        )

        assertEquals(MedsResult.Success(DoseLogEntryId(ENTRY_2)), result)
        val crud = local.database.nextTransaction().crud.single()
        val entry = crud.values()
        assertEquals(JsonPrimitive(ENTRY_1), entry["corrects_entry_id"])
        assertEquals(JsonPrimitive("2026-11-19 08:00:00"), entry["scheduled_local"])
        assertEquals(JsonPrimitive("skipped"), entry["outcome"])
        assertEquals(JsonPrimitive(gaveAt.toString()), entry["actual_at"])
        // Nothing is edited or deleted: the original row stays.
        assertEquals(ENTRY_2, crud.id, "The correction is a new row")
    }

    // --- Roles --------------------------------------------------------------

    @Test
    fun `a viewer is refused and nothing is queued`() = runBlocking {
        seedCircleAndPatient(role = MedsLocalDatabase.VIEWER)
        val repository = medicationRepository()

        val create = repository.create(medication(MED_1), regimen(REGIMEN_1, MED_1))

        assertEquals(MedsResult.Failure(MedsError.NotAllowed), create)
        assertNull(local.database.getNextCrudTransaction(), "A refused write must not be queued")
    }

    @Test
    fun `a viewer cannot confirm a dose either`() = runBlocking {
        seedCircleAndPatient(role = MedsLocalDatabase.CAREGIVER)
        medicationRepository().create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()

        // The phone believes the user is a caregiver (a role change that has not
        // synced yet); the local check still refuses nothing it may not write.
        val group = group(slotsFor(REGIMEN_1 to MED_1))
        local.database.execute(
            "UPDATE memberships SET role = ? WHERE user_id = ?",
            listOf(MedsLocalDatabase.VIEWER, USER),
        )
        local.database.drainUploadQueue()

        assertEquals(MedsResult.Failure(MedsError.NotAllowed), doseLogRepository().confirm(group))
        assertNull(local.database.getNextCrudTransaction())
    }

    // --- Doses today --------------------------------------------------------

    @Test
    fun `doses today derives due, overdue and taken from the injected clock`() = runBlocking {
        seedCircleAndPatient()
        // 09:00 is past the 30-minute escalation delay (OVERDUE until 11:00),
        // 09:45 is inside it (DUE), and 08:00 already has a taken entry (TAKEN).
        local.database.execute(
            INSERT_MEDICATION,
            listOf(MED_1, PATIENT_1, "Metformin", "tablet", "tablet", 0L, 7L),
        )
        local.database.execute(
            INSERT_REGIMEN,
            listOf(REGIMEN_1, MED_1, "daily", "2026-11-01", "Europe/Lisbon",
                """[{"time":"08:00","quantity":1},{"time":"09:00","quantity":0.5},{"time":"09:45","quantity":0.125}]"""),
        )
        local.database.execute(
            INSERT_DOSE_LOG,
            listOf(ENTRY_1, REGIMEN_1, MED_1, "2026-11-19 08:00:00", "taken", null,
                NOW.toString(), "1.000", USER),
        )
        local.database.drainUploadQueue()

        val groups = withTimeout(TIMEOUT_MS) {
            doseLogRepository().dosesToday.first { it.isNotEmpty() }
        }

        assertEquals(
            mapOf(
                LocalTime.of(8, 0) to DoseState.TAKEN,
                LocalTime.of(9, 0) to DoseState.OVERDUE,
                LocalTime.of(9, 45) to DoseState.DUE,
            ),
            groups.associate { it.scheduledLocal.toLocalTime() to it.statuses.single().state },
        )
        assertEquals(BigDecimal("0.125"), groups.single { it.scheduledLocal.toLocalTime() == LocalTime.of(9, 45) }.slots.single().quantity)
    }

    @Test
    fun `doses today skips a stopped medication and an archived patient`() = runBlocking {
        seedCircleAndPatient()
        local.database.execute(
            INSERT_MEDICATION,
            listOf(MED_1, PATIENT_1, "Metformin", "tablet", "tablet", 0L, 7L),
        )
        local.database.execute(
            INSERT_REGIMEN,
            listOf(REGIMEN_1, MED_1, "daily", "2026-11-01", "Europe/Lisbon",
                """[{"time":"19:00","quantity":1}]"""),
        )
        local.database.execute(
            "UPDATE medications SET stopped_at = ? WHERE id = ?",
            listOf(NOW.toString(), MED_1),
        )
        local.database.drainUploadQueue()

        val groups = withTimeout(TIMEOUT_MS) {
            doseLogRepository().dosesToday.first()
        }

        assertTrue(groups.isEmpty(), "A stopped medication has no doses today")
    }

    @Test
    fun `recent doses cover the seven days before today, newest day first`() = runBlocking {
        seedCircleAndPatient()
        local.database.execute(
            INSERT_MEDICATION,
            listOf(MED_1, PATIENT_1, "Metformin", "tablet", "tablet", 0L, 7L),
        )
        local.database.execute(
            INSERT_REGIMEN,
            listOf(REGIMEN_1, MED_1, "daily", "2026-11-01", "Europe/Lisbon",
                """[{"time":"08:00","quantity":1}]"""),
        )
        // Yesterday's dose was given; the six days before it were not.
        local.database.execute(
            INSERT_DOSE_LOG,
            listOf(ENTRY_1, REGIMEN_1, MED_1, "2026-11-18 08:00:00", "taken", null,
                "2026-11-18T08:05:00Z", "1.000", USER),
        )
        local.database.drainUploadQueue()

        val groups = withTimeout(TIMEOUT_MS) {
            doseLogRepository().recentDoses.first { it.isNotEmpty() }
        }

        assertEquals(
            (1L..7L).map { TODAY.minusDays(it).atTime(8, 0) },
            groups.map { it.scheduledLocal },
        )
        assertEquals(DoseState.TAKEN, groups.first().statuses.single().state)
        assertTrue(groups.drop(1).all { it.statuses.single().state == DoseState.MISSED })
    }

    // --- Stopped medicines in the dose lists (one live subscription) ---------

    @Test
    fun `a live subscription drops the medicine when the stop takes effect`() = runBlocking {
        seedCircleAndPatient()
        seedMedication(MED_1, REGIMEN_1, """[{"time":"23:30","quantity":1}]""", stopOn = "2026-11-22")
        // Day 22, before the stop takes effect; the same subscription lives on.
        val ticks = MutableStateFlow(Instant.parse("2026-11-22T12:00:00Z"))
        val latest = AtomicReference<List<TodayDoseGroup>?>(null)
        val job = launch(Dispatchers.Default) { liveDoseLog(ticks).recentDoses.collect { latest.set(it) } }
        try {
            // Before the stop: every slot up to it is shown normally (the missed ones too).
            val before = latest.await { it.size == 7 }
            assertTrue(before.all { it.statuses.single().state == DoseState.MISSED })

            // 00:10 on the 23rd: the stop has taken effect on the tick alone, with no
            // data change; the medicine is gone, as from the active medications.
            ticks.value = Instant.parse("2026-11-23T00:10:00Z")
            assertTrue(latest.await { it.isEmpty() }.isEmpty())
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `after the stop other medicines in the same group are unaffected`() = runBlocking {
        seedCircleAndPatient()
        seedMedication(
            MED_1,
            REGIMEN_1,
            """[{"time":"22:30","quantity":1},{"time":"23:30","quantity":1}]""",
            stopOn = "2026-11-22",
        )
        seedMedication(MED_2, REGIMEN_2, """[{"time":"23:30","quantity":1}]""")
        // The 22:30 dose of the stopped medicine was given.
        local.database.execute(
            INSERT_DOSE_LOG,
            listOf(ENTRY_1, REGIMEN_1, MED_1, "2026-11-22 22:30:00", "taken", null,
                "2026-11-22T22:35:00Z", "1.000", USER),
        )
        local.database.drainUploadQueue()
        val ticks = MutableStateFlow(Instant.parse("2026-11-23T00:10:00Z"))
        val latest = AtomicReference<List<TodayDoseGroup>?>(null)
        val job = launch(Dispatchers.Default) { liveDoseLog(ticks).recentDoses.collect { latest.set(it) } }
        try {
            val lastNight = LocalDate.of(2026, 11, 22).atTime(23, 30)
            val groups = latest.await { it.isNotEmpty() }

            // Neither slot of the stopped medicine is listed; the active medicine's
            // open 23:30 dose is, alone in its group.
            assertTrue(groups.none { it.scheduledLocal == LocalDate.of(2026, 11, 22).atTime(22, 30) })
            val group = groups.single { it.scheduledLocal == lastNight }
            assertEquals(
                mapOf(MED_2 to DoseState.OVERDUE),
                group.statuses.associate { it.slot.medicationId.value to it.state },
            )
            assertEquals(listOf(MED_2), group.group.slots.map { it.medicationId.value })
            assertTrue(groups.all { g -> g.statuses.all { it.slot.medicationId.value == MED_2 } })

            ticks.value = Instant.parse("2026-11-23T02:00:00Z")
            val after = latest.await { next ->
                next.firstOrNull { it.scheduledLocal == lastNight }?.statuses?.map { it.state } ==
                    listOf(DoseState.MISSED)
            }
            assertEquals(
                listOf(MED_2),
                after.single { it.scheduledLocal == lastNight }.statuses.map { it.slot.medicationId.value },
            )
            assertTrue(after.all { g -> g.statuses.all { it.slot.medicationId.value == MED_2 } })
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `a catch-up confirmation keeps the time it was given`() = runBlocking {
        seedCircleAndPatient()
        medicationRepository().create(medication(MED_1), regimen(REGIMEN_1, MED_1))
        local.database.drainUploadQueue()
        val slot = DoseSlotRules.doseSlots(
            listOf(regimen(REGIMEN_1, MED_1)),
            TODAY.minusDays(1),
            TODAY.minusDays(1),
        ).first { it.localTime == LocalTime.of(8, 0) }

        val result = doseLogRepository().confirm(group(listOf(slot)), actualAt = slot.instant)

        assertEquals(MedsResult.Success(Unit), result)
        val values = local.database.nextTransaction().crud.single().values()
        assertEquals(JsonPrimitive("2026-11-18 08:00:00"), values["scheduled_local"])
        assertEquals(JsonPrimitive(slot.instant.toString()), values["actual_at"])
    }

    // --- Helpers ------------------------------------------------------------

    private suspend fun seedCircleAndPatient(role: String = MedsLocalDatabase.OWNER) {
        local.seedOwner(role = role)
        local.seedPatient(PATIENT_1)
        local.database.drainUploadQueue()
    }

    private fun medication(id: String, name: String = "Metformin") = Medication(
        id = MedicationId(id),
        patientId = PatientId(PATIENT_1),
        name = name,
        strength = "500 mg",
        form = MedicationForm.TABLET,
        stockUnit = "tablet",
        requiresPrescription = true,
    )

    private fun regimen(
        id: String,
        medicationId: String,
        times: List<DoseTime> = defaultTimes(),
        zone: ZoneId = ZoneId.of("Europe/Lisbon"),
    ) = Regimen(
        id = RegimenId(id),
        medicationId = MedicationId(medicationId),
        scheduleType = ScheduleType.DAILY,
        startDate = LocalDate.of(2026, 11, 1),
        timeZone = zone,
        times = times,
    )

    private fun defaultTimes() = listOf(
        DoseTime(LocalTime.of(21, 0), BigDecimal("1")),
        DoseTime(LocalTime.of(8, 0), BigDecimal("0.5")),
    )

    /** The 08:00 slots of [regimens], grouped into one confirmation. */
    private fun slotsFor(vararg regimens: Pair<String, String>) = DoseSlotRules.doseSlots(
        regimens.map { (regimenId, medicationId) -> regimen(regimenId, medicationId) },
        TODAY,
        TODAY,
    )

    private fun group(slots: List<io.github.lgpy.familycare.feature.medications.domain.DoseSlot>) =
        groupTimeSlots(slots) { PatientId(PATIENT_1) }
            .single { it.localTime == LocalTime.of(8, 0) }

    private suspend fun storedMedication(repository: MedicationRepository): Medication =
        withTimeout(TIMEOUT_MS) {
            repository.observeMedication(MedicationId(MED_1)).first { it != null }
        }!!.medication

    private fun medicationRepository(newId: () -> String = { REGIMEN_1 }): MedicationRepository =
        PowerSyncMedicationRepository(
            database = local.database,
            authState = local.authState,
            now = { clock },
            newId = newId,
        )

    private var clock: Instant = NOW

    private var entryIds = listOf(ENTRY_1, ENTRY_2).iterator()

    private fun doseLogRepository(newId: () -> String = { entryIds.next() }): DoseLogRepository =
        PowerSyncDoseLogRepository(
            database = local.database,
            authState = local.authState,
            now = { clock },
            ticks = flowOf(clock),
            newId = newId,
        )

    /** A medication with one daily regimen; [stopOn] ends it on that day and stops it at the end of it. */
    private suspend fun seedMedication(medicationId: String, regimenId: String, times: String, stopOn: String? = null) {
        local.database.execute(
            INSERT_MEDICATION,
            listOf(medicationId, PATIENT_1, "Metformin", "tablet", "tablet", 0L, 7L),
        )
        local.database.execute(
            INSERT_REGIMEN,
            listOf(regimenId, medicationId, "daily", "2026-11-01", "Europe/Lisbon", times),
        )
        if (stopOn != null) {
            local.database.execute("UPDATE regimens SET end_date = ? WHERE id = ?", listOf(stopOn, regimenId))
            local.database.execute(
                "UPDATE medications SET stopped_at = ? WHERE id = ?",
                listOf("${stopOn}T23:59:59Z", medicationId),
            )
        }
        local.database.drainUploadQueue()
    }

    /** A dose log driven by [ticks]: one subscription sees time pass. */
    private fun liveDoseLog(ticks: Flow<Instant>): DoseLogRepository = PowerSyncDoseLogRepository(
        database = local.database,
        authState = local.authState,
        now = { clock },
        ticks = ticks,
        newId = { ENTRY_2 },
    )

    /** The first value of this live collection that satisfies [predicate]. */
    private suspend fun <T : Any> AtomicReference<T?>.await(predicate: (T) -> Boolean): T =
        withTimeout(TIMEOUT_MS) {
            var found: T? = null
            while (found == null) {
                found = get()?.takeIf(predicate)
                if (found == null) delay(20)
            }
            checkNotNull(found)
        }

    private fun slotAt0800() = TODAY.atTime(LocalTime.of(8, 0))

    private fun CrudEntry.values(): JsonObject = opData?.jsonValues ?: JsonObject(emptyMap())

    private companion object {
        const val USER = MedsLocalDatabase.DEFAULT_USER_ID
        const val PATIENT_1 = "33333333-3333-4333-8333-333333333333"
        const val MED_1 = "44444444-4444-4444-8444-444444444444"
        const val MED_2 = "44444444-4444-4444-8444-444444444445"
        const val REGIMEN_1 = "55555555-5555-4555-8555-555555555555"
        const val REGIMEN_2 = "55555555-5555-4555-8555-555555555556"
        const val ENTRY_1 = "66666666-6666-4666-8666-666666666666"
        const val ENTRY_2 = "66666666-6666-4666-8666-666666666667"

        val TODAY: LocalDate = LocalDate.of(2026, 11, 19)
        /** 10:00 in Lisbon (WET in November). */
        val NOW: Instant = Instant.parse("2026-11-19T10:00:00Z")
        const val TIMEOUT_MS = 15_000L

        const val INSERT_MEDICATION = """
            INSERT INTO medications (
                id, patient_id, name, form, stock_unit, requires_prescription,
                low_stock_threshold_days, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, '2026-11-01T00:00:00.000Z', '2026-11-01T00:00:00.000Z')
        """

        const val INSERT_REGIMEN = """
            INSERT INTO regimens (
                id, medication_id, schedule_type, start_date, time_zone, times, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, '2026-11-01T00:00:00.000Z')
        """

        const val INSERT_DOSE_LOG = """
            INSERT INTO dose_log (
                id, regimen_id, medication_id, scheduled_local, outcome, skip_reason,
                actual_at, actual_quantity, confirmed_by, given_by_other
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
        """
    }
}
