package io.github.lgpy.familycare.feature.medications.dashboard

import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationWithRegimens
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.ReminderRouting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** The active medicines, and which of them only someone else looks after. */
internal data class RoutedMedicines(
    val all: List<MedicationWithRegimens>,
    /** Medicines [ReminderRouting.isOnlySomeoneElses] keeps off this phone's warnings. */
    val onlySomeoneElses: Set<MedicationId>,
)

/** A medicine whose patient has not loaded is kept: a warning is never dropped on missing data. */
internal fun routedMedicines(
    medicationRepository: MedicationRepository,
    patientRepository: PatientRepository,
    careCircleRepository: CareCircleRepository,
): Flow<RoutedMedicines> = combine(
    medicationRepository.activeMedications,
    patientRepository.patients,
    careCircleRepository.members,
) { medications, patients, members ->
    val myUserId = members.firstOrNull { it.isMe }?.userId
    val patientsById = patients.associateBy { it.id }
    RoutedMedicines(
        all = medications,
        onlySomeoneElses = medications
            .map { it.medication }
            .filter { medication ->
                patientsById[medication.patientId]?.let { patient ->
                    ReminderRouting.isOnlySomeoneElses(patient, medication, myUserId)
                } == true
            }
            .mapTo(mutableSetOf()) { it.id },
    )
}
