package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.Patient
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy

/**
 * Who should be reminded on **this** phone (docs/domain/care-circle.md
 * "Reminder routing", D7/D11).
 *
 * This decides which local alarms to schedule: the reminder itself
 * ([shouldRemindOnThisDevice]) and the later missed-dose alert
 * ([shouldAlertOnThisDevice], D37).
 * A medication may override the patient's policy and primary caregiver, so the
 * *effective* values are computed first: the medication's override when set,
 * otherwise the patient's setting.
 *
 * Rules:
 * - [ReminderPolicy.PRIMARY_WITH_ESCALATION]: only the effective primary
 *   caregiver's phone reminds. A null primary means **nobody**.
 *   The app flags such a patient elsewhere (D24); the scheduler must not send a
 *   reminder to every caregiver instead.
 * - [ReminderPolicy.PRIMARY_ONLY]: only the effective primary caregiver's phone
 *   reminds, and a null primary means nobody, so the app flags the patient elsewhere (D24).
 * - [ReminderPolicy.ALL_CAREGIVERS]: every owner or caregiver is reminded; the
 *   first confirmation wins and clears the others (`DoseLogRepository`).
 * - [ReminderPolicy.ROTA]: not built; treat it as "nobody locally" so a future
 *   server value cannot start spamming every phone.
 * - A viewer (or a user with no role / not signed in) is never reminded.
 *
 * Pure Kotlin so the rule is unit-tested without Android (D22).
 */
object ReminderRouting {

    /** The policy that actually applies to [medication]. */
    fun effectivePolicy(patient: Patient, medication: Medication): ReminderPolicy =
        medication.reminderPolicy ?: patient.reminderPolicy

    /** The primary caregiver that actually applies to [medication]. */
    fun effectivePrimaryCaregiverId(
        patient: Patient,
        medication: Medication,
    ): String? = medication.primaryCaregiverId ?: patient.primaryCaregiverId

    /**
     * Whether this phone should schedule reminders for [medication] of
     * [patient].
     *
     * @param myUserId `auth.users.id` of the signed-in user, or null when signed out.
     * @param myRole the signed-in user's role in the patient's circle, or null
     *   when they are not a member.
     */
    fun shouldRemindOnThisDevice(
        patient: Patient,
        medication: Medication,
        myUserId: String?,
        myRole: MemberRole?,
    ): Boolean {
        if (myUserId == null) return false
        if (!canBeReminded(myRole)) return false

        return when (effectivePolicy(patient, medication)) {
            ReminderPolicy.PRIMARY_WITH_ESCALATION ->
                effectivePrimaryCaregiverId(patient, medication) == myUserId

            ReminderPolicy.PRIMARY_ONLY ->
                effectivePrimaryCaregiverId(patient, medication) == myUserId

            ReminderPolicy.ALL_CAREGIVERS -> true

            // Modelled in the core but not built: schedule nothing locally.
            ReminderPolicy.ROTA -> false
        }
    }

    /**
     * Whether this phone checks for a missed dose of [medication] after the
     * escalation delay (D37): owners and caregivers other than the effective
     * primary, under [ReminderPolicy.PRIMARY_WITH_ESCALATION] only. With no
     * primary (D24) every caregiver is alerted, because nobody was reminded.
     */
    fun shouldAlertOnThisDevice(
        patient: Patient,
        medication: Medication,
        myUserId: String?,
        myRole: MemberRole?,
    ): Boolean = myUserId != null &&
        canBeReminded(myRole) &&
        effectivePolicy(patient, medication) == ReminderPolicy.PRIMARY_WITH_ESCALATION &&
        effectivePrimaryCaregiverId(patient, medication) != myUserId

    /**
     * Whether [medication] is someone else's alone: [ReminderPolicy.PRIMARY_ONLY]
     * with another person as the effective primary. Today's attention card and
     * the missed-doses list leave it out, as reminders and alerts already do.
     * With no primary nobody is looking after it, so it is not left out.
     */
    fun isOnlySomeoneElses(
        patient: Patient,
        medication: Medication,
        myUserId: String?,
    ): Boolean {
        val primary = effectivePrimaryCaregiverId(patient, medication)
        return myUserId != null &&
            effectivePolicy(patient, medication) == ReminderPolicy.PRIMARY_ONLY &&
            primary != null &&
            primary != myUserId
    }

    /** Whether [userId]'s phone says anything about [medication]: the reminder or the later alert. */
    fun isTold(patient: Patient, medication: Medication, userId: String?, role: MemberRole?): Boolean =
        shouldRemindOnThisDevice(patient, medication, userId, role) ||
            shouldAlertOnThisDevice(patient, medication, userId, role)

    /** Owners and caregivers can act; viewers are read-only and never reminded. */
    fun canBeReminded(role: MemberRole?): Boolean =
        role == MemberRole.OWNER || role == MemberRole.CAREGIVER
}
