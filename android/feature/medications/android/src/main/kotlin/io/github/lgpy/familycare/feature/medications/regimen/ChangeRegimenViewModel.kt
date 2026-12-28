package io.github.lgpy.familycare.feature.medications.regimen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedsError
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.domain.CourseProgress
import io.github.lgpy.familycare.feature.medications.domain.CourseRules
import io.github.lgpy.familycare.feature.medications.domain.DoseLogEntry
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.Regimen
import io.github.lgpy.familycare.feature.medications.domain.RegimenId
import io.github.lgpy.familycare.feature.medications.domain.ScheduleType
import io.github.lgpy.familycare.feature.medications.domain.TreatmentLength
import io.github.lgpy.familycare.feature.medications.ui.DoseTimeEntry
import io.github.lgpy.familycare.feature.medications.ui.LengthFormState
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.ui.ScheduleFormState
import io.github.lgpy.familycare.feature.medications.ui.steppedQuantity
import io.github.lgpy.familycare.feature.medications.ui.uiError
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * "Change dose or schedule" (docs/domain/medications.md "Regimen", D9).
 *
 * A change never edits the current version: [MedicationRepository.changeRegimen]
 * ends it the day before [ChangeRegimenUiState.effectiveFrom] and starts a new
 * one. The date defaults to tomorrow, because a change must be *after* the
 * current version's start (today is allowed only when the version started
 * earlier); the domain rejects anything else and this form mirrors the check so
 * the date field is marked before the write.
 *
 * "For how long?" is the exception (D41): changed on its own, it moves the end of
 * the version in use and the date does not apply. Its days count from the first
 * dose of the treatment, not from this change.
 */
class ChangeRegimenViewModel(
    private val medicationId: String,
    private val medicationRepository: MedicationRepository,
    careCircleRepository: CareCircleRepository,
    doseLogRepository: DoseLogRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ChangeRegimenUiState(effectiveFrom = today().plusDays(1).toString()),
    )
    val uiState: StateFlow<ChangeRegimenUiState> = _uiState.asStateFlow()

    /** The form as it was loaded, to tell what was edited. */
    private var baselineSchedule = ScheduleFormState()
    private var baselineLength = LengthFormState()

    /** The versions before the current one, and what was recorded for all of them. */
    private var earlier: List<Regimen> = emptyList()
    private var entries: List<DoseLogEntry> = emptyList()

    /** The first dose of the treatment, which its days are counted from. */
    private var treatmentStart: LocalDateTime? = null

    init {
        viewModelScope.launch {
            val role = careCircleRepository.myRole.first()
            val loaded = medicationRepository.observeMedication(MedicationId(medicationId)).first()
            val regimen = loaded?.currentRegimen
            earlier = loaded?.history.orEmpty()
            entries = doseLogRepository.observeMedicationEntries(MedicationId(medicationId)).first()
            treatmentStart = loaded?.regimens?.let(CourseRules::currentRun)?.firstOrNull()
                ?.let(CourseRules::firstDose)?.scheduledLocal
            baselineSchedule = ScheduleFormState.of(regimen)
            baselineLength = LengthFormState.of(regimen, loaded?.medication?.reviewOn, treatmentStart)
            _uiState.update { state ->
                state.copy(
                    loaded = true,
                    notFound = loaded == null || regimen == null,
                    canWrite = role.canWrite,
                    medicationName = loaded?.medication?.name,
                    stockUnit = loaded?.medication?.stockUnit.orEmpty(),
                    current = regimen,
                    schedule = baselineSchedule,
                    length = baselineLength,
                ).withCourse()
            }
        }
    }

    fun onEffectiveFromChanged(value: String) =
        update { it.copy(effectiveFrom = value) }

    fun onLengthChanged(value: LengthFormState) = update { it.copy(length = value) }

    fun onScheduleTypeChanged(type: ScheduleType) = updateSchedule { it.copy(scheduleType = type) }

    fun onWeekdayToggled(day: DayOfWeek) = updateSchedule { state ->
        state.copy(
            weekdays = if (day in state.weekdays) state.weekdays - day else state.weekdays + day,
        )
    }

    fun onIntervalDaysChanged(value: String) = updateSchedule { it.copy(intervalDays = value) }

    fun onTimeChanged(index: Int, value: String) = updateSchedule { state ->
        state.copy(times = state.times.mapIndexed { i, entry ->
            if (i == index) entry.copy(time = value) else entry
        })
    }

    fun onQuantityStep(index: Int, steps: Int) = updateSchedule { state ->
        state.copy(times = state.times.mapIndexed { i, entry ->
            if (i == index) entry.copy(quantity = steppedQuantity(entry.quantity, steps)) else entry
        })
    }

    fun onAddTime() = updateSchedule { state ->
        state.copy(
            times = state.times + DoseTimeEntry(
                time = (state.times.lastOrNull()?.time ?: "08:00"),
                quantity = BigDecimal.ONE,
            ),
        )
    }

    fun onRemoveTime(index: Int) = updateSchedule { state ->
        if (state.times.size <= 1) state else state.copy(times = state.times.filterIndexed { i, _ -> i != index })
    }

    fun clearError() = _uiState.update { it.copy(error = null) }

    fun save() {
        val state = _uiState.value
        val regimen = state.current
        if (!state.loaded || !state.canWrite || state.saving || regimen == null) return
        if (state.schedule == baselineSchedule && state.length == baselineLength) {
            _uiState.update { it.copy(saved = true) }
            return
        }
        val plan = state.plan(regimen)
        if (plan is ChangePlan.Invalid) {
            _uiState.update { it.copy(errors = plan.fields) }
            return
        }

        _uiState.update { it.copy(errors = emptySet(), saving = true, error = null) }
        viewModelScope.launch {
            val result = when (plan) {
                is ChangePlan.Length ->
                    medicationRepository.changeLength(MedicationId(medicationId), regimen, plan.length)

                is ChangePlan.NewVersion -> medicationRepository.changeRegimen(
                    current = regimen,
                    effectiveFrom = plan.from,
                    times = plan.started.times,
                    scheduleType = plan.started.scheduleType,
                    weekdays = plan.started.weekdays,
                    intervalDays = plan.started.intervalDays,
                    length = plan.length,
                )

                is ChangePlan.Invalid -> return@launch
            }
            when (result) {
                is MedsResult.Success<*> ->
                    _uiState.update { it.copy(saving = false, saved = true) }

                is MedsResult.Failure ->
                    _uiState.update {
                        it.copy(
                            saving = false,
                            errors = (result.error as? MedsError.Invalid)?.fields.orEmpty(),
                            error = result.uiError(),
                        )
                    }
            }
        }
    }

    /** Works out the new versions of the treatment as the form stands, or why it cannot. */
    private fun ChangeRegimenUiState.plan(regimen: Regimen): ChangePlan {
        // A change of length alone moves the end of the version in use; only a
        // new schedule needs a new version from a date (D9, D41).
        if (schedule == baselineSchedule) {
            val changed = length.applyTo(regimen, treatmentStart)
                ?: return ChangePlan.Invalid(setOf(MedicationField.REGIMEN_END_DATE))
            return ChangePlan.Length(changed, length.lengthOf(changed))
        }

        val fields = mutableSetOf<MedicationField>()
        val from = runCatching { LocalDate.parse(effectiveFrom.trim()) }.getOrNull()
        val end = regimen.endDate
        if (from == null || !from.isAfter(regimen.startDate) || (end != null && from.isAfter(end))) {
            fields += MedicationField.REGIMEN_START_DATE
        }
        val parsed = schedule.parse(
            id = NewVersionId,
            medicationId = MedicationId(medicationId),
            timeZone = regimen.timeZone,
        )
        fields += parsed.fields
        val described = parsed.regimen
        if (from == null || described == null || fields.isNotEmpty()) return ChangePlan.Invalid(fields)

        val started = described.copy(startDate = from).endingAs(this, regimen)
            ?: return ChangePlan.Invalid(setOf(MedicationField.REGIMEN_END_DATE))
        return ChangePlan.NewVersion(from, started, length.lengthOf(started))
    }

    /**
     * This new version with the length the form shows. A course that was set to a
     * number of doses rather than full days keeps its last dose until someone
     * changes the days.
     */
    private fun Regimen.endingAs(state: ChangeRegimenUiState, current: Regimen): Regimen? {
        val countedInDoses = state.length == baselineLength &&
            current.lastDoseAt != null &&
            state.length.applyTo(current, treatmentStart)?.lastDoseAt != current.lastDoseAt
        return if (countedInDoses) {
            copy(endDate = current.endDate, lastDoseAt = current.lastDoseAt)
        } else {
            state.length.applyTo(this, treatmentStart)
        }
    }

    /** Where the treatment would stand with the form saved as it is. */
    private fun ChangeRegimenUiState.withCourse(): ChangeRegimenUiState {
        val regimen = current ?: return this
        val versions = when (val plan = plan(regimen)) {
            is ChangePlan.Invalid -> return copy(course = null)
            is ChangePlan.Length -> listOf(
                if (length == baselineLength) regimen else plan.regimen,
            )
            is ChangePlan.NewVersion -> listOf(
                regimen.copy(endDate = plan.from.minusDays(1)),
                plan.started,
            )
        }
        return copy(course = CourseRules.progress(earlier + versions, entries, today()))
    }

    private fun updateSchedule(block: (ScheduleFormState) -> ScheduleFormState) =
        update { it.copy(schedule = block(it.schedule)) }

    private fun update(block: (ChangeRegimenUiState) -> ChangeRegimenUiState) =
        _uiState.update { block(it).copy(errors = emptySet()).withCourse() }

    /** What saving the form would write. */
    private sealed interface ChangePlan {
        data class Length(val regimen: Regimen, val length: TreatmentLength) : ChangePlan
        data class NewVersion(val from: LocalDate, val started: Regimen, val length: TreatmentLength) : ChangePlan
        data class Invalid(val fields: Set<MedicationField>) : ChangePlan
    }

    private companion object {
        /** Stands in for the new version until the repository gives it an id. */
        val NewVersionId = RegimenId("new-version")
    }
}

/** What the change-regimen screen holds. */
data class ChangeRegimenUiState(
    val loaded: Boolean = false,
    val notFound: Boolean = false,
    val canWrite: Boolean = false,
    val medicationName: String? = null,
    /** The stored unit token, so amounts are never bare numbers. */
    val stockUnit: String = "",
    val current: Regimen? = null,
    val effectiveFrom: String = "",
    val schedule: ScheduleFormState = ScheduleFormState(),
    val length: LengthFormState = LengthFormState(),
    /** Where the treatment would stand once saved; null while it has no end. */
    val course: CourseProgress? = null,
    val errors: Set<MedicationField> = emptySet(),
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: MedsUiError? = null,
)
