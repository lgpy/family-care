@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.lgpy.familycare.feature.medications.organizer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.DiscardChangesDialog
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PillTile
import io.github.lgpy.familycare.core.ui.components.ScreenHeader
import io.github.lgpy.familycare.core.ui.components.inlineIconSize
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGrouping
import io.github.lgpy.familycare.feature.medications.ui.messageRes
import kotlin.math.abs
import kotlin.math.exp
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * The filling groups editor (D38): groups the user names, with the medicines
 * in the order they fill them. Groups and medicines move by their handles, a
 * medicine also from one group to another.
 */
@Composable
fun OrganizerGroupsScreen(
    patientId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<OrganizerGroupsViewModel>(
        parameters = { parametersOf(patientId) },
    )
    val uiState by viewModel.uiState.collectAsState()
    var sheet by remember { mutableStateOf<GroupSheet?>(null) }
    var discardDialog by remember { mutableStateOf(false) }
    val unsaved = uiState.changed && !uiState.saved
    val leave = { if (unsaved) discardDialog = true else onBack() }

    BackHandler(enabled = unsaved) { discardDialog = true }
    LaunchedEffect(uiState.saved) {
        if (uiState.saved) {
            viewModel.consumeSaved()
            onBack()
        }
    }

    val compartmentNames = uiState.compartments.indices.map { index ->
        compartmentName(uiState.compartments, index)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = leave) {
                Icon(
                    imageVector = FcIcons.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                )
            }
            ScreenHeader(
                title = stringResource(R.string.organizer_groups_title),
                subtitle = uiState.patientName,
            )
        }

        if (!uiState.loaded) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Column
        }

        GroupsList(
            uiState = uiState,
            compartmentNames = compartmentNames,
            onGroupsChange = viewModel::setGroups,
            onEdit = { group, name -> sheet = GroupSheet(group.id, name, group.space) },
            onAdd = { sheet = GroupSheet(id = null, name = "", space = null) },
            modifier = Modifier.weight(1f),
        )

        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
            if (uiState.canWrite) {
                Button(
                    onClick = { viewModel.save(compartmentNames) },
                    enabled = !uiState.saving && uiState.groups.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Text(text = stringResource(R.string.organizer_save))
                }
            } else {
                Text(
                    text = stringResource(R.string.patient_read_only),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }

    sheet?.let { current ->
        GroupNameSheet(
            sheet = current,
            compartmentNames = compartmentNames,
            canDelete = uiState.groups.size > 1,
            onDismiss = { sheet = null },
            onDone = { name, space ->
                if (current.id == null) {
                    viewModel.addGroup(name, space)
                } else {
                    viewModel.editGroup(current.id, name, space)
                }
                sheet = null
            },
            onDelete = {
                current.id?.let(viewModel::removeGroup)
                sheet = null
            },
        )
    }

    if (discardDialog) {
        DiscardChangesDialog(
            onKeepEditing = { discardDialog = false },
            onDiscard = {
                discardDialog = false
                onBack()
            },
        )
    }
}

/** The group being edited; a null [id] is a new one. */
private data class GroupSheet(val id: Int?, val name: String, val space: Int?)

/** What is being dragged: a whole group, or one medicine. */
private sealed interface DragTarget {
    data class Group(val id: Int) : DragTarget
    data class Item(val item: OrganizerFillItem) : DragTarget
}

/**
 * Where every row is, what is being dragged and which rows are still sliding.
 *
 * Rows are measured where the layout puts them; the dragged ones are drawn at
 * [draggedTop] instead, so the list can reorder under the finger without a jump.
 */
@Stable
private class DragState {
    private val tops = mutableStateMapOf<DragTarget, Float>()
    private val heights = mutableStateMapOf<DragTarget, Float>()

    /** How far rows that just moved are still drawn from their new place. */
    private val sliding = mutableStateMapOf<DragTarget, Float>()
    private var draggedTop by mutableFloatStateOf(0f)
    private var grab = 0f
    private var fingerStart = 0f

    /** The visible part of the list, and the rows scrolling inside it. */
    var viewport: LayoutCoordinates? = null
    var content: LayoutCoordinates? = null

    var dragging by mutableStateOf<DragTarget?>(null)
        private set

    /** Whether whole groups are moving, so their cards slide with their rows. */
    var movingGroups by mutableStateOf(false)
        private set

    /** The finger, from the top of [viewport]. */
    var finger = 0f
        private set

    /** How far the finger is from where it picked the row up. */
    val fingerTravel: Float get() = finger - fingerStart
    val moving: Boolean get() = dragging != null || sliding.isNotEmpty()

    fun start(target: DragTarget, handle: LayoutCoordinates, y: Float) {
        val top = tops[target] ?: return
        val fingerInContent = content?.localPositionOf(handle, Offset(0f, y))?.y ?: return
        finger = viewport?.localPositionOf(handle, Offset(0f, y))?.y ?: return
        fingerStart = finger
        grab = fingerInContent - top
        draggedTop = top
        sliding.clear()
        movingGroups = target is DragTarget.Group
        dragging = target
    }

    fun move(handle: LayoutCoordinates, y: Float) {
        finger = viewport?.localPositionOf(handle, Offset(0f, y))?.y ?: return
        follow()
    }

    /** Puts the dragged rows back under the finger, after it or the list moved. */
    fun follow() {
        val port = viewport ?: return
        val inContent = content?.localPositionOf(port, Offset(0f, finger))?.y ?: return
        draggedTop = inContent - grab
    }

    /** Lets go: the dragged rows, [groups]' own when it is a group, slide into place. */
    fun stop(groups: List<DraftFillGroup>) {
        val target = dragging ?: return
        val offset = translation()
        dragging = null
        sliding[target] = offset
        if (target is DragTarget.Group) {
            groups.firstOrNull { it.id == target.id }?.items?.forEach {
                sliding[DragTarget.Item(it.item)] = offset
            }
        }
    }

    /** Records where the layout put a row; one that moved slides there from where it was. */
    fun placed(target: DragTarget, top: Float, height: Float, dragged: Boolean) {
        val before = tops[target]
        if (before != null && before != top && moving && !dragged) {
            sliding[target] = (sliding[target] ?: 0f) + before - top
        }
        tops[target] = top
        heights[target] = height
    }

    /** Moves every sliding row closer to its place; [seconds] since the last frame. */
    fun slide(seconds: Float) {
        val left = exp(-SLIDE_RATE * seconds)
        sliding.toMap().forEach { (target, offset) ->
            val next = offset * left
            if (abs(next) < 1f) sliding.remove(target) else sliding[target] = next
        }
    }

    /** How far the dragged rows are drawn from their place in the list. */
    fun translation(): Float {
        val target = dragging ?: return 0f
        return draggedTop - (tops[target] ?: draggedTop)
    }

    fun slideOf(target: DragTarget): Float = sliding[target] ?: 0f

    /**
     * [groups] with the dragged thing where the finger has taken it, or
     * [groups] itself when it is there already. Works from row heights alone,
     * so a fast drag over many rows needs no layout in between.
     */
    fun reorder(groups: List<DraftFillGroup>): List<DraftFillGroup> {
        val target = dragging ?: return groups
        var current = groups
        var direction: Boolean? = null
        while (true) {
            val down = neighbourPassed(current, target) ?: return current
            // Never back and forth: heights differ, so two orders could both seem due.
            if (direction != null && direction != down) return current
            direction = down
            val next = when (target) {
                is DragTarget.Group -> current.moveGroup(target.id, down)
                is DragTarget.Item -> current.moveItem(target.item, down)
            }
            if (next == current) return current
            current = next
        }
    }

    /**
     * True when the dragged thing has passed the middle of what is below it,
     * false when of what is above it, null when it is in its place.
     */
    private fun neighbourPassed(groups: List<DraftFillGroup>, target: DragTarget): Boolean? {
        val blocks = groups.flatMap { group ->
            val rows = listOf(DragTarget.Group(group.id)) + group.items.map { DragTarget.Item(it.item) }
            if (target is DragTarget.Group) {
                listOf(rows.first() to rows.sumOf(::heightOf))
            } else {
                rows.map { it to heightOf(it) }
            }
        }
        val index = blocks.indexOfFirst { it.first == target }
        if (index < 0) return null
        val top = blocks.take(index).sumOf { it.second }
        val previous = blocks.getOrNull(index - 1)
        val next = blocks.getOrNull(index + 1)
        return when {
            previous != null && draggedTop < top - previous.second / 2 -> false
            next != null && draggedTop > top + next.second / 2 -> true
            else -> null
        }
    }

    private fun heightOf(target: DragTarget): Double = (heights[target] ?: 0f).toDouble()

    private companion object {
        /** Rows cover about 90% of the way in a tenth of a second. */
        const val SLIDE_RATE = 22f
    }
}

/** One row of the editor, so every row sits in one flat list. */
private data class EditorRow(val target: DragTarget, val group: DraftFillGroup, val item: DraftFillItem?)

@Composable
private fun GroupsList(
    uiState: OrganizerGroupsUiState,
    compartmentNames: List<String>,
    onGroupsChange: (List<DraftFillGroup>) -> Unit,
    onEdit: (DraftFillGroup, String) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val drag = remember { DragState() }
    val shown by rememberUpdatedState(uiState.groups)
    val change by rememberUpdatedState(onGroupsChange)
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    val speed = with(LocalDensity.current) { 720.dp.toPx() }
    val slop = LocalViewConfiguration.current.touchSlop
    val settle = {
        val next = drag.reorder(shown)
        if (next !== shown) change(next)
        drag.stop(next)
    }

    LaunchedEffect(drag.moving) {
        var last = withFrameNanos { it }
        while (drag.moving) {
            val now = withFrameNanos { it }
            // By time, not by frame: the same speed on a 60 and a 120 Hz screen.
            val seconds = ((now - last) / 1e9f).coerceAtMost(0.05f)
            last = now
            drag.slide(seconds)
            if (drag.dragging == null) continue
            // Scrolls when the finger itself is taken to an edge, faster the
            // closer it gets; picking up a row that is already there does not.
            val height = drag.viewport?.size?.height ?: 0
            val pull = when {
                drag.finger < edge && drag.fingerTravel < -slop -> (drag.finger - edge) / edge
                drag.finger > height - edge && drag.fingerTravel > slop ->
                    (drag.finger - (height - edge)) / edge
                else -> 0f
            }.coerceIn(-1f, 1f)
            if (pull != 0f) scroll.scrollBy(pull * speed * seconds)
            drag.follow()
            val next = drag.reorder(shown)
            if (next !== shown) change(next)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onPlaced { drag.viewport = it }
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = stringResource(R.string.organizer_groups_intro, uiState.patientName.orEmpty()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
        )
        // One flat list of keyed rows: a medicine that changes group is then the
        // same row moving. Nested per group, crossing a border would rebuild
        // the row under the finger and end its drag.
        val rows = uiState.groups.flatMap { group ->
            listOf(EditorRow(DragTarget.Group(group.id), group, item = null)) +
                group.items.map { EditorRow(DragTarget.Item(it.item), group, it) }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onPlaced { drag.content = it },
        ) {
            rows.forEach { (target, group, item) ->
                key(target) {
                    val groupDragged = drag.dragging == DragTarget.Group(group.id)
                    if (item == null) {
                        val name = group.name
                            ?: group.compartmentIndex?.let(compartmentNames::getOrNull).orEmpty()
                        GroupHeaderRow(
                            name = name,
                            space = group.space,
                            compartmentNames = compartmentNames,
                            last = group.items.isEmpty(),
                            dragged = groupDragged,
                            canWrite = uiState.canWrite,
                            drag = drag,
                            target = target,
                            onEdit = { onEdit(group, name) },
                            onMove = { down -> change(shown.moveGroup(group.id, down)) },
                            onDrop = settle,
                        )
                    } else {
                        GroupItemRow(
                            item = item,
                            // By time: each says its own. Else the group's name or header already does.
                            ownSpace = item.item.compartmentIndex.takeIf { group.space == null },
                            compartmentNames = compartmentNames,
                            last = item == group.items.last(),
                            groupDragged = groupDragged,
                            dragged = drag.dragging == target,
                            canWrite = uiState.canWrite,
                            drag = drag,
                            target = target,
                            onMove = { down -> change(shown.moveItem(item.item, down)) },
                            onDrop = settle,
                        )
                    }
                }
            }
        }
        if (uiState.canWrite) {
            OutlinedButton(
                onClick = onAdd,
                enabled = uiState.canAddGroup,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
            ) {
                Icon(
                    imageVector = FcIcons.Add,
                    contentDescription = null,
                    modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = stringResource(R.string.organizer_group_add))
            }
        }
        uiState.error?.let { error ->
            Text(
                text = stringResource(error.messageRes()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

/** Records where a row is laid out. Placed before any translation, which it must not see. */
private fun Modifier.trackRow(drag: DragState, target: DragTarget, dragged: Boolean): Modifier =
    onPlaced { drag.placed(target, it.positionInParent().y, it.size.height.toFloat(), dragged) }

/** Draws a row under the finger while [dragged], else sliding to its place. */
private fun Modifier.followDrag(drag: DragState, target: DragTarget, dragged: Boolean): Modifier =
    graphicsLayer { translationY = if (dragged) drag.translation() else drag.slideOf(target) }

@Composable
private fun GroupHeaderRow(
    name: String,
    space: Int?,
    compartmentNames: List<String>,
    last: Boolean,
    dragged: Boolean,
    canWrite: Boolean,
    drag: DragState,
    target: DragTarget,
    onEdit: () -> Unit,
    onMove: (down: Boolean) -> Unit,
    onDrop: () -> Unit,
) {
    val bottom = if (last) 16.dp else 0.dp
    val sameName = space != null &&
        compartmentNames.getOrNull(space)?.trim().equals(name.trim(), ignoreCase = true)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragged) 1f else 0f)
            .trackRow(drag, target, dragged)
            .followDrag(drag, target, dragged)
            .padding(top = 10.dp)
            .background(
                color = cardColor(dragged),
                shape = RoundedCornerShape(16.dp, 16.dp, bottom, bottom),
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canWrite) {
            DragHandle(name = name, drag = drag, target = target, onMove = onMove, onDrop = onDrop)
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp, vertical = 8.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            // Its compartment is written out only when the group has another name.
            if (space == null) {
                SpaceText(text = stringResource(R.string.organizer_group_goes_by_time))
            } else if (!sameName) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SpaceText(text = stringResource(R.string.organizer_group_goes_in))
                    SpaceName(space = space, name = compartmentNames.getOrNull(space).orEmpty())
                }
            }
        }
        if (space != null && sameName) CompartmentDot(space)
        if (canWrite) {
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = FcIcons.Edit,
                    contentDescription = stringResource(R.string.organizer_group_edit),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** A compartment's colour and name. */
@Composable
private fun SpaceName(space: Int, name: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompartmentDot(space, modifier = Modifier.size(10.dp))
        SpaceText(text = name)
    }
}

@Composable
private fun SpaceText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun GroupItemRow(
    item: DraftFillItem,
    ownSpace: Int?,
    compartmentNames: List<String>,
    last: Boolean,
    groupDragged: Boolean,
    dragged: Boolean,
    canWrite: Boolean,
    drag: DragState,
    target: DragTarget,
    onMove: (down: Boolean) -> Unit,
    onDrop: () -> Unit,
) {
    val bottom = if (last) 16.dp else 0.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragged || groupDragged) 1f else 0f)
            .trackRow(drag, target, dragged || groupDragged)
            .then(
                if (drag.movingGroups) Modifier.followDrag(drag, target, groupDragged) else Modifier,
            )
            .background(
                color = cardColor(groupDragged),
                shape = RoundedCornerShape(0.dp, 0.dp, bottom, bottom),
            )
            .padding(start = 8.dp, end = 8.dp, bottom = if (last) 8.dp else 4.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (dragged) {
                MaterialTheme.colorScheme.surfaceContainerHighest
            } else {
                MaterialTheme.colorScheme.surface
            },
            border = if (dragged) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (drag.movingGroups) Modifier else Modifier.followDrag(drag, target, dragged),
                ),
        ) {
            Row(
                modifier = Modifier.padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val title = item.strength?.let { "${item.name} $it" } ?: item.name
                PillTile(look = item.look, size = 36.dp, contentDescription = null)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    ownSpace?.let { SpaceName(space = it, name = compartmentNames.getOrNull(it).orEmpty()) }
                }
                if (canWrite) {
                    DragHandle(name = title, drag = drag, target = target, onMove = onMove, onDrop = onDrop)
                }
            }
        }
    }
}

@Composable
private fun cardColor(dragged: Boolean) = if (dragged) {
    MaterialTheme.colorScheme.surfaceContainerHighest
} else {
    MaterialTheme.colorScheme.surfaceContainerLow
}

/** The handle that drags [target]; a screen reader gets move up and move down instead. */
@Composable
private fun DragHandle(
    name: String,
    drag: DragState,
    target: DragTarget,
    onMove: (down: Boolean) -> Unit,
    onDrop: () -> Unit,
) {
    val drop by rememberUpdatedState(onDrop)
    var handle by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val description = stringResource(R.string.organizer_move, name)
    val up = stringResource(R.string.organizer_move_up)
    val down = stringResource(R.string.organizer_move_down)
    Box(
        modifier = Modifier
            .size(48.dp)
            .onPlaced { handle = it }
            .semantics {
                contentDescription = description
                customActions = listOf(
                    CustomAccessibilityAction(up) {
                        onMove(false)
                        true
                    },
                    CustomAccessibilityAction(down) {
                        onMove(true)
                        true
                    },
                )
            }
            .pointerInput(drag, target) {
                // Picks up on touch: the handle does nothing else, and waiting
                // for a drag distance lets the list scroll away first.
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    handle?.let { drag.start(target, it, down.position.y) }
                    try {
                        drag(down.id) { change ->
                            change.consume()
                            handle?.let { drag.move(it, change.position.y) }
                        }
                    } finally {
                        drop()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = FcIcons.DragHandle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Names a new or existing group and picks its space, or deletes it. */
@Composable
private fun GroupNameSheet(
    sheet: GroupSheet,
    compartmentNames: List<String>,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onDone: (name: String, space: Int?) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember(sheet) { mutableStateOf(sheet.name) }
    var picked by remember(sheet) { mutableStateOf(sheet.id != null) }
    var pickedSpace by remember(sheet) { mutableStateOf(sheet.space) }
    // A new group called like a compartment starts on it, until one is picked.
    val space = if (picked) pickedSpace else OrganizerGrouping.spaceNamed(name, compartmentNames)
    val pick = { index: Int? ->
        picked = true
        pickedSpace = index
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        ) {
            Text(
                text = stringResource(
                    if (sheet.id == null) R.string.organizer_group_add else R.string.organizer_group_edit,
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(OrganizerGrouping.MAX_NAME_LENGTH) },
                label = { Text(text = stringResource(R.string.organizer_compartment_name)) },
                supportingText = { Text(text = stringResource(R.string.organizer_group_name_helper)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.organizer_group_space_label),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Column(modifier = Modifier.selectableGroup()) {
                compartmentNames.forEachIndexed { index, compartment ->
                    SpaceOption(
                        title = compartment,
                        detail = null,
                        dot = index,
                        selected = space == index,
                        onClick = { pick(index) },
                    )
                }
                SpaceOption(
                    title = stringResource(R.string.organizer_group_space_by_time),
                    detail = stringResource(R.string.organizer_group_space_by_time_note),
                    dot = null,
                    selected = space == null,
                    onClick = { pick(null) },
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sheet.id != null) {
                    OutlinedButton(
                        onClick = onDelete,
                        enabled = canDelete,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(text = stringResource(R.string.organizer_group_delete))
                    }
                }
                Button(
                    onClick = { onDone(name, space) },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = stringResource(R.string.organizer_group_done))
                }
            }
            if (sheet.id != null) {
                Text(
                    text = stringResource(R.string.organizer_group_delete_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** One choice of where a group's pills go; [dot] is its compartment. */
@Composable
private fun SpaceOption(
    title: String,
    detail: String?,
    dot: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
            detail?.let { SpaceText(text = it) }
        }
        dot?.let { CompartmentDot(it) }
    }
}
