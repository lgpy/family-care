package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The user's filling groups (D38): placement, fallbacks and halves shared between rows. */
class OrganizerGroupingTest {

    private val from = LocalDate.of(2026, 12, 21)
    private val lev = MedicationId("lev")
    private val met = MedicationId("met")
    private val new = MedicationId("new")

    private val names = listOf("Fast", "Breakfast", "Dinner")

    private fun item(id: MedicationId, compartment: Int) = OrganizerFillItem(id, compartment)

    private fun arrange(available: List<OrganizerFillItem>, vararg groups: OrganizerFillGroup) =
        OrganizerGrouping.arrange(available, groups.toList(), names)
            .map { it.name to it.items }

    @Test
    fun `without saved groups there is one per compartment`() {
        val result = OrganizerGrouping.arrange(
            available = listOf(item(met, 0), item(met, 2)),
            groups = null,
            compartmentNames = names,
        )

        assertEquals(listOf(null, null, null), result.map { it.name })
        assertEquals(listOf(0, 1, 2), result.map { it.compartmentIndex })
        assertEquals(listOf(listOf(item(met, 0)), emptyList(), listOf(item(met, 2))), result.map { it.items })
    }

    @Test
    fun `saved groups keep their order and skip what is no longer taken`() {
        assertEquals(
            listOf("Jejum" to listOf(item(lev, 0)), "Jantar" to emptyList()),
            arrange(
                listOf(item(lev, 0)),
                OrganizerFillGroup("Jejum", listOf(item(lev, 0))),
                OrganizerFillGroup("Jantar", listOf(item(met, 2))),
            ),
        )
    }

    @Test
    fun `a new medicine joins the last group of its compartment`() {
        assertEquals(
            listOf(
                "Jejum" to listOf(item(lev, 0)),
                "Resto da manhã" to listOf(item(met, 0), item(new, 0)),
                "Jantar" to listOf(item(met, 2)),
            ),
            arrange(
                listOf(item(new, 0), item(met, 2), item(met, 0), item(lev, 0)),
                OrganizerFillGroup("Jejum", listOf(item(lev, 0))),
                OrganizerFillGroup("Resto da manhã", listOf(item(met, 0))),
                OrganizerFillGroup("Jantar", listOf(item(met, 2))),
            ),
        )
    }

    @Test
    fun `a medicine whose time changed stays in its by-time group, and anything else gets its own`() {
        assertEquals(
            listOf("A" to listOf(item(lev, 1)), "B" to emptyList(), null to listOf(item(new, 2))),
            arrange(
                listOf(item(lev, 1), item(new, 2)),
                OrganizerFillGroup("A", listOf(item(lev, 0))),
                OrganizerFillGroup("B", emptyList()),
            ),
        )
    }

    @Test
    fun `a group's space is the chosen one, else the compartment it is named after`() {
        fun space(name: String, space: OrganizerGroupSpace? = null) =
            OrganizerGrouping.spaceOf(OrganizerFillGroup(name, emptyList(), space), names)

        assertEquals(0, space(" fast "))
        assertEquals(null, space("Jejum"))
        assertEquals(null, space("Fast", OrganizerGroupSpace.ByTime))
        assertEquals(2, space("Fast", OrganizerGroupSpace.Compartment(2)))
        assertEquals(null, space("Fast", OrganizerGroupSpace.Compartment(3)))
    }

    @Test
    fun `a new medicine never lands in a group with another space`() {
        val groups = OrganizerGrouping.arrange(
            available = listOf(item(lev, 1), item(new, 1), item(met, 2)),
            groups = listOf(
                OrganizerFillGroup("Fast", listOf(item(lev, 1))),
                OrganizerFillGroup("Dinner", listOf(item(met, 2))),
            ),
            compartmentNames = names,
        )

        assertEquals(listOf(listOf(item(lev, 1)), listOf(item(met, 2)), listOf(item(new, 1))), groups.map { it.items })
        assertEquals(listOf(0, 2, 1), groups.map { it.space })
    }

    @Test
    fun `moving a medicine to a group moves it in the box and nowhere else`() {
        fun source(id: MedicationId) = OrganizerSource(
            Fixtures.medication(id = id, name = id.value),
            listOf(
                Regimen(
                    id = RegimenId("reg-${id.value}"),
                    medicationId = id,
                    scheduleType = ScheduleType.DAILY,
                    startDate = LocalDate.of(2026, 12, 1),
                    timeZone = Fixtures.zone,
                    times = listOf(DoseTime(LocalTime.of(8, 0), BigDecimal.ONE)),
                ),
            ),
        )
        val plan = OrganizerPlanning.fillPlan(
            organizer = PillOrganizer(
                patientId = Fixtures.patientId,
                days = 4,
                compartments = listOf(5 to "Fast", 7 to "Breakfast", 17 to "Dinner")
                    .map { (hour, label) -> OrganizerCompartment(LocalTime.of(hour, 0), label) },
                fillGroups = listOf(
                    OrganizerFillGroup("Fast", listOf(item(lev, 1))),
                    OrganizerFillGroup("Breakfast", listOf(item(met, 1))),
                ),
            ),
            sources = listOf(source(lev), source(met)),
            from = from,
            now = Instant.parse("2026-12-20T12:00:00Z"),
        )

        fun names(compartment: Int) = plan.cell(from, compartment)?.entries.orEmpty().map { it.medication.id }
        assertEquals(listOf(lev), names(0))
        assertEquals(listOf(met), names(1))
        assertEquals(8, plan.cells.size)
        val sections = OrganizerGrouping.sections(plan)
        assertEquals(listOf("Fast", "Breakfast"), sections.map { it.name })
        assertEquals(listOf(listOf(0), listOf(1)), sections.map { it.rows.single().plan.compartments })
    }

    @Test
    fun `the server limits are checked`() {
        assertTrue(OrganizerGrouping.isValid(listOf(OrganizerFillGroup("Jejum", emptyList()))))
        assertFalse(OrganizerGrouping.isValid(emptyList()))
        assertFalse(OrganizerGrouping.isValid(listOf(OrganizerFillGroup(" ", emptyList()))))
        assertFalse(OrganizerGrouping.isValid(listOf(OrganizerFillGroup("x".repeat(41), emptyList()))))
        assertFalse(OrganizerGrouping.isValid(listOf(OrganizerFillGroup("A", listOf(item(lev, 4))))))
        assertFalse(OrganizerGrouping.isValid(List(21) { OrganizerFillGroup("A", emptyList()) }))
    }

    @Test
    fun `half tablets are cut once across the two rows of a medicine`() {
        val medication = Fixtures.medication(id = met, name = "Metformina")
        val half = BigDecimal("0.5")
        val plan = OrganizerPlanning.fillPlan(
            organizer = PillOrganizer(
                patientId = Fixtures.patientId,
                days = 7,
                compartments = listOf(5, 11, 17).map { OrganizerCompartment(LocalTime.of(it, 0)) },
            ),
            sources = listOf(
                OrganizerSource(
                    medication,
                    listOf(
                        Regimen(
                            id = RegimenId("reg"),
                            medicationId = met,
                            scheduleType = ScheduleType.DAILY,
                            startDate = LocalDate.of(2026, 12, 1),
                            timeZone = Fixtures.zone,
                            times = listOf(
                                DoseTime(LocalTime.of(8, 0), half),
                                DoseTime(LocalTime.of(20, 0), half),
                            ),
                        ),
                    ),
                ),
            ),
            from = from,
            now = Instant.parse("2026-12-20T12:00:00Z"),
        )

        val sections = OrganizerGrouping.sections(plan)

        assertEquals(listOf(0, 2), sections.map { it.compartmentIndex })
        val (morning, evening) = sections.map { it.rows.single() }
        assertEquals(4, morning.plan.tabletsToSplit)
        assertTrue(morning.leavesSpareHalf)
        assertFalse(morning.usesSpareHalf)
        assertEquals(3, evening.plan.tabletsToSplit)
        assertFalse(evening.leavesSpareHalf)
        assertTrue(evening.usesSpareHalf)
        assertEquals(0, BigDecimal("3.5").compareTo(morning.plan.totalQuantity))
        assertEquals(7, plan.medications.single().tabletsToSplit)
        assertFalse(plan.medications.single().leavesSpareHalf)
    }

    @Test
    fun `placements join equal doses, and split different quantities and days`() {
        fun plan(vararg times: DoseTime, mask: Int? = null) = OrganizerPlanning.fillPlan(
            organizer = PillOrganizer(
                patientId = Fixtures.patientId,
                days = 4,
                compartments = listOf(5, 11, 17).map { OrganizerCompartment(LocalTime.of(it, 0)) },
            ),
            sources = listOf(
                OrganizerSource(
                    Fixtures.medication(id = met, name = "Metformina"),
                    listOf(
                        Regimen(
                            id = RegimenId("reg"),
                            medicationId = met,
                            scheduleType = if (mask == null) ScheduleType.DAILY else ScheduleType.WEEKDAYS,
                            weekdays = mask,
                            startDate = LocalDate.of(2026, 12, 1),
                            timeZone = Fixtures.zone,
                            times = times.toList(),
                        ),
                    ),
                ),
            ),
            from = from,
            now = Instant.parse("2026-12-20T12:00:00Z"),
        ).medications.single().placements.map { Triple(it.quantity.toPlainString(), it.compartments, it.dates) }

        val days = (0L..3L).map(from::plusDays)
        val morning = LocalTime.of(8, 0)
        val evening = LocalTime.of(20, 0)
        val half = BigDecimal("0.5")

        assertEquals(
            listOf(Triple("1", listOf(0, 2), days)),
            plan(DoseTime(morning, BigDecimal.ONE), DoseTime(evening, BigDecimal.ONE)),
        )
        assertEquals(
            listOf(Triple("1", listOf(0), days), Triple("0.5", listOf(2), days)),
            plan(DoseTime(morning, BigDecimal.ONE), DoseTime(evening, half)),
        )
        // Two doses in one compartment add up.
        assertEquals(
            listOf(Triple("1.5", listOf(0), days)),
            plan(DoseTime(morning, BigDecimal.ONE), DoseTime(LocalTime.of(9, 0), half)),
        )
        assertEquals(
            listOf(Triple("1", listOf(0), listOf(days[0], days[2]))),
            plan(DoseTime(morning, BigDecimal.ONE), mask = WeekdayMask.MONDAY or WeekdayMask.WEDNESDAY),
        )
    }
}
