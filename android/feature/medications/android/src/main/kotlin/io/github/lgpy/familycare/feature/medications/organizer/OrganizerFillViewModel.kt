package io.github.lgpy.familycare.feature.medications.organizer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.data.PillOrganizerRepository
import io.github.lgpy.familycare.feature.medications.data.StockRepository
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillRow
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillSection
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGrouping
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPlanning
import io.github.lgpy.familycare.feature.medications.domain.OrganizerRules
import io.github.lgpy.familycare.feature.medications.domain.OrganizerSource
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.ui.toUiError
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the fill screen (and its one-at-a-time step mode) shows. */
data class OrganizerFillUiState(
    val loaded: Boolean = false,
    val patientName: String? = null,
    val patientMissing: Boolean = false,
    val canWrite: Boolean = false,
    val organizer: PillOrganizer? = null,
    val from: LocalDate? = null,
    val plan: OrganizerFillPlan? = null,
    /** The rows of [plan] in the user's filling groups (D38). */
    val sections: List<OrganizerFillSection> = emptyList(),
    val checked: Set<OrganizerFillItem> = emptySet(),
    val stepMode: Boolean = false,
    val stepIndex: Int = 0,
    val markingFilled: Boolean = false,
    val filled: Boolean = false,
    val error: MedsUiError? = null,
) {

    /** The rows in the one-at-a-time walk: those with at least one dose actually placed. */
    val stepRows: List<OrganizerFillRow>
        get() = sections.flatMap { it.rows }.filter { it.plan.isFilled }

    val stepTotal: Int get() = stepRows.size

    val step: OrganizerFillRow? get() = stepRows.getOrNull(stepIndex)

    /** The group the current step is in. */
    val stepSection: OrganizerFillSection?
        get() = step?.let { current -> sections.firstOrNull { current in it.rows } }

    /** How many checklist rows are ticked. */
    val doneCount: Int get() = sections.sumOf { doneCount(it) }

    /** How many checklist rows there are. */
    val totalCount: Int get() = sections.sumOf { it.rows.size }

    /** How many rows of [section] are ticked. */
    fun doneCount(section: OrganizerFillSection): Int = section.rows.count { it.item in checked }
}

/**
 * The fill screen's state and actions (mockup screens 3 and 4, plus Idea 1
 * "One at a time"). The plan is recomputed from the patient's organizer, the
 * regimen versions and the tracked stock on hand; the selected fill range is
 * shifted by whole organizer spans with the arrows.
 *
 * The list and the walk follow the user's filling groups (D38), where a medicine
 * taken at two times of day is two rows.
 *
 * Checkbox state is local only (nothing is persisted per medicine), and is
 * ticked wholesale when the one-at-a-time walk finishes. "Organizer filled"
 * calls [PillOrganizerRepository.markFilled] with the plan's range.
 */
class OrganizerFillViewModel(
    private val patientId: String,
    private val pillOrganizerRepository: PillOrganizerRepository,
    private val medicationRepository: MedicationRepository,
    private val stockRepository: StockRepository,
    private val patientRepository: PatientRepository,
    private val careCircleRepository: CareCircleRepository,
    private val compartmentNames: (List<OrganizerCompartment>) -> List<String> =
        { compartments -> compartments.map { it.label.orEmpty() } },
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {

    private data class Local(
        val selectedFrom: LocalDate? = null,
        val checked: Set<OrganizerFillItem> = emptySet(),
        val stepMode: Boolean = false,
        val stepIndex: Int = 0,
        val markingFilled: Boolean = false,
        val filled: Boolean = false,
        val error: MedsUiError? = null,
    )

    private val local = MutableStateFlow(Local())

    private val patientIdValue: PatientId = PatientId(patientId)

    val uiState: StateFlow<OrganizerFillUiState> = combine(
        pillOrganizerRepository.observe(patientIdValue),
        medicationRepository.observe(patientIdValue),
        stockRepository.overviews,
        combine(
            careCircleRepository.myRole,
            patientRepository.observe(patientIdValue),
        ) { role, patient -> role to patient },
        local,
    ) { organizer, medications, overviews, rolePatient, state ->
        val (role, patient) = rolePatient
        val canWrite = patient != null && role.canWrite(patient)
        val at = now()
        val today = at.atZone(ZoneId.systemDefault()).toLocalDate()
        val from = state.selectedFrom ?: organizer?.let { OrganizerRules.defaultFillFrom(it, today) }
        val plan = if (organizer != null && from != null) {
            val stock = overviews
                .filter { it.item.medication.patientId == patientIdValue && it.tracked }
                .associate { it.medication.id to it.summary.stock }
            OrganizerPlanning.fillPlan(
                organizer = organizer,
                sources = medications.map { OrganizerSource(it.medication, it.regimens) },
                from = from,
                now = at,
                stock = stock,
                compartmentNames = compartmentNames(organizer.compartments),
            )
        } else {
            null
        }
        val sections = plan?.let(OrganizerGrouping::sections).orEmpty()
        val rows = sections.flatMap { it.rows }
        val items = rows.map { it.item }.toSet()
        val steps = rows.filter { it.plan.isFilled }
        val stepMode = state.stepMode && canWrite && steps.isNotEmpty()
        val stepIndex = if (stepMode) state.stepIndex.coerceIn(0, steps.lastIndex) else 0
        OrganizerFillUiState(
            loaded = true,
            patientName = patient?.displayName,
            patientMissing = patient == null,
            canWrite = canWrite,
            organizer = organizer,
            from = from,
            plan = plan,
            sections = sections,
            checked = state.checked intersect items,
            stepMode = stepMode,
            stepIndex = stepIndex,
            markingFilled = state.markingFilled,
            filled = state.filled,
            error = state.error,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = OrganizerFillUiState(),
    )

    /** Moves the fill range one whole organizer span back. */
    fun previousRange() = shiftRange(-1)

    /** Moves the fill range one whole organizer span forward. */
    fun nextRange() = shiftRange(1)

    private fun shiftRange(steps: Int) {
        val state = uiState.value
        val organizer = state.organizer ?: return
        val from = state.from ?: return
        val shifted = organizer.shiftFillStart(from, steps)
        local.update {
            it.copy(
                selectedFrom = shifted,
                checked = emptySet(),
                stepMode = false,
                stepIndex = 0,
                error = null,
            )
        }
    }

    /** Ticks or unticks one row of "Take out of the boxes" (writers only; local state). */
    fun toggleChecked(item: OrganizerFillItem) {
        if (!uiState.value.canWrite) return
        local.update { state ->
            state.copy(
                checked = if (item in state.checked) state.checked - item else state.checked + item,
            )
        }
    }

    /** Opens the one-at-a-time step mode at the first medicine. */
    fun startStepMode() {
        val state = uiState.value
        if (!state.loaded || !state.canWrite || state.stepRows.isEmpty()) return
        local.update { it.copy(stepMode = true, stepIndex = 0, error = null) }
    }

    /** Leaves the one-at-a-time step mode (the checklist keeps its current ticks). */
    fun exitStepMode() {
        local.update { it.copy(stepMode = false, stepIndex = 0) }
    }

    /** Back in the step walk: the previous medicine, or the checklist from the first. */
    fun stepBack() {
        val state = uiState.value
        if (!state.stepMode) return
        if (state.stepIndex <= 0) {
            local.update { it.copy(stepMode = false, stepIndex = 0) }
        } else {
            local.update { it.copy(stepIndex = state.stepIndex - 1) }
        }
    }

    /** Done, next medicine: advances, and after the last one returns with every row ticked. */
    fun stepDone() {
        val state = uiState.value
        if (!state.stepMode || !state.canWrite) return
        if (state.stepIndex >= state.stepRows.lastIndex) {
            val all = state.sections.flatMap { section -> section.rows.map { it.item } }.toSet()
            local.update {
                it.copy(stepMode = false, stepIndex = 0, checked = all)
            }
        } else {
            local.update { it.copy(stepIndex = state.stepIndex + 1) }
        }
    }

    /** Confirms the fill for the range the plan covers. */
    fun markFilled() {
        val state = uiState.value
        if (!state.canWrite || state.markingFilled || state.filled) return
        val plan = state.plan ?: return
        local.update { it.copy(markingFilled = true, error = null) }
        viewModelScope.launch {
            when (val result = pillOrganizerRepository.markFilled(patientIdValue, plan.from, plan.through)) {
                is MedsResult.Success -> local.update {
                    it.copy(markingFilled = false, filled = true, error = null)
                }
                is MedsResult.Failure -> local.update {
                    it.copy(
                        markingFilled = false,
                        filled = false,
                        error = result.error.toUiError(),
                    )
                }
            }
        }
    }

    /** Clears the filled flag once the screen has navigated back. */
    fun consumeFilled() {
        local.update { it.copy(filled = false) }
    }

    /** Clears a failed write's message. */
    fun clearError() {
        local.update { it.copy(error = null) }
    }
}
