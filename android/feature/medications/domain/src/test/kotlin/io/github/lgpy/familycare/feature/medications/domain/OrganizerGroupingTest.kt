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

    private fun item(id: MedicationId, compartment: Int) = OrganizerFillItem(id, compartment)

    private fun arrange(available: List<OrganizerFillItem>, vararg groups: OrganizerFillGroup) =
        OrganizerGrouping.arrange(available, groups.toList(), compartmentCount = 3)
            .map { it.name to it.items }

    @Test
    fun `without saved groups there is one per compartment`() {
        val result = OrganizerGrouping.arrange(
            available = listOf(item(met, 0), item(met, 2)),
            groups = null,
            compartmentCount = 3,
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
    fun `a medicine whose time changed stays in its group, and anything else goes last`() {
        assertEquals(
            listOf("A" to listOf(item(lev, 1)), "B" to listOf(item(new, 2))),
            arrange(
                listOf(item(lev, 1), item(new, 2)),
                OrganizerFillGroup("A", listOf(item(lev, 0))),
                OrganizerFillGroup("B", emptyList()),
            ),
        )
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
    }
}
