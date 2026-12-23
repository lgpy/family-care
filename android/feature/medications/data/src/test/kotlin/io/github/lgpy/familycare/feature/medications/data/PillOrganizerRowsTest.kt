package io.github.lgpy.familycare.feature.medications.data

import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGroupSpace
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The text and JSON contract between the server and the pill organizer
 * repository: `compartments`, dates, timestamps, day/week columns and the
 * INSERT/UPDATE parameter lists.
 */
class PillOrganizerRowsTest {

    // --- compartments JSON ---------------------------------------------------

    @Test
    fun `compartments are formatted as a compact json array with HH_MM starts and nullable labels`() {
        val json = formatCompartments(
            listOf(
                OrganizerCompartment(LocalTime.of(5, 0), "Pequeno-almoço"),
                OrganizerCompartment(LocalTime.of(16, 0), null),
            ),
        )

        assertEquals(
            """[{"starts":"05:00","label":"Pequeno-almoço"},{"starts":"16:00","label":null}]""",
            json,
        )
    }

    @Test
    fun `compartments are parsed back, preserving order and null labels`() {
        val compartments = parseCompartments(
            """[{"starts":"05:00","label":"Breakfast"},{"starts":"21:00","label":null},{"starts":"23:00"}]""",
        )

        assertEquals(
            listOf(
                OrganizerCompartment(LocalTime.of(5, 0), "Breakfast"),
                OrganizerCompartment(LocalTime.of(21, 0), null),
                OrganizerCompartment(LocalTime.of(23, 0), null),
            ),
            compartments,
        )
    }

    @Test
    fun `a malformed compartments array is refused whole`() {
        assertNull(parseCompartments(null))
        assertNull(parseCompartments(""))
        assertNull(parseCompartments("[]"))
        assertNull(parseCompartments("not json"))
        assertNull(parseCompartments("""{"starts":"05:00"}"""))
        assertNull(parseCompartments("""[{"starts":"noon","label":null}]"""))
        assertNull(parseCompartments("""[{"starts":"05:00","label":42}]"""))
        assertNull(parseCompartments("""[{"starts":"05:00","label":"ok"},{"starts":"06:00","label":true}]"""))
        assertNull(parseCompartments("""[{"starts":"05:00","label":[]}]"""))
    }

    // --- fill groups JSON ----------------------------------------------------

    @Test
    fun `fill groups survive a round trip with their names and order`() {
        val groups = listOf(
            OrganizerFillGroup("Jejum", listOf(OrganizerFillItem(MedicationId("med-1"), 0))),
            OrganizerFillGroup("Resto da manhã", emptyList(), OrganizerGroupSpace.ByTime),
            OrganizerFillGroup("Almoço", emptyList(), OrganizerGroupSpace.Compartment(1)),
        )

        val json = formatFillGroups(groups)

        assertEquals(
            """[{"name":"Jejum","items":[{"medication_id":"med-1","compartment":0}]},""" +
                """{"name":"Resto da manhã","space":"time","items":[]},""" +
                """{"name":"Almoço","space":1,"items":[]}]""",
            json,
        )
        assertEquals(groups, parseFillGroups(json))
    }

    @Test
    fun `unreadable fill groups fall back to none without losing the organizer`() {
        assertNull(parseFillGroups(null))
        assertNull(parseFillGroups("[]"))
        assertNull(parseFillGroups("not json"))
        assertNull(parseFillGroups("""[{"name":" ","items":[]}]"""))
        assertNull(parseFillGroups("""[{"name":"A"}]"""))
        assertNull(parseFillGroups("""[{"name":"A","items":[{"medication_id":"m","compartment":"0"}]}]"""))
        assertNull(parseFillGroups("""[{"name":"A","items":[{"medication_id":"m","compartment":4}]}]"""))

        // A space from a newer app goes by time instead of losing the groups.
        assertEquals(
            listOf(OrganizerFillGroup("A", emptyList(), OrganizerGroupSpace.ByTime)),
            parseFillGroups("""[{"name":"A","space":9,"items":[]}]"""),
        )

        val organizer = organizerRow().copy(fillGroups = "not json").toOrganizer()
        assertNotNull(organizer)
        assertNull(organizer!!.fillGroups)
    }

    // --- Row to domain -------------------------------------------------------

    @Test
    fun `a pill organizer row becomes the domain organizer`() {
        val organizer = organizerRow(
            days = 7,
            weekStart = 1,
            filledFrom = "2026-12-21",
            filledThrough = "2026-12-27",
            filledAt = "2026-12-20T18:30:00.000Z",
            filledBy = "user-1",
        ).toOrganizer()

        assertNotNull(organizer)
        organizer!!
        assertEquals("patient-1", organizer.patientId.value)
        assertEquals(7, organizer.days)
        assertEquals(
            listOf(
                OrganizerCompartment(LocalTime.of(5, 0), null),
                OrganizerCompartment(LocalTime.of(11, 0), "Almoço"),
            ),
            organizer.compartments,
        )
        assertEquals(DayOfWeek.MONDAY, organizer.weekStart)
        assertEquals(LocalDate.of(2026, 12, 21), organizer.filledFrom)
        assertEquals(LocalDate.of(2026, 12, 27), organizer.filledThrough)
        assertEquals(Instant.parse("2026-12-20T18:30:00Z"), organizer.filledAt)
        assertEquals("user-1", organizer.filledBy)
    }

    @Test
    fun `an unfilled organizer row has null fill columns and accepts a Sunday week start`() {
        val organizer = organizerRow(
            weekStart = 7,
            filledFrom = null,
            filledThrough = null,
            filledAt = null,
            filledBy = null,
        ).toOrganizer()

        assertEquals(DayOfWeek.SUNDAY, organizer!!.weekStart)
        assertNull(organizer.filledFrom)
        assertNull(organizer.filledThrough)
        assertNull(organizer.filledAt)
        assertNull(organizer.filledBy)
    }

    @Test
    fun `the server timestamp format is read`() {
        val organizer = organizerRow(
            filledFrom = "2026-12-21",
            filledThrough = "2026-12-27",
            filledAt = "2026-12-20 18:30:00+00",
        ).toOrganizer()

        assertEquals(Instant.parse("2026-12-20T18:30:00Z"), organizer!!.filledAt)
    }

    @Test
    fun `a row with unreadable or invalid values is skipped instead of breaking the screen`() {
        assertNull(organizerRow(days = 0).toOrganizer())
        assertNull(organizerRow(days = 32).toOrganizer())
        assertNull(organizerRow(weekStart = 0).toOrganizer())
        assertNull(organizerRow(weekStart = 8).toOrganizer())
        assertNull(organizerRow(compartments = "[]").toOrganizer())
        assertNull(organizerRow(filledFrom = "21/12/2026").toOrganizer())
        assertNull(organizerRow(filledFrom = "2026-12-21", filledThrough = "soon").toOrganizer())
        assertNull(organizerRow(filledAt = "not a timestamp").toOrganizer())
        // Label too long and starts not strictly ascending both fail validation.
        assertNull(
            organizerRow(
                compartments = """[{"starts":"05:00","label":"${"a".repeat(41)}"}]""",
            ).toOrganizer(),
        )
        assertNull(
            organizerRow(
                compartments = """[{"starts":"11:00","label":null},{"starts":"05:00","label":null}]""",
            ).toOrganizer(),
        )
    }

    @Test
    fun `the first row is the patient's organizer and no rows means none`() {
        assertNull(emptyList<PillOrganizerRow>().toOrganizer())
        assertEquals("patient-1", listOf(organizerRow()).toOrganizer()!!.patientId.value)
    }

    // --- Parameter lists -----------------------------------------------------

    @Test
    fun `insert parameters put the patient id in both id and patient_id`() {
        val organizer = organizerRow().toOrganizer()!!
        val params = pillOrganizerInsertParameters(organizer)

        assertEquals(9, params.size)
        assertEquals("patient-1", params[0])
        assertEquals("patient-1", params[1])
        assertEquals(7, params[2])
        assertTrue((params[3] as String).startsWith("""[{"starts":"05:00""""))
        assertEquals(1, params[4])
        assertNull(params[5])
        assertNull(params[6])
        assertNull(params[7])
        assertNull(params[8])
    }

    @Test
    fun `update parameters carry setup and fill columns and filter by patient id last`() {
        val organizer = organizerRow(
            filledFrom = "2026-12-21",
            filledThrough = "2026-12-27",
            filledAt = "2026-12-20T18:30:00.000Z",
            filledBy = "user-1",
        ).toOrganizer()!!
        val params = pillOrganizerUpdateParameters(organizer)

        assertEquals(8, params.size)
        assertEquals(7, params[0])
        assertEquals(1, params[2])
        assertEquals("2026-12-21", params[3])
        assertEquals("2026-12-27", params[4])
        assertEquals("2026-12-20T18:30:00Z", params[5])
        assertEquals("user-1", params[6])
        assertEquals("patient-1", params[7])
        assertEquals(pillOrganizerInsertParameters(organizer).drop(2), params.dropLast(1))
    }

    @Test
    fun `mark-filled parameters carry the range, now, user and the patient filter`() {
        val params = pillOrganizerFilledParameters(
            patientId = "patient-1",
            from = LocalDate.of(2026, 12, 21),
            through = LocalDate.of(2026, 12, 27),
            filledAt = Instant.parse("2026-12-20T18:30:00Z"),
            filledBy = "user-1",
        )

        assertEquals(
            listOf(
                "2026-12-21",
                "2026-12-27",
                "2026-12-20T18:30:00Z",
                "user-1",
                "patient-1",
            ),
            params,
        )
        assertFalse(params.isEmpty())
    }

    // --- Builders ------------------------------------------------------------

    private fun organizerRow(
        id: String = "patient-1",
        patientId: String = "patient-1",
        days: Long = 7,
        compartments: String =
            """[{"starts":"05:00","label":null},{"starts":"11:00","label":"Almoço"}]""",
        weekStart: Long = 1,
        filledFrom: String? = null,
        filledThrough: String? = null,
        filledAt: String? = null,
        filledBy: String? = null,
    ) = PillOrganizerRow(
        id = id,
        patientId = patientId,
        days = days,
        compartments = compartments,
        weekStart = weekStart,
        filledFrom = filledFrom,
        filledThrough = filledThrough,
        filledAt = filledAt,
        filledBy = filledBy,
    )
}
