package io.github.lgpy.familycare.feature.medications.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * The pill organizer's setup rules, presets, compartment lookup and default
 * fill start, case by case.
 */
class OrganizerRulesTest {

    private fun organizer(
        days: Int = 7,
        starts: List<String> = listOf("05:00", "11:00", "16:00", "21:00"),
        labels: List<String?> = starts.map { null },
        weekStart: DayOfWeek = DayOfWeek.MONDAY,
        filledFrom: LocalDate? = null,
        filledThrough: LocalDate? = null,
    ): PillOrganizer = PillOrganizer(
        patientId = Fixtures.patientId,
        days = days,
        compartments = starts.mapIndexed { index, start ->
            OrganizerCompartment(LocalTime.parse(start), labels[index])
        },
        weekStart = weekStart,
        filledFrom = filledFrom,
        filledThrough = filledThrough,
    )

    // --- Presets -------------------------------------------------------------

    @Test
    fun `presets appear in the spec's order with their days and default starts`() {
        assertEquals(
            listOf(
                OrganizerPreset.WEEK_1_A_DAY,
                OrganizerPreset.WEEK_2_A_DAY,
                OrganizerPreset.WEEK_3_A_DAY,
                OrganizerPreset.WEEK_4_A_DAY,
                OrganizerPreset.MONTH_31_DAYS,
                OrganizerPreset.ONE_DAY_4_A_DAY,
            ),
            OrganizerPreset.entries.toList(),
        )
        assertEquals(
            listOf(7 to 1, 7 to 2, 7 to 3, 7 to 4, 31 to 1, 1 to 4),
            OrganizerPreset.entries.map { it.days to it.compartmentsPerDay },
        )
        assertEquals(listOf("05:00"), OrganizerPreset.WEEK_1_A_DAY.defaultStarts.map { it.toString() })
        assertEquals(
            listOf("05:00", "16:00"),
            OrganizerPreset.WEEK_2_A_DAY.defaultStarts.map { it.toString() },
        )
        assertEquals(
            listOf("05:00", "11:00", "17:00"),
            OrganizerPreset.WEEK_3_A_DAY.defaultStarts.map { it.toString() },
        )
        assertEquals(
            listOf("05:00", "11:00", "16:00", "21:00"),
            OrganizerPreset.WEEK_4_A_DAY.defaultStarts.map { it.toString() },
        )
        assertEquals(listOf("05:00"), OrganizerPreset.MONTH_31_DAYS.defaultStarts.map { it.toString() })
        assertEquals(
            listOf("05:00", "11:00", "16:00", "21:00"),
            OrganizerPreset.ONE_DAY_4_A_DAY.defaultStarts.map { it.toString() },
        )
    }

    @Test
    fun `presets make valid unfilled organizers with null labels and the given week start`() {
        OrganizerPreset.entries.forEach { preset ->
            val organizer = preset.organizer(Fixtures.patientId, weekStart = DayOfWeek.SUNDAY)

            assertTrue(organizer.validate().isValid, "${preset.name}: ${organizer.validate().errors}")
            assertEquals(preset.days, organizer.days)
            assertEquals(DayOfWeek.SUNDAY, organizer.weekStart)
            assertEquals(preset.compartmentsPerDay, organizer.compartments.size)
            assertEquals(preset.defaultStarts, organizer.compartments.map { it.starts })
            assertTrue(organizer.compartments.all { it.label == null })
            assertNull(organizer.filledFrom)
            assertNull(organizer.filledThrough)
            assertNull(organizer.filledAt)
            assertNull(organizer.filledBy)
            assertEquals(preset.days == 7, preset.isWeek)
        }
    }

    @Test
    fun `presets can be matched by shape and starts looked up by compartment count`() {
        assertEquals(OrganizerPreset.WEEK_4_A_DAY, OrganizerPreset.matching(7, 4))
        assertEquals(OrganizerPreset.MONTH_31_DAYS, OrganizerPreset.matching(31, 1))
        assertNull(OrganizerPreset.matching(14, 1))
        assertEquals(listOf("05:00", "16:00"), OrganizerPreset.startsFor(2)!!.map { it.toString() })
        assertNull(OrganizerPreset.startsFor(5))
    }

    // --- Validation ----------------------------------------------------------

    @Test
    fun `days are valid from 1 to 31`() {
        assertTrue(organizer(days = 1).validate().isValid)
        assertTrue(organizer(days = 31).validate().isValid)
        assertEquals(
            setOf(MedicationField.ORGANIZER_DAYS),
            organizer(days = 0).validate().errors,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_DAYS),
            organizer(days = 32).validate().errors,
        )
    }

    @Test
    fun `there are 1 to 4 compartments`() {
        assertTrue(organizer(starts = listOf("05:00")).validate().isValid)
        assertTrue(
            organizer(starts = listOf("05:00", "11:00", "16:00", "21:00")).validate().isValid,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_COMPARTMENTS),
            organizer(starts = emptyList(), labels = emptyList()).validate().errors,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_COMPARTMENTS),
            organizer(
                starts = listOf("05:00", "08:00", "11:00", "16:00", "21:00"),
            ).validate().errors,
        )
    }

    @Test
    fun `compartment starts must be strictly ascending and distinct`() {
        assertTrue(organizer(starts = listOf("05:00", "11:00", "16:00", "21:00")).validate().isValid)
        assertEquals(
            setOf(MedicationField.ORGANIZER_COMPARTMENT_STARTS),
            organizer(starts = listOf("11:00", "05:00")).validate().errors,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_COMPARTMENT_STARTS),
            organizer(starts = listOf("05:00", "05:00")).validate().errors,
        )
    }

    @Test
    fun `a label is null or 1 to 40 characters`() {
        assertTrue(organizer(starts = listOf("05:00"), labels = listOf(null)).validate().isValid)
        assertTrue(organizer(starts = listOf("05:00"), labels = listOf("a")).validate().isValid)
        assertTrue(
            organizer(starts = listOf("05:00"), labels = listOf("a".repeat(40))).validate().isValid,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_COMPARTMENT_LABEL),
            organizer(starts = listOf("05:00"), labels = listOf("")).validate().errors,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_COMPARTMENT_LABEL),
            organizer(starts = listOf("05:00"), labels = listOf("a".repeat(41))).validate().errors,
        )
    }

    @Test
    fun `fill bounds are both null or both set with through not before from`() {
        val day = LocalDate.of(2026, 12, 21)
        assertTrue(organizer().validate().isValid)
        assertTrue(
            organizer(filledFrom = day, filledThrough = day).validate().isValid,
        )
        assertTrue(
            organizer(filledFrom = day, filledThrough = day.plusDays(6)).validate().isValid,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_FILL_RANGE),
            organizer(filledFrom = day, filledThrough = null).validate().errors,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_FILL_RANGE),
            organizer(filledFrom = null, filledThrough = day).validate().errors,
        )
        assertEquals(
            setOf(MedicationField.ORGANIZER_FILL_RANGE),
            organizer(filledFrom = day, filledThrough = day.minusDays(1)).validate().errors,
        )
    }

    // --- Compartments and wrap ----------------------------------------------

    @Test
    fun `a time belongs to the last compartment whose start it reaches`() {
        val organizer = organizer()

        assertEquals(0, organizer.compartmentIndexFor(LocalTime.of(5, 0)))
        assertEquals(0, organizer.compartmentIndexFor(LocalTime.of(10, 59)))
        assertEquals(1, organizer.compartmentIndexFor(LocalTime.of(11, 0)))
        assertEquals(1, organizer.compartmentIndexFor(LocalTime.of(15, 59)))
        assertEquals(2, organizer.compartmentIndexFor(LocalTime.of(16, 0)))
        assertEquals(2, organizer.compartmentIndexFor(LocalTime.of(20, 59)))
        assertEquals(3, organizer.compartmentIndexFor(LocalTime.of(21, 0)))
        assertEquals(3, organizer.compartmentIndexFor(LocalTime.of(23, 59)))
    }

    @Test
    fun `a time before the first start wraps to the last compartment`() {
        val organizer = organizer()

        assertEquals(3, organizer.compartmentIndexFor(LocalTime.of(0, 0)))
        assertEquals(3, organizer.compartmentIndexFor(LocalTime.of(4, 59)))
        assertEquals(organizer.compartments[3], organizer.compartmentFor(LocalTime.of(4, 59)))
        assertEquals(organizer.compartments[0], organizer.compartmentFor(LocalTime.of(5, 10)))
    }

    @Test
    fun `compartment end times are a minute before the next start and wrap for the last`() {
        val organizer = organizer()

        assertEquals(LocalTime.of(10, 59), organizer.compartmentEndTime(0))
        assertEquals(LocalTime.of(15, 59), organizer.compartmentEndTime(1))
        assertEquals(LocalTime.of(20, 59), organizer.compartmentEndTime(2))
        assertEquals(LocalTime.of(4, 59), organizer.compartmentEndTime(3))

        val one = organizer(starts = listOf("05:00"))
        assertEquals(LocalTime.of(4, 59), one.compartmentEndTime(0))
        assertThrows(IllegalArgumentException::class.java) { organizer.compartmentEndTime(4) }
    }

    // --- Eligible forms ------------------------------------------------------

    @Test
    fun `only tablets and capsules go in the organizer`() {
        assertTrue(MedicationForm.TABLET.isOrganizerEligible)
        assertTrue(MedicationForm.CAPSULE.isOrganizerEligible)
        listOf(
            MedicationForm.DROPS,
            MedicationForm.LIQUID,
            MedicationForm.INJECTION,
            MedicationForm.INHALER,
            MedicationForm.PATCH,
            MedicationForm.CREAM,
            MedicationForm.OTHER,
        ).forEach { form ->
            assertFalse(form.isOrganizerEligible, form.name)
            assertFalse(OrganizerRules.isOrganizerEligible(form), form.name)
        }
    }

    // --- Default fill start --------------------------------------------------

    @Test
    fun `a week organizer starts on the week containing tomorrow`() {
        val organizer = organizer(days = 7, weekStart = DayOfWeek.MONDAY)
        val today = LocalDate.of(2026, 12, 20) // Sunday

        assertEquals(DayOfWeek.SUNDAY, today.dayOfWeek)
        val from = OrganizerRules.defaultFillFrom(organizer, today)

        assertEquals(LocalDate.of(2026, 12, 21), from)
        assertEquals(DayOfWeek.MONDAY, from.dayOfWeek)
        assertEquals(LocalDate.of(2026, 12, 27), organizer.fillThrough(from))
        assertEquals(DayOfWeek.SUNDAY, organizer.fillThrough(from).dayOfWeek)
    }

    @Test
    fun `a week organizer that is already filled offers the next week`() {
        val today = LocalDate.of(2026, 12, 21) // Monday, the week filled the day before

        assertEquals(
            LocalDate.of(2026, 12, 28),
            OrganizerRules.defaultFillFrom(
                organizer(days = 7, filledThrough = LocalDate.of(2026, 12, 27)),
                today,
            ),
        )
        // A stale fill does not push the start forward.
        assertEquals(
            LocalDate.of(2026, 12, 21),
            OrganizerRules.defaultFillFrom(
                organizer(days = 7, filledThrough = LocalDate.of(2026, 12, 13)),
                LocalDate.of(2026, 12, 20),
            ),
        )
    }

    @Test
    fun `a week organizer follows its own week start`() {
        val sundayStart = organizer(days = 7, weekStart = DayOfWeek.SUNDAY)
        val today = LocalDate.of(2026, 12, 19) // Saturday

        assertEquals(
            LocalDate.of(2026, 12, 20), // Sunday, the day after today
            OrganizerRules.defaultFillFrom(sundayStart, today),
        )
    }

    @Test
    fun `a non-week organizer uses filledThrough plus one or tomorrow`() {
        val today = LocalDate.of(2026, 12, 20)
        val tomorrow = LocalDate.of(2026, 12, 21)

        assertEquals(
            tomorrow,
            OrganizerRules.defaultFillFrom(organizer(days = 31), today),
        )
        assertEquals(
            tomorrow,
            OrganizerRules.defaultFillFrom(
                organizer(days = 31, filledThrough = today),
                today,
            ),
        )
        assertEquals(
            LocalDate.of(2026, 12, 26),
            OrganizerRules.defaultFillFrom(
                organizer(days = 31, filledThrough = LocalDate.of(2026, 12, 25)),
                today,
            ),
        )
        assertEquals(
            tomorrow,
            OrganizerRules.defaultFillFrom(
                organizer(days = 31, filledThrough = LocalDate.of(2026, 12, 19)),
                today,
            ),
        )
    }

    @Test
    fun `arrows move a fill range by its number of days`() {
        val organizer = organizer(days = 7)
        val from = LocalDate.of(2026, 12, 21)

        assertEquals(LocalDate.of(2026, 12, 28), organizer.shiftFillStart(from, 1))
        assertEquals(LocalDate.of(2026, 12, 14), organizer.shiftFillStart(from, -1))
        assertEquals(LocalDate.of(2026, 12, 21), organizer.shiftFillStart(from, 0))
        assertEquals(LocalDate.of(2027, 1, 1), organizer(days = 31).shiftFillStart(
            LocalDate.of(2026, 12, 1),
            1,
        ))
        assertEquals(LocalDate.of(2026, 12, 21)..LocalDate.of(2026, 12, 27), organizer.fillRange(from))
    }
}
