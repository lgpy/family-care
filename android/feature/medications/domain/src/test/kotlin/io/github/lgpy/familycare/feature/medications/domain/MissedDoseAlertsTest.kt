package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.Patient
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which phones check for a missed dose, and when (D37). */
class MissedDoseAlertsTest {

    private val patient = Fixtures.patient().copy(
        reminderPolicy = ReminderPolicy.PRIMARY_WITH_ESCALATION,
        primaryCaregiverId = "rita",
    )
    private val sevenAm = Instant.parse("2026-11-16T07:00:00Z")

    private fun source(medication: Medication = Fixtures.medication(), regimen: String = "reg-1") = ReminderSource(
        medication,
        listOf(Fixtures.regimen(id = RegimenId(regimen), medicationId = medication.id)),
    )

    /** The alerts for the 08:00 dose of 16 November. */
    private fun alerts(
        now: Instant = sevenAm,
        patient: Patient = this.patient,
        sources: List<ReminderSource> = listOf(source()),
        entries: List<DoseLogEntry> = emptyList(),
        me: String? = "me",
        role: MemberRole? = MemberRole.CAREGIVER,
    ) = ReminderPlanning.missedDoseAlerts(now, sources, mapOf(patient.id to patient), entries, me, role)
        .filter { it.group.instant == Instant.parse("2026-11-16T08:00:00Z") }

    @Test
    fun `another caregiver checks after the escalation delay`() {
        val alert = alerts().single()
        assertEquals(Instant.parse("2026-11-16T08:30:00Z"), alert.alertAt)
        assertEquals(Instant.parse("2026-11-16T10:00:00Z"), alert.until)
        assertEquals("rita", alert.primaryCaregiverId)
    }

    @Test
    fun `the primary, a viewer and a signed-out phone do not check`() {
        assertTrue(alerts(me = "rita").isEmpty())
        assertTrue(alerts(role = MemberRole.VIEWER).isEmpty())
        assertTrue(alerts(role = null).isEmpty())
        assertTrue(alerts(me = null).isEmpty())
    }

    @Test
    fun `only the escalating policy checks`() {
        ReminderPolicy.entries.filter { it != ReminderPolicy.PRIMARY_WITH_ESCALATION }.forEach { policy ->
            assertTrue(alerts(patient = patient.copy(reminderPolicy = policy)).isEmpty(), policy.name)
        }
    }

    @Test
    fun `without a primary everyone checks and nobody is named`() {
        assertNull(alerts(patient = patient.copy(primaryCaregiverId = null)).single().primaryCaregiverId)
    }

    @Test
    fun `a medication's own primary is respected`() {
        val mine = source(Fixtures.medication(primaryCaregiverId = "me"))
        assertTrue(alerts(sources = listOf(mine)).isEmpty())
    }

    @Test
    fun `different primaries in one group are not reduced to one name`() {
        val other = source(
            Fixtures.medication(id = MedicationId("med-2"), primaryCaregiverId = "ana"),
            regimen = "reg-2",
        )
        val alert = alerts(sources = listOf(source(), other)).single()
        assertEquals(2, alert.group.slotCount)
        assertNull(alert.primaryCaregiverId)
    }

    @Test
    fun `a given or skipped dose needs no check`() {
        assertTrue(alerts(entries = listOf(Fixtures.taken())).isEmpty())
        assertTrue(alerts(entries = listOf(Fixtures.skipped())).isEmpty())
    }

    @Test
    fun `a partly confirmed group alerts only about the rest`() {
        val second = source(Fixtures.medication(id = MedicationId("med-2")), regimen = "reg-2")
        val alert = alerts(sources = listOf(source(), second), entries = listOf(Fixtures.taken())).single()
        assertEquals(listOf(MedicationId("med-2")), alert.group.slots.map { it.medicationId })
    }

    @Test
    fun `an unconfirmed dose stays until its missed window ends`() {
        assertEquals(1, alerts(now = Instant.parse("2026-11-16T10:00:00Z")).size)
        assertTrue(alerts(now = Instant.parse("2026-11-16T10:00:01Z")).isEmpty())
    }

    @Test
    fun `a delay as long as the missed window still alerts, for an hour`() {
        val late = patient.copy(escalationDelayMinutes = 120, missedWindowMinutes = 120)
        val alert = alerts(now = Instant.parse("2026-11-16T10:00:05Z"), patient = late).single()
        assertEquals(Instant.parse("2026-11-16T11:00:00Z"), alert.until)
    }

    @Test
    fun `the longest delay is not cut off by the look-back`() {
        val day = patient.copy(escalationDelayMinutes = 1440, missedWindowMinutes = 1440)
        assertEquals(1, alerts(now = Instant.parse("2026-11-17T08:59:00Z"), patient = day).size)
    }

    @Test
    fun `an alert and a reminder of the same group have different codes`() {
        val at = Instant.parse("2026-11-16T08:00:00Z")
        assertNotEquals(ReminderIds.requestCode(patient.id, at), ReminderIds.alertCode(patient.id, at))
    }
}