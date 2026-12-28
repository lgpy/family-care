package io.github.lgpy.familycare.feature.medications.dashboard

import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.MedicationsRoutes
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.slot
import io.github.lgpy.familycare.feature.medications.testPatientId
import io.github.lgpy.familycare.feature.medications.todayGroup
import io.github.lgpy.familycare.feature.medications.reminders.ReminderHealth
import io.github.lgpy.familycare.feature.medications.reminders.ReminderProblem
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The merged Today "Needs attention" card: one list, in the mockup's order
 * (doses, low stock, reminder health), and nothing at all when there is nothing
 * to say.
 */
class AttentionDashboardCardTest {

    private val scheduled: LocalDateTime = LocalDateTime.of(2026, 11, 16, 8, 0)
    private val regimen = regimen(id = "reg-1", medicationId = "med-1")

    private val doseGroup = DoseGroupUi(
        group = todayGroup(listOf(slot(regimen, scheduled))),
        patientName = "Grandpa",
        state = DoseGroupState.OVERDUE,
        givenBy = null,
        at = null,
        pills = emptyList(),
    )

    private val lowStockLine = LowStockLine(
        medicationId = "med-1",
        patientId = "patient-1",
        patientName = "Grandpa",
        medicationName = "Metformin",
        strength = "850 mg",
        daysRemaining = 5,
        needsPrescription = true,
    )

    private val unhealthy = ReminderHealth(
        notificationsAllowed = true,
        channelEnabled = true,
        exactAlarmsAllowed = true,
        batteryOptimisationIgnored = false,
        scheduledCount = 2,
        plannedCount = 2,
        nextAlarmAt = null,
    )

    @Test
    fun `doses come first, then low stock, then reminder health`() {
        val rows = attentionRows(
            doses = NeedsAttentionUiState(groups = listOf(doseGroup)),
            stock = LowStockUiState(loaded = true, lines = listOf(lowStockLine)),
            health = unhealthy,
        )

        assertEquals(
            listOf("Patient", "LowStock", "Reminders"),
            rows.map { it::class.simpleName },
        )
    }

    @Test
    fun `this phone's update comes before the doses, someone else's after them`() {
        val medicine = MedicineOf("Metformin", "Grandpa")
        val rows = attentionRows(
            doses = NeedsAttentionUiState(groups = listOf(doseGroup)),
            stock = LowStockUiState(loaded = true, lines = listOf(lowStockLine)),
            health = null,
            versions = AppVersionsUiState(
                unreadable = listOf(
                    UnreadableLine(
                        medicationId = MedicationId("med-9"),
                        patientId = PatientId("patient-1"),
                        medicine = medicine,
                        canOpen = true,
                        wouldRemindMe = true,
                    ),
                ),
                outdatedPhones = listOf(OutdatedPhoneLine("Rui", listOf(medicine))),
            ),
        )

        assertEquals(
            listOf("UpdateThisPhone", "Patient", "OutdatedPhone", "LowStock"),
            rows.map { it::class.simpleName },
        )
    }

    @Test
    fun `several low medicines become one summary row naming whose they are`() {
        val rows = attentionRows(
            doses = NeedsAttentionUiState(),
            stock = LowStockUiState(
                loaded = true,
                lines = listOf(
                    lowStockLine,
                    lowStockLine.copy(medicationId = "med-2", patientName = "Grandma"),
                    lowStockLine.copy(medicationId = "med-3"),
                ),
            ),
            health = null,
        )

        assertEquals(
            listOf(AttentionRow.LowStockSummary(count = 3, patientNames = listOf("Grandpa", "Grandma"))),
            rows,
        )
    }

    @Test
    fun `a healthy reminder setup contributes no row`() {
        val healthy = ReminderHealth(
            notificationsAllowed = true,
            channelEnabled = true,
            exactAlarmsAllowed = true,
            batteryOptimisationIgnored = true,
            scheduledCount = 0,
            plannedCount = 0,
            nextAlarmAt = null,
        )

        val rows = attentionRows(
            doses = NeedsAttentionUiState(),
            stock = LowStockUiState(loaded = true),
            health = healthy,
        )

        assertTrue(rows.isEmpty())
    }

    @Test
    fun `the reminder row names the problems the check found`() {
        val rows = attentionRows(
            doses = NeedsAttentionUiState(),
            stock = LowStockUiState(loaded = true),
            health = unhealthy,
        )

        assertEquals(
            AttentionRow.Reminders(listOf(ReminderProblem.BATTERY_OPTIMISATION)),
            rows.single(),
        )
    }

    @Test
    fun `nothing at all means the card is hidden`() {
        val rows = attentionRows(
            doses = NeedsAttentionUiState(loaded = true),
            stock = LowStockUiState(loaded = true),
            health = null,
        )

        assertTrue(rows.isEmpty())
    }

    @Test
    fun `a single unconfirmed dose still offers its one-tap action`() {
        // The row's copy is "Grandpa's 08:00 not confirmed" + "1 medicine", and
        // the button says "Give it" (meds_give_all's singular). The pure part is
        // that a writable member sees the action while something is open.
        assertTrue(showsGiveAction(canWrite = true, allConfirmed = false))
    }

    @Test
    fun `a fully confirmed group and a read-only member get the chevron`() {
        assertFalse(showsGiveAction(canWrite = true, allConfirmed = true))
        assertFalse(showsGiveAction(canWrite = false, allConfirmed = false))
    }

    @Test
    fun `one person is one row however many times are open`() {
        val lunch = scheduled.plusHours(5)
        val lunchGroup = doseGroup.copy(group = todayGroup(listOf(slot(regimen, lunch))))
        val row = attentionRows(
            doses = NeedsAttentionUiState(groups = listOf(doseGroup, lunchGroup)),
            stock = LowStockUiState(loaded = true),
            health = null,
        ).single() as AttentionRow.Patient

        assertEquals(2, row.doseCount)
        assertEquals(listOf(scheduled, lunch), row.groups.map { it.scheduledLocal })
        assertEquals("patients/${testPatientId.value}/doses", patientRoute(row))
        assertEquals(
            "one open time goes straight to it",
            MedicationsRoutes.doseSlot(testPatientId.value, scheduled),
            patientRoute(AttentionRow.Patient(listOf(doseGroup))),
        )
    }

    @Test
    fun `earlier missed doses are one row, after today's doses and before low stock`() {
        val rows = attentionRows(
            doses = NeedsAttentionUiState(
                groups = listOf(doseGroup),
                missedEarlier = listOf(
                    MissedEarlier(testPatientId, "Grandpa", doseCount = 2),
                    MissedEarlier(testPatientId, "Grandpa"),
                    MissedEarlier(io.github.lgpy.familycare.core.domain.circle.PatientId("p2"), "Grandma"),
                ),
            ),
            stock = LowStockUiState(loaded = true, lines = listOf(lowStockLine)),
            health = null,
        )

        assertEquals(
            listOf("Patient", "MissedEarlier", "LowStock"),
            rows.map { it::class.simpleName },
        )
        assertEquals(
            AttentionRow.MissedEarlier(count = 4),
            rows[1],
        )
    }

}
