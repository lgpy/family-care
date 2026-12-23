package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.PatientId
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/**
 * One compartment of a pill organizer (D35).
 *
 * [starts] is when the compartment begins; it runs until the minute before the
 * next compartment starts, or the minute before [PillOrganizer]'s first start
 * for the last compartment (the overnight wrap). [label] is the user's own name
 * for the compartment, or null to show the localized default name for its
 * position (`Every day`, `Morning`, `Breakfast`, …).
 */
data class OrganizerCompartment(
    val starts: LocalTime,
    val label: String? = null,
)

/**
 * A patient's pill organizer setup and when it was last filled.
 *
 * One row per patient, with `id = patient_id` on the server, so two phones
 * setting it up offline converge on the same row (last write wins). The type
 * mirrors `meds.pill_organizers`: [validate] applies the server's check
 * constraints before the repository queues a write.
 *
 * @param days How many days one fill covers (1..31; the presets are 1, 7 and 31).
 * @param compartments 1..4 compartments, with strictly ascending [starts].
 * @param weekStart ISO weekday the week starts on (1 = Monday); used to align a
 *   seven-day fill range.
 * @param filledFrom First day of the last confirmed fill, or null when the
 *   organizer has never been filled.
 * @param filledThrough Last day of the last confirmed fill, inclusive; both
 *   fill bounds are null or both are set, and through is never before from.
 * @param filledAt When the fill was confirmed; null when never filled.
 * @param filledBy The user id who confirmed the fill; null when never filled.
 * @param fillGroups The user's named filling groups in filling order (D38), or
 *   null when they were never edited; see [OrganizerGrouping].
 */
data class PillOrganizer(
    val patientId: PatientId,
    val days: Int,
    val compartments: List<OrganizerCompartment>,
    val weekStart: DayOfWeek = DayOfWeek.MONDAY,
    val filledFrom: LocalDate? = null,
    val filledThrough: LocalDate? = null,
    val filledAt: Instant? = null,
    val filledBy: String? = null,
    val fillGroups: List<OrganizerFillGroup>? = null,
) {

    /** Intrinsic validity, mirroring the `meds.pill_organizers` check constraints. */
    fun validate(): MedicationValidation = OrganizerRules.validate(this)

    /**
     * The compartment [time] belongs to: the last compartment whose [starts] is
     * at or before [time]. A time before the first start belongs to the **last**
     * compartment (overnight wrap, e.g. 04:59 is in Bedtime).
     */
    fun compartmentIndexFor(time: LocalTime): Int =
        OrganizerRules.compartmentIndexFor(compartments, time)

    /** The compartment [time] belongs to; see [compartmentIndexFor]. */
    fun compartmentFor(time: LocalTime): OrganizerCompartment =
        compartments[compartmentIndexFor(time)]

    /**
     * The last minute of compartment [index]: one minute before the next
     * compartment starts, or one minute before the first start for the last
     * compartment (so Breakfast 05:00..10:59 and Bedtime 21:00..04:59).
     */
    fun compartmentEndTime(index: Int): LocalTime {
        require(index in compartments.indices) { "No compartment at index $index" }
        val next = compartments[(index + 1) % compartments.size].starts
        return next.minusMinutes(1L)
    }

    /** The last date of a fill range that starts on [from], inclusive. */
    fun fillThrough(from: LocalDate): LocalDate = from.plusDays((days - 1).toLong())

    /** The whole fill range of [days] from [from], inclusive. */
    fun fillRange(from: LocalDate): ClosedRange<LocalDate> = from..fillThrough(from)

    /**
     * Moves the start of a fill range [steps] ranges forward (or back when
     * negative): the prev/next arrows move by [days].
     */
    fun shiftFillStart(from: LocalDate, steps: Int = 1): LocalDate =
        from.plusDays(days.toLong() * steps)
}

/**
 * The setup cards of the pill organizer, in the order the spec lists them:
 * Week 1/2/3/4 a day, Month (31 days, 1 a day), One day (4 a day).
 *
 * Each card creates the same number of days and compartments at the default
 * starts; labels stay null so the UI shows its localized default names.
 */
enum class OrganizerPreset(
    val days: Int,
    val compartmentsPerDay: Int,
    val defaultStarts: List<LocalTime>,
) {
    WEEK_1_A_DAY(7, 1, listOf(LocalTime.of(5, 0))),
    WEEK_2_A_DAY(7, 2, listOf(LocalTime.of(5, 0), LocalTime.of(16, 0))),
    WEEK_3_A_DAY(7, 3, listOf(LocalTime.of(5, 0), LocalTime.of(11, 0), LocalTime.of(17, 0))),
    WEEK_4_A_DAY(
        7,
        4,
        listOf(LocalTime.of(5, 0), LocalTime.of(11, 0), LocalTime.of(16, 0), LocalTime.of(21, 0)),
    ),
    MONTH_31_DAYS(31, 1, listOf(LocalTime.of(5, 0))),
    ONE_DAY_4_A_DAY(
        1,
        4,
        listOf(LocalTime.of(5, 0), LocalTime.of(11, 0), LocalTime.of(16, 0), LocalTime.of(21, 0)),
    ),
    ;

    /** Whether this preset is a seven-day week organizer. */
    val isWeek: Boolean get() = days == 7

    /** The preset's compartments: default starts, all labels null. */
    fun defaultCompartments(): List<OrganizerCompartment> =
        defaultStarts.map { OrganizerCompartment(starts = it, label = null) }

    /** A new, unfilled organizer for [patientId] with this preset's shape. */
    fun organizer(
        patientId: PatientId,
        weekStart: DayOfWeek = DayOfWeek.MONDAY,
    ): PillOrganizer = PillOrganizer(
        patientId = patientId,
        days = days,
        compartments = defaultCompartments(),
        weekStart = weekStart,
    )

    companion object {
        /** The preset with this shape, or null when the saved organizer has a custom size. */
        fun matching(days: Int, compartmentsPerDay: Int): OrganizerPreset? =
            entries.firstOrNull { it.days == days && it.compartmentsPerDay == compartmentsPerDay }

        /** The default starts for a compartment count (1..4), or null outside 1..4. */
        fun startsFor(compartmentsPerDay: Int): List<LocalTime>? =
            entries.firstOrNull { it.compartmentsPerDay == compartmentsPerDay }?.defaultStarts
    }
}

/**
 * The pill organizer rules (D35), in one place.
 *
 * The numbers mirror the check constraints of `meds.pill_organizers` and the
 * server's `organizer_compartments_are_valid` function, so a local save is
 * rejected before it reaches the upload queue, where a constraint failure could
 * only be reported as a permanent error.
 */
object OrganizerRules {

    /** Mirrors `meds.pill_organizers_days_range`. */
    const val MIN_DAYS: Int = 1
    const val MAX_DAYS: Int = 31

    /** Mirrors `meds.organizer_compartments_are_valid`. */
    const val MIN_COMPARTMENTS: Int = 1
    const val MAX_COMPARTMENTS: Int = 4

    /** A label is null or 1..40 characters. */
    const val MIN_LABEL_LENGTH: Int = 1
    const val MAX_LABEL_LENGTH: Int = 40

    /** Intrinsic rules: days, compartments, ascending starts, labels and fill bounds. */
    fun validate(organizer: PillOrganizer): MedicationValidation {
        val errors = mutableSetOf<MedicationField>()

        if (organizer.days !in MIN_DAYS..MAX_DAYS) {
            errors += MedicationField.ORGANIZER_DAYS
        }
        if (organizer.compartments.size !in MIN_COMPARTMENTS..MAX_COMPARTMENTS) {
            errors += MedicationField.ORGANIZER_COMPARTMENTS
        }
        if (organizer.compartments.any {
                compartment ->
                val label = compartment.label
                label != null && label.length !in MIN_LABEL_LENGTH..MAX_LABEL_LENGTH
            }
        ) {
            errors += MedicationField.ORGANIZER_COMPARTMENT_LABEL
        }
        val ascending = organizer.compartments.zipWithNext().all { (first, second) ->
            second.starts.isAfter(first.starts)
        }
        if (!ascending) {
            errors += MedicationField.ORGANIZER_COMPARTMENT_STARTS
        }

        val from = organizer.filledFrom
        val through = organizer.filledThrough
        if ((from == null) != (through == null)) {
            errors += MedicationField.ORGANIZER_FILL_RANGE
        }
        if (from != null && through != null && through.isBefore(from)) {
            errors += MedicationField.ORGANIZER_FILL_RANGE
        }

        return MedicationValidation(errors)
    }

    /**
     * The index of the compartment [time] belongs to: the last start at or
     * before [time], or the last compartment when [time] is before every
     * start (overnight wrap).
     */
    fun compartmentIndexFor(compartments: List<OrganizerCompartment>, time: LocalTime): Int {
        require(compartments.isNotEmpty()) { "An organizer needs at least one compartment" }
        return compartments.indices.lastOrNull { index ->
            !compartments[index].starts.isAfter(time)
        } ?: compartments.lastIndex
    }

    /**
     * The default first day of a fill for [organizer] given [today]:
     *
     * - a week organizer (`days == 7`) fills the week aligned on
     *   [PillOrganizer.weekStart] that contains tomorrow (Sun 20 Dec →
     *   Mon 21..Sun 27 with a Monday week start);
     * - otherwise the day after [PillOrganizer.filledThrough] when that fill
     *   has not ended before today, else tomorrow.
     */
    fun defaultFillFrom(organizer: PillOrganizer, today: LocalDate): LocalDate {
        val tomorrow = today.plusDays(1)
        val through = organizer.filledThrough
        if (organizer.days == 7) {
            val week = tomorrow.with(TemporalAdjusters.previousOrSame(organizer.weekStart))
            // A week that is already filled is not offered again: the next
            // unfilled week, still aligned on the week start, comes first.
            return if (through != null && !through.isBefore(organizer.fillThrough(week))) {
                through.plusDays(1).with(TemporalAdjusters.previousOrSame(organizer.weekStart))
                    .let { if (it.isAfter(through)) it else it.plusWeeks(1) }
            } else {
                week
            }
        }
        return if (through != null && !through.isBefore(today)) through.plusDays(1) else tomorrow
    }

    /** Whether [form] goes in the pill organizer: tablets and capsules only. */
    fun isOrganizerEligible(form: MedicationForm): Boolean = form.isOrganizerEligible
}
