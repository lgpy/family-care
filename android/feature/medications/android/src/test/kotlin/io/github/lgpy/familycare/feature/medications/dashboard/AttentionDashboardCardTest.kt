package io.github.lgpy.familycare.feature.medications.dashboard

import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.MedicationsRoutes
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.slot
import io.github.lgpy.familycare.feature.medications.testPatientId
import io.github.lgpy.familycare.feature.medications.todayGroup
import io.github.lgpy.familycare.feature.medications.reminders.ReminderHealth
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The merged Today "Needs attention" card: who comes first, what is only a
 * count, and nothing at all when there is nothing to say.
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

    private fun content(
        doses: NeedsAttentionUiState = NeedsAttentionUiState(),
        stock: LowStockUiState = LowStockUiState(loaded = true),
        health: ReminderHealth? = null,
        versions: AppVersionsUiState = AppVersionsUiState(),
    ) = attentionContent(doses = doses, stock = stock, health = health, versions = versions)

    /** One person with [doses] medicines waiting since [at]. */
    private fun waiting(patient: String, at: LocalDateTime, doses: Int = 1): DoseGroupUi {
        val slots = (1..doses).map { slot(regimen(id = "$patient-$it", medicationId = "$patient-m$it"), at) }
        val group = todayGroup(slots)
        return doseGroup.copy(
            group = group.copy(group = group.group.copy(patientId = PatientId(patient))),
            patientName = patient,
        )
    }

    @Test
    fun `missed, low stock and reminders are counts, not rows`() {
        val content = content(
            doses = NeedsAttentionUiState(
                groups = listOf(doseGroup),
                missedEarlier = listOf(
                    MissedEarlier(testPatientId, "Grandpa", doseCount = 2),
                    MissedEarlier(PatientId("p2"), "Grandma"),
                ),
            ),
            stock = LowStockUiState(loaded = true, lines = listOf(lowStockLine)),
            health = unhealthy,
        )

        assertEquals(listOf("Patient"), content.rows.map { it::class.simpleName })
        assertEquals(3, content.missed)
        assertEquals(1, content.low)
        assertTrue(content.fixReminders)
    }

    @Test
    fun `the longest waiting person comes first, then the one with most doses`() {
        val content = content(
            doses = NeedsAttentionUiState(
                groups = listOf(
                    waiting("few", scheduled, doses = 1),
                    waiting("later", scheduled.plusHours(1), doses = 5),
                    waiting("many", scheduled, doses = 3),
                    waiting("earliest", scheduled.plusHours(2)),
                    waiting("earliest", scheduled.minusHours(1)),
                ),
            ),
        )

        val rows = content.rows.map { it as AttentionRow.Patient }
        assertEquals(listOf("earliest", "many", "few", "later"), rows.map { it.patientName })
        assertEquals(scheduled.minusHours(1), rows.first().oldest.scheduledLocal)
        assertEquals(2, rows.first().doseCount)
    }

    @Test
    fun `this phone's update comes before the doses, someone else's after them`() {
        val medicine = MedicineOf("Metformin", "Grandpa")
        val content = content(
            doses = NeedsAttentionUiState(groups = listOf(doseGroup)),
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
            listOf("UpdateThisPhone", "Patient", "OutdatedPhone"),
            content.rows.map { it::class.simpleName },
        )
    }

    @Test
    fun `a healthy reminder setup and nothing else hides the card`() {
        assertTrue(content(health = unhealthy.copy(batteryOptimisationIgnored = true)).isEmpty)
        assertTrue(content().isEmpty)
        assertFalse(content(health = unhealthy).isEmpty)
    }

    @Test
    fun `only a member who may write gets the one-tap action, while something is open`() {
        assertTrue(showsGiveAction(canWrite = true, allConfirmed = false))
        assertFalse(showsGiveAction(canWrite = true, allConfirmed = true))
        assertFalse(showsGiveAction(canWrite = false, allConfirmed = false))
    }

    @Test
    fun `Today offers give all from one hour before the time`() {
        assertFalse(canGiveFromToday(scheduled.minusMinutes(61), scheduled))
        assertTrue(canGiveFromToday(scheduled.minusHours(1), scheduled))
        assertTrue(canGiveFromToday(scheduled.plusMinutes(5), scheduled))
    }

    @Test
    fun `one person is one row however many times are open`() {
        val lunch = scheduled.plusHours(5)
        val lunchGroup = doseGroup.copy(group = todayGroup(listOf(slot(regimen, lunch))))
        val row = content(doses = NeedsAttentionUiState(groups = listOf(doseGroup, lunchGroup)))
            .rows.single() as AttentionRow.Patient

        assertEquals(2, row.doseCount)
        assertEquals(listOf(scheduled, lunch), row.groups.map { it.scheduledLocal })
        assertEquals("patients/${testPatientId.value}/doses", patientRoute(row))
        assertEquals(
            "one open time goes straight to it",
            MedicationsRoutes.doseSlot(testPatientId.value, scheduled),
            patientRoute(AttentionRow.Patient(listOf(doseGroup))),
        )
    }
}