package io.github.lgpy.familycare.ui.activity

import androidx.annotation.StringRes
import io.github.lgpy.familycare.core.data.activity.ActivityEvent
import io.github.lgpy.familycare.core.ui.R
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * What happened, as one short title: a string resource and what fills it. The
 * filling is a name as written ([args]) or, for an appointment that has only a
 * type, that type in words ([thing]).
 */
data class ActivityTitle(
    @StringRes val template: Int,
    val args: List<String> = emptyList(),
    @StringRes val thing: Int? = null,
)

/** One day of the feed, newest day first; [events] stay newest first. */
data class ActivityDay(
    val date: LocalDate,
    val events: List<ActivityEvent>,
)

/**
 * Turns one audit row into the title the feed shows (D30), or null when the row
 * is bookkeeping the feed should not show. Who did it, and for whom, is the
 * row's second line.
 *
 * The mapping is `(table_name, action)` to a template, exactly as
 * docs/domain/patient-lifecycle.md §Activity describes it: the server sends a
 * short label and the names, never the audit payloads, so nothing clinical can
 * leak into the title. [someone] is the already-localized fallback for a name
 * the row no longer resolves ("Someone"/"Alguém").
 *
 * A regimen change writes two audit rows in one transaction: the insert of the
 * new version and the update that sets the previous version's end_date. That
 * update is bookkeeping and returns null — the feed shows the change once, on the
 * insert. An end moved on its own (D41) looks the same from here, because the
 * server sends no payload, so the feed does not show it.
 *
 * This is a pure function so the mapping is testable without Compose.
 */
fun activityTitle(event: ActivityEvent, someone: String): ActivityTitle? {
    val name = listOf(event.label.orPlaceholder(someone))
    fun byAction(@StringRes added: Int, @StringRes changed: Int, @StringRes removed: Int) =
        when (event.action) {
            ACTION_INSERT -> added
            ACTION_UPDATE -> changed
            else -> removed
        }

    return when (event.action) {
        ACTION_SIGN_IN -> ActivityTitle(R.string.activity_signed_in)
        ACTION_SESSION_ENDED -> ActivityTitle(R.string.activity_signed_out)
        ACTION_PATIENT_ERASED -> ActivityTitle(R.string.activity_erased_patient)
        ACTION_PATIENT_EXPORTED -> ActivityTitle(R.string.activity_exported_patient_data)

        ACTION_INSERT, ACTION_UPDATE, ACTION_DELETE -> when (event.table()) {
            TABLE_MEDICATIONS -> ActivityTitle(
                byAction(R.string.activity_added, R.string.activity_changed, R.string.activity_removed),
                name,
            )

            TABLE_DOSE_LOG -> ActivityTitle(R.string.activity_recorded_dose, name)

            TABLE_APPOINTMENTS -> {
                val template = byAction(
                    R.string.activity_added,
                    R.string.activity_changed,
                    R.string.activity_removed,
                )
                // The server sends the title, or the type's code without one.
                when (val kind = appointmentKind(event.label)) {
                    null -> ActivityTitle(template, name)
                    else -> ActivityTitle(template, thing = kind)
                }
            }

            TABLE_SESSION_SERIES -> ActivityTitle(
                byAction(
                    R.string.activity_added_sessions,
                    R.string.activity_changed_sessions,
                    R.string.activity_removed_sessions,
                ),
                name,
            )

            TABLE_SESSION_CHANGES -> ActivityTitle(R.string.activity_changed_session, name)
            TABLE_PATIENT_INFO -> ActivityTitle(R.string.activity_updated_patient_info)
            TABLE_PATIENTS -> ActivityTitle(
                byAction(
                    R.string.activity_added_patient,
                    R.string.activity_updated_patient,
                    R.string.activity_removed_patient,
                ),
            )

            TABLE_MEMBERSHIPS, TABLE_CARE_CIRCLES -> ActivityTitle(R.string.activity_changed_circle)
            TABLE_INVITATIONS -> ActivityTitle(R.string.activity_changed_invitations)
            TABLE_PROFILES -> ActivityTitle(R.string.activity_updated_profile)
            TABLE_PILL_ORGANIZERS -> ActivityTitle(R.string.activity_changed_organizer)

            TABLE_REGIMENS -> when (event.action) {
                ACTION_INSERT -> ActivityTitle(R.string.activity_changed_schedule, name)
                // The update that closes the previous version's end_date is
                // bookkeeping of the same change; the feed shows it once.
                else -> null
            }

            TABLE_STOCK_MOVEMENTS -> ActivityTitle(R.string.activity_updated_stock, name)
            else -> otherChange(event, someone)
        }

        else -> otherChange(event, someone)
    }
}

/**
 * An unmapped table: named by its label, never by the raw table name, so a table
 * name can never leak into the feed.
 */
private fun otherChange(event: ActivityEvent, someone: String) = ActivityTitle(
    R.string.activity_changed,
    listOf(event.label.orPlaceholder(event.patientName.orPlaceholder(someone))),
)

/** The words for an appointment type's code, or null when [label] is a title. */
@StringRes
private fun appointmentKind(label: String?): Int? = when (label) {
    "consultation" -> R.string.activity_a_consultation
    "blood_test" -> R.string.activity_a_blood_test
    "exam" -> R.string.activity_an_exam
    "checkup" -> R.string.activity_a_checkup
    "other", null -> R.string.activity_an_appointment
    else -> null
}

/**
 * Adding a medicine writes the medicine, its first schedule and often a stock
 * count, a moment apart. Only the medicine stays, so one act is one line.
 */
fun foldNewMedicines(events: List<ActivityEvent>): List<ActivityEvent> {
    val added = events.filter { it.table() == TABLE_MEDICATIONS && it.action == ACTION_INSERT }
    if (added.isEmpty()) return events
    return events.filterNot { event ->
        val partOfAdding = when (event.table()) {
            TABLE_REGIMENS, TABLE_STOCK_MOVEMENTS -> event.action == ACTION_INSERT
            TABLE_MEDICATIONS -> event.action == ACTION_UPDATE
            else -> false
        }
        partOfAdding && added.any { medicine ->
            medicine.label == event.label &&
                medicine.patientId == event.patientId &&
                medicine.actorId == event.actorId &&
                event.occurredAt - medicine.occurredAt in Duration.ZERO..ADDING_TAKES_AT_MOST
        }
    }
}

/** Groups [events] (newest first) into the days of [zone], newest day first. */
fun activityDays(events: List<ActivityEvent>, zone: ZoneId): List<ActivityDay> = events
    .groupBy { event ->
        java.time.Instant.ofEpochMilli(event.occurredAt.toEpochMilliseconds())
            .atZone(zone)
            .toLocalDate()
    }
    .map { (date, dayEvents) -> ActivityDay(date, dayEvents.sortedByDescending { it.occurredAt }) }
    .sortedByDescending { it.date }

internal fun String?.orPlaceholder(fallback: String): String =
    this?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

/** The table's own name, without a schema prefix (`meds.medications` → `medications`). */
private fun ActivityEvent.table(): String =
    tableName.substringAfterLast('.').lowercase()

/** Generous for a slow upload, short enough that a later change is its own line. */
private val ADDING_TAKES_AT_MOST = 1.minutes

private const val ACTION_INSERT = "insert"
private const val ACTION_UPDATE = "update"
private const val ACTION_DELETE = "delete"
private const val ACTION_SIGN_IN = "auth.sign_in"
private const val ACTION_SESSION_ENDED = "auth.session_ended"
private const val ACTION_PATIENT_ERASED = "patient.erased"
private const val ACTION_PATIENT_EXPORTED = "patient.exported"

private const val TABLE_MEDICATIONS = "medications"
private const val TABLE_DOSE_LOG = "dose_log"
private const val TABLE_APPOINTMENTS = "appointments"
private const val TABLE_SESSION_SERIES = "session_series"
private const val TABLE_SESSION_CHANGES = "session_changes"
private const val TABLE_PATIENT_INFO = "patient_info"
private const val TABLE_PATIENTS = "patients"
private const val TABLE_MEMBERSHIPS = "memberships"
private const val TABLE_INVITATIONS = "invitations"
private const val TABLE_CARE_CIRCLES = "care_circles"
private const val TABLE_PROFILES = "profiles"
private const val TABLE_REGIMENS = "regimens"
private const val TABLE_STOCK_MOVEMENTS = "stock_movements"
private const val TABLE_PILL_ORGANIZERS = "pill_organizers"
