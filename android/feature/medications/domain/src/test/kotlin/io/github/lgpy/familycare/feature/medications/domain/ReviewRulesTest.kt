package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.CareCircleId
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.Patient
import io.github.lgpy.familycare.core.domain.circle.PatientId
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReviewRulesTest {

    private val day = LocalDate.of(2027, 1, 11)
    private val patient = Patient(
        id = PatientId("p"),
        circleId = CareCircleId("c"),
        displayName = "Rosa",
        primaryCaregiverId = "me",
    )
    private val medication = Medication(
        id = MedicationId("m"),
        patientId = patient.id,
        name = "Medicine A",
        form = MedicationForm.TABLET,
        stockUnit = "tablet",
        reviewOn = day,
    )

    private fun reminders(now: String, medication: Medication = this.medication, me: String = "me") =
        ReviewRules.reminders(
            medications = listOf(medication),
            patients = mapOf(patient.id to patient),
            myUserId = me,
            myRole = MemberRole.CAREGIVER,
            now = Instant.parse(now),
            zone = ZoneId.of("Europe/Lisbon"),
        )

    @Test
    fun `the question opens on the day and stays open until someone answers`() {
        assertFalse(ReviewRules.isDue(medication, day.minusDays(1)))
        assertTrue(ReviewRules.isDue(medication, day))
        assertTrue(ReviewRules.isDue(medication, day.plusDays(5)))
        assertFalse(ReviewRules.isDue(medication.copy(reviewOn = null), day))
        assertFalse(ReviewRules.isDue(medication.copy(stoppedAt = Instant.parse("2027-01-12T00:00:00Z")), day))
    }

    @Test
    fun `it is asked at nine on the day, on the phone that is reminded of the doses`() {
        assertEquals(Instant.parse("2027-01-11T09:00:00Z"), reminders("2027-01-10T12:00:00Z").single().at)
        assertTrue(reminders("2027-01-08T12:00:00Z").isEmpty())
        assertTrue(reminders("2027-01-10T12:00:00Z", me = "someone-else").isEmpty())
    }

    @Test
    fun `one that was missed is still asked, and another day is another reminder`() {
        val late = reminders("2027-01-14T12:00:00Z").single()
        assertEquals(Instant.parse("2027-01-11T09:00:00Z"), late.at)
        val again = reminders("2027-01-14T12:00:00Z", medication.copy(reviewOn = day.plusDays(4))).single()
        assertNotEquals(late.id, again.id)
    }
}