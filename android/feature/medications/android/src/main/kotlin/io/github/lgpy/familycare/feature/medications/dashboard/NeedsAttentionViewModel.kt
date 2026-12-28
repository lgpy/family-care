package io.github.lgpy.familycare.feature.medications.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.GivenBy
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.RECENT_DOSE_DAYS
import io.github.lgpy.familycare.feature.medications.data.TodayDoseGroup
import io.github.lgpy.familycare.feature.medications.domain.DoseState
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.ReviewRules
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
 * The "Needs attention" card (docs/ux/screens.md §1, docs/domain/medications.md):
 * overdue and missed dose groups of the circle, ordered above "Doses today".
 *
 * Missed groups of the [RECENT_DOSE_DAYS] days before today are not rows of
 * their own: [NeedsAttentionUiState.missedEarlier] becomes one summary row that
 * opens the missed-doses list.
 *
 * Its rows come from two sources: today's groups ([DoseLogRepository.dosesToday],
 * kept when OVERDUE or MISSED) and the earlier-day groups of
 * [DoseLogRepository.recentDoses] that are late but not yet missed (marked
 * [DoseGroupUi.fromEarlierDay]). Both use the same group-confirm write, which
 * writes only the open slots. Medicines only someone else looks after
 * ([routedMedicines]) are left out. A group that is
 * still unconfirmed cannot already have a confirmation, but the same
 * double-confirmation guard is kept so a sync arriving between the tap and the
 * save cannot cause a second entry.
 */
class NeedsAttentionViewModel(
    private val doseLogRepository: DoseLogRepository,
    medicationRepository: MedicationRepository,
    careCircleRepository: CareCircleRepository,
    patientRepository: PatientRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {

    private val local = MutableStateFlow(NeedsAttentionUiState())

    private val groupsFlow = combine(
        doseLogRepository.dosesToday,
        doseLogRepository.recentDoses,
    ) { today, recent -> today to recent }

    val uiState: StateFlow<NeedsAttentionUiState> = combine(
        local,
        groupsFlow,
        routedMedicines(medicationRepository, patientRepository, careCircleRepository),
        careCircleRepository.myRole,
        careCircleRepository.members,
    ) { state, (groups, recent), routed, role, members ->
        val medications = routed.all
        val others = routed.onlySomeoneElses
        val patientNames = medications.associate { it.patient.patientId to it.patient.displayName }
        val memberNames = members.associate { it.userId to it.displayName }
        val myUserId = members.firstOrNull { it.isMe }?.userId
        val pillLooks = medications.associate { it.medication.id.value to it.medication.pillLook }
        state.copy(
            loaded = true,
            canWrite = role.canWrite,
            // Earlier-day groups that are late but not yet missed (a 23:00 dose
            // after midnight) come first; once missed they are counted by
            // [missedEarlier] below. Today's groups keep the overdue/missed rule.
            groups = recent
                .filter { group -> group.isLateNotMissed() && group.hasOpenDoseOutside(others) }
                .map { group ->
                    group.toUi(
                        patientName = patientNames[group.patientId].orEmpty(),
                        memberNames = memberNames,
                        myUserId = myUserId,
                        pillLooks = pillLooks,
                        fromEarlierDay = true,
                    )
                } + groups
                .filter { group -> group.hasOpenDoseOutside(others) }
                .map { group ->
                    group.toUi(
                        patientName = patientNames[group.patientId].orEmpty(),
                        memberNames = memberNames,
                        myUserId = myUserId,
                        pillLooks = pillLooks,
                    )
                }
                .filter { group ->
                    group.state == DoseGroupState.OVERDUE || group.state == DoseGroupState.MISSED
                },
            missedEarlier = recent
                .filter { group ->
                    group.statuses.any { it.state == DoseState.MISSED && it.slot.medicationId !in others }
                }
                .map { group ->
                    MissedEarlier(
                        patientId = group.patientId,
                        patientName = patientNames[group.patientId].orEmpty(),
                        doseCount = group.statuses.count {
                            it.state == DoseState.MISSED && it.slot.medicationId !in others
                        },
                    )
                },
            reviews = if (role.canWrite) {
                medications
                    .filter { it.id !in others && !it.scheduleUnreadable && ReviewRules.isDue(it.medication, today()) }
                    .map {
                        ReviewLine(
                            patientId = it.patient.patientId,
                            patientName = it.patient.displayName,
                            medicationId = it.id,
                            medicine = listOfNotNull(it.medication.name, it.medication.strength).joinToString(" "),
                        )
                    }
            } else {
                emptyList()
            },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NeedsAttentionUiState(),
    )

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

/**
 * An earlier-day group the card still offers: at least one slot has no
 * effective entry and none is MISSED. Every earlier-day group is past its
 * scheduled time, so its open slots count whether the domain says DUE (the
 * escalation delay has not passed) or OVERDUE.
 */
private fun TodayDoseGroup.isLateNotMissed(): Boolean =
    statuses.none { it.state == DoseState.MISSED } &&
        statuses.any { !it.isConfirmed }

/** Whether a dose still to confirm is of a medicine not in [others]. */
internal fun TodayDoseGroup.hasOpenDoseOutside(others: Set<MedicationId>): Boolean =
    statuses.any { !it.isConfirmed && it.slot.medicationId !in others }

/** What the card shows: overdue/missed groups and dialog state. */
data class NeedsAttentionUiState(
    val groups: List<DoseGroupUi> = emptyList(),
    val canWrite: Boolean = false,
    val loaded: Boolean = false,
    val saving: Boolean = false,
    val warning: DoseGroupUi? = null,
    val error: MedsUiError? = null,
    /** One entry per missed group of the days before today, newest day first. */
    val missedEarlier: List<MissedEarlier> = emptyList(),
    /** Medicines whose review date has come (D41). */
    val reviews: List<ReviewLine> = emptyList(),
)

/** A medicine to keep going with or stop, for someone who may choose. */
data class ReviewLine(
    val patientId: PatientId,
    val patientName: String,
    val medicationId: MedicationId,
    val medicine: String,
)

/** A missed group of an earlier day, as far as the summary row needs it. */
data class MissedEarlier(
    val patientId: PatientId,
    val patientName: String,
    /** The missed medicines in it. */
    val doseCount: Int = 1,
)
