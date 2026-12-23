package io.github.lgpy.familycare.feature.medications.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * One thing to do while filling: the doses of [medicationId] whose time falls in
 * the compartment at [compartmentIndex]. A medicine taken at breakfast and
 * dinner is two items, so each can sit in its own group.
 *
 * The index is where the *time* belongs and only identifies the item; the
 * group's space decides where the pills really go.
 */
data class OrganizerFillItem(
    val medicationId: MedicationId,
    val compartmentIndex: Int,
)

/**
 * A group the user named ("Jejum", "Resto da manhã"), with its items in the
 * order they fill them (D38).
 *
 * [space] is where its pills go. Null when it was never chosen: a group with the
 * name of a compartment then uses that one, and any other goes by time.
 */
data class OrganizerFillGroup(
    val name: String,
    val items: List<OrganizerFillItem>,
    val space: OrganizerGroupSpace? = null,
)

/** Where the pills of a group go. */
sealed interface OrganizerGroupSpace {

    /** Each in the compartment its time belongs to. */
    data object ByTime : OrganizerGroupSpace

    /** All in the compartment at [index], whatever their times. */
    data class Compartment(val index: Int) : OrganizerGroupSpace
}

/**
 * A group as shown: a saved one has a [name]; a default one has none and takes
 * the name of its [compartmentIndex].
 *
 * [space] is the compartment all its pills go in, or null when each goes by time.
 */
data class OrganizerArrangedGroup(
    val name: String?,
    val compartmentIndex: Int?,
    val items: List<OrganizerFillItem>,
    val space: Int? = compartmentIndex,
) {

    /** The compartment the pills of [item] go in, when it is in this group. */
    fun compartmentOf(item: OrganizerFillItem): Int = space ?: item.compartmentIndex
}

/**
 * One row of the "Take out of the boxes" list: [plan] narrowed to the doses of
 * one item.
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

/** Orders the filling, and picks the compartments, by the user's groups (D38). */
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
                } &&
                (group.space as? OrganizerGroupSpace.Compartment)
                    ?.let { it.index in 0 until OrganizerRules.MAX_COMPARTMENTS } != false
        }

    /**
     * The compartment [group] puts its pills in, or null for by time.
     *
     * [compartmentNames] are the names on screen, by index. A chosen compartment
     * the organizer no longer has goes by time.
     */
    fun spaceOf(group: OrganizerFillGroup, compartmentNames: List<String>): Int? =
        when (val space = group.space) {
            OrganizerGroupSpace.ByTime -> null
            is OrganizerGroupSpace.Compartment -> space.index.takeIf { it in compartmentNames.indices }
            null -> spaceNamed(group.name, compartmentNames)
        }

    /** The compartment called [name], ignoring case and outer spaces, or null. */
    fun spaceNamed(name: String, compartmentNames: List<String>): Int? {
        val wanted = name.trim()
        if (wanted.isEmpty()) return null
        return compartmentNames.indexOfFirst { it.trim().equals(wanted, ignoreCase = true) }
            .takeIf { it >= 0 }
    }

    /**
     * Puts [available] items into [groups], or into one group per compartment
     * when the user never edited them. Every available item appears exactly
     * once and groups may come out empty.
     *
     * Saved items that are no longer available are skipped. An available item
     * nobody placed yet (a new medicine, or a changed time) must land where its
     * time belongs, so it goes to the end of the last group with that space, else
     * of the last by-time group with something for the same compartment, else of
     * the last by-time group with the same medicine. When there is none it gets a
     * group of its own compartment at the end, never one that would put it in
     * another.
     */
    fun arrange(
        available: List<OrganizerFillItem>,
        groups: List<OrganizerFillGroup>?,
        compartmentNames: List<String>,
    ): List<OrganizerArrangedGroup> {
        val items = available.distinct()
        if (groups.isNullOrEmpty()) {
            return List(compartmentNames.size) { index ->
                OrganizerArrangedGroup(
                    name = null,
                    compartmentIndex = index,
                    items = items.filter { it.compartmentIndex == index },
                )
            }
        }

        val spaces = groups.map { spaceOf(it, compartmentNames) }
        val unplaced = items.toMutableSet()
        val placed = groups.map { group ->
            group.items.filterTo(mutableListOf()) { unplaced.remove(it) }
        }
        val homeless = unplaced.filter { item ->
            val target = spaces.indexOfLast { it == item.compartmentIndex }.takeIf { it >= 0 }
                ?: groups.indices.lastOrNull { index ->
                    spaces[index] == null &&
                        groups[index].items.any { it.compartmentIndex == item.compartmentIndex }
                }
                ?: groups.indices.lastOrNull { index ->
                    spaces[index] == null &&
                        groups[index].items.any { it.medicationId == item.medicationId }
                }
            if (target != null) placed[target] += item
            target == null
        }
        return groups.mapIndexed { index, group ->
            OrganizerArrangedGroup(
                name = group.name,
                compartmentIndex = null,
                items = placed[index],
                space = spaces[index],
            )
        } + homeless.groupBy { it.compartmentIndex }.toSortedMap().map { (index, own) ->
            OrganizerArrangedGroup(name = null, compartmentIndex = index, items = own)
        }
    }

    /** The rows of [plan] in the organizer's groups; groups with nothing to fill are left out. */
    fun sections(plan: OrganizerFillPlan): List<OrganizerFillSection> {
        val plans = plan.medications.associateBy { it.medication.id }
        // Halves carry over between the rows of one medicine: 7 halves in the
        // morning leave one that the 7 in the evening start with.
        val fractionsSoFar = mutableMapOf<MedicationId, BigDecimal>()
        return plan.groups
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
        val doses = medPlan.doses.filter { it.item == item }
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
