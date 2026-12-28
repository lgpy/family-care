package io.github.lgpy.familycare.feature.medications.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationWithRegimens
import io.github.lgpy.familycare.feature.medications.data.PillOrganizerRepository
import io.github.lgpy.familycare.feature.medications.data.StockRepository
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.domain.OrganizerRules
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import io.github.lgpy.familycare.feature.medications.domain.ScheduleType
import io.github.lgpy.familycare.feature.medications.domain.WeekdayMask
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * One medication row of a patient's list, with the stock the meter shows.
 *
 * [daysRemaining] is the domain's derived number (null when no schedule
 * consumes it, and null while the ledger is untracked — an untracked ledger
 * starts at 0, which must not read as "0 days left"), and [low] is the same
 * flag the shopping list uses, so the row never recounts the ledger.
 */
data class PatientMedicationUi(
    val item: MedicationWithRegimens,
    val daysRemaining: Int? = null,
    val low: Boolean = false,
) {

    /** Shorthand for the medication, kept for the screens and tests. */
    val medication: Medication get() = item.medication
}

/** How the Medicines tab orders its active list. */
enum class PatientMedicationsOrder {
    /** Grouped by the organizer's compartments (or the four default ones). */
    BY_TIME,

    /** One flat A-to-Z list, the list the tab showed before the organizer. */
    A_TO_Z,
}

/**
 * The localized default name of an unlabelled organizer compartment
 * (the meds_by_time_default_* strings in the screen). The mapping depends
 * on how many compartments the organizer has, as the pill-organizer spec
 * lays out.
 */
enum class DefaultCompartmentName {
    EVERY_DAY,
    MORNING,
    MIDDAY,
    EVENING,
    BREAKFAST,
    LUNCH,
    DINNER,
    BEDTIME,
}

/** The heading of one By-time group, resolved to a string by the screen. */
sealed interface PatientMedicationGroupTitle {

    /** The user's own name for the compartment. */
    data class Custom(val label: String) : PatientMedicationGroupTitle

    /** An unlabelled compartment: show the localized default for its position. */
    data class Default(val name: DefaultCompartmentName) : PatientMedicationGroupTitle

    /** Medicines with no current regimen. */
    data object NoSchedule : PatientMedicationGroupTitle

    /** The schedule needs a newer version of the app (D42). */
    data object Unreadable : PatientMedicationGroupTitle
}

/** One dose time in a By-time group, with the quantity the regimen gives then. */
data class PatientMedicationDoseAtTime(
    val time: LocalTime,
    val quantity: BigDecimal,
)

/**
 * One medicine as it appears inside a By-time group.
 *
 * [doses] are the regimen's times that land in this group, sorted by time.
 * [alsoAt] holds the titles of the other compartments the same medicine
 * appears in, so the row can say "also at dinner". [weekdays] and [weekly]
 * describe a weekday schedule ("Mon, Wed, Fri" / "Sundays"); [inOrganizer] is
 * false for forms kept out of the organizer (not tablets or capsules).
 */
data class PatientMedicationTimeEntry(
    val item: PatientMedicationUi,
    val doses: List<PatientMedicationDoseAtTime> = emptyList(),
    val scheduleType: ScheduleType? = null,
    val weekdayMask: Int? = null,
    val weekdays: List<DayOfWeek> = emptyList(),
    val weekly: Boolean = false,
    val intervalDays: Int? = null,
    val inOrganizer: Boolean = true,
) {

    /** Shorthand for the medication, kept for the screen and tests. */
    val medication: Medication get() = item.medication
}

/**
 * One heading of the By-time list: a compartment (with the actual dose times
 * that fall in it) or the final "No schedule" group.
 */
data class PatientMedicationGroup(
    val title: PatientMedicationGroupTitle,
    val compartmentIndex: Int? = null,
    val times: List<LocalTime> = emptyList(),
    val entries: List<PatientMedicationTimeEntry> = emptyList(),
)

/**
 * The pill-organizer card above the By-time groups.
 *
 * Writers always see it (with "Set up" before an organizer exists and
 * "Fill week"/"Fill" afterwards); viewers only see it once an organizer is
 * set, and then without a button.
 */
data class OrganizerCardState(
    val visible: Boolean = false,
    val setUp: Boolean = false,
    val fillDays: Int? = null,
    val compartmentsPerDay: Int = 0,
    val canWrite: Boolean = false,
) {

    /** "Fill week"/"Fill" is offered only to writers once the organizer exists. */
    val showFillButton: Boolean get() = setUp && canWrite

    /** "Set up" is offered only to writers before the organizer exists. */
    val showSetUpButton: Boolean get() = !setUp && canWrite

    /** A seven-day organizer fills a week ("Fill week"); anything else "Fill". */
    val fillIsWeek: Boolean get() = fillDays == 7
}

/**
 * One patient's medications (docs/ux/screens.md §3): the active ones first, and
 * the stopped ones collapsed behind a header. A medicine is "stopped" once its
 * stop has taken effect ([Medication.isStoppedAt]); a medicine stopped with a
 * last day of today stays among the active ones until that day is over.
 *
 * The Medicines tab opens ordered "By time of day" (the pill organizer's
 * compartments, D35): each medicine sits in
 * every compartment its current regimen has a time in, with the organizer card
 * above the groups. "A to Z" keeps the flat list the tab showed before. The
 * order lives in [PatientMedicationsUiState.order].
 *
 * The full patient profile with tabs is M6, so this is the medications entry
 * point the Patients list opens today. The list is read-only here; adding,
 * editing, changing the schedule and stopping each have their own screen.
 *
 * The stock overviews are the same flow the shopping list and the Today card
 * read: a medication's days left and low flag are derived once in the domain and
 * only displayed here ([PatientMedicationUi.daysRemaining]).
 */
class PatientMedicationsViewModel(
    private val patientId: String,
    medicationRepository: MedicationRepository,
    patientRepository: PatientRepository,
    stockRepository: StockRepository,
    careCircleRepository: CareCircleRepository,
    pillOrganizerRepository: PillOrganizerRepository,
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {

    private val local = MutableStateFlow(PatientMedicationsUiState())

    private data class Snapshot(
        val patientName: String? = null,
        val patientMissing: Boolean = false,
        val canWrite: Boolean = false,
        val active: List<PatientMedicationUi> = emptyList(),
        val stopped: List<PatientMedicationUi> = emptyList(),
        val organizer: PillOrganizer? = null,
    )

    private val snapshot = combine(
        medicationRepository.observe(PatientId(patientId)),
        stockRepository.overviews,
        patientRepository.observe(PatientId(patientId)),
        careCircleRepository.myRole,
        pillOrganizerRepository.observe(PatientId(patientId)),
    ) { medications, overviews, patient, role, organizer ->
        val stock = overviews.associateBy { it.medication.id.value }

        fun row(item: MedicationWithRegimens): PatientMedicationUi {
            val overview = stock[item.medication.id.value]
            return PatientMedicationUi(
                item = item,
                // An untracked ledger starts at 0, which the meter would read
                // as "0 days left"; the app was never told what is in the box
                // (StockOverview.tracked), so the row shows no stock state
                // until the first count, refill or discard.
                daysRemaining = overview?.takeIf { it.tracked }?.summary?.daysRemaining,
                low = overview?.low == true,
            )
        }

        val at = now()
        val active = medications
            .filterNot { it.medication.isStoppedAt(at) }
            .sortedBy { it.medication.name.lowercase() }
            .map(::row)
        val stopped = medications
            .filter { it.medication.isStoppedAt(at) }
            .sortedByDescending { it.medication.stoppedAt }
            .map(::row)
        Snapshot(
            patientName = patient?.displayName,
            patientMissing = patient == null,
            canWrite = patient != null && role.canWrite(patient),
            active = active,
            stopped = stopped,
            organizer = organizer,
        )
    }

    val uiState: StateFlow<PatientMedicationsUiState> = combine(snapshot, local) { data, state ->
        val card = organizerCardState(data.organizer, data.canWrite)
        PatientMedicationsUiState(
            loaded = true,
            patientName = data.patientName,
            patientMissing = data.patientMissing,
            canWrite = data.canWrite,
            active = data.active,
            stopped = data.stopped,
            stoppedExpanded = state.stoppedExpanded,
            order = state.order,
            groups = if (state.order == PatientMedicationsOrder.BY_TIME) {
                buildByTimeGroups(data.active, data.organizer)
            } else {
                emptyList()
            },
            hasOrganizer = data.organizer != null,
            organizerCard = card,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PatientMedicationsUiState(),
    )

    /** Shows or hides the "Stopped" section. */
    fun toggleStopped() {
        local.update { it.copy(stoppedExpanded = !it.stoppedExpanded) }
    }

    /** Switches the active list between By time of day and A to Z. */
    fun setOrder(order: PatientMedicationsOrder) {
        local.update { it.copy(order = order) }
    }
}

/** What the patient's medication list shows. */
data class PatientMedicationsUiState(
    val loaded: Boolean = false,
    val patientName: String? = null,
    /** The patient id exists in the route but not in the local database. */
    val patientMissing: Boolean = false,
    val canWrite: Boolean = false,
    val active: List<PatientMedicationUi> = emptyList(),
    val stopped: List<PatientMedicationUi> = emptyList(),
    val stoppedExpanded: Boolean = false,
    /** The selected order; By time of day until the user picks A to Z. */
    val order: PatientMedicationsOrder = PatientMedicationsOrder.BY_TIME,
    /**
     * The By-time groups when [order] is [PatientMedicationsOrder.BY_TIME];
     * empty in A-to-Z order, where [active] is the whole list.
     */
    val groups: List<PatientMedicationGroup> = emptyList(),
    /** Whether the patient has a saved organizer (affects the kept-out note). */
    val hasOrganizer: Boolean = false,
    /** The organizer card above the groups. */
    val organizerCard: OrganizerCardState = OrganizerCardState(),
) {
    val isEmpty: Boolean get() = active.isEmpty() && stopped.isEmpty()
}

/** The card writers always see and viewers see only once an organizer exists. */
internal fun organizerCardState(organizer: PillOrganizer?, canWrite: Boolean): OrganizerCardState {
    val setUp = organizer != null
    return OrganizerCardState(
        visible = canWrite || setUp,
        setUp = setUp,
        fillDays = organizer?.days,
        compartmentsPerDay = organizer?.compartments?.size ?: 0,
        canWrite = canWrite,
    )
}

/**
 * Groups [active] by the organizer's compartments (or the four-compartment
 * default when none is set). A medicine goes in every compartment its current
 * regimen has a time in; times before the first start wrap into the last
 * compartment. Medicines with no current regimen go in a final "No schedule"
 * group. Compartments with no medicine are left out, and each group's [times]
 * are the actual dose times in it, ascending.
 */
internal fun buildByTimeGroups(
    active: List<PatientMedicationUi>,
    organizer: PillOrganizer?,
): List<PatientMedicationGroup> {
    val compartments = organizer?.compartments ?: OrganizerPreset.WEEK_4_A_DAY.defaultCompartments()
    val byCompartment = linkedMapOf<Int, MutableList<PatientMedicationTimeEntry>>()
    val unscheduled = mutableListOf<PatientMedicationTimeEntry>()

    active.forEach { item ->
        val medication = item.medication
        val regimen = item.item.currentRegimen
        val times = regimen?.sortedTimes().orEmpty()
        val eligible = medication.form.isOrganizerEligible
        if (regimen == null || times.isEmpty()) {
            unscheduled += PatientMedicationTimeEntry(
                item = item,
                scheduleType = regimen?.scheduleType,
                weekdayMask = regimen?.weekdays,
                weekdays = emptyList(),
                weekly = false,
                intervalDays = regimen?.intervalDays,
                inOrganizer = eligible,
            )
            return@forEach
        }
        val mask = regimen.weekdays?.takeIf { regimen.scheduleType == ScheduleType.WEEKDAYS }
        val weekdays = if (regimen.scheduleType == ScheduleType.WEEKDAYS && mask != null) {
            WeekdayMask.days(mask)
        } else {
            emptyList()
        }
        val interval = regimen.intervalDays?.takeIf {
            regimen.scheduleType == ScheduleType.EVERY_N_DAYS
        }

        val groupedTimes = times.groupBy { doseTime ->
            OrganizerRules.compartmentIndexFor(compartments, doseTime.time)
        }
        val indices = groupedTimes.keys.sorted()
        indices.forEach { index ->
            val doses = groupedTimes.getValue(index)
                .map { PatientMedicationDoseAtTime(it.time, it.quantity) }
                .sortedBy { it.time }
            byCompartment.getOrPut(index) { mutableListOf() } += PatientMedicationTimeEntry(
                item = item,
                doses = doses,
                scheduleType = regimen.scheduleType,
                weekdayMask = mask,
                weekdays = weekdays,
                weekly = weekdays.size == 1,
                intervalDays = interval,
                inOrganizer = eligible,
            )
        }
    }

    val groups = mutableListOf<PatientMedicationGroup>()
    compartments.indices.forEach { index ->
        val entries = byCompartment[index] ?: return@forEach
        val sorted = entries.sortedWith(
            compareBy(
                { entry -> entry.doses.minOfOrNull { it.time } },
                { entry -> entry.medication.name.lowercase() },
                { entry -> entry.medication.id.value },
            ),
        )
        groups += PatientMedicationGroup(
            title = compartmentTitle(compartments, index),
            compartmentIndex = index,
            times = sorted.flatMap { it.doses }.map { it.time }.distinct().sorted(),
            entries = sorted,
        )
    }
    val (unreadable, none) = unscheduled.partition { it.item.item.scheduleUnreadable }
    listOf(
        PatientMedicationGroupTitle.Unreadable to unreadable,
        PatientMedicationGroupTitle.NoSchedule to none,
    ).filter { (_, entries) -> entries.isNotEmpty() }.forEach { (title, entries) ->
        groups += PatientMedicationGroup(
            title = title,
            compartmentIndex = null,
            times = emptyList(),
            entries = entries.sortedWith(
                compareBy(
                    { it.medication.name.lowercase() },
                    { it.medication.id.value },
                ),
            ),
        )
    }
    return groups
}

/** The title of compartment [index]: its own label when set, else the default for its position. */
private fun compartmentTitle(
    compartments: List<OrganizerCompartment>,
    index: Int,
): PatientMedicationGroupTitle {
    val label = compartments[index].label
    return if (label != null) {
        PatientMedicationGroupTitle.Custom(label)
    } else {
        PatientMedicationGroupTitle.Default(defaultCompartmentName(compartments.size, index))
    }
}

/** The localized default name for compartment [index] of [count] (1..4). */
private fun defaultCompartmentName(count: Int, index: Int): DefaultCompartmentName = when (count) {
    1 -> DefaultCompartmentName.EVERY_DAY
    2 -> if (index == 0) DefaultCompartmentName.MORNING else DefaultCompartmentName.EVENING
    3 -> when (index) {
        0 -> DefaultCompartmentName.MORNING
        1 -> DefaultCompartmentName.MIDDAY
        else -> DefaultCompartmentName.EVENING
    }
    else -> when (index) {
        0 -> DefaultCompartmentName.BREAKFAST
        1 -> DefaultCompartmentName.LUNCH
        2 -> DefaultCompartmentName.DINNER
        else -> DefaultCompartmentName.BEDTIME
    }
}