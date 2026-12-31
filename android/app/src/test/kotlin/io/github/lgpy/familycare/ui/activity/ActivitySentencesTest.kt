package io.github.lgpy.familycare.ui.activity

import io.github.lgpy.familycare.core.data.activity.ActivityEvent
import io.github.lgpy.familycare.core.ui.R
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The `(table_name, action)` → title mapping of the activity feed (D30). */
class ActivitySentencesTest {

    @Test
    fun aMedicineIsAddedChangedOrRemovedByName() {
        assertEquals(
            ActivityTitle(R.string.activity_added, listOf("Metformin")),
            title(table = "medications", action = "insert"),
        )
        assertEquals(R.string.activity_changed, title("medications", "update")!!.template)
        // A schema-qualified table name still maps.
        assertEquals(R.string.activity_removed, title("meds.medications", "delete")!!.template)
    }

    @Test
    fun aDoseASessionAndTheStockNameWhatTheyAreAbout() {
        assertEquals(
            ActivityTitle(R.string.activity_recorded_dose, listOf("Metformin")),
            title("dose_log", "insert"),
        )
        assertEquals(
            ActivityTitle(R.string.activity_updated_stock, listOf("Metformin")),
            title("meds.stock_movements", "insert"),
        )
        assertEquals(
            ActivityTitle(R.string.activity_added_sessions, listOf("Dialysis")),
            title("core.session_series", "insert", label = "Dialysis"),
        )
        assertEquals(R.string.activity_changed_sessions, title("session_series", "update")!!.template)
        assertEquals(R.string.activity_removed_sessions, title("session_series", "delete")!!.template)
        // Moving a session is an insert the first time and an update after that.
        assertEquals(R.string.activity_changed_session, title("session_changes", "insert")!!.template)
        assertEquals(R.string.activity_changed_session, title("session_changes", "update")!!.template)
    }

    @Test
    fun anAppointmentWithoutATitleNamesItsTypeInWords() {
        assertEquals(
            ActivityTitle(R.string.activity_added, thing = R.string.activity_a_blood_test),
            title("appointments", "insert", label = "blood_test"),
        )
        assertEquals(
            ActivityTitle(R.string.activity_removed, thing = R.string.activity_a_checkup),
            title("appointments", "delete", label = "checkup"),
        )
        assertEquals(
            ActivityTitle(R.string.activity_changed, thing = R.string.activity_an_appointment),
            title("appointments", "update", label = "other"),
        )
        assertEquals(
            ActivityTitle(R.string.activity_added, listOf("Eye doctor")),
            title("appointments", "insert", label = "Eye doctor"),
        )
    }

    @Test
    fun everyOtherKnownTableAndSecurityEventHasItsOwnTitle() {
        val expected = mapOf(
            ("patient_info" to "update") to R.string.activity_updated_patient_info,
            ("patients" to "insert") to R.string.activity_added_patient,
            ("patients" to "update") to R.string.activity_updated_patient,
            ("memberships" to "insert") to R.string.activity_changed_circle,
            ("care_circles" to "update") to R.string.activity_changed_circle,
            ("invitations" to "insert") to R.string.activity_changed_invitations,
            ("profiles" to "update") to R.string.activity_updated_profile,
            ("meds.pill_organizers" to "insert") to R.string.activity_changed_organizer,
            ("auth.sessions" to "auth.sign_in") to R.string.activity_signed_in,
            ("auth.sessions" to "auth.session_ended") to R.string.activity_signed_out,
            ("patients" to "patient.erased") to R.string.activity_erased_patient,
            ("patients" to "patient.exported") to R.string.activity_exported_patient_data,
        )

        expected.forEach { (row, template) ->
            assertEquals(row.toString(), ActivityTitle(template), title(row.first, row.second))
        }
    }

    @Test
    fun aRegimenInsertIsAScheduleChangeButTheEndDateUpdateIsBookkeeping() {
        assertEquals(
            ActivityTitle(R.string.activity_changed_schedule, listOf("Metformin")),
            title("regimens", "insert"),
        )
        // One change writes the insert plus the update that closes the previous
        // version's end_date; only the insert may reach the feed.
        assertNull(title("regimens", "update"))
        assertNull(title("regimens", "delete"))
    }

    @Test
    fun anUnknownTableNeverLeaksItsRawName() {
        assertEquals(
            ActivityTitle(R.string.activity_changed, listOf("Metformin")),
            title("meds.escalations", "insert"),
        )
        assertEquals(
            ActivityTitle(R.string.activity_changed, listOf(SOMEONE)),
            activityTitle(
                event(table = "core.audit_log", action = "update", label = null, patientName = " "),
                SOMEONE,
            ),
        )
    }

    @Test
    fun addingAMedicineIsOneLine() {
        val events = listOf(
            event("stock", "2026-11-18T10:00:02Z", table = "stock_movements"),
            event("regimen", "2026-11-18T10:00:01Z", table = "regimens"),
            event("medicine", "2026-11-18T10:00:00Z", table = "medications"),
        )

        assertEquals(listOf("medicine"), foldNewMedicines(events).map { it.id })
    }

    @Test
    fun aLaterChangeOrAnotherMedicineStaysItsOwnLine() {
        val events = listOf(
            event("later", "2026-11-18T10:20:00Z", table = "stock_movements"),
            event("other", "2026-11-18T10:00:01Z", table = "regimens", label = "Aspirin"),
            event("medicine", "2026-11-18T10:00:00Z", table = "medications"),
            event("before", "2026-11-18T09:59:59Z", table = "stock_movements"),
        )

        assertEquals(events, foldNewMedicines(events))
    }
    @Test
    fun eventsAreGroupedByLocalDayNewestFirst() {
        val late = event(id = "late", occurredAt = "2026-11-18T22:00:00Z")
        val early = event(id = "early", occurredAt = "2026-11-18T08:00:00Z")
        val previous = event(id = "previous", occurredAt = "2026-11-17T23:30:00Z")

        val days = activityDays(listOf(late, early, previous), ZoneId.of("UTC"))

        assertEquals(
            listOf(LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 17)),
            days.map { it.date },
        )
        assertEquals(listOf("late", "early"), days[0].events.map { it.id })
        assertEquals(listOf("previous"), days[1].events.map { it.id })
    }

    private fun title(table: String, action: String, label: String? = "Metformin") =
        activityTitle(event(table = table, action = action, label = label), SOMEONE)

    private fun event(
        id: String = "event-1",
        occurredAt: String = "2026-11-18T10:00:00Z",
        table: String = "medications",
        action: String = "insert",
        actorName: String? = "Rita",
        patientName: String? = "Avó",
        label: String? = "Metformin",
    ) = ActivityEvent(
        id = id,
        occurredAt = Instant.parse(occurredAt),
        eventKind = if (action.startsWith("auth.") || action.startsWith("patient.")) {
            "security"
        } else {
            "data"
        },
        action = action,
        tableName = table,
        actorName = actorName,
        patientName = patientName,
        label = label,
    )

    private companion object {
        const val SOMEONE = "Someone"
    }
}
