package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalTime

/**
 * One medication and its regimen versions, as the fill planner needs them.
 *
 * The data layer's `MedicationWithRegimens` is deliberately not reused, for
 * the same reason as [ReminderSource]: that type belongs to the module's data
 * layer and the planner stays pure Kotlin (D22).
 */
data class OrganizerSource(
    val medication: Medication,
    val regimens: List<Regimen>,
)

/** The identity of one cell of the box: a column, 0-based, and a compartment. */
data class OrganizerCellKey(
    val day: Int,
    val compartmentIndex: Int,
)

/** One medication's merged quantity in a cell. */
data class OrganizerFillEntry(
    val medication: Medication,
    val quantity: BigDecimal,
)

/**
 * One cell of the box.
 *
 * [entries] holds the medications that go in the cell, merged per medication
 * (two doses of the same medicine in one compartment add up). [short] holds the
 * medicines with a dose that belongs here but is not in stock: the box then
 * draws a dashed placeholder.
 */
data class OrganizerFillCell(
    val day: Int,
    val compartmentIndex: Int,
    val entries: List<OrganizerFillEntry>,
    val short: List<Medication>,
) {

    /** This cell's map key. */
    val key: OrganizerCellKey get() = OrganizerCellKey(day, compartmentIndex)
}

/**
 * One dose slot of a medication in the box.
 *
 * [day] is its column in the box. [date] is only for naming its weekday; no
 * date is shown (D39).
 *
 * [short] is true when the slot is beyond the medication's tracked stock (the
 * plan fills the box from its first column); a short slot is left out of the
 * cells and listed in the shortage warning instead.
 *
 * [compartmentIndex] is where it goes; [timeCompartmentIndex] is where its time
 * belongs. They differ when the user's filling group has its own space (D38).
 */
data class OrganizerDose(
    val medication: Medication,
    val day: Int,
    val date: LocalDate,
    val compartmentIndex: Int,
    val scheduledTime: LocalTime,
    val quantity: BigDecimal,
    val short: Boolean,
    val timeCompartmentIndex: Int = compartmentIndex,
) {

    /** The cell this dose belongs to. */
    val key: OrganizerCellKey get() = OrganizerCellKey(day, compartmentIndex)

    /** The row of the filling groups this dose is part of. */
    val item: OrganizerFillItem get() = OrganizerFillItem(medication.id, timeCompartmentIndex)
}

/**
 * One medication's totals for the whole box.
 *
 * [totalQuantity] is what stock allows into the box (the sum of the filled
 * doses); [neededQuantity] is what a full box takes, and [shortQuantity] how
 * much of that is missing. [tabletsToSplit] is `ceil(sum of fractional parts)`
 * of the filled doses when any dose is fractional, else 0. [doses] has every
 * slot, filled and short, in the order of the box.
 *
 * [repeatEveryDays] is 1 for a daily medicine, 7 for a weekly one, N for every
 * N days, or null when no single number says it (Mon, Wed and Fri).
 */
data class OrganizerMedicationPlan(
    val medication: Medication,
    val doses: List<OrganizerDose>,
    val totalQuantity: BigDecimal,
    val neededQuantity: BigDecimal,
    val shortQuantity: BigDecimal,
    val tabletsToSplit: Int,
    val repeatEveryDays: Int?,
) {

    /** Doses placed in cells, in the order of the box. */
    val filledDoses: List<OrganizerDose> get() = doses.filterNot { it.short }

    /** The compartments it belongs in, filled or short. */
    val compartments: List<Int> get() = doses.map { it.compartmentIndex }.distinct().sorted()

    /** The columns it belongs in, filled or short. */
    val days: List<Int> get() = doses.map { it.day }.distinct().sorted()

    /** Whether any slot of this medicine is short. */
    val hasShortage: Boolean get() = doses.any { it.short }

    /** Whether the medicine has at least one filled dose. */
    val isFilled: Boolean get() = doses.any { !it.short }

    /** Whether a cut tablet leaves half over at the end of the box. */
    val leavesSpareHalf: Boolean get() = totalQuantity.remainder(BigDecimal.ONE).signum() != 0

    /**
     * What to put where: one entry per different quantity and set of columns,
     * so 1 in the morning and ½ at night are two, and the same dose in two
     * compartments is one. Short doses are left out.
     */
    val placements: List<OrganizerPlacement>
        get() = filledDoses
            .groupBy { it.compartmentIndex }
            .toSortedMap()
            .flatMap { (compartment, inCompartment) ->
                inCompartment
                    .groupBy { it.day }
                    .mapValues { (_, sameDay) ->
                        QuantityRules.normalize(
                            sameDay.fold(BigDecimal.ZERO) { sum, dose -> sum + dose.quantity },
                        )
                    }
                    .entries
                    .groupBy({ it.value }, { it.key })
                    .map { (quantity, days) -> Triple(quantity, days.sorted(), compartment) }
            }
            .groupBy({ it.first to it.second }, { it.third })
            .map { (key, compartments) -> OrganizerPlacement(key.first, compartments, key.second) }
}

/** Put [quantity] in each of [compartments] in each of the columns [days]. */
data class OrganizerPlacement(
    val quantity: BigDecimal,
    val compartments: List<Int>,
    val days: List<Int>,
)

/**
 * What goes in every cell of the box, the per-medication totals, what is short
 * and the medicines kept out of the organizer (forms other than tablets and
 * capsules).
 *
 * [cells] is keyed by (column, compartment index) and holds only cells that
 * have at least one filled entry or at least one short dose. [medications]
 * lists the eligible medicines with doses in the box, and [keptOut] the
 * non-eligible ones. [groups] are the filling groups, some possibly empty (D38).
 *
 * [firstDay] is the first day planned for; it is never shown. [startsTomorrow]
 * is true when the box is not whole weeks and something in it is not taken
 * every day, so the user must know which day the first column is.
 */
data class OrganizerFillPlan(
    val organizer: PillOrganizer,
    val firstDay: LocalDate,
    val cells: Map<OrganizerCellKey, OrganizerFillCell>,
    val medications: List<OrganizerMedicationPlan>,
    val keptOut: List<Medication>,
    val groups: List<OrganizerArrangedGroup> = emptyList(),
    val startsTomorrow: Boolean = false,
) {

    /** The cell at ([day], [compartmentIndex]), or null when nothing goes there. */
    fun cell(day: Int, compartmentIndex: Int): OrganizerFillCell? =
        cells[OrganizerCellKey(day, compartmentIndex)]

    /** Whether any eligible medicine is short of stock for a full box. */
    val hasShortage: Boolean get() = medications.any { it.hasShortage }

    /** Whether [medPlan] goes in every column of the box. */
    fun isEveryDay(medPlan: OrganizerMedicationPlan): Boolean = medPlan.days.size == organizer.days
}

/**
 * Computes an [OrganizerFillPlan] from the organizer, the patient's medications
 * with their regimen versions and the stock on hand.
 *
 * Deliberately mirrors [ReminderPlanning]: pure Kotlin, takes [OrganizerSource]s
 * instead of the data layer's `MedicationWithRegimens`, and leaves time and
 * stock to the caller.
 *
 * ### Schedule
 * The box holds the next `days` days from `firstDay`, so a course about to end
 * or a changed dose is right without the user choosing a range. A box of whole
 * weeks puts each day in its own weekday's column, Monday first
 * ([PillOrganizer.columnOf]). A stop takes effect at [Medication.stoppedAt]:
 * doses after it are never planned, even if a regimen row was not ended. Only
 * tablets and capsules are placed; other forms with doses in these days are
 * listed in [OrganizerFillPlan.keptOut].
 *
 * ### Compartments
 * A dose goes in the compartment its time belongs to, unless its filling group
 * has a space of its own (D38, [OrganizerGrouping]).
 *
 * ### Stock
 * [stock] holds the tracked current quantity of each medication (the caller
 * takes it from `StockOverview.summary.stock` where `StockOverview.tracked`
 * is true; an absent id means untracked and is never short). The box is filled
 * from its first column, and the doses beyond the stock are marked short.
 */
object OrganizerPlanning {

    /**
     * @param stock Tracked current stock by medication id; missing means
     *   untracked (never short). Values may be negative; everything is short
     *   in that case.
     * @param compartmentNames The compartments' names on screen, by index, for
     *   groups that use the compartment they are named after.
     */
    fun fillPlan(
        organizer: PillOrganizer,
        sources: List<OrganizerSource>,
        firstDay: LocalDate,
        stock: Map<MedicationId, BigDecimal> = emptyMap(),
        compartmentNames: List<String> = organizer.compartments.map { it.label.orEmpty() },
    ): OrganizerFillPlan {
        require(organizer.compartments.isNotEmpty()) {
            "An organizer needs at least one compartment"
        }
        val lastDay = firstDay.plusDays(organizer.days - 1L)
        val dosesByTime = mutableListOf<List<OrganizerDose>>()
        val repeats = mutableMapOf<MedicationId, Int?>()
        val keptOut = mutableListOf<Medication>()
        val cellBuilders = linkedMapOf<OrganizerCellKey, CellBuilder>()
        var notDaily = false

        sources.forEach { source ->
            val medication = source.medication
            val regimens = source.regimens
            val stoppedAt = medication.stoppedAt
            if (stoppedAt == null && medication.form.isOrganizerEligible) {
                notDaily = notDaily || regimens.any {
                    it.scheduleType != ScheduleType.DAILY && it.endDate?.isBefore(firstDay) != true
                }
            }

            val slots = DoseSlotRules.doseSlots(regimens, firstDay, lastDay)
                .filter { slot ->
                    slot.medicationId == medication.id &&
                        (stoppedAt == null || !slot.instant.isAfter(stoppedAt))
                }
            if (slots.isEmpty()) return@forEach

            if (!medication.form.isOrganizerEligible) {
                keptOut += medication
                return@forEach
            }

            val used = slots.map { it.regimenId }.toSet()
            repeats[medication.id] = regimens.filter { it.id in used }
                .map(::repeatEveryDays)
                .distinct()
                .singleOrNull()

            val available = stock[medication.id]
            var cumulative = BigDecimal.ZERO
            dosesByTime += slots
                .map { slot -> organizer.columnOf(firstDay, slot.localDate) to slot }
                .sortedWith(compareBy({ it.first }, { it.second.localTime }))
                .map { (day, slot) ->
                    val quantity = QuantityRules.normalize(slot.quantity)
                    cumulative = QuantityRules.normalize(cumulative + quantity)
                    OrganizerDose(
                        medication = medication,
                        day = day,
                        date = slot.localDate,
                        compartmentIndex = organizer.compartmentIndexFor(slot.localTime),
                        scheduledTime = slot.localTime,
                        quantity = quantity,
                        short = available != null && cumulative > available,
                    )
                }
        }

        dosesByTime.sortWith(
            compareBy({ it.first().medication.name.lowercase() }, { it.first().medication.id.value }),
        )
        val groups = OrganizerGrouping.arrange(
            available = dosesByTime.flatMap { doses ->
                doses.map { it.item }.distinct().sortedBy { it.compartmentIndex }
            },
            groups = organizer.fillGroups,
            compartmentNames = compartmentNames,
        )
        val compartmentOf = groups
            .flatMap { group -> group.items.map { it to group.compartmentOf(it) } }
            .toMap()

        val medicationPlans = dosesByTime.map { byTime ->
            val medication = byTime.first().medication
            val doses = byTime.map { it.copy(compartmentIndex = compartmentOf.getValue(it.item)) }
            val filledDoses = doses.filterNot { it.short }
            val neededQuantity = doses.total()
            val fractionalSum = filledDoses.fold(BigDecimal.ZERO) { sum, dose ->
                sum + dose.quantity.remainder(BigDecimal.ONE)
            }

            doses.forEach { dose ->
                val builder = cellBuilders.getOrPut(dose.key) { CellBuilder() }
                if (dose.short) {
                    builder.short += dose.medication
                } else {
                    builder.add(dose.medication, dose.quantity)
                }
            }

            OrganizerMedicationPlan(
                medication = medication,
                doses = doses,
                totalQuantity = filledDoses.total(),
                neededQuantity = neededQuantity,
                shortQuantity = stock[medication.id]
                    ?.let { (neededQuantity - it.max(BigDecimal.ZERO)).max(BigDecimal.ZERO) }
                    ?.let(QuantityRules::normalize)
                    ?: BigDecimal.ZERO,
                tabletsToSplit = fractionalSum.setScale(0, RoundingMode.CEILING).toInt(),
                repeatEveryDays = repeats[medication.id],
            )
        }

        keptOut.sortWith(KEPT_OUT_ORDER)

        val cells = linkedMapOf<OrganizerCellKey, OrganizerFillCell>()
        cellBuilders.entries
            .sortedWith(compareBy({ it.key.day }, { it.key.compartmentIndex }))
            .forEach { (key, builder) ->
                cells[key] = OrganizerFillCell(
                    day = key.day,
                    compartmentIndex = key.compartmentIndex,
                    entries = builder.entries(),
                    short = builder.short.toList(),
                )
            }

        return OrganizerFillPlan(
            organizer = organizer,
            firstDay = firstDay,
            cells = cells,
            medications = medicationPlans,
            keptOut = keptOut,
            groups = groups,
            startsTomorrow = !organizer.isWholeWeeks &&
                (notDaily || medicationPlans.any { it.days.size != organizer.days }),
        )
    }

    /** See [OrganizerMedicationPlan.repeatEveryDays]. */
    private fun repeatEveryDays(regimen: Regimen): Int? = when (regimen.scheduleType) {
        ScheduleType.DAILY -> 1
        ScheduleType.WEEKDAYS -> when (regimen.weekdays?.let(WeekdayMask::days)?.size) {
            1 -> 7
            7 -> 1
            else -> null
        }
        ScheduleType.EVERY_N_DAYS -> regimen.intervalDays
    }

    /** Accumulates one cell's merged entries and short medicines. */
    private class CellBuilder {
        private val entries = linkedMapOf<MedicationId, OrganizerFillEntry>()

        val short = linkedSetOf<Medication>()

        fun add(medication: Medication, quantity: BigDecimal) {
            val existing = entries[medication.id]
            entries[medication.id] = OrganizerFillEntry(
                medication = medication,
                quantity = QuantityRules.normalize((existing?.quantity ?: BigDecimal.ZERO) + quantity),
            )
        }

        fun entries(): List<OrganizerFillEntry> =
            entries.values.sortedWith(compareBy({ it.medication.name.lowercase() }, { it.medication.id.value }))
    }
}

/** The quantity of all these doses together. */
internal fun List<OrganizerDose>.total(): BigDecimal =
    QuantityRules.normalize(fold(BigDecimal.ZERO) { sum, dose -> sum + dose.quantity })
private val KEPT_OUT_ORDER: Comparator<Medication> = compareBy(
    { it.name.lowercase() },
    { it.id.value },
)
