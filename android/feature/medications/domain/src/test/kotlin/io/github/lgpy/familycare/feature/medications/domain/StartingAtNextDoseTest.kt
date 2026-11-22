package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StartingAtNextDoseTest {

    private fun regimen(start: String, zone: String = "Europe/Lisbon") = Regimen(
        id = RegimenId("regimen"),
        medicationId = MedicationId("medication"),
        scheduleType = ScheduleType.DAILY,
        startDate = LocalDate.parse(start),
        timeZone = ZoneId.of(zone),
        times = listOf(DoseTime(LocalTime.of(8, 0), BigDecimal.ONE)),
    )

    @Test
    fun `a medicine starting today begins at the current minute`() {
        val started = RegimenRules.startingAtNextDose(
            regimen("2026-11-22"),
            Instant.parse("2026-11-22T21:37:42Z"),
        )

        assertEquals(Instant.parse("2026-11-22T21:37:00Z"), started.firstDoseAt)
    }

    @Test
    fun `a chosen past or future start date keeps every dose`() {
        val now = Instant.parse("2026-11-22T21:37:42Z")

        assertNull(RegimenRules.startingAtNextDose(regimen("2026-11-20"), now).firstDoseAt)
        assertNull(RegimenRules.startingAtNextDose(regimen("2026-11-23"), now).firstDoseAt)
    }

    @Test
    fun `today is read in the regimen's zone`() {
        val started = RegimenRules.startingAtNextDose(
            regimen("2026-11-23", "Asia/Tokyo"),
            Instant.parse("2026-11-22T21:37:42Z"),
        )

        assertEquals(Instant.parse("2026-11-22T21:37:00Z"), started.firstDoseAt)
    }
}
