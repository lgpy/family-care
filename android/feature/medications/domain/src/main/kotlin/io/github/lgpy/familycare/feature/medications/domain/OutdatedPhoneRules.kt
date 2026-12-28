package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.AppInstall
import io.github.lgpy.familycare.core.domain.circle.AppVersionRules
import io.github.lgpy.familycare.core.domain.circle.CircleMember
import io.github.lgpy.familycare.core.domain.circle.Patient
import java.time.LocalDate

/** A medicine and the oldest app version that can read its schedule. */
data class VersionNeed(val medication: Medication, val minAppVersion: Int)

/** Someone whose phone would miss reminders, and for which medicines. */
data class OutdatedPhone(val member: CircleMember, val medications: List<Medication>)

/**
 * Whose phones are too old for the schedules in use (D42).
 *
 * Only a phone that would miss a reminder or a missed-dose alert is listed:
 * being behind is not a problem by itself. A phone that never reported a
 * version is from before D42, so it is too old for any schedule that needs one.
 * The signed-in user is left out: this phone says for itself what it cannot
 * read.
 */
object OutdatedPhoneRules {

    fun outdatedPhones(
        needs: List<VersionNeed>,
        patients: List<Patient>,
        members: List<CircleMember>,
        installs: List<AppInstall>,
        today: LocalDate,
    ): List<OutdatedPhone> {
        val patientsById = patients.associateBy { it.id }
        return members.filterNot { it.isMe }.mapNotNull { member ->
            val version = AppVersionRules.furthestBehind(installs, member.userId, today)?.versionCode ?: 0
            val missed = needs.filter { need ->
                need.minAppVersion > version &&
                    patientsById[need.medication.patientId]?.let { patient ->
                        ReminderRouting.isTold(patient, need.medication, member.userId, member.role)
                    } == true
            }
            missed.takeIf { it.isNotEmpty() }?.let { OutdatedPhone(member, it.map(VersionNeed::medication)) }
        }
    }
}