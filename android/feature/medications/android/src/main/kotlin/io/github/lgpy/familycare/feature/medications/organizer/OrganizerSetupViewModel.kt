package io.github.lgpy.familycare.feature.medications.organizer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationWithRegimens
import io.github.lgpy.familycare.feature.medications.data.MedsError
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.data.PillOrganizerRepository
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.domain.OrganizerRules
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.ui.toUiError
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the pill organizer setup screen shows (mockup screen 2). */
data class OrganizerSetupUiState(
    val loaded: Boolean = false,
    val patientName: String? = null,
    val patientMissing: Boolean = false,
    val canWrite: Boolean = false,
    /** The number-of-days field's raw text; [days] and [daysInvalid] come from it. */
    val daysInput: String = OrganizerPreset.WEEK_4_A_DAY.days.toString(),
    /** Days parsed from [daysInput], or 0 while [daysInvalid]. */
    val days: Int = OrganizerPreset.WEEK_4_A_DAY.days,
    /** True when [daysInput] is not a number from 1 to 31. */
    val daysInvalid: Boolean = false,
    val compartments: List<OrganizerCompartment> =
        OrganizerPreset.WEEK_4_A_DAY.defaultCompartments(),
    val weekStart: DayOfWeek = DayOfWeek.MONDAY,
    val filledFrom: LocalDate? = null,
    val filledThrough: LocalDate? = null,
    val filledAt: Instant? = null,
    val filledBy: String? = null,
    val hasExistingOrganizer: Boolean = false,
    /** Dose times of the patient's current regimens that land in each compartment index. */
    val doseTimesByCompartment: Map<Int, List<LocalTime>> = emptyMap(),
    val keptOut: List<io.github.lgpy.familycare.feature.medications.domain.Medication> = emptyList(),
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: MedsUiError? = null,
    val validationErrors: Set<MedicationField> = emptySet(),
)

/**
 * The setup screen's state: the organizer's preset, editable compartments and
 * week start, plus the patient's dose times per compartment and the medicines
 * kept out of the organizer.
 *
 * Like the other medications view models, the repository is the writer: the
 * screen edits a local draft and Save writes it through [PillOrganizerRepository],
 * preserving the last fill stamp so renaming a compartment does not forget when
 * the organizer was last filled.
 */
class OrganizerSetupViewModel(
    private val patientId: String,
    private val pillOrganizerRepository: PillOrganizerRepository,
    private val medicationRepository: MedicationRepository,
    private val patientRepository: PatientRepository,
    private val careCircleRepository: CareCircleRepository,
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {

    /** What the screen shows while the organizer is loaded; also the seed of the first edit. */
    private data class Draft(
        val loaded: Boolean = false,
        val daysInput: String = OrganizerPreset.WEEK_4_A_DAY.days.toString(),
        val compartments: List<OrganizerCompartment> =
            OrganizerPreset.WEEK_4_A_DAY.defaultCompartments(),
        val weekStart: DayOfWeek = DayOfWeek.MONDAY,
        val filledFrom: LocalDate? = null,
        val filledThrough: LocalDate? = null,
        val filledAt: Instant? = null,
        val filledBy: String? = null,
        val hasExistingOrganizer: Boolean = false,
        val saving: Boolean = false,
        val saved: Boolean = false,
        val error: MedsUiError? = null,
        val validationErrors: Set<MedicationField> = emptySet(),
    )

    private val draft = MutableStateFlow(Draft())

    /**
     * Applies [transform] to the draft, first seeding it from the state the
     * repository currently shows so edits made before the first save build on
     * the saved organizer (or the new-organizer default).
     */
    private fun edit(transform: (Draft) -> Draft) {
        val visible = uiState.value
        draft.update { current ->
            val base = if (current.loaded) {
                current
            } else {
                Draft(
                    loaded = true,
                    daysInput = visible.daysInput,
                    compartments = visible.compartments,
                    weekStart = visible.weekStart,
                    filledFrom = visible.filledFrom,
                    filledThrough = visible.filledThrough,
                    filledAt = visible.filledAt,
                    filledBy = visible.filledBy,
                    hasExistingOrganizer = visible.hasExistingOrganizer,
                    saving = visible.saving,
                    saved = visible.saved,
                    error = visible.error,
                    validationErrors = visible.validationErrors,
                )
            }
            transform(base)
        }
    }

    val uiState: StateFlow<OrganizerSetupUiState> = combine(
        pillOrganizerRepository.observe(PatientId(patientId)),
        medicationRepository.observe(PatientId(patientId)),
        patientRepository.observe(PatientId(patientId)),
        careCircleRepository.myRole,
        draft,
    ) { organizer, medications, patient, role, local ->
        val initial = if (!local.loaded) {
            if (organizer != null) {
                local.copy(
                    loaded = true,
                    daysInput = organizer.days.toString(),
                    compartments = organizer.compartments,
                    weekStart = organizer.weekStart,
                    filledFrom = organizer.filledFrom,
                    filledThrough = organizer.filledThrough,
                    filledAt = organizer.filledAt,
                    filledBy = organizer.filledBy,
                    hasExistingOrganizer = true,
                )
            } else {
                local.copy(
                    loaded = true,
                    daysInput = OrganizerPreset.WEEK_4_A_DAY.days.toString(),
                    compartments = OrganizerPreset.WEEK_4_A_DAY.defaultCompartments(),
                    weekStart = DayOfWeek.MONDAY,
                    filledFrom = null,
                    filledThrough = null,
                    filledAt = null,
                    filledBy = null,
                    hasExistingOrganizer = false,
                )
            }
        } else {
            local
        }
        val at = now()
        val active = medications.filterNot { it.medication.isStoppedAt(at) }
        val keptOut = active
            .map { it.medication }
            .filterNot { it.form.isOrganizerEligible }
            .distinctBy { it.id }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id.value }))
        val doseTimes = doseTimesByCompartment(initial.compartments, active)
        val days = initial.daysInput.toIntOrNull()
            ?.takeIf { it in OrganizerRules.MIN_DAYS..OrganizerRules.MAX_DAYS }
        OrganizerSetupUiState(
            loaded = true,
            patientName = patient?.displayName,
            patientMissing = patient == null,
            canWrite = patient != null && role.canWrite(patient),
            daysInput = initial.daysInput,
            days = days ?: 0,
            daysInvalid = days == null,
            compartments = initial.compartments,
            weekStart = initial.weekStart,
            filledFrom = initial.filledFrom,
            filledThrough = initial.filledThrough,
            filledAt = initial.filledAt,
            filledBy = initial.filledBy,
            hasExistingOrganizer = initial.hasExistingOrganizer,
            doseTimesByCompartment = doseTimes,
            keptOut = keptOut,
            saving = initial.saving,
            saved = initial.saved,
            error = initial.error,
            validationErrors = initial.validationErrors,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = OrganizerSetupUiState(),
    )

    /** Updates the number-of-days field; only digits are kept (1 to 31 is checked by the field). */
    fun setDaysInput(value: String) {
        if (!uiState.value.loaded || !uiState.value.canWrite) return
        val digits = value.filter { it.isDigit() }.take(3)
        edit {
            it.copy(
                daysInput = digits,
                saved = false,
                error = null,
                validationErrors = it.validationErrors - MedicationField.ORGANIZER_DAYS,
            )
        }
    }

    /**
     * Picks how many compartments a day the organizer has (1..4), replacing the
     * compartments with that count's default starts and leaving the days alone.
     */
    fun setCompartmentsPerDay(count: Int) {
        if (!uiState.value.loaded || !uiState.value.canWrite) return
        if (count !in OrganizerRules.MIN_COMPARTMENTS..OrganizerRules.MAX_COMPARTMENTS) return
        val starts = OrganizerPreset.startsFor(count) ?: return
        edit { state ->
            if (state.compartments.size == count) return@edit state
            state.copy(
                compartments = starts.map { OrganizerCompartment(starts = it, label = null) },
                saved = false,
                error = null,
                validationErrors = emptySet(),
            )
        }
    }

    /** Updates one compartment's start time and optional name (blank becomes null = default). */
    fun updateCompartment(index: Int, starts: LocalTime, label: String?) {
        if (!uiState.value.loaded || !uiState.value.canWrite) return
        val normalized = label?.trim()?.takeIf { it.isNotEmpty() }
        edit { state ->
            if (index !in state.compartments.indices) return@edit state
            val next = state.compartments.toMutableList()
            next[index] = OrganizerCompartment(starts = starts, label = normalized)
            state.copy(
                compartments = next,
                saved = false,
                error = null,
                validationErrors = emptySet(),
            )
        }
    }

    /** Renames one compartment without changing its start time. */
    fun renameCompartment(index: Int, label: String?) {
        val starts = uiState.value.compartments.getOrNull(index)?.starts ?: return
        updateCompartment(index, starts, label)
    }

    /** Changes one compartment's start time without changing its name. */
    fun setCompartmentStart(index: Int, starts: LocalTime) {
        val compartment = uiState.value.compartments.getOrNull(index) ?: return
        updateCompartment(index, starts, compartment.label)
    }

    /** Sets the day a seven-day week starts on (weeks only). */
    fun setWeekStart(day: DayOfWeek) {
        if (!uiState.value.loaded || !uiState.value.canWrite) return
        edit { it.copy(weekStart = day, saved = false, error = null) }
    }

    /** Advances the week start to the next weekday (the setup field cycles on tap). */
    fun nextWeekStart() {
        val next = uiState.value.weekStart.plus(1)
        setWeekStart(next)
    }

    /**
     * Saves the draft through [PillOrganizerRepository]. Invalid drafts are
     * rejected before anything is queued; the fields are exposed in
     * [OrganizerSetupUiState.validationErrors].
     */
    fun save() {
        val state = uiState.value
        if (state.saving || !state.loaded || !state.canWrite || state.daysInvalid) return
        val organizer = PillOrganizer(
            patientId = PatientId(patientId),
            days = state.days,
            compartments = state.compartments,
            weekStart = state.weekStart,
            filledFrom = state.filledFrom,
            filledThrough = state.filledThrough,
            filledAt = state.filledAt,
            filledBy = state.filledBy,
        )
        val validation = organizer.validate()
        if (!validation.isValid) {
            edit {
                it.copy(validationErrors = validation.errors, error = null, saved = false)
            }
            return
        }
        edit {
            it.copy(saving = true, error = null, validationErrors = emptySet(), saved = false)
        }
        viewModelScope.launch {
            when (val result = pillOrganizerRepository.save(organizer)) {
                is MedsResult.Success -> edit {
                    it.copy(saving = false, saved = true, error = null)
                }
                is MedsResult.Failure -> edit {
                    val fields = (result.error as? MedsError.Invalid)?.fields ?: emptySet()
                    it.copy(
                        saving = false,
                        saved = false,
                        error = result.error.toUiError(),
                        validationErrors = fields,
                    )
                }
            }
        }
    }

    /** Clears the saved flag once the screen has navigated back. */
    fun consumeSaved() {
        edit { it.copy(saved = false) }
    }

    /** Clears a failed save's message. */
    fun clearError() {
        edit { it.copy(error = null) }
    }

    private fun doseTimesByCompartment(
        compartments: List<OrganizerCompartment>,
        medications: List<MedicationWithRegimens>,
    ): Map<Int, List<LocalTime>> {
        if (compartments.isEmpty()) return emptyMap()
        val times = mutableMapOf<Int, MutableSet<LocalTime>>()
        medications.forEach { item ->
            item.currentRegimen?.times?.forEach { doseTime ->
                val index = OrganizerRules.compartmentIndexFor(compartments, doseTime.time)
                times.getOrPut(index) { mutableSetOf() }.add(doseTime.time)
            }
        }
        return times.mapValues { (_, values) -> values.sorted() }
    }
}
