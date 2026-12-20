package io.github.lgpy.familycare.feature.medications.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * The pill organizer fill plan: schedules (daily, weekdays, weekly, every N
 * days, version changes, stops), merging, splitting, shortage and kept-out
 * forms.
 */
class OrganizerFillPlanTest {

    private val from = LocalDate.of(2026, 12, 21) // Monday
    private val through = LocalDate.of(2026, 12, 27) // Sunday
    private val now = Instant.parse("2026-12-20T12:00:00Z") // Sunday noon, Lisbon winter

    private fun organizer(
        days: Int = 7,
        starts: List<String> = listOf("05:00", "11:00", "16:00", "21:00"),
        weekStart: DayOfWeek = DayOfWeek.MONDAY,
    ): PillOrganizer = PillOrganizer(
        patientId = Fixtures.patientId,
        days = days,
        compartments = starts.map { OrganizerCompartment(LocalTime.parse(it), null) },
        weekStart = weekStart,
    )

    private fun source(
        medication: Medication,
        vararg regimens: Regimen,
    ): OrganizerSource = OrganizerSource(medication, regimens.toList())

    private fun regimen(
        id: String = "reg-1",
        medicationId: MedicationId = Fixtures.medicationId,
        times: List<DoseTime> = listOf(Fixtures.time("08:00", 1)),
        startDate: LocalDate = LocalDate.of(2026, 12, 1),
        endDate: LocalDate? = null,
        scheduleType: ScheduleType = ScheduleType.DAILY,
        weekdays: Int? = null,
        intervalDays: Int? = null,
    ): Regimen = Regimen(
        id = RegimenId(id),
        medicationId = medicationId,
        scheduleType = scheduleType,
        startDate = startDate,
        timeZone = Fixtures.zone,
        times = times,
        endDate = endDate,
        weekdays = weekdays,
        intervalDays = intervalDays,
    )

    private fun med(
        id: String = Fixtures.medicationId.value,
        name: String = "Metformin",
        form: MedicationForm = MedicationForm.TABLET,
        stoppedAt: Instant? = null,
    ): Medication = Fixtures.medication(
        id = MedicationId(id),
        name = name,
        form = form,
        stoppedAt = stoppedAt,
    )

    private fun plan(
        sources: List<OrganizerSource>,
        stock: Map<MedicationId, BigDecimal> = emptyMap(),
        organizer: PillOrganizer = organizer(),
        at: Instant = now,
        start: LocalDate = from,
    ): OrganizerFillPlan = OrganizerPlanning.fillPlan(
        organizer = organizer,
        sources = sources,
        from = start,
        now = at,
        stock = stock,
    )

    // --- Daily schedules and merging ----------------------------------------

    @Test
    fun `a daily medicine fills every day in its compartment`() {
        val medication = med()
        val result = plan(
            listOf(source(medication, regimen(times = listOf(Fixtures.time("07:30", 1))))),
        )

        assertEquals(from, result.from)
        assertEquals(through, result.through)
        assertEquals(1, result.medications.size)
        val plan = result.medications.single()
        assertEquals(medication, plan.medication)
        assertEquals(7, plan.doses.size)
        assertEquals(BigDecimal("7"), plan.totalQuantity)
        assertEquals(BigDecimal("7"), plan.neededQuantity)
        assertEquals(0, plan.tabletsToSplit)
        assertEquals(listOf(0), plan.compartments)
        assertEquals((21..27).map { LocalDate.of(2026, 12, it) }, plan.dates)
        assertFalse(plan.hasShortage)
        assertFalse(result.hasShortage)
        assertTrue(result.keptOut.isEmpty())

        (21..27).forEach { day ->
            val date = LocalDate.of(2026, 12, day)
            val cell = result.cell(date, 0)
            assertNotNull(cell, "missing cell for $date")
            assertFalse(cell!!.short)
            val entry = cell.entries.single()
            assertEquals(medication.id, entry.medication.id)
            assertEquals(BigDecimal("1"), entry.quantity)
            assertEquals(LocalTime.of(7, 30), plan.doses.first { it.date == date }.scheduledTime)
        }
        assertNull(result.cell(from, 1))
        assertNull(result.cell(from, 2))
        assertNull(result.cell(from, 3))
    }

    @Test
    fun `two doses of one medicine in one compartment merge into one entry`() {
        val medication = med()
        val result = plan(
            listOf(
                source(
                    medication,
                    regimen(times = listOf(Fixtures.time("07:30", 1), Fixtures.time("09:00", "1.5"))),
                ),
            ),
        )

        val plan = result.medications.single()
        assertEquals(14, plan.doses.size)
        assertEquals(BigDecimal("17.5"), plan.totalQuantity)
        val first = result.cell(from, 0)!!
        assertEquals(1, first.entries.size)
        assertEquals(BigDecimal("2.5"), first.entries.single().quantity)
        assertEquals(7, result.cells.size)
    }

    @Test
    fun `two medicines in one cell keep separate entries`() {
        val metformin = med(id = "med-met", name = "Metformin")
        val ramipril = med(id = "med-ram", name = "Ramipril")
        val result = plan(
            listOf(
                source(ramipril, regimen("r2", ramipril.id, times = listOf(Fixtures.time("08:00", 1)))),
                source(metformin, regimen("r1", metformin.id, times = listOf(Fixtures.time("08:00", 1)))),
            ),
        )

        val cell = result.cell(from, 0)!!
        assertEquals(2, cell.entries.size)
        assertEquals(listOf("Metformin", "Ramipril"), cell.entries.map { it.medication.name })
        assertEquals(listOf("Metformin", "Ramipril"), result.medications.map { it.medication.name })
    }

    // --- Other schedule types ------------------------------------------------

    @Test
    fun `a weekdays schedule only produces its selected days`() {
        val medication = med()
        val result = plan(
            listOf(
                source(
                    medication,
                    regimen(
                        scheduleType = ScheduleType.WEEKDAYS,
                        weekdays = WeekdayMask.of(
                            DayOfWeek.MONDAY,
                            DayOfWeek.WEDNESDAY,
                            DayOfWeek.FRIDAY,
                        ),
                    ),
                ),
            ),
        )

        val plan = result.medications.single()
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 21),
                LocalDate.of(2026, 12, 23),
                LocalDate.of(2026, 12, 25),
            ),
            plan.dates,
        )
        assertEquals(BigDecimal("3"), plan.totalQuantity)
        assertEquals(3, result.cells.size)
        assertNull(result.cell(LocalDate.of(2026, 12, 22), 0))
        assertNotNull(result.cell(LocalDate.of(2026, 12, 25), 0))
    }

    @Test
    fun `a weekly Sunday medicine lands in lunch on the last day only`() {
        val medication = med(name = "Vitamina D3", form = MedicationForm.CAPSULE)
        val result = plan(
            listOf(
                source(
                    medication,
                    regimen(
                        times = listOf(Fixtures.time("13:00", 1)),
                        scheduleType = ScheduleType.WEEKDAYS,
                        weekdays = WeekdayMask.of(DayOfWeek.SUNDAY),
                    ),
                ),
            ),
        )

        val plan = result.medications.single()
        assertEquals(listOf(1), plan.compartments)
        assertEquals(listOf(LocalDate.of(2026, 12, 27)), plan.dates)
        assertEquals(BigDecimal("1"), plan.totalQuantity)
        assertEquals(1, result.cells.size)
        val cell = result.cell(LocalDate.of(2026, 12, 27), 1)!!
        assertEquals(1, cell.entries.size)
        assertEquals(medication.id, cell.entries.single().medication.id)
    }

    @Test
    fun `an every N days schedule anchors on the regimen start date`() {
        val medication = med()
        val result = plan(
            listOf(
                source(
                    medication,
                    regimen(
                        startDate = LocalDate.of(2026, 12, 21),
                        scheduleType = ScheduleType.EVERY_N_DAYS,
                        intervalDays = 2,
                    ),
                ),
            ),
        )

        val plan = result.medications.single()
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 21),
                LocalDate.of(2026, 12, 23),
                LocalDate.of(2026, 12, 25),
                LocalDate.of(2026, 12, 27),
            ),
            plan.dates,
        )
        assertEquals(BigDecimal("4"), plan.totalQuantity)
    }

    // --- Version changes and stops ------------------------------------------

    @Test
    fun `a regimen version change mid-range follows each version on its own days`() {
        val medication = med()
        val result = plan(
            listOf(
                source(
                    medication,
                    regimen(
                        id = "reg-old",
                        times = listOf(Fixtures.time("08:00", 1)),
                        startDate = LocalDate.of(2026, 12, 1),
                        endDate = LocalDate.of(2026, 12, 22),
                    ),
                    regimen(
                        id = "reg-new",
                        times = listOf(Fixtures.time("13:00", 2)),
                        startDate = LocalDate.of(2026, 12, 23),
                    ),
                ),
            ),
        )

        val plan = result.medications.single()
        assertEquals(7, plan.doses.size)
        assertEquals(BigDecimal("12"), plan.totalQuantity)
        assertEquals(BigDecimal("12"), plan.neededQuantity)
        assertEquals(listOf(0, 1), plan.compartments)
        assertEquals((21..27).map { LocalDate.of(2026, 12, it) }, plan.dates)
        assertEquals(BigDecimal("1"), result.cell(LocalDate.of(2026, 12, 22), 0)!!.entries.single().quantity)
        assertEquals(BigDecimal("2"), result.cell(LocalDate.of(2026, 12, 23), 1)!!.entries.single().quantity)
        assertNull(result.cell(LocalDate.of(2026, 12, 23), 0))
    }

    @Test
    fun `a medicine stopped mid-range keeps only the days up to its stop`() {
        val stop = Instant.parse("2026-12-24T23:59:59Z")
        val medication = med(stoppedAt = stop)
        val result = plan(
            listOf(
                source(
                    medication,
                    regimen(endDate = LocalDate.of(2026, 12, 24)),
                ),
            ),
        )

        val plan = result.medications.single()
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 21),
                LocalDate.of(2026, 12, 22),
                LocalDate.of(2026, 12, 23),
                LocalDate.of(2026, 12, 24),
            ),
            plan.dates,
        )
        assertEquals(BigDecimal("4"), plan.totalQuantity)
        assertNull(result.cell(LocalDate.of(2026, 12, 25), 0))
    }

    @Test
    fun `a medicine stopped before the range is skipped entirely`() {
        val stopped = med(id = "med-stopped", name = "Stopped", stoppedAt = Instant.parse("2026-12-20T23:59:59Z"))
        val future = med(id = "med-future", name = "Future")
        val result = plan(
            listOf(
                source(stopped, regimen("r-stopped", stopped.id, endDate = LocalDate.of(2026, 12, 20))),
                source(future, regimen("r-future", future.id, startDate = LocalDate.of(2027, 1, 1))),
            ),
        )

        assertTrue(result.medications.isEmpty())
        assertTrue(result.keptOut.isEmpty())
        assertTrue(result.cells.isEmpty())
    }

    // --- Splitting -----------------------------------------------------------

    @Test
    fun `half a tablet a day needs four tablets cut for a week`() {
        val medication = med(name = "Bisoprolol")
        val result = plan(
            listOf(
                source(
                    medication,
                    regimen(times = listOf(Fixtures.time("08:00", "0.5"))),
                ),
            ),
        )

        val plan = result.medications.single()
        assertEquals(BigDecimal("3.5"), plan.totalQuantity)
        assertEquals(4, plan.tabletsToSplit)
        assertEquals(7, plan.filledDoses.size)
        assertTrue(plan.doses.all { it.quantity.compareTo(BigDecimal("0.5")) == 0 })
        assertEquals(BigDecimal("0.5"), result.cell(from, 0)!!.entries.single().quantity)
    }

    @Test
    fun `tablets to split sums the fractional parts of each filled dose`() {
        val medication = med(name = "Bisoprolol")
        val result = plan(
            sources = listOf(
                source(
                    medication,
                    regimen(
                        times = listOf(Fixtures.time("08:00", "1.5")),
                        startDate = LocalDate.of(2026, 12, 21),
                    ),
                ),
            ),
            organizer = organizer(days = 2, starts = listOf("05:00")),
        )

        val plan = result.medications.single()
        assertEquals(BigDecimal("3"), plan.totalQuantity)
        // Two 1.5 doses: fractional parts 0.5 + 0.5 = 1 -> cut 1 tablet.
        assertEquals(1, plan.tabletsToSplit)
        assertEquals(BigDecimal("1.5"), result.cell(from, 0)!!.entries.single().quantity)
    }

    // --- Shortage ------------------------------------------------------------

    @Test
    fun `stock already promised to doses before the range makes later slots short`() {
        val medication = med(name = "Atorvastatina")
        val result = plan(
            sources = listOf(
                source(
                    medication,
                    regimen(times = listOf(Fixtures.time("18:00", 1))),
                ),
            ),
            // Sunday 20 Dec, noon: the 18:00 dose today is still due before the
            // Monday range and consumes one of the four in stock.
            at = Instant.parse("2026-12-20T12:00:00Z"),
            stock = mapOf(medication.id to BigDecimal("4")),
        )

        val plan = result.medications.single()
        assertEquals(BigDecimal("3"), plan.totalQuantity)
        assertEquals(BigDecimal("7"), plan.neededQuantity)
        assertEquals(4, plan.shortCount)
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 24),
                LocalDate.of(2026, 12, 25),
                LocalDate.of(2026, 12, 26),
                LocalDate.of(2026, 12, 27),
            ),
            plan.shortDates,
        )
        assertEquals(listOf(2), plan.compartments)
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 21),
                LocalDate.of(2026, 12, 22),
                LocalDate.of(2026, 12, 23),
            ),
            plan.dates,
        )
        assertTrue(plan.hasShortage)
        assertTrue(result.hasShortage)

        (21..23).forEach { day ->
            val cell = result.cell(LocalDate.of(2026, 12, day), 2)!!
            assertFalse(cell.short)
            assertEquals(BigDecimal("1"), cell.entries.single().quantity)
        }
        (24..27).forEach { day ->
            val cell = result.cell(LocalDate.of(2026, 12, day), 2)
            assertNotNull(cell)
            assertTrue(cell!!.short)
            assertTrue(cell.entries.isEmpty())
        }
        assertEquals((24..27).map { OrganizerCellKey(LocalDate.of(2026, 12, it), 2) }.toSet(), result.shortCells)
        assertEquals(4, result.shortDoses.size)
    }

    @Test
    fun `a dose before the range that is already past does not consume stock`() {
        val medication = med(name = "Atorvastatina")
        val result = plan(
            sources = listOf(
                source(medication, regimen(times = listOf(Fixtures.time("18:00", 1)))),
            ),
            // Sunday 20 Dec, 20:00: the 18:00 dose is already past.
            at = Instant.parse("2026-12-20T20:00:00Z"),
            stock = mapOf(medication.id to BigDecimal("4")),
        )

        val plan = result.medications.single()
        assertEquals(BigDecimal("4"), plan.totalQuantity)
        assertEquals(BigDecimal("7"), plan.neededQuantity)
        assertEquals(3, plan.shortCount)
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 25),
                LocalDate.of(2026, 12, 26),
                LocalDate.of(2026, 12, 27),
            ),
            plan.shortDates,
        )
    }

    @Test
    fun `an untracked medicine is never short`() {
        val medication = med()
        val result = plan(
            sources = listOf(source(medication, regimen())),
            stock = emptyMap(),
        )

        val plan = result.medications.single()
        assertEquals(BigDecimal("7"), plan.totalQuantity)
        assertFalse(plan.hasShortage)
        assertTrue(result.shortCells.isEmpty())
        assertTrue(result.cells.values.none { it.short })
    }

    @Test
    fun `stock of another medicine does not affect this one`() {
        val medication = med(id = "med-one")
        val other = med(id = "med-other", name = "Other")
        val result = plan(
            sources = listOf(source(medication, regimen("r1", medication.id))),
            stock = mapOf(other.id to BigDecimal.ZERO),
        )

        assertEquals(BigDecimal("7"), result.medications.single().totalQuantity)
        assertFalse(result.hasShortage)
    }

    @Test
    fun `a cell mixing a short dose and a filled medicine still has entries and the short flag`() {
        val shortMed = med(id = "med-short", name = "Atorvastatina")
        val plentyMed = med(id = "med-plenty", name = "Lorazepam")
        val result = plan(
            sources = listOf(
                source(shortMed, regimen("r-short", shortMed.id, times = listOf(Fixtures.time("22:00", 1)))),
                source(plentyMed, regimen("r-plenty", plentyMed.id, times = listOf(Fixtures.time("22:00", 1)))),
            ),
            // Three in stock, one still due at 22:00 today before the range starts,
            // so Mon and Tue are filled and Wed onward is short.
            stock = mapOf(shortMed.id to BigDecimal("3")),
        )

        val filledCell = result.cell(from, 3)!!
        assertFalse(filledCell.short)
        assertEquals(2, filledCell.entries.size)
        val shortCell = result.cell(LocalDate.of(2026, 12, 23), 3)!!
        assertTrue(shortCell.short)
        assertEquals(listOf("Lorazepam"), shortCell.entries.map { it.medication.name })
        assertEquals(5, result.medications.single { it.medication.id == shortMed.id }.shortCount)
    }

    // --- Kept out ------------------------------------------------------------

    @Test
    fun `non-tablet and non-capsule forms with doses in the range are kept out`() {
        val tablet = med(id = "med-tablet", name = "Tablet", form = MedicationForm.TABLET)
        val capsule = med(id = "med-capsule", name = "Capsule", form = MedicationForm.CAPSULE)
        val drops = med(id = "med-drops", name = "Drops", form = MedicationForm.DROPS)
        val injection = med(id = "med-injection", name = "Injection", form = MedicationForm.INJECTION)
        val noDoses = med(id = "med-patch", name = "Patch", form = MedicationForm.PATCH)
        val stopped = med(
            id = "med-stopped",
            name = "Stopped cream",
            form = MedicationForm.CREAM,
            stoppedAt = Instant.parse("2026-12-20T23:59:59Z"),
        )
        val result = plan(
            listOf(
                source(tablet, regimen("r-tablet", tablet.id, times = listOf(Fixtures.time("08:00", 1)))),
                source(capsule, regimen("r-capsule", capsule.id, times = listOf(Fixtures.time("13:00", 1)))),
                source(drops, regimen("r-drops", drops.id, times = listOf(Fixtures.time("18:00", 1)))),
                source(injection, regimen("r-injection", injection.id, times = listOf(Fixtures.time("22:00", 1)))),
                source(
                    noDoses,
                    regimen(
                        "r-patch",
                        noDoses.id,
                        startDate = LocalDate.of(2027, 1, 1),
                        times = listOf(Fixtures.time("22:00", 1)),
                    ),
                ),
                source(
                    stopped,
                    regimen(
                        "r-stopped",
                        stopped.id,
                        endDate = LocalDate.of(2026, 12, 20),
                        times = listOf(Fixtures.time("22:00", 1)),
                    ),
                ),
            ),
        )

        assertEquals(listOf("Capsule", "Tablet"), result.medications.map { it.medication.name })
        assertEquals(listOf("Drops", "Injection"), result.keptOut.map { it.name })
        // Neither kept-out time (18:00 dinner, 22:00 bedtime) appears in a cell.
        assertNull(result.cell(from, 2))
        assertNull(result.cell(from, 3))
        assertEquals(14, result.cells.size)
        assertEquals(listOf(0, 1), result.cells.values.map { it.compartmentIndex }.distinct().sorted())
    }

    @Test
    fun `a kept-out medicine with no doses in the range is not listed`() {
        val drops = med(id = "med-drops", name = "Drops", form = MedicationForm.DROPS)
        val result = plan(
            listOf(
                source(
                    drops,
                    regimen(
                        "r-drops",
                        drops.id,
                        startDate = LocalDate.of(2027, 1, 1),
                    ),
                ),
            ),
        )

        assertTrue(result.medications.isEmpty())
        assertTrue(result.keptOut.isEmpty())
        assertTrue(result.cells.isEmpty())
    }
}
