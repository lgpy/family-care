package io.github.lgpy.familycare.feature.medications.missed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.dashboard.DoseGroupUi
import io.github.lgpy.familycare.feature.medications.dashboard.routedMedicines
import io.github.lgpy.familycare.feature.medications.dashboard.toUi
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.RECENT_DOSE_DAYS
import io.github.lgpy.familycare.feature.medications.data.TodayDoseGroup
import io.github.lgpy.familycare.feature.medications.domain.DoseSlot
import io.github.lgpy.familycare.feature.medications.domain.DoseState
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.SkipReason
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.ui.uiError
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The missed-doses list (docs/ux/screens.md §2): dose groups of the
 * [RECENT_DOSE_DAYS] days before today that nobody confirmed, so a caregiver who
 * forgot to tap "Give" can still record them. Medicines only someone else looks
 * after ([routedMedicines]) are left out.
 *
 * "All given" records every still-open slot of the group at its scheduled time:
 * "now" would place it after a stock count made since, and stock would subtract
 * it twice. "None given" records them as skipped; there is no reason to pick, so
 * it is stored as [SkipReason.OTHER], the same value the dose-slot screen uses
 * for an unanswered skip. Anything in between is marked on that screen.
 *
 * A group the caregiver acted on stays on the list, folded to its result, until
 * the screen closes, so a tap never makes a card jump away under the finger.
 */
class MissedDosesViewModel(
    private val doseLogRepository: DoseLogRepository,
    medicationRepository: MedicationRepository,
    careCircleRepository: CareCircleRepository,
    patientRepository: PatientRepository,
) : ViewModel() {

    private val local = MutableStateFlow(Local())

    val uiState: StateFlow<MissedDosesUiState> = combine(
        local,
        doseLogRepository.recentDoses,
        routedMedicines(medicationRepository, patientRepository, careCircleRepository),
        careCircleRepository.myRole,
        careCircleRepository.members,
    ) { state, groups, routed, role, members ->
        val medications = routed.all
        val patientNames = medications.associate { it.patient.patientId to it.patient.displayName }
        val memberNames = members.associate { it.userId to it.displayName }
        val myUserId = members.firstOrNull { it.isMe }?.userId
        val pillLooks = medications.associate { it.medication.id.value to it.medication.pillLook }
        val shown = groups
            .filter { group -> group.isMissed(except = routed.onlySomeoneElses) || group.key() in state.touched }
            .map { group ->
                MissedGroupUi(
                    dose = group.toUi(
                        patientName = patientNames[group.patientId].orEmpty(),
                        memberNames = memberNames,
                        myUserId = myUserId,
                        pillLooks = pillLooks,
                    ),
                    open = group.isMissed(),
                )
            }
        MissedDosesUiState(
            loaded = true,
            canWrite = role.canWrite,
            days = shown
                .groupBy { it.dose.scheduledLocal.toLocalDate() }
                .map { (date, dayGroups) -> MissedDay(date = date, groups = dayGroups) },
            clearable = groups
                .flatMap { it.statuses }
                .filter { it.state == DoseState.MISSED && it.slot.medicationId !in routed.onlySomeoneElses }
                .map { it.slot },
            saving = state.saving,
            error = state.error,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MissedDosesUiState(),
    )

    /** Opened by name: keeps the card on the list for when it is recorded there. */
    fun onOpened(patientId: PatientId, scheduledLocal: LocalDateTime) {
        local.update { it.copy(touched = it.touched + (patientId to scheduledLocal)) }
    }

    /** "All given": every still-open slot, at the scheduled time. */
    fun onGiven(patientId: PatientId, scheduledLocal: LocalDateTime) =
        record(patientId, scheduledLocal, given = true)

    /** "None given": every still-open slot of the group becomes a skipped entry. */
    fun onNotGiven(patientId: PatientId, scheduledLocal: LocalDateTime) =
        record(patientId, scheduledLocal, given = false)

    private fun record(patientId: PatientId, scheduledLocal: LocalDateTime, given: Boolean) {
        val state = uiState.value
        if (!state.canWrite || state.saving) return
        val dose = state.days
            .flatMap { it.groups }
            .firstOrNull { it.dose.patientId == patientId && it.dose.scheduledLocal == scheduledLocal }
            ?.takeIf { it.open }
            ?.dose
            ?: return
        val open = dose.openSlots
        if (open.isEmpty()) return

        local.update {
            it.copy(touched = it.touched + (patientId to scheduledLocal), saving = true, error = null)
        }
        viewModelScope.launch {
            val result = doseLogRepository.confirm(
                group = dose.timeSlotGroup.copy(slots = open),
                skipped = if (given) emptyMap() else open.associate { it.slotId to SkipReason.OTHER },
                actualAt = open.first().instant,
            )
            local.update { it.copy(saving = false, error = result.uiError()) }
        }
    }
    /**
     * "Clear all": takes every missed dose on the list off it, for everyone,
     * without saying whether it was given. Stock does not change (D40).
     */
    fun clearAll() {
        val state = uiState.value
        if (!state.canWrite || state.saving || state.clearable.isEmpty()) return

        val open = state.days.flatMap { it.groups }.filter { it.open }
            .map { it.dose.patientId to it.dose.scheduledLocal }
            .toSet()
        // A cleared group leaves the list even when it was opened before.
        local.update { it.copy(touched = it.touched - open, saving = true, error = null) }
        viewModelScope.launch {
            val result = doseLogRepository.clearMissed(state.clearable)
            local.update { it.copy(saving = false, error = result.uiError()) }
        }
    }

    fun clearError() {
        local.update { it.copy(error = null) }
    }

    private data class Local(
        val touched: Set<Pair<PatientId, LocalDateTime>> = emptySet(),
        val saving: Boolean = false,
        val error: MedsUiError? = null,
    )
}

private fun TodayDoseGroup.isMissed(except: Set<MedicationId> = emptySet()): Boolean =
    statuses.any { it.state == DoseState.MISSED && it.slot.medicationId !in except }

private fun TodayDoseGroup.key(): Pair<PatientId, LocalDateTime> = patientId to scheduledLocal

/** What the list shows: the days with something missed, newest first. */
data class MissedDosesUiState(
    val loaded: Boolean = false,
    val canWrite: Boolean = false,
    val days: List<MissedDay> = emptyList(),
    /** Every missed dose on the list: what "Clear all" clears. */
    val clearable: List<DoseSlot> = emptyList(),
    val saving: Boolean = false,
    val error: MedsUiError? = null,
)

/** One day's groups, oldest time first. */
data class MissedDay(
    val date: LocalDate,
    val groups: List<MissedGroupUi>,
)

/**
 * One patient's doses at one time. [open] is false once every slot was
 * recorded; the card then folds to "given" or "not given".
 */
data class MissedGroupUi(
    val dose: DoseGroupUi,
    val open: Boolean,
)
