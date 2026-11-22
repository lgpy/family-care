package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Which posted reminders a reschedule keeps: a group whose time has passed
 * stays while a slot is unconfirmed and the missed window is open.
 */
class OpenReminderGroupsTest {

    private val dueAt = Instant.parse("2026-11-16T08:00:00Z")
    private val tenMinutesLater = Instant.parse("2026-11-16T08:10:00Z")
    private val patient = Fixtures.patient().copy(reminderPolicy = ReminderPolicy.ALL_CAREGIVERS)

    private fun source(
        medication: Medication = Fixtures.medication(),
        times: List<DoseTime> = listOf(Fixtures.time("08:00", 1)),
    ) = ReminderSource(medication, listOf(Fixtures.regimen(medicationId = medication.id, times = times)))

    private fun keptCodes(
        now: Instant,
        sources: List<ReminderSource> = listOf(source()),
        entries: List<DoseLogEntry> = emptyList(),
        patients: Map<io.github.lgpy.familycare.core.domain.circle.PatientId, io.github.lgpy.familycare.core.domain.circle.Patient> =
            mapOf(patient.id to patient),
        role: MemberRole? = MemberRole.OWNER,
    ): Set<Int> {
        val planned = ReminderPlanning.plan(now, sources, patients, entries, "me", role)
        val open = ReminderPlanning.openGroups(now, sources, patients, entries, "me", role)
        return (planned + open).map { ReminderIds.requestCode(it) }.toSet()
    }

    private val code = ReminderIds.requestCode(Fixtures.patientId, dueAt)

    @Test
    fun `the plan alone drops a group due ten minutes ago`() {
        val plan = ReminderPlanning.plan(
            tenMinutesLater, listOf(source()), mapOf(patient.id to patient), emptyList(), "me", MemberRole.OWNER,
        )
        assertTrue(plan.none { it.instant == dueAt })
    }

    @Test
    fun `a group due ten minutes ago with no entry is kept`() {
        assertTrue(code in keptCodes(tenMinutesLater))
    }

    @Test
    fun `a taken group is not kept`() {
        assertTrue(code !in keptCodes(tenMinutesLater, entries = listOf(Fixtures.taken())))
    }

    @Test
    fun `a skipped group is not kept`() {
        assertTrue(code !in keptCodes(tenMinutesLater, entries = listOf(Fixtures.skipped())))
    }

    @Test
    fun `a partly confirmed group is kept`() {
        val second = Fixtures.medication(id = MedicationId("med-2"), name = "Aspirin")
        val secondSource = ReminderSource(
            second,
            listOf(Fixtures.regimen(id = RegimenId("reg-2"), medicationId = second.id)),
        )
        val sources = listOf(source(), secondSource)
        val entries = listOf(Fixtures.taken())

        val open = ReminderPlanning.openGroups(
            tenMinutesLater, sources, mapOf(patient.id to patient), entries, "me", MemberRole.OWNER,
        )
        assertEquals(1, open.size)
        assertEquals(listOf(second.id), open.single().slots.map { it.medicationId })
    }

    @Test
    fun `kept through the missed window and dropped after it`() {
        // Default window is 120 minutes.
        assertTrue(code in keptCodes(Instant.parse("2026-11-16T10:00:00Z")))
        assertTrue(code !in keptCodes(Instant.parse("2026-11-16T10:00:01Z")))
    }

    @Test
    fun `a shorter patient window ends sooner`() {
        val short = patient.copy(missedWindowMinutes = 30)
        val patients = mapOf(short.id to short)
        assertTrue(code in keptCodes(Instant.parse("2026-11-16T08:30:00Z"), patients = patients))
        assertTrue(code !in keptCodes(Instant.parse("2026-11-16T08:31:00Z"), patients = patients))
    }

    @Test
    fun `a medication stopped before the dose was due is not kept`() {
        val stopped = source(Fixtures.medication(stoppedAt = Instant.parse("2026-11-16T07:55:00Z")))
        assertTrue(code !in keptCodes(tenMinutesLater, sources = listOf(stopped)))
    }

    @Test
    fun `an open dose before the stop instant is kept even after the stop took effect`() {
        val stopped = source(Fixtures.medication(stoppedAt = Instant.parse("2026-11-16T08:05:00Z")))
        assertTrue(code in keptCodes(tenMinutesLater, sources = listOf(stopped)))
    }

    @Test
    fun `an open last-day group stays after midnight until its missed window ends`() {
        // Last day 16 November, so stoppedAt is its last second; the 23:30 dose is unconfirmed.
        val lastDayDose = Instant.parse("2026-11-16T23:30:00Z")
        val stopped = ReminderSource(
            Fixtures.medication(stoppedAt = Instant.parse("2026-11-16T23:59:59Z")),
            listOf(
                Fixtures.regimen(
                    times = listOf(Fixtures.time("23:30", 1)),
                    endDate = java.time.LocalDate.parse("2026-11-16"),
                ),
            ),
        )
        val lastCode = ReminderIds.requestCode(Fixtures.patientId, lastDayDose)

        fun open(now: String) = ReminderPlanning.openGroups(
            Instant.parse(now), listOf(stopped), mapOf(patient.id to patient), emptyList(), "me", MemberRole.OWNER,
        ).map { ReminderIds.requestCode(it) }

        // 00:10 on the 17th: the stop has taken effect, the dose is 40 minutes old.
        assertTrue(lastCode in open("2026-11-17T00:10:00Z"))
        // The window is 120 minutes: through 01:30:00, gone after it.
        assertTrue(lastCode in open("2026-11-17T01:30:00Z"))
        assertTrue(lastCode !in open("2026-11-17T01:30:01Z"))
    }

    @Test
    fun `an archived or missing patient is not kept`() {
        val archived = patient.copy(archivedAt = kotlin.time.Instant.parse("2026-11-16T08:05:00Z"))
        assertTrue(code !in keptCodes(tenMinutesLater, patients = mapOf(archived.id to archived)))
        assertTrue(code !in keptCodes(tenMinutesLater, patients = emptyMap()))
    }

    @Test
    fun `a user who is no longer reminded is not kept`() {
        assertTrue(code !in keptCodes(tenMinutesLater, role = MemberRole.VIEWER))
        assertTrue(code !in keptCodes(tenMinutesLater, role = null))
    }

    private val slotA = Fixtures.slot()
    private val slotB = Fixtures.slot(
        regimenId = RegimenId("reg-2"),
        medicationId = MedicationId("med-2"),
    )
    private val entryA = Fixtures.entry(id = "e-a")
    private val entryB = Fixtures.entry(
        id = "e-b",
        regimenId = RegimenId("reg-2"),
        medicationId = MedicationId("med-2"),
    )

    @Test
    fun `no slot confirmed means every slot is open`() {
        assertEquals(listOf(slotA, slotB), ReminderPlanning.openSlots(listOf(slotA, slotB), emptyList()))
    }

    @Test
    fun `a partly confirmed group has only the unconfirmed slot open`() {
        assertEquals(listOf(slotB), ReminderPlanning.openSlots(listOf(slotA, slotB), listOf(entryA)))
    }

    @Test
    fun `a skipped slot counts as confirmed`() {
        val skippedA = Fixtures.skipped(id = "e-a")
        assertEquals(listOf(slotB), ReminderPlanning.openSlots(listOf(slotA, slotB), listOf(skippedA)))
    }

    @Test
    fun `a fully confirmed group has no open slot`() {
        assertTrue(ReminderPlanning.openSlots(listOf(slotA, slotB), listOf(entryA, entryB)).isEmpty())
    }
}
