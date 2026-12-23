package io.github.lgpy.familycare.feature.medications.organizer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.PillOrganizerRepository
import io.github.lgpy.familycare.feature.medications.data.StockRepository
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillSection
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGrouping
import io.github.lgpy.familycare.feature.medications.domain.OrganizerMedicationPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPlanning
import io.github.lgpy.familycare.feature.medications.domain.OrganizerRules
import io.github.lgpy.familycare.feature.medications.domain.OrganizerSource
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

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
    val stepMode: Boolean = false,
    val stepIndex: Int = 0,
) {

    /**
     * The one-at-a-time walk: each medicine once, where the groups first have
     * it, with everything it needs placed. Medicines with no dose to place are
     * left out.
     */
    val steps: List<OrganizerMedicationPlan>
        get() {
            val plans = plan?.medications.orEmpty().associateBy { it.medication.id }
            return sections.flatMap { it.rows }
                .map { it.item.medicationId }
                .distinct()
                .mapNotNull(plans::get)
                .filter { it.isFilled }
        }

    val step: OrganizerMedicationPlan? get() = steps.getOrNull(stepIndex)

    /** The groups the current step's medicine is in. */
    val stepSections: List<OrganizerFillSection>
        get() = step?.let { current ->
            sections.filter { section ->
                section.rows.any { it.item.medicationId == current.medication.id && it.plan.isFilled }
            }
        }.orEmpty()
}

/**
 * The fill screen's state and actions (mockup screens 3 and 4, plus Idea 1
 * "One at a time"). The plan is recomputed from the patient's organizer, the
 * regimen versions and the tracked stock on hand; the selected fill range is
 * shifted by whole organizer spans with the arrows.
 *
 * The list and the walk follow the user's filling groups (D38). In the list a
 * medicine taken at two times of day is two rows; in the walk it is one step.
 *
 * It is only a guide (D39): nothing here is saved.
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
        val stepMode: Boolean = false,
        val stepIndex: Int = 0,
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
        OrganizerFillUiState(
            loaded = true,
            patientName = patient?.displayName,
            patientMissing = patient == null,
            canWrite = canWrite,
            organizer = organizer,
            from = from,
            plan = plan,
            sections = sections,
        ).let { shown ->
            val stepMode = state.stepMode && canWrite && shown.steps.isNotEmpty()
            shown.copy(
                stepMode = stepMode,
                stepIndex = if (stepMode) state.stepIndex.coerceIn(0, shown.steps.lastIndex) else 0,
            )
        }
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
                stepMode = false,
                stepIndex = 0,
            )
        }
    }

    /** Opens the one-at-a-time step mode at the first medicine. */
    fun startStepMode() {
        val state = uiState.value
        if (!state.loaded || !state.canWrite || state.steps.isEmpty()) return
        local.update { it.copy(stepMode = true, stepIndex = 0) }
    }

    /** Leaves the one-at-a-time step mode. */
    fun exitStepMode() {
        local.update { it.copy(stepMode = false, stepIndex = 0) }
    }

    /** Back in the step walk: the previous medicine, or the overview from the first. */
    fun stepBack() {
        val state = uiState.value
        if (!state.stepMode) return
        if (state.stepIndex <= 0) {
            local.update { it.copy(stepMode = false, stepIndex = 0) }
        } else {
            local.update { it.copy(stepIndex = state.stepIndex - 1) }
        }
    }

    /** Next medicine; after the last one, back to the overview to check the box against. */
    fun nextStep() {
        val state = uiState.value
        if (!state.stepMode) return
        if (state.stepIndex >= state.steps.lastIndex) {
            exitStepMode()
        } else {
            local.update { it.copy(stepIndex = state.stepIndex + 1) }
        }
    }
}
