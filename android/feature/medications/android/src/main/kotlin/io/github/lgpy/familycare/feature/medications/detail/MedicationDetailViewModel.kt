package io.github.lgpy.familycare.feature.medications.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationWithRegimens
import io.github.lgpy.familycare.feature.medications.data.MedsError
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.data.StockOverview
import io.github.lgpy.familycare.feature.medications.data.StockRepository
import io.github.lgpy.familycare.feature.medications.domain.CourseProgress
import io.github.lgpy.familycare.feature.medications.domain.CourseRules
import io.github.lgpy.familycare.feature.medications.domain.DoseLogEntry
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.Regimen
import io.github.lgpy.familycare.feature.medications.domain.RegimenId
import io.github.lgpy.familycare.feature.medications.domain.ReviewRules
import io.github.lgpy.familycare.feature.medications.domain.StockMovementKind
import io.github.lgpy.familycare.feature.medications.domain.TreatmentLength
import io.github.lgpy.familycare.feature.medications.ui.LengthPreview
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.ui.parseStockQuantity
import io.github.lgpy.familycare.feature.medications.ui.stockErrors
import io.github.lgpy.familycare.feature.medications.ui.uiError
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One medication (docs/ux/screens.md §3, docs/build-plan.md M3 "versioned regimen
 * changes", M5 "stock"): its details, the current schedule, the earlier versions,
 * the stock ledger's summary and the most recent doses, plus the three dosing
 * actions and the three stock actions.
 *
 * Stopping asks for a last day, which defaults to today (in the current
 * version's own time zone) and is clamped to the
 * current version's own bounds (never before its start, never after an existing
 * end). The repository applies [io.github.lgpy.familycare.feature.medications.domain.RegimenRules.stop]
 * and ends the regimen on that day, setting `stopped_at` in the same
 * transaction: a last day before today stops the medicine at once, a last day of
 * today or later stops it after that day, so its doses continue through it
 * (today and the last second of the day are the regimen's zone's).
 *
 * Stock (D28) is read as one [StockOverview] from [StockRepository], so the
 * screen never adds up the ledger: refill, recount and discard are one local
 * insert each, and the summary comes back through the same watch.
 */
class MedicationDetailViewModel(
    private val medicationId: String,
    private val medicationRepository: MedicationRepository,
    doseLogRepository: DoseLogRepository,
    private val stockRepository: StockRepository,
    careCircleRepository: CareCircleRepository,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {

    private val local = MutableStateFlow(MedicationDetailUiState())

    val uiState: StateFlow<MedicationDetailUiState> = combine(
        medicationRepository.observeMedication(MedicationId(medicationId)),
        doseLogRepository.observeMedicationEntries(MedicationId(medicationId)),
        stockRepository.observeOverview(MedicationId(medicationId)),
        careCircleRepository.myRole,
        local,
    ) { loaded, entries, stock, role, state ->
        val current = loaded?.currentRegimen
        state.copy(
            loaded = true,
            notFound = loaded == null,
            canWrite = role.canWrite,
            medication = loaded,
            stock = stock,
            course = current?.let { CourseRules.progress(loaded.regimens, entries, today(it)) },
            extension = state.extension?.previewed(current),
            reviewDue = loaded?.medication?.let {
                ReviewRules.isDue(it, now().atZone(ZoneId.systemDefault()).toLocalDate())
            } == true && !loaded.scheduleUnreadable,
            recentEntries = entries
                .sortedWith(compareByDescending<DoseLogEntry> { it.scheduledLocal }.thenByDescending { it.actualAt })
                .take(MedicationDetailUiState.RECENT_ENTRIES),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MedicationDetailUiState(),
    )

    /** Opens the stop dialog with a last day the domain will accept. */
    fun requestStop() {
        val current = uiState.value.medication?.currentRegimen ?: return
        // Today in the regimen's own zone, the one its doses and end date use.
        val today = now().atZone(current.timeZone).toLocalDate()
        val lastDay = when {
            today.isBefore(current.startDate) -> current.startDate
            current.endDate != null && today.isAfter(current.endDate) -> current.endDate
            else -> today
        }
        local.update { it.copy(showStop = true, stopLastDay = lastDay.toString(), stopDateInvalid = false) }
    }

    fun dismissStop() = local.update { it.copy(showStop = false) }

    fun onLastDayChanged(value: String) =
        local.update { it.copy(stopLastDay = value, stopDateInvalid = false) }

    fun clearError() = local.update { it.copy(error = null) }

    /** Stops the medication from [MedicationDetailUiState.stopLastDay]. */
    fun confirmStop() {
        val state = uiState.value
        val loaded = state.medication ?: return
        val current = loaded.currentRegimen ?: return
        if (!state.canWrite || state.stopping) return

        val lastDay = runCatching { LocalDate.parse(state.stopLastDay.trim()) }.getOrNull()
        if (lastDay == null) {
            local.update { it.copy(stopDateInvalid = true) }
            return
        }

        local.update { it.copy(stopping = true, error = null) }
        viewModelScope.launch {
            when (
                val result = medicationRepository.stop(
                    medication = loaded.medication,
                    regimen = current,
                    lastDay = lastDay,
                )
            ) {
                is MedsResult.Success<*> -> local.update {
                    it.copy(stopping = false, showStop = false)
                }

                is MedsResult.Failure -> local.update {
                    it.copy(
                        stopping = false,
                        stopDateInvalid = result.error is MedsError.Invalid,
                        error = result.uiError(),
                    )
                }
            }
        }
    }

    // --- Course and review (D41) ----------------------------------------------

    /** Opens "Add more days" with a starting number. */
    fun requestExtension() {
        if (!uiState.value.canExtend) return
        local.update { it.copy(extension = ExtensionState(), error = null) }
    }

    fun dismissExtension() = local.update { it.copy(extension = null) }

    fun onExtensionDaysChanged(value: String) =
        local.update { it.copy(extension = it.extension?.copy(days = value)) }

    fun onExtensionDaysStep(steps: Int) = local.update {
        it.copy(extension = it.extension?.stepped(steps))
    }

    /**
     * Adds the days: a course still running moves its end; one that finished
     * before today starts again from the next dose, so the days between stay
     * without doses.
     */
    fun confirmExtension() {
        val state = uiState.value
        val loaded = state.medication ?: return
        val current = loaded.currentRegimen ?: return
        val days = state.extension?.dayCount ?: return
        if (!state.canExtend || state.savingCourse) return
        val longer = extended(current, days) ?: return

        saveCourse {
            if (longer.id == current.id) {
                medicationRepository.changeLength(
                    loaded.id,
                    current,
                    TreatmentLength(longer.endDate, longer.lastDoseAt, loaded.medication.reviewOn),
                )
            } else {
                medicationRepository.startAgain(current, longer)
            }
        }
    }

    /** "Keep going": no end, and no more questions. */
    fun keepGoing() = setReview(null)

    /** "Remind me tomorrow". */
    fun reviewTomorrow() = setReview(now().atZone(ZoneId.systemDefault()).toLocalDate().plusDays(1))

    private fun setReview(reviewOn: LocalDate?) {
        val state = uiState.value
        val loaded = state.medication ?: return
        if (!state.canWrite || state.savingCourse) return
        saveCourse { medicationRepository.setReview(loaded.id, reviewOn) }
    }

    private fun saveCourse(write: suspend () -> MedsResult<*>) {
        local.update { it.copy(savingCourse = true, error = null) }
        viewModelScope.launch {
            when (val result = write()) {
                is MedsResult.Success<*> -> local.update { it.copy(savingCourse = false, extension = null) }
                is MedsResult.Failure -> local.update {
                    it.copy(savingCourse = false, error = result.uiError())
                }
            }
        }
    }

    /** [current] going on for [days] more days: itself, or a new version once it has ended. */
    private fun extended(current: Regimen, days: Int): Regimen? =
        if (current.endDate?.isBefore(today(current)) == true) {
            CourseRules.startedAgain(current, days, now(), RegimenId(newId()))
        } else {
            CourseRules.extendedBy(current, days)
        }

    private fun ExtensionState.previewed(current: Regimen?): ExtensionState {
        val days = dayCount
        val longer = if (current == null || days == null) null else extended(current, days)
        val doses = longer?.let(CourseRules::doses).orEmpty()
        val before = current?.takeIf { it.id == longer?.id }?.let(CourseRules::doses).orEmpty()
        return copy(added = LengthPreview.of(doses.drop(before.size)))
    }

    private fun today(regimen: Regimen): LocalDate = now().atZone(regimen.timeZone).toLocalDate()

    // --- Pill look (D33) -----------------------------------------------------
    /** Opens the pill-look sheet (the same one the new-medication form uses). */
    fun requestPillLook() {
        if (!uiState.value.canWrite) return
        local.update { it.copy(showPillLook = true) }
    }

    fun dismissPillLook() = local.update { it.copy(showPillLook = false) }

    /**
     * Saves the look the sheet returned through
     * [MedicationRepository.update], so every other column of the medication
     * (name, strength, form, stock unit, instructions, prescription, policy,
     * stopped state) stays exactly as it was.
     *
     * A viewer or a second save while one is in flight never reaches the
     * repository. The sheet closes immediately, like the form's; a failure
     * shows the usual message on the screen.
     */
    fun savePillLook(look: PillLook) {
        val state = uiState.value
        val loaded = state.medication ?: return
        if (!state.canWrite || state.savingPillLook) return

        local.update { it.copy(savingPillLook = true, showPillLook = false, error = null) }
        viewModelScope.launch {
            when (val result = medicationRepository.update(loaded.medication.copy(pillLook = look))) {
                is MedsResult.Success<*> -> local.update { it.copy(savingPillLook = false) }
                is MedsResult.Failure -> local.update {
                    it.copy(savingPillLook = false, error = result.uiError())
                }
            }
        }
    }

    // --- Stock (D28) ---------------------------------------------------------

    /** Opens the refill dialog: stock that came in. */
    fun requestRefill() = openStock(StockAction.REFILL)

    /** Opens the recount dialog: "there are N now". */
    fun requestRecount() = openStock(StockAction.RECOUNT)

    /** Opens the discard dialog: stock thrown away, with a reason. */
    fun requestDiscard() = openStock(StockAction.DISCARD)

    fun dismissStock() =
        local.update { it.copy(stockAction = null, stockErrors = emptySet()) }

    fun onStockQuantityChanged(value: String) =
        local.update {
            it.copy(stockQuantity = value, stockErrors = it.stockErrors - MedicationField.STOCK_QUANTITY)
        }

    fun onStockReasonChanged(value: String) =
        local.update {
            it.copy(stockReason = value, stockErrors = it.stockErrors - MedicationField.STOCK_REASON)
        }

    /**
     * Writes the open dialog's movement. A viewer, an unparsable quantity, an
     * out-of-range one or a discard with no reason never reaches the repository;
     * the domain's own [stockErrors] mark the input otherwise.
     */
    fun confirmStock() {
        val state = uiState.value
        val action = state.stockAction ?: return
        val loaded = state.medication ?: return
        if (!state.canWrite || state.recordingStock) return

        val kind = when (action) {
            StockAction.REFILL -> StockMovementKind.REFILL
            StockAction.RECOUNT -> StockMovementKind.COUNT
            StockAction.DISCARD -> StockMovementKind.DISCARD
        }

        val quantity = parseStockQuantity(state.stockQuantity)
        if (quantity == null) {
            local.update { it.copy(stockErrors = setOf(MedicationField.STOCK_QUANTITY)) }
            return
        }
        val errors = stockErrors(quantity, kind, state.stockReason)
        if (errors.isNotEmpty()) {
            local.update { it.copy(stockErrors = errors) }
            return
        }

        val reason = state.stockReason.trim()
        local.update { it.copy(recordingStock = true, error = null, stockErrors = emptySet()) }
        viewModelScope.launch {
            val result = when (action) {
                StockAction.REFILL -> stockRepository.recordRefill(loaded.id, quantity)
                StockAction.RECOUNT -> stockRepository.recordCount(loaded.id, quantity)
                StockAction.DISCARD -> stockRepository.recordDiscard(loaded.id, quantity, reason)
            }
            when (result) {
                is MedsResult.Success<*> -> local.update {
                    it.copy(recordingStock = false, stockAction = null, stockQuantity = "", stockReason = "")
                }

                is MedsResult.Failure -> local.update {
                    it.copy(
                        recordingStock = false,
                        stockErrors = (result.error as? MedsError.Invalid)?.fields.orEmpty(),
                        error = result.uiError(),
                    )
                }
            }
        }
    }

    private fun openStock(action: StockAction) {
        if (!uiState.value.canWrite) return
        local.update {
            it.copy(
                stockAction = action,
                stockQuantity = "",
                stockReason = "",
                stockErrors = emptySet(),
                error = null,
            )
        }
    }
}

/** Which stock dialog is open on the detail screen (D28). */
enum class StockAction { REFILL, RECOUNT, DISCARD }

/** "Add more days" while it is open. */
data class ExtensionState(
    /** As typed or stepped. */
    val days: String = "2",
    /** The doses those days add, or null when there are none. */
    val added: LengthPreview? = null,
) {
    val dayCount: Int? get() = days.trim().toIntOrNull()?.takeIf { it in 1..CourseRules.MAX_DAYS }

    internal fun stepped(steps: Int): ExtensionState =
        copy(days = ((dayCount ?: 0) + steps).coerceIn(1, CourseRules.MAX_DAYS).toString())
}

/** What the medication detail screen shows. */data class MedicationDetailUiState(
    val loaded: Boolean = false,
    val notFound: Boolean = false,
    val canWrite: Boolean = false,
    val medication: MedicationWithRegimens? = null,
    /** The ledger, its summary and the medication, from [StockRepository] (D28). */
    val stock: StockOverview? = null,
    val recentEntries: List<DoseLogEntry> = emptyList(),
    /** What is left of a treatment that ends; null while it has no end (D41). */
    val course: CourseProgress? = null,
    /** "Add more days", while it is open. */
    val extension: ExtensionState? = null,
    /** The review date has come and nobody has chosen yet. */
    val reviewDue: Boolean = false,
    /** A change to the course or the review date is being written. */
    val savingCourse: Boolean = false,
    val showStop: Boolean = false,
    val stopLastDay: String = "",
    val stopDateInvalid: Boolean = false,
    val stopping: Boolean = false,
    /** The pill-look sheet is open (D33). */
    val showPillLook: Boolean = false,
    /** A look returned by the sheet is being written. */
    val savingPillLook: Boolean = false,
    /** The stock dialog that is open, if any. */
    val stockAction: StockAction? = null,
    /** The quantity typed in that dialog, kept as text while it is typed. */
    val stockQuantity: String = "",
    /** The discard reason typed in that dialog. */
    val stockReason: String = "",
    /** The stock inputs the domain rejected. */
    val stockErrors: Set<MedicationField> = emptySet(),
    val recordingStock: Boolean = false,
    val error: MedsUiError? = null,
) {

    /** A treatment someone stopped, even from a later day, is not extended. */
    val canExtend: Boolean get() = canWrite && medication?.medication?.stoppedAt == null

    /** Earlier versions, oldest first ("5 mg until 3 March"). */
    val history: List<io.github.lgpy.familycare.feature.medications.domain.Regimen>
        get() = medication?.history.orEmpty()

    /** The ledger's summary, or null while it has not loaded. */
    val stockSummary: io.github.lgpy.familycare.feature.medications.domain.StockSummary?
        get() = stock?.summary

    companion object {
        const val RECENT_ENTRIES: Int = 12
    }
}
