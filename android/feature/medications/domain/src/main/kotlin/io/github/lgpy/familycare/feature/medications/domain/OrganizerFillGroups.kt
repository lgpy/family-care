package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * One thing to do while filling: put [medicationId] in the compartments at
 * [compartmentIndex]. A medicine taken at breakfast and dinner is two items,
 * so each can sit in its own group.
 */
data class OrganizerFillItem(
    val medicationId: MedicationId,
    val compartmentIndex: Int,
)

/**
 * A group the user named ("Jejum", "Resto da manhã"), with its items in the
 * order they fill them (D38).
 *
 * Groups only order the filling: which compartment a dose goes in still comes
 * from its time.
 */
data class OrganizerFillGroup(
    val name: String,
    val items: List<OrganizerFillItem>,
)

/**
 * A group as shown: a saved one has a [name]; a default one has none and takes
 * the name of its [compartmentIndex].
 */
data class OrganizerArrangedGroup(
    val name: String?,
    val compartmentIndex: Int?,
    val items: List<OrganizerFillItem>,
)

/**
 * One row of the "Take out of the boxes" list: [plan] narrowed to the doses of
 * one compartment.
 *
 * [usesSpareHalf] is true when an earlier row of the same medicine left half a
 * tablet that this row takes; [leavesSpareHalf] when this row leaves one.
 */
data class OrganizerFillRow(
    val item: OrganizerFillItem,
    val plan: OrganizerMedicationPlan,
    val usesSpareHalf: Boolean,
    val leavesSpareHalf: Boolean,
)

/** A group of the fill screen with at least one row. */
data class OrganizerFillSection(
    val name: String?,
    val compartmentIndex: Int?,
    val rows: List<OrganizerFillRow>,
)

/** Orders the filling by the user's groups (D38). */
object OrganizerGrouping {

    /** Mirrors `meds.organizer_fill_groups_are_valid`. */
    const val MAX_GROUPS: Int = 20
    const val MAX_ITEMS: Int = 400
    const val MAX_NAME_LENGTH: Int = 40

    /** Whether the server accepts [groups]. */
    fun isValid(groups: List<OrganizerFillGroup>): Boolean =
        groups.size in 1..MAX_GROUPS && groups.all { group ->
            group.name.isNotBlank() &&
                group.name.length <= MAX_NAME_LENGTH &&
                group.items.size <= MAX_ITEMS &&
                group.items.all {
                    it.compartmentIndex in 0 until OrganizerRules.MAX_COMPARTMENTS
                }
        }

    /**
     * Puts [available] items into [groups], or into one group per compartment
     * when the user never edited them. Every available item appears exactly
     * once and groups may come out empty.
     *
     * Saved items that are no longer available are skipped. An available item
     * nobody placed yet (a new medicine, or a changed time) goes to the end of
     * the last group that has something for the same compartment, else of the
     * last group with the same medicine, else of the last group.
     */
    fun arrange(
        available: List<OrganizerFillItem>,
        groups: List<OrganizerFillGroup>?,
        compartmentCount: Int,
    ): List<OrganizerArrangedGroup> {
        val items = available.distinct()
        if (groups.isNullOrEmpty()) {
            return List(compartmentCount) { index ->
                OrganizerArrangedGroup(
                    name = null,
                    compartmentIndex = index,
                    items = items.filter { it.compartmentIndex == index },
                )
            }
        }

        val unplaced = items.toMutableSet()
        val placed = groups.map { group ->
            group.items.filterTo(mutableListOf()) { unplaced.remove(it) }
        }
        unplaced.forEach { item ->
            val target = groups.indexOfLast { group ->
                group.items.any { it.compartmentIndex == item.compartmentIndex }
            }.takeIf { it >= 0 }
                ?: groups.indexOfLast { group ->
                    group.items.any { it.medicationId == item.medicationId }
                }.takeIf { it >= 0 }
                ?: groups.lastIndex
            placed[target] += item
        }
        return groups.mapIndexed { index, group ->
            OrganizerArrangedGroup(name = group.name, compartmentIndex = null, items = placed[index])
        }
    }

    /** The rows of [plan] in the organizer's groups; groups with nothing to fill are left out. */
    fun sections(plan: OrganizerFillPlan): List<OrganizerFillSection> {
        val plans = plan.medications.associateBy { it.medication.id }
        val available = plan.medications.flatMap { medPlan ->
            medPlan.doses.map { it.compartmentIndex }.distinct().sorted()
                .map { OrganizerFillItem(medPlan.medication.id, it) }
        }
        // Halves carry over between the rows of one medicine: 7 halves in the
        // morning leave one that the 7 in the evening start with.
        val fractionsSoFar = mutableMapOf<MedicationId, BigDecimal>()
        return arrange(available, plan.organizer.fillGroups, plan.organizer.compartments.size)
            .filter { it.items.isNotEmpty() }
            .map { group ->
                OrganizerFillSection(
                    name = group.name,
                    compartmentIndex = group.compartmentIndex,
                    rows = group.items.map { item ->
                        val before = fractionsSoFar[item.medicationId] ?: BigDecimal.ZERO
                        val (row, after) = row(plans.getValue(item.medicationId), item, before)
                        fractionsSoFar[item.medicationId] = after
                        row
                    },
                )
            }
    }

    /**
     * The compartments [regimens] have times in from [today] on, for the
     * groups editor: unlike a fill plan it is not limited to one range, so an
     * every-other-week medicine can be placed too.
     */
    fun compartmentsOf(
        organizer: PillOrganizer,
        regimens: List<Regimen>,
        today: LocalDate,
    ): List<Int> = regimens
        .filter { regimen -> regimen.endDate?.isBefore(today) != true }
        .flatMap { regimen -> regimen.times.map { organizer.compartmentIndexFor(it.time) } }
        .distinct()
        .sorted()

    private fun row(
        medPlan: OrganizerMedicationPlan,
        item: OrganizerFillItem,
        fractionsBefore: BigDecimal,
    ): Pair<OrganizerFillRow, BigDecimal> {
        val doses = medPlan.doses.filter { it.compartmentIndex == item.compartmentIndex }
        val filled = doses.filterNot { it.short }
        val fractions = filled.fold(BigDecimal.ZERO) { sum, dose ->
            sum + dose.quantity.remainder(BigDecimal.ONE)
        }
        val after = fractionsBefore + fractions
        val row = OrganizerFillRow(
            item = item,
            plan = medPlan.copy(
                doses = doses,
                totalQuantity = QuantityRules.normalize(
                    filled.fold(BigDecimal.ZERO) { sum, dose -> sum + dose.quantity },
                ),
                neededQuantity = QuantityRules.normalize(
                    doses.fold(BigDecimal.ZERO) { sum, dose -> sum + dose.quantity },
                ),
                tabletsToSplit = after.ceiling() - fractionsBefore.ceiling(),
                compartments = filled.map { it.compartmentIndex }.distinct(),
                dates = filled.map { it.date }.distinct().sorted(),
            ),
            usesSpareHalf = fractions.signum() > 0 && fractionsBefore.hasFraction(),
            leavesSpareHalf = fractions.signum() > 0 && after.hasFraction(),
        )
        return row to after
    }

    private fun BigDecimal.ceiling(): Int = setScale(0, RoundingMode.CEILING).toInt()

    private fun BigDecimal.hasFraction(): Boolean = remainder(BigDecimal.ONE).signum() != 0
}
