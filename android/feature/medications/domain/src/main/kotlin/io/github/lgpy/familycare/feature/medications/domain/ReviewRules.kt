package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.Patient
import io.github.lgpy.familycare.core.domain.circle.PatientId
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** One question to ask on this phone: keep going with [medication], or stop? */
data class ReviewReminder(
    val medication: Medication,
    val at: Instant,
) {
    /** Changes with the date, so asking again on another day is a new reminder. */
    val id: Int
        get() = "review|${medication.id.value}|${medication.reviewOn}".hashCode() and 0x7fffffff
}

/**
 * The review date of a medicine whose end is not known yet (D41).
 *
 * It only asks. Doses go on until someone chooses, and a medicine someone has
 * already stopped, even from a later day, has nothing left to ask.
 */
object ReviewRules {

    /** When the question is asked on the day. */
    val TIME: LocalTime = LocalTime.of(9, 0)

    /** Whether the question is open on [today]. */
    fun isDue(medication: Medication, today: LocalDate): Boolean =
        medication.stoppedAt == null && medication.reviewOn?.isAfter(today) == false

    /**
     * The questions this phone asks by [ReminderPlanning]'s horizon, including
     * those whose time has passed and nobody has answered. They go to whoever is
     * reminded of the doses.
     */
    fun reminders(
        medications: List<Medication>,
        patients: Map<PatientId, Patient>,
        myUserId: String?,
        myRole: MemberRole?,
        now: Instant,
        zone: ZoneId,
    ): List<ReviewReminder> {
        val horizon = now.plusSeconds(HORIZON_SECONDS)
        return medications.mapNotNull { medication ->
            val day = medication.reviewOn?.takeIf { medication.stoppedAt == null } ?: return@mapNotNull null
            val patient = patients[medication.patientId] ?: return@mapNotNull null
            ReviewReminder(medication, day.atTime(TIME).atZone(zone).toInstant()).takeIf {
                !it.at.isAfter(horizon) &&
                    ReminderRouting.shouldRemindOnThisDevice(patient, medication, myUserId, myRole)
            }
        }
    }

    private const val HORIZON_SECONDS = 48L * 60 * 60
}