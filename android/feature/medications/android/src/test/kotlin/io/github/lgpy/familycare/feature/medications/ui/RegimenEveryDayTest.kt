package io.github.lgpy.familycare.feature.medications.ui

import io.github.lgpy.familycare.feature.medications.domain.ScheduleType
import io.github.lgpy.familycare.feature.medications.domain.WeekdayMask
import io.github.lgpy.familycare.feature.medications.regimen
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a schedule is said as "Every day" instead of naming its days. */
class RegimenEveryDayTest {

    @Test
    fun `all seven weekdays and every one day are every day`() {
        assertTrue(regimen().isEveryDay())
        assertTrue(regimen(scheduleType = ScheduleType.WEEKDAYS).copy(weekdays = WeekdayMask.ALL).isEveryDay())
        assertTrue(regimen(scheduleType = ScheduleType.EVERY_N_DAYS).copy(intervalDays = 1).isEveryDay())
    }

    @Test
    fun `a day left out or unknown is not every day`() {
        val weekdays = regimen(scheduleType = ScheduleType.WEEKDAYS)
        assertFalse(weekdays.copy(weekdays = WeekdayMask.ALL - WeekdayMask.SUNDAY).isEveryDay())
        assertFalse(weekdays.copy(weekdays = null).isEveryDay())
        assertFalse(regimen(scheduleType = ScheduleType.EVERY_N_DAYS).copy(intervalDays = 2).isEveryDay())
    }
}