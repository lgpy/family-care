package io.github.lgpy.familycare.feature.medications.reminders

import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.domain.DoseSlot
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.RegimenId
import io.github.lgpy.familycare.feature.medications.domain.TimeSlotGroup
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime

/**
 * The extras and actions the alarm, notification and action broadcasts share.
 *
 * A dose group is passed as plain strings so a receiver never needs the database
 * to build the notification: the plan is computed when the alarm is scheduled,
 * and the alarm carries exactly what the notification and "Given ✓" need.
 * Nothing here is persisted beyond the alarm's PendingIntent.
 */
object ReminderContract {

    /** The notification channel (D26). */
    const val CHANNEL_ID: String = "dose_reminders"

    /** Fired by the alarm scheduled for one time-slot group. */
    const val ACTION_REMIND = "io.github.lgpy.familycare.action.DOSE_REMIND"

    /** The channel of the missed-dose alerts (D37). */
    const val ALERT_CHANNEL_ID: String = "missed_dose_alerts"

    /** Fired by the missed-dose alarm, after the escalation delay (D37). */
    const val ACTION_ALERT = "io.github.lgpy.familycare.action.DOSE_ALERT"

    /** Fired by "Check again" on a "couldn't check" alert. */
    const val ACTION_CHECK_AGAIN = "io.github.lgpy.familycare.action.DOSE_CHECK_AGAIN"

    /** Fired by the alarm of a review date (D41). */
    const val ACTION_REVIEW = "io.github.lgpy.familycare.action.MEDICINE_REVIEW"

    /** Fired by "Remind me tomorrow" on the review notification. */
    const val ACTION_REVIEW_LATER = "io.github.lgpy.familycare.action.MEDICINE_REVIEW_LATER"

    /** Fired by "Given ✓" on the notification. */
    const val ACTION_GIVE = "io.github.lgpy.familycare.action.DOSE_GIVE"

    /** Fired by "Snooze 15 min" on the notification. */
    const val ACTION_SNOOZE = "io.github.lgpy.familycare.action.DOSE_SNOOZE"

    /** Fired by the daily safety alarm and the system broadcasts. */
    const val ACTION_RESCHEDULE = "io.github.lgpy.familycare.action.RESCHEDULE_REMINDERS"

    const val EXTRA_PATIENT_ID = "patientId"
    const val EXTRA_PATIENT_NAME = "patientName"
    const val EXTRA_SCHEDULED_LOCAL = "scheduledLocal"
    const val EXTRA_INSTANT = "instant"
    const val EXTRA_SLOTS = "slots"

    /** Marks an action as coming from a missed-dose alert, not a reminder. */
    const val EXTRA_ALERT = "alert"
    const val EXTRA_PRIMARY_NAME = "primaryName"

    /** A snoozed alert: shown again although it was handled before. */
    const val EXTRA_AGAIN = "again"

    /**
     * Extra the app shell reads to open a screen from a notification: the
     * medication route of the dose slot (`patients/<id>/doses/<date_time>`).
     */
    const val EXTRA_ROUTE = "route"

    private const val SLOT_SEPARATOR = "\u001F"

    /** Encodes the group into the alarm intent's extras. */
    fun putGroup(intent: android.content.Intent, group: TimeSlotGroup, patientName: String): android.content.Intent =
        intent
            .putExtra(EXTRA_PATIENT_ID, group.patientId.value)
            .putExtra(EXTRA_PATIENT_NAME, patientName)
            .putExtra(EXTRA_SCHEDULED_LOCAL, group.scheduledLocal.toString())
            .putStringArrayListExtra(
                EXTRA_SLOTS,
                ArrayList(
                    group.slots.map { slot ->
                        listOf(
                            slot.regimenId.value,
                            slot.medicationId.value,
                            slot.scheduledLocal.toString(),
                            slot.instant.toEpochMilli().toString(),
                            slot.quantity.toPlainString(),
                        ).joinToString(SLOT_SEPARATOR)
                    },
                ),
            )

    /** The group an alarm/action intent carries, or null when it is malformed. */
    fun groupFrom(intent: android.content.Intent): TimeSlotGroup? {
        val patientId = intent.getStringExtra(EXTRA_PATIENT_ID) ?: return null
        val scheduledLocal = intent.getStringExtra(EXTRA_SCHEDULED_LOCAL) ?: return null
        val encoded = intent.getStringArrayListExtra(EXTRA_SLOTS) ?: return null
        val slots = encoded.mapNotNull { row ->
            val parts = row.split(SLOT_SEPARATOR)
            if (parts.size != 5) return@mapNotNull null
            val local = runCatching { LocalDateTime.parse(parts[2]) }.getOrNull()
                ?: return@mapNotNull null
            val instant = parts[3].toLongOrNull() ?: return@mapNotNull null
            val quantity = runCatching { BigDecimal(parts[4]) }.getOrNull()
                ?: return@mapNotNull null
            DoseSlot(
                regimenId = RegimenId(parts[0]),
                medicationId = MedicationId(parts[1]),
                scheduledLocal = local,
                instant = Instant.ofEpochMilli(instant),
                quantity = quantity,
            )
        }
        if (slots.isEmpty()) return null
        val groupLocal = runCatching { LocalDateTime.parse(scheduledLocal) }.getOrNull()
            ?: return null
        return TimeSlotGroup(
            patientId = PatientId(patientId),
            scheduledLocal = groupLocal,
            slots = slots,
        )
    }

    /** Encodes a missed-dose alert: the group plus who was reminded. */
    internal fun putNotice(intent: android.content.Intent, notice: MissedDoseNotice): android.content.Intent =
        putGroup(intent, notice.group, notice.patientName)
            .putExtra(EXTRA_ALERT, true)
            .putExtra(EXTRA_PRIMARY_NAME, notice.primaryName)

    /** The missed-dose alert [intent] carries, or null when it is not one. */
    internal fun noticeFrom(intent: android.content.Intent): MissedDoseNotice? {
        if (!intent.getBooleanExtra(EXTRA_ALERT, false)) return null
        return MissedDoseNotice(
            group = groupFrom(intent) ?: return null,
            patientName = patientNameFrom(intent).orEmpty(),
            primaryName = intent.getStringExtra(EXTRA_PRIMARY_NAME),
        )
    }

    /** The patient's display name carried for the private notification text. */
    fun patientNameFrom(intent: android.content.Intent): String? =
        intent.getStringExtra(EXTRA_PATIENT_NAME)

    /** The route that opens this group's dose-slot screen. */
    fun routeFor(group: TimeSlotGroup): String =
        "patients/${group.patientId.value}/doses/" +
            io.github.lgpy.familycare.feature.medications.MedicationsRoutes.encodeScheduledLocal(
                group.scheduledLocal,
            )
}
