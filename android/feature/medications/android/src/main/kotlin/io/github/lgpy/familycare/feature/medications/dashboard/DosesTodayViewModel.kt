package io.github.lgpy.familycare.feature.medications.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.GivenBy
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.TodayDoseGroup
import io.github.lgpy.familycare.feature.medications.domain.DoseLogEntry
import io.github.lgpy.familycare.feature.medications.domain.DoseSlot
import io.github.lgpy.familycare.feature.medications.domain.DoseState
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.TimeSlotGroup
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.ui.uiError
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The one-line state of a dose group on Today. */
enum class DoseGroupState {
    UPCOMING,
    DUE,
    OVERDUE,
    MISSED,
    TAKEN,
    SKIPPED,

    /** Every slot is confirmed, but not all the same way (some taken, some skipped). */
    PARTLY,
}

/** Who recorded the confirmations of a group, resolved from the entry. */
data class GivenByUi(
    val name: String?,
    val isMe: Boolean,
    val someoneElse: Boolean,
)

/** One "Doses today" row: a patient's doses at one wall-clock time. */
data class DoseGroupUi(
    val group: TodayDoseGroup,
    val patientName: String,
    val state: DoseGroupState,
    val givenBy: GivenByUi?,
    val at: LocalTime?,
    /** How each medicine of the dose looks, in dose-slot order. */
    val pills: List<PillLook?>,
    /**
     * The group comes from the earlier-days source ([DoseLogRepository.recentDoses]),
     * which the repository decides per regimen zone, not by the phone's date.
     */
    val fromEarlierDay: Boolean = false,
) {

    val patientId: PatientId get() = group.patientId

    val scheduledLocal: LocalDateTime get() = group.scheduledLocal

    /** The wall-clock time, e.g. `08:00`. */
    val time: LocalTime get() = scheduledLocal.toLocalTime()

    val doseCount: Int get() = group.slots.size

    /** Every slot has a taken or skipped entry. */
    val allConfirmed: Boolean get() = group.allConfirmed

    /** The slots with no effective entry (given or skipped) yet. */
    val openSlots: List<DoseSlot>
        get() = group.statuses.filterNot { it.isConfirmed }.map { it.slot }

    /** How many doses are still open: what "Give" would record. */
    val openCount: Int get() = openSlots.size

    /** At least one slot already has an effective confirmation. */
    val hasConfirmation: Boolean get() = group.statuses.any { it.isConfirmed }

    /** The group confirmation target, from the data layer's view. */
    val timeSlotGroup: TimeSlotGroup
        get() = group.group
}

/**
 * The "Doses today" card: every active medication's slot for today, grouped per
 * patient and time, with the state the domain derived and a one-tap "Give ✓".
 *
 * Medicines only someone else looks after are left out, like everywhere else on
 * Today; the patient's page still has them.
 *
 * Group confirmation is a UI convenience: [DoseLogRepository.confirm] still
 * writes one entry per medication. A group that already has an effective
 * confirmation is not given again in one tap; the card asks first
 * ([DosesTodayUiState.warning]) because a second entry is a double dose
 * (docs/domain/medications.md "Double confirmation").
 *
 * A viewer sees the same rows without the button, and the repository refuses the
 * write anyway.
 *
 * [DosesTodayUiState.hasPatients] lets the card tell "no doses today" from the
 * first-run case where the circle has nobody in it yet: only then does the card
 * offer the Add patient call to action.
 */
class DosesTodayViewModel(
    private val doseLogRepository: DoseLogRepository,
    medicationRepository: MedicationRepository,
    careCircleRepository: CareCircleRepository,
    patientRepository: PatientRepository,
) : ViewModel() {

    private val local = MutableStateFlow(DosesTodayUiState())

    val uiState: StateFlow<DosesTodayUiState> = combine(
        local,
        doseLogRepository.dosesToday,
        routedMedicines(medicationRepository, patientRepository, careCircleRepository),
        combine(
            careCircleRepository.myRole,
            careCircleRepository.members,
        ) { role, members -> role to members },
        patientRepository.patients,
    ) { state, groups, routed, circle, patients ->
        val medications = routed.all
        val (role, members) = circle
        val patientNames = medications.associate { it.patient.patientId to it.patient.displayName }
        val memberNames = members.associate { it.userId to it.displayName }
        val myUserId = members.firstOrNull { it.isMe }?.userId
        val pillLooks = medications.associate { it.medication.id.value to it.medication.pillLook }
        state.copy(
            loaded = true,
            canWrite = role.canWrite,
            hasPatients = patients.isNotEmpty(),
            groups = groups.mapNotNull { it.without(routed.onlySomeoneElses) }.map { group ->
                group.toUi(
                    patientName = patientNames[group.patientId].orEmpty(),
                    memberNames = memberNames,
                    myUserId = myUserId,
                    pillLooks = pillLooks,
                )
            },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DosesTodayUiState(),
    )

    /** "Give ✓" for a whole group, or the double-confirmation warning first. */
    fun give(patientId: PatientId, scheduledLocal: LocalDateTime) {
        val group = uiState.value.groups.firstOrNull {
            it.patientId == patientId && it.scheduledLocal == scheduledLocal
        } ?: return
        if (uiState.value.saving) return
        if (group.allConfirmed) {
            local.update { it.copy(warning = group) }
            return
        }
        // Some slots confirmed, some open: only the open ones are written.
        save(group, onlyOpen = true)
    }

    /** The second tap of the double-confirmation dialog: writes another entry. */
    fun giveAnyway() {
        val group = uiState.value.warning ?: return
        local.update { it.copy(warning = null) }
        save(group, onlyOpen = false)
    }

    fun dismissWarning() {
        local.update { it.copy(warning = null) }
    }

    fun clearError() {
        local.update { it.copy(error = null) }
    }

    private fun save(group: DoseGroupUi, onlyOpen: Boolean) {
        val target = if (onlyOpen) {
            group.timeSlotGroup.copy(slots = group.openSlots)
        } else {
            group.timeSlotGroup
        }
        local.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val result = doseLogRepository.confirm(target, givenBy = GivenBy.Me)
            local.update { it.copy(saving = false, error = result.uiError()) }
        }
    }
}

/** What the card shows: rows, whether the button exists, and dialog state. */
data class DosesTodayUiState(
    val groups: List<DoseGroupUi> = emptyList(),
    val canWrite: Boolean = false,
    val loaded: Boolean = false,
    /** Whether the circle has any active patient, so the card can offer Add patient. */
    val hasPatients: Boolean = false,
    val saving: Boolean = false,
    /** A group whose doses were already confirmed; the dialog is showing. */
    val warning: DoseGroupUi? = null,
    val error: MedsUiError? = null,
) {

    /** The groups the timeline draws: the attention card above already has the late ones. */
    val timelineGroups: List<DoseGroupUi>
        get() = groups.filterNot { it.state == DoseGroupState.OVERDUE || it.state == DoseGroupState.MISSED }

    /** Everyone's doses at [time] were given, counting the late ones the timeline leaves out. */
    fun allGivenAt(time: LocalTime): Boolean =
        groups.filter { it.time == time }.all { it.state == DoseGroupState.TAKEN }
}

/** The group without the medicines in [others], or null when nothing is left. */
private fun TodayDoseGroup.without(others: Set<MedicationId>): TodayDoseGroup? =
    TodayDoseGroup(
        group = group.copy(slots = slots.filterNot { it.medicationId in others }),
        statuses = statuses.filterNot { it.slot.medicationId in others },
    ).takeIf { it.slots.isNotEmpty() }

/** Translates one domain group into what the card draws. */
internal fun TodayDoseGroup.toUi(
    patientName: String,
    memberNames: Map<String, String?>,
    myUserId: String?,
    pillLooks: Map<String, PillLook?> = emptyMap(),
    fromEarlierDay: Boolean = false,
): DoseGroupUi {
    val latest = statuses.flatMap { it.effectiveEntries }.maxByOrNull { it.actualAt }
    return DoseGroupUi(
        group = this,
        patientName = patientName,
        state = aggregateState(statuses.map { it.state }),
        givenBy = latest?.toGivenByUi(memberNames, myUserId),
        at = latest?.actualAt?.atZone(ZoneId.systemDefault())?.toLocalTime(),
        pills = slots.map { slot -> pillLooks[slot.medicationId.value] },
        fromEarlierDay = fromEarlierDay,
    )
}

/**
 * The most urgent state of the group: missed beats overdue beats due beats
 * upcoming, and an unconfirmed slot hides the taken ones (there is still
 * something to do).
 */
private fun aggregateState(states: List<DoseState>): DoseGroupState {
    if (states.isEmpty()) return DoseGroupState.UPCOMING
    val live = states.filterNot { it == DoseState.TAKEN || it == DoseState.SKIPPED }
    if (live.isEmpty()) {
        return when {
            states.all { it == DoseState.TAKEN } -> DoseGroupState.TAKEN
            states.all { it == DoseState.SKIPPED } -> DoseGroupState.SKIPPED
            else -> DoseGroupState.PARTLY
        }
    }
    return when {
        DoseState.MISSED in live -> DoseGroupState.MISSED
        DoseState.OVERDUE in live -> DoseGroupState.OVERDUE
        DoseState.DUE in live -> DoseGroupState.DUE
        else -> DoseGroupState.UPCOMING
    }
}

private fun DoseLogEntry.toGivenByUi(
    memberNames: Map<String, String?>,
    myUserId: String?,
): GivenByUi {
    if (givenByOther) {
        return GivenByUi(name = givenByName, isMe = false, someoneElse = true)
    }
    val userId = givenByUserId
    return GivenByUi(
        name = userId?.let { memberNames[it] },
        isMe = userId != null && userId == myUserId,
        someoneElse = false,
    )
}
