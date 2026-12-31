package io.github.lgpy.familycare.feature.medications.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.AppInstallRepository
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.OutdatedPhoneRules
import io.github.lgpy.familycare.feature.medications.domain.ReminderRouting
import io.github.lgpy.familycare.feature.medications.domain.VersionNeed
import java.time.LocalDate
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * What an out-of-date app would miss (D42): the medicines this phone cannot
 * read, and the other people whose phones cannot read a schedule in use.
 *
 * Medicines only someone else looks after are left out, like everywhere else on
 * Today. When it is not known who looks after an unreadable medicine, it is
 * shown: a warning is never dropped on missing data.
 */
class AppVersionsViewModel(
    medicationRepository: MedicationRepository,
    patientRepository: PatientRepository,
    careCircleRepository: CareCircleRepository,
    appInstallRepository: AppInstallRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {

    val uiState: StateFlow<AppVersionsUiState> = combine(
        medicationRepository.unreadableMedicines,
        medicationRepository.activeMedications,
        patientRepository.patients,
        careCircleRepository.members,
        appInstallRepository.installs,
    ) { unreadable, active, patients, members, installs ->
        val patientsById = patients.associateBy { it.id }
        val me = members.firstOrNull { it.isMe }
        val day = today()

        val lines = unreadable.mapNotNull { item ->
            val patient = patientsById[item.patientId]
            val medication = item.medication
            val known = patient != null && medication != null
            if (known && ReminderRouting.isOnlySomeoneElses(patient, medication, me?.userId)) {
                return@mapNotNull null
            }
            UnreadableLine(
                medicationId = item.id,
                patientId = item.patientId,
                medicine = MedicineOf(title(item.name, item.strength), item.patientName),
                canOpen = medication != null,
                wouldRemindMe = me != null && ReminderRouting.canBeReminded(me.role) &&
                    (!known || ReminderRouting.isTold(patient, medication, me.userId, me.role)),
            )
        }

        AppVersionsUiState(
            unreadable = lines,
            outdatedPhones = OutdatedPhoneRules.outdatedPhones(
                needs = active.map { VersionNeed(it.medication, it.minAppVersion(day)) },
                patients = patients,
                members = members,
                installs = installs,
                today = day,
            ).map { phone ->
                OutdatedPhoneLine(
                    name = phone.member.displayName,
                    medicines = phone.medications.map { medication ->
                        MedicineOf(
                            medicine = title(medication),
                            patientName = patientsById[medication.patientId]?.displayName.orEmpty(),
                        )
                    },
                )
            },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppVersionsUiState(),
    )

    private fun title(medication: Medication) = title(medication.name, medication.strength)

    private fun title(name: String, strength: String?) = listOfNotNull(name, strength).joinToString(" ")
}

/** What Today says about app versions. */
data class AppVersionsUiState(
    /** Medicines whose schedule this phone cannot read. */
    val unreadable: List<UnreadableLine> = emptyList(),
    /** Other people whose phones would miss a reminder. */
    val outdatedPhones: List<OutdatedPhoneLine> = emptyList(),
) {
    /** The medicines this phone would otherwise remind its user about. */
    val notReminded: List<MedicineOf> get() = unreadable.filter { it.wouldRemindMe }.map { it.medicine }
}

/** "Medicine E (Rosa)". */
data class MedicineOf(val medicine: String, val patientName: String)

data class UnreadableLine(
    val medicationId: MedicationId,
    val patientId: PatientId,
    val medicine: MedicineOf,
    /** False when not even the medicine itself can be read, so it has no page. */
    val canOpen: Boolean,
    val wouldRemindMe: Boolean,
)

data class OutdatedPhoneLine(
    /** Null while the person's profile has not synced. */
    val name: String?,
    val medicines: List<MedicineOf>,
)