package io.github.lgpy.familycare.feature.medications.organizer

import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem

/** One medicine in the groups editor. */
data class DraftFillItem(
    val item: OrganizerFillItem,
    val name: String,
    val strength: String?,
    val look: PillLook?,
)

/**
 * One group in the groups editor. [id] only identifies it on screen.
 *
 * [name] is null while a default group keeps the name of its
 * [compartmentIndex]; saving writes that name out. [space] is the compartment its
 * pills go in, or null when each goes by time.
 */
data class DraftFillGroup(
    val id: Int,
    val name: String?,
    val compartmentIndex: Int?,
    val space: Int?,
    val items: List<DraftFillItem>,
)

/**
 * Moves [item] one row up or down the screen. Group headers are rows too, so
 * past either end of a group the item crosses into the neighbouring one.
 */
fun List<DraftFillGroup>.moveItem(item: OrganizerFillItem, down: Boolean): List<DraftFillGroup> {
    val groupIndex = indexOfFirst { group -> group.items.any { it.item == item } }
    if (groupIndex < 0) return this
    val items = this[groupIndex].items
    val index = items.indexOfFirst { it.item == item }
    val moved = items[index]
    val without = items - moved
    val target = if (down) index + 1 else index - 1
    if (target in items.indices) {
        return replaceItems(groupIndex, without.toMutableList().apply { add(target, moved) })
    }
    val neighbour = if (down) groupIndex + 1 else groupIndex - 1
    if (neighbour !in indices) return this
    val neighbourItems = this[neighbour].items
    return replaceItems(groupIndex, without)
        .replaceItems(neighbour, if (down) listOf(moved) + neighbourItems else neighbourItems + moved)
}

/** Moves the group [id] one place up or down. */
fun List<DraftFillGroup>.moveGroup(id: Int, down: Boolean): List<DraftFillGroup> {
    val index = indexOfFirst { it.id == id }
    val target = if (down) index + 1 else index - 1
    if (index < 0 || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(index)) }
}

/**
 * Deletes the group [id]; its medicines join the end of the group before it,
 * or the start of the next one when it was the first. The only group stays.
 */
fun List<DraftFillGroup>.deleteGroup(id: Int): List<DraftFillGroup> {
    val index = indexOfFirst { it.id == id }
    if (index < 0 || size == 1) return this
    val orphans = this[index].items
    val merged = if (index == 0) {
        replaceItems(1, orphans + this[1].items)
    } else {
        replaceItems(index - 1, this[index - 1].items + orphans)
    }
    return merged.filterNot { it.id == id }
}

private fun List<DraftFillGroup>.replaceItems(
    index: Int,
    items: List<DraftFillItem>,
): List<DraftFillGroup> = mapIndexed { i, group -> if (i == index) group.copy(items = items) else group }
