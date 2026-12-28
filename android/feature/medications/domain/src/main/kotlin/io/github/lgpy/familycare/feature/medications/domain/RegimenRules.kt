package io.github.lgpy.familycare.feature.medications.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The regimen rules from docs/domain/medications.md, including versioning
 * (D9): a dose change never edits a regimen, it ends the current version and
 * starts a new one.
 *
 * Everything here is pure and clock-free: callers pass the date a change takes
 * effect, so the same rules run in tests, in the app and (mirrored in
 * TypeScript) on the server.
 *
 * ### Versioning contract
 * - [changeRegimen] requires `effectiveFrom > current.startDate`; a change on
 *   the day the regimen started would leave a zero-day version and make history
 *   ambiguous. The UI asks for the next day instead.
 * - When the current version has an end date, a change may take effect at most
 *   on that last day. Later than that would leave the new version no days (or,
 *   further out, days with no regimen); that is a new regimen, not a change.
 * - The new version inherits the current version's end, so a treatment that was
 *   due to stop on 30 April still stops on 30 April after a dose change, unless
 *   the change says how long it lasts from then on.
 * - [changeLength] moves the end of the version in use, either way, as long as
 *   neither the old nor the new end is already past (D41).
 * - [stop] may only move the end date earlier, never later, and never before the
 *   start date.
 */
object RegimenRules {

    /** At most this many fixed times per day; more is a data-entry mistake. */
    const val MAX_TIMES_PER_DAY: Int = 12

    /** Mirrors `meds.regimens_interval_range`. */
    const val MIN_INTERVAL_DAYS: Int = 2
    const val MAX_INTERVAL_DAYS: Int = 365

    /**
     * The intrinsic rules: the schedule fields agree with the schedule type,
     * the date bounds are ordered, and the times are storable.
     *
     * Ordering of [Regimen.times] is **not** an error: the model sorts them
     * ([Regimen.sortedTimes], [Regimen.normalized]) so a caller may pass them in
     * any order. Duplicate times are an error because the quantity of the
     * second would be ambiguous.
     */
    fun validate(regimen: Regimen): MedicationValidation {
        val errors = mutableSetOf<MedicationField>()

        when (regimen.scheduleType) {
            ScheduleType.DAILY -> {
                if (regimen.weekdays != null) errors += MedicationField.REGIMEN_WEEKDAYS
                if (regimen.intervalDays != null) errors += MedicationField.REGIMEN_INTERVAL_DAYS
            }

            ScheduleType.WEEKDAYS -> {
                if (!WeekdayMask.isValid(regimen.weekdays)) {
                    errors += MedicationField.REGIMEN_WEEKDAYS
                }
                if (regimen.intervalDays != null) errors += MedicationField.REGIMEN_INTERVAL_DAYS
            }

            ScheduleType.EVERY_N_DAYS -> {
                val interval = regimen.intervalDays
                if (interval == null || interval !in MIN_INTERVAL_DAYS..MAX_INTERVAL_DAYS) {
                    errors += MedicationField.REGIMEN_INTERVAL_DAYS
                }
                if (regimen.weekdays != null) errors += MedicationField.REGIMEN_WEEKDAYS
            }
        }

        val endDate = regimen.endDate
        if (endDate != null && endDate.isBefore(regimen.startDate)) {
            errors += MedicationField.REGIMEN_END_DATE
        }
        if (endDate == null && regimen.lastDoseAt != null) {
            errors += MedicationField.REGIMEN_END_DATE
        }

        val times = regimen.times
        if (times.size !in 1..MAX_TIMES_PER_DAY) {
            errors += MedicationField.REGIMEN_TIMES
        }
        if (times.any { !it.isValid }) {
            errors += MedicationField.REGIMEN_TIMES
        }
        if (times.map { it.time }.toSet().size != times.size) {
            errors += MedicationField.REGIMEN_TIMES
        }

        return MedicationValidation(errors)
    }

    /**
     * [regimen] as a new medicine's first schedule added at [now]: when it starts
     * today in its own zone, it begins at the next dose. One that already has a
     * first dose keeps it, because the length of a course was counted from there. The minute is kept, so a
     * dose due in the minute the medicine is added still counts. A past or future
     * start date was chosen on purpose and is left alone.
     */
    fun startingAtNextDose(regimen: Regimen, now: Instant): Regimen =
        if (regimen.firstDoseAt == null &&
            regimen.startDate == now.atZone(regimen.timeZone).toLocalDate()
        ) {
            regimen.copy(firstDoseAt = now.truncatedTo(ChronoUnit.MINUTES))
        } else {
            regimen
        }

    /**
     * A new version of [current] from [effectiveFrom], keeping the medication,
     * the treatment's end date and (unless overridden) the zone and schedule.
     *
     * [current] is ended on the day before [effectiveFrom]; the returned
     * [RegimenChange.Changed] pair therefore never overlaps and never leaves a
     * gap. When the dates allow the change, both rows are validated and every
     * field error is returned together so the form can mark all of them at once;
     * a rejected date returns only the date error.
     *
     * The caller supplies [newId] (generated on the phone, D3) and must not
     * reuse the current version's id.
     *
     * @param times The new times (quantity changes live here). Defaults to the
     *   current ones.
     * @param length How long the treatment lasts from here. Null keeps the current
     *   end.
     */
    fun changeRegimen(
        current: Regimen,
        effectiveFrom: LocalDate,
        newId: RegimenId,
        times: List<DoseTime> = current.times,
        scheduleType: ScheduleType = current.scheduleType,
        weekdays: Int? = current.weekdays,
        intervalDays: Int? = current.intervalDays,
        timeZone: ZoneId = current.timeZone,
        length: TreatmentLength? = null,
    ): RegimenChange {
        require(newId != current.id) { "A regimen change needs a new id" }

        val errors = mutableSetOf<MedicationField>()

        if (!effectiveFrom.isAfter(current.startDate)) {
            // A change on (or before) the first day would leave a zero-day version.
            errors += MedicationField.REGIMEN_START_DATE
        }
        val currentEnd = current.endDate
        if (currentEnd != null && effectiveFrom.isAfter(currentEnd)) {
            // The current version ends before the change: the new version would
            // have no days. Starting a new regimen is the right operation.
            errors += MedicationField.REGIMEN_START_DATE
        }

        if (errors.isNotEmpty()) {
            return RegimenChange.Rejected(errors)
        }

        val ended = current.copy(endDate = effectiveFrom.minusDays(1)).normalized()
        val started = Regimen(
            id = newId,
            medicationId = current.medicationId,
            scheduleType = scheduleType,
            startDate = effectiveFrom,
            timeZone = timeZone,
            times = times,
            endDate = if (length == null) currentEnd else length.endDate,
            weekdays = weekdays,
            intervalDays = intervalDays,
            lastDoseAt = if (length == null) current.lastDoseAt else length.lastDoseAt,
        ).normalized()

        errors += validate(ended).errors
        errors += validate(started).errors
        if (errors.isNotEmpty()) {
            return RegimenChange.Rejected(errors)
        }
        return RegimenChange.Changed(ended = ended, started = started)
    }

    /**
     * Ends [regimen] on [lastDay] (inclusive), the treatment being stopped or
     * finished.
     *
     * The new end date may not be before [Regimen.startDate] — a regimen must
     * keep at least one day — and may not be after an existing end date,
     * because stopping never extends a treatment. Use [changeRegimen] to change
     * the schedule.
     */
    fun stop(regimen: Regimen, lastDay: LocalDate): RegimenStop {
        val errors = mutableSetOf<MedicationField>()

        if (lastDay.isBefore(regimen.startDate)) {
            errors += MedicationField.REGIMEN_END_DATE
        }
        val currentEnd = regimen.endDate
        if (currentEnd != null && lastDay.isAfter(currentEnd)) {
            errors += MedicationField.REGIMEN_END_DATE
        }
        if (errors.isNotEmpty()) {
            return RegimenStop.Rejected(errors)
        }

        val stopped = regimen.copy(endDate = lastDay).normalized()
        errors += validate(stopped).errors
        return if (errors.isEmpty()) {
            RegimenStop.Stopped(stopped)
        } else {
            RegimenStop.Rejected(errors)
        }
    }

    /**
     * [regimen] with its end moved to [length], for a treatment that is extended,
     * shortened or no longer has an end.
     *
     * The past never changes: a version that has already ended before [today] is
     * history ([CourseRules.startedAgain] is the way to take it again), and the
     * new end may not be before [today] or the start date.
     */
    fun changeLength(regimen: Regimen, length: TreatmentLength, today: LocalDate): RegimenLengthChange {
        val changed = regimen.copy(endDate = length.endDate, lastDoseAt = length.lastDoseAt).normalized()
        val inThePast = regimen.endDate?.isBefore(today) == true || length.endDate?.isBefore(today) == true
        val errors = validate(changed).errors +
            if (inThePast) setOf(MedicationField.REGIMEN_END_DATE) else emptySet()
        return if (errors.isEmpty()) {
            RegimenLengthChange.Changed(changed)
        } else {
            RegimenLengthChange.Rejected(errors)
        }
    }

    /**
     * Every pair of versions of the same medication whose date ranges intersect.
     *
     * Adjacent versions (one ends on 9 March, the next starts on 10 March) do
     * not overlap. An open-ended version extends to infinity, so it overlaps
     * every later version of the same medication. Regimens of different
     * medications are never compared.
     */
    fun findOverlaps(regimens: List<Regimen>): List<RegimenOverlap> {
        val overlaps = mutableListOf<RegimenOverlap>()
        val byMedication = regimens.groupBy { it.medicationId }
        byMedication.forEach { (_, versions) ->
            val ordered = versions.sortedWith(
                compareBy({ it.startDate }, { it.endDate ?: LocalDate.MAX }, { it.id.value }),
            )
            for (i in ordered.indices) {
                for (j in i + 1 until ordered.size) {
                    val earlier = ordered[i]
                    val later = ordered[j]
                    // `ordered` is by start date, so only the later start needs
                    // comparing against the earlier end.
                    val earlierEnd = earlier.endDate ?: LocalDate.MAX
                    if (!later.startDate.isAfter(earlierEnd)) {
                        overlaps += RegimenOverlap(earlier = earlier, later = later)
                    }
                }
            }
        }
        return overlaps.sortedWith(
            compareBy(
                { it.earlier.medicationId.value },
                { it.earlier.startDate },
                { it.later.startDate },
                { it.earlier.id.value },
                { it.later.id.value },
            ),
        )
    }

    /** Whether any two versions of the same medication overlap. */
    fun hasOverlaps(regimens: List<Regimen>): Boolean = findOverlaps(regimens).isNotEmpty()

    /**
     * The overlap rule as a validation, for a screen that saves a whole
     * medication's version list at once.
     */
    fun validateNoOverlap(regimens: List<Regimen>): MedicationValidation =
        if (hasOverlaps(regimens)) {
            MedicationValidation(setOf(MedicationField.REGIMEN_OVERLAP))
        } else {
            MedicationValidation()
        }
}

/** The outcome of [RegimenRules.changeRegimen]. */
sealed interface RegimenChange {

    /** Both rows to persist: the ended current version and the new one. */
    data class Changed(val ended: Regimen, val started: Regimen) : RegimenChange

    /** Nothing may be saved; [errors] says which fields to mark. */
    data class Rejected(val errors: Set<MedicationField>) : RegimenChange
}

/** The outcome of [RegimenRules.changeLength]. */
sealed interface RegimenLengthChange {

    /** The regimen with its new end. */
    data class Changed(val regimen: Regimen) : RegimenLengthChange

    /** Nothing may be saved; [errors] says which fields to mark. */
    data class Rejected(val errors: Set<MedicationField>) : RegimenLengthChange
}

/** The outcome of [RegimenRules.stop]. */
sealed interface RegimenStop {

    /** The regimen with its end date set to the last day. */
    data class Stopped(val regimen: Regimen) : RegimenStop

    /** Nothing may be saved; [errors] says which fields to mark. */
    data class Rejected(val errors: Set<MedicationField>) : RegimenStop
}

/**
 * Two versions of one medication whose inclusive date ranges intersect,
 * `earlier` being the one that starts first.
 */
data class RegimenOverlap(val earlier: Regimen, val later: Regimen)
