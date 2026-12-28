package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * How long a medicine is taken: the answer to "For how long?".
 *
 * - No end: everything null.
 * - A number of days or doses: [endDate] and [lastDoseAt], so a course that
 *   starts partway through a day also ends partway through one.
 * - Until a date: [endDate] alone, and every dose on that day counts.
 * - Not sure yet: [reviewOn] alone. The date only asks; it never stops doses.
 */
data class TreatmentLength(
    val endDate: LocalDate? = null,
    val lastDoseAt: Instant? = null,
    val reviewOn: LocalDate? = null,
)

/**
 * Where an ending treatment stands.
 *
 * @param left The doses from today on that nobody has recorded, in order.
 * @param lastDose The last dose of the treatment, past or future.
 */
data class CourseProgress(
    val totalDoses: Int,
    val left: List<DoseSlot>,
    val lastDose: DoseSlot,
) {
    val dosesLeft: Int get() = left.size
    val isFinished: Boolean get() = left.isEmpty()
}

/**
 * The arithmetic of a treatment that ends.
 *
 * Everything is counted from the doses [DoseSlotRules] produces, never from an
 * average, so "7 days, three times a day" is 21 doses whenever it starts.
 */
object CourseRules {

    const val MAX_DAYS: Int = 365

    /** Twelve times a day for a year. */
    const val MAX_DOSES: Int = MAX_DAYS * RegimenRules.MAX_TIMES_PER_DAY

    /** The first dose of [regimen], or null when its schedule never occurs. */
    fun firstDose(regimen: Regimen): DoseSlot? = DoseSlotRules.doseSlots(
        listOf(regimen),
        regimen.startDate,
        regimen.startDate.plusDays(LONGEST_GAP_DAYS),
    ).firstOrNull()

    /** The last dose of an ending [regimen], or null when it is open or has none. */
    fun lastDose(regimen: Regimen): DoseSlot? {
        val end = regimen.endDate ?: return null
        return DoseSlotRules.doseSlots(listOf(regimen), end.minusDays(LONGEST_GAP_DAYS), end).lastOrNull()
    }

    /** Every dose of an ending [regimen], or null while it is open. */
    fun doses(regimen: Regimen): List<DoseSlot>? =
        regimen.endDate?.let { DoseSlotRules.doseSlots(listOf(regimen), regimen.startDate, it) }

    /**
     * [regimen] lasting [days] full days from [from] (its own first dose unless
     * it continues an earlier version), or null when no dose falls in them.
     */
    fun lastingDays(regimen: Regimen, days: Int, from: LocalDateTime? = null): Regimen? {
        if (days !in 1..MAX_DAYS) return null
        val open = regimen.open()
        val start = from ?: firstDose(open)?.scheduledLocal ?: return null
        val until = start.plusDays(days.toLong())
        return DoseSlotRules.doseSlots(listOf(open), open.startDate, until.toLocalDate())
            .lastOrNull { it.scheduledLocal.isBefore(until) }
            ?.let { open.endingWith(it) }
    }

    /** [regimen] ending with its dose number [doses], or null when that is out of range. */
    fun lastingDoses(regimen: Regimen, doses: Int): Regimen? {
        if (doses !in 1..MAX_DOSES) return null
        val open = regimen.open()
        val first = firstDose(open) ?: return null
        val daysPerOccurrence = when (open.scheduleType) {
            ScheduleType.DAILY -> 1
            ScheduleType.WEEKDAYS -> DAYS_IN_WEEK
            ScheduleType.EVERY_N_DAYS -> open.intervalDays ?: return null
        }
        return DoseSlotRules.doseSlots(
            listOf(open),
            open.startDate,
            first.localDate.plusDays(doses.toLong() * daysPerOccurrence),
        ).getOrNull(doses - 1)?.let { open.endingWith(it) }
    }

    /**
     * [regimen] going on for [days] more days after its last dose, or null when
     * it has no end or no dose falls in them. A treatment that ends on a date
     * keeps ending with a whole day.
     */
    fun extendedBy(regimen: Regimen, days: Int): Regimen? {
        val end = regimen.endDate ?: return null
        if (days !in 1..MAX_DAYS) return null
        if (regimen.lastDoseAt == null) return regimen.copy(endDate = end.plusDays(days.toLong()))
        val last = lastDose(regimen)?.scheduledLocal ?: return null
        val until = last.plusDays(days.toLong())
        val open = regimen.open()
        return DoseSlotRules.doseSlots(listOf(open), last.toLocalDate(), until.toLocalDate())
            .lastOrNull { it.scheduledLocal.isAfter(last) && !it.scheduledLocal.isAfter(until) }
            ?.let { open.endingWith(it) }
    }

    /**
     * A finished [regimen] taken again from the next dose after [now], for
     * [days] days. It is a new version: the days in between were never due.
     */
    fun startedAgain(regimen: Regimen, days: Int, now: Instant, newId: RegimenId): Regimen? {
        val again = regimen.open().copy(
            id = newId,
            startDate = now.atZone(regimen.timeZone).toLocalDate(),
            firstDoseAt = null,
        )
        return lastingDays(RegimenRules.startingAtNextDose(again, now), days)
    }

    /**
     * How many days, counted from [from], an ending [regimen] takes: the number
     * [lastingDays] would need to end with the same dose. Null while it is open.
     */
    fun daysOf(regimen: Regimen, from: LocalDateTime? = null): Int? {
        val last = lastDose(regimen)?.scheduledLocal ?: return null
        val first = from ?: firstDose(regimen)?.scheduledLocal ?: return null
        return ChronoUnit.DAYS.between(first, last).toInt() + 1
    }

    /**
     * The versions that make up the treatment being taken now, oldest first: the
     * latest one and those that led to it without a break.
     */
    fun currentRun(regimens: List<Regimen>): List<Regimen> {
        val run = ArrayDeque<Regimen>()
        regimens.sortedByDescending { it.startDate }.forEach { version ->
            val next = run.firstOrNull()
            if (next != null && version.endDate?.plusDays(1) != next.startDate) return run
            run.addFirst(version)
        }
        return run
    }

    /**
     * The doses left from [today] on, or null while the treatment has no end.
     *
     * A dose due earlier today still counts until it is recorded, so its tablet
     * is not reported as spare while it may still be given.
     */
    fun dosesLeft(regimens: List<Regimen>, entries: List<DoseLogEntry>, today: LocalDate): List<DoseSlot>? {
        val end = endOf(regimens) ?: return null
        val recorded = DoseLogRules.effectiveEntries(entries)
            .mapTo(hashSetOf()) { DoseSlotId(it.regimenId, it.scheduledLocal) }
        return DoseSlotRules.doseSlots(regimens, today, end).filter { it.slotId !in recorded }
    }

    /** Where the treatment stands on [today], or null while it has no end. */
    fun progress(regimens: List<Regimen>, entries: List<DoseLogEntry>, today: LocalDate): CourseProgress? {
        val run = currentRun(regimens)
        val left = dosesLeft(run, entries, today) ?: return null
        val all = run.flatMap { doses(it).orEmpty() }
        return CourseProgress(
            totalDoses = all.size,
            left = left,
            lastDose = all.lastOrNull() ?: return null,
        )
    }

    /** What a set of doses takes out of stock. */
    fun quantityOf(doses: List<DoseSlot>): BigDecimal =
        doses.fold(BigDecimal.ZERO) { total, slot -> total + slot.quantity }

    private fun endOf(regimens: List<Regimen>): LocalDate? =
        if (regimens.any { it.isOpenEnded }) null else regimens.mapNotNull { it.endDate }.maxOrNull()

    private fun Regimen.open(): Regimen = copy(endDate = null, lastDoseAt = null)

    private fun Regimen.endingWith(last: DoseSlot): Regimen =
        copy(endDate = last.localDate, lastDoseAt = last.instant)

    private const val DAYS_IN_WEEK = 7

    /** The longest a schedule can go without a dose ([RegimenRules.MAX_INTERVAL_DAYS]). */
    private const val LONGEST_GAP_DAYS = 365L
}