package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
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

/** The identity of one cell of the fill grid: a local [date] and a compartment. */
data class OrganizerCellKey(
    val date: LocalDate,
    val compartmentIndex: Int,
)

/** One medication's merged quantity in a cell. */
data class OrganizerFillEntry(
    val medication: Medication,
    val quantity: BigDecimal,
)

/**
 * One cell of the fill grid.
 *
 * [entries] holds the medications that go in the cell, merged per medication
 * (two doses of the same medicine in one compartment add up). [short] is true
 * when at least one dose that should be in this cell is short for lack of
 * stock: the grid then draws a dashed placeholder there.
 */
data class OrganizerFillCell(
    val date: LocalDate,
    val compartmentIndex: Int,
    val entries: List<OrganizerFillEntry>,
    val short: Boolean,
) {

    /** This cell's map key. */
    val key: OrganizerCellKey get() = OrganizerCellKey(date, compartmentIndex)

    /** The quantity of [medication] in this cell, or null when it has none here. */
    fun quantityOf(medication: Medication): BigDecimal? =
        entries.firstOrNull { it.medication.id == medication.id }?.quantity
}

/**
 * One dose slot of a medication in the fill range.
 *
 * [short] is true when the slot is beyond the medication's tracked stock (the
 * plan walks slots chronologically); a short slot is left out of the cells and
 * listed in the shortage warnings instead.
 *
 * [compartmentIndex] is where it goes; [timeCompartmentIndex] is where its time
 * belongs. They differ when the user's filling group has its own space (D38).
 */
data class OrganizerDose(
    val medication: Medication,
    val date: LocalDate,
    val compartmentIndex: Int,
    val scheduledTime: LocalTime,
    val quantity: BigDecimal,
    val short: Boolean,
    val timeCompartmentIndex: Int = compartmentIndex,
) {

    /** The cell this dose belongs to. */
    val key: OrganizerCellKey get() = OrganizerCellKey(date, compartmentIndex)

    /** The row of the filling groups this dose is part of. */
    val item: OrganizerFillItem get() = OrganizerFillItem(medication.id, timeCompartmentIndex)
}

/**
 * One medication's totals for the fill range.
 *
 * [totalQuantity] is what goes into the organizer (the sum of filled, non-short
 * doses), matching the checklist quantity; [neededQuantity] includes the short
 * slots too, so a shortage banner can say "Needs 7, only 4 in stock".
 * [tabletsToSplit] is `ceil(sum of fractional parts)` of the filled doses when
 * any dose is fractional, else 0. [compartments] and [dates] describe the
 * filled doses only; [doses] has every slot in the range (filled and short)
 * chronologically.
 */
data class OrganizerMedicationPlan(
    val medication: Medication,
    val doses: List<OrganizerDose>,
    val totalQuantity: BigDecimal,
    val neededQuantity: BigDecimal,
    val tabletsToSplit: Int,
    val compartments: List<Int>,
    val dates: List<LocalDate>,
) {

    /** Doses placed in cells, in chronological order. */
    val filledDoses: List<OrganizerDose> get() = doses.filterNot { it.short }

    /** Doses left out for lack of stock, in chronological order. */
    val shortDoses: List<OrganizerDose> get() = doses.filter { it.short }

    /** How many slots are short. */
    val shortCount: Int get() = shortDoses.size

    /** Distinct dates with a short slot, ascending ("Fri, Sat, Sun"). */
    val shortDates: List<LocalDate> get() = shortDoses.map { it.date }.distinct().sorted()

    /** Whether any slot of this medicine is short. */
    val hasShortage: Boolean get() = doses.any { it.short }

    /** Whether the medicine has at least one filled dose. */
    val isFilled: Boolean get() = doses.any { !it.short }

    /** Whether a cut tablet leaves half over at the end of the range. */
    val leavesSpareHalf: Boolean get() = totalQuantity.remainder(BigDecimal.ONE).signum() != 0

    /**
     * What to put where: one entry per different quantity and set of days, so
     * 1 in the morning and ½ at night are two, and the same dose in two
     * compartments is one. Short doses are left out.
     */
    val placements: List<OrganizerPlacement>
        get() = filledDoses
            .groupBy { it.compartmentIndex }
            .toSortedMap()
            .flatMap { (compartment, inCompartment) ->
                inCompartment
                    .groupBy { it.date }
                    .mapValues { (_, sameDay) ->
                        QuantityRules.normalize(
                            sameDay.fold(BigDecimal.ZERO) { sum, dose -> sum + dose.quantity },
                        )
                    }
                    .entries
                    .groupBy({ it.value }, { it.key })
                    .map { (quantity, dates) -> Triple(quantity, dates.sorted(), compartment) }
            }
            .groupBy({ it.first to it.second }, { it.third })
            .map { (key, compartments) -> OrganizerPlacement(key.first, compartments, key.second) }
}

/** Put [quantity] in each of [compartments] on each of [dates]. */
data class OrganizerPlacement(
    val quantity: BigDecimal,
    val compartments: List<Int>,
    val dates: List<LocalDate>,
)

/**
 * The pill organizer's fill plan for one range: what goes in every cell, the
 * per-medication checklist totals, the shortage slots and the medicines kept out
 * of the organizer (forms other than tablets and capsules).
 *
 * [cells] is keyed by (date, compartment index) and holds only cells that have
 * at least one filled entry or at least one short dose. [medications] lists the
 * eligible medicines with doses in the range, and [keptOut] the non-eligible
 * ones with doses in the range. [groups] are the filling groups for the range,
 * some possibly empty (D38).
 */
data class OrganizerFillPlan(
    val organizer: PillOrganizer,
    val from: LocalDate,
    val through: LocalDate,
    val cells: Map<OrganizerCellKey, OrganizerFillCell>,
    val medications: List<OrganizerMedicationPlan>,
    val keptOut: List<Medication>,
    val groups: List<OrganizerArrangedGroup> = emptyList(),
) {

    /** The cell at ([date], [compartmentIndex]), or null when nothing goes there. */
    fun cell(date: LocalDate, compartmentIndex: Int): OrganizerFillCell? =
        cells[OrganizerCellKey(date, compartmentIndex)]

    /** Cells with at least one short dose. */
    val shortCells: Set<OrganizerCellKey>
        get() = cells.filterValues { it.short }.keys

    /** Every short dose in the range, grouped by medication order. */
    val shortDoses: List<OrganizerDose>
        get() = medications.flatMap { it.shortDoses }

    /** Whether any eligible medicine is short of stock in this range. */
    val hasShortage: Boolean get() = medications.any { it.hasShortage }
}

/**
 * Computes an [OrganizerFillPlan] from the organizer, the patient's medications
 * with their regimen versions, the range and the stock on hand.
 *
 * Deliberately mirrors [ReminderPlanning]: pure Kotlin, takes [OrganizerSource]s
 * instead of the data layer's `MedicationWithRegimens`, and leaves time and
 * stock to the caller.
 *
 * ### Schedule
 * Slots come from [DoseSlotRules.doseSlots] over [from]..[from]+`days`-1, so a
 * regimen version change or a stop mid-range keeps the right doses for each
 * day. A medication stopped before [from] is skipped entirely. A stop takes
 * effect at [Medication.stoppedAt]: doses after it are never planned, even if a
 * regimen row was not ended. Only tablets and capsules are placed; other forms
 * with doses in the range are listed in [OrganizerFillPlan.keptOut].
 *
 * ### Compartments
 * A dose goes in the compartment its time belongs to, unless its filling group
 * has a space of its own (D38, [OrganizerGrouping]).
 *
 * ### Stock
 * [stock] holds the tracked current quantity of each medication (the caller
 * takes it from `StockOverview.summary.stock` where `StockOverview.tracked`
 * is true; an absent id means untracked and is never short). For a tracked
 * medication, `available = current stock - quantity of this medication's slots
 * with instant >= now and local date < from` (doses still due before the range
 * starts). Slots are walked chronologically and those beyond `available` are
 * marked short; they leave a short cell/placeholder and are counted in
 * [OrganizerMedicationPlan.shortDoses] instead of being placed.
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
        from: LocalDate,
        now: Instant,
        stock: Map<MedicationId, BigDecimal> = emptyMap(),
        compartmentNames: List<String> = organizer.compartments.map { it.label.orEmpty() },
    ): OrganizerFillPlan {
        require(organizer.compartments.isNotEmpty()) {
            "An organizer needs at least one compartment"
        }
        val through = organizer.fillThrough(from)
        val dosesByTime = mutableListOf<List<OrganizerDose>>()
        val keptOut = mutableListOf<Medication>()
        val cellBuilders = linkedMapOf<OrganizerCellKey, CellBuilder>()

        sources.forEach { source ->
            val medication = source.medication
            val regimens = source.regimens
            if (regimens.isEmpty()) return@forEach

            val stoppedAt = medication.stoppedAt
            val latestZone = regimens
                .maxWithOrNull(compareBy({ it.startDate }, { it.id.value }))
                ?.timeZone
                ?: return@forEach
            if (stoppedAt != null && stoppedAt.isBefore(from.atStartOfDay(latestZone).toInstant())) {
                // Stopped before the range begins: no doses, nowhere to show it.
                return@forEach
            }

            val rangeSlots = DoseSlotRules.doseSlots(regimens, from, through)
                .filter { slot ->
                    slot.medicationId == medication.id &&
                        (stoppedAt == null || !slot.instant.isAfter(stoppedAt))
                }
            if (rangeSlots.isEmpty()) return@forEach

            if (!medication.form.isOrganizerEligible) {
                keptOut += medication
                return@forEach
            }

            val currentStock = stock[medication.id]
            val available = currentStock?.let { current ->
                current - quantityDueBeforeFrom(regimens, medication.id, from, now, stoppedAt)
            }

            var cumulativeDue = BigDecimal.ZERO
            dosesByTime += rangeSlots.map { slot ->
                val quantity = QuantityRules.normalize(slot.quantity)
                cumulativeDue = QuantityRules.normalize(cumulativeDue + quantity)
                val short = available != null && cumulativeDue > available
                val compartmentIndex = organizer.compartmentIndexFor(slot.localTime)
                OrganizerDose(
                    medication = medication,
                    date = slot.localDate,
                    compartmentIndex = compartmentIndex,
                    scheduledTime = slot.localTime,
                    quantity = quantity,
                    short = short,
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
            val totalQuantity = QuantityRules.normalize(
                filledDoses.fold(BigDecimal.ZERO) { sum, dose -> sum + dose.quantity },
            )
            val neededQuantity = QuantityRules.normalize(
                doses.fold(BigDecimal.ZERO) { sum, dose -> sum + dose.quantity },
            )
            val fractionalSum = filledDoses.fold(BigDecimal.ZERO) { sum, dose ->
                sum + dose.quantity.remainder(BigDecimal.ONE)
            }
            val tabletsToSplit = if (fractionalSum.signum() > 0) {
                fractionalSum.setScale(0, RoundingMode.CEILING).toInt()
            } else {
                0
            }

            doses.forEach { dose ->
                val builder = cellBuilders.getOrPut(dose.key) { CellBuilder() }
                if (dose.short) {
                    builder.short = true
                } else {
                    builder.add(dose.medication, dose.quantity)
                }
            }

            OrganizerMedicationPlan(
                medication = medication,
                doses = doses,
                totalQuantity = totalQuantity,
                neededQuantity = neededQuantity,
                tabletsToSplit = tabletsToSplit,
                compartments = filledDoses.map { it.compartmentIndex }.distinct().sorted(),
                dates = filledDoses.map { it.date }.distinct().sorted(),
            )
        }

        keptOut.sortWith(KEPT_OUT_ORDER)

        val cells = linkedMapOf<OrganizerCellKey, OrganizerFillCell>()
        cellBuilders.entries
            .sortedWith(compareBy({ it.key.date }, { it.key.compartmentIndex }))
            .forEach { (key, builder) ->
                cells[key] = OrganizerFillCell(
                    date = key.date,
                    compartmentIndex = key.compartmentIndex,
                    entries = builder.entries(),
                    short = builder.short,
                )
            }

        return OrganizerFillPlan(
            organizer = organizer,
            from = from,
            through = through,
            cells = cells,
            medications = medicationPlans,
            keptOut = keptOut,
            groups = groups,
        )
    }

    /**
     * The medication's slots due on or after [now] whose local date is before
     * [from]: they consume current stock before the fill range starts.
     */
    private fun quantityDueBeforeFrom(
        regimens: List<Regimen>,
        medicationId: MedicationId,
        from: LocalDate,
        now: Instant,
        stoppedAt: Instant?,
    ): BigDecimal {
        val lastDate = from.minusDays(1)
        return regimens.fold(BigDecimal.ZERO) { total, regimen ->
            val firstDate = now.atZone(regimen.timeZone).toLocalDate()
            if (lastDate.isBefore(firstDate)) return@fold total
            val slots = DoseSlotRules.doseSlots(listOf(regimen), firstDate, lastDate)
                .filter { slot ->
                    slot.medicationId == medicationId &&
                        !slot.instant.isBefore(now) &&
                        slot.localDate.isBefore(from) &&
                        (stoppedAt == null || !slot.instant.isAfter(stoppedAt))
                }
            total + slots.fold(BigDecimal.ZERO) { sum, slot -> sum + slot.quantity }
        }
    }

    /** Accumulates one cell's merged entries and short flag. */
    private class CellBuilder {
        private val entries = linkedMapOf<MedicationId, OrganizerFillEntry>()

        var short: Boolean = false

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

private val KEPT_OUT_ORDER: Comparator<Medication> = compareBy(
    { it.name.lowercase() },
    { it.id.value },
)
