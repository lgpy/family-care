package io.github.lgpy.familycare.feature.medications.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderHealthTest {

    private val healthy = ReminderHealth(
        notificationsAllowed = true,
        channelEnabled = true,
        exactAlarmsAllowed = true,
        batteryOptimisationIgnored = true,
        scheduledCount = 30,
        plannedCount = 30,
        nextAlarmAt = null,
    )

    @Test
    fun `a healthy phone has nothing to fix`() {
        assertTrue(healthy.isHealthy)
        assertTrue(healthy.problems.isEmpty())
    }

    @Test
    fun `missed-dose alerts count as a thing to fix but this phone still reminds`() {
        val health = healthy.copy(missedDoseAlertsOn = false)

        assertEquals(listOf(ReminderProblem.MISSED_DOSE_ALERTS), health.problems)
        assertTrue(health.isHealthy)
    }

    @Test
    fun `turning notifications off is one thing to fix`() {
        val health = healthy.copy(notificationsAllowed = false)

        assertEquals(listOf(ReminderProblem.NOTIFICATIONS), health.problems)
        assertFalse(health.isHealthy)
    }
}
