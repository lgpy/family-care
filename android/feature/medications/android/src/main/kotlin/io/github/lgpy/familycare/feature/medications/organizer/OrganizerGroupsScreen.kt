@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.lgpy.familycare.feature.medications.organizer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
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
            onEdit = { group, name -> sheet = GroupSheet(group.id, name) },
            onAdd = { sheet = GroupSheet(id = null, name = "") },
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
            canDelete = uiState.groups.size > 1,
            onDismiss = { sheet = null },
            onDone = { name ->
                if (current.id == null) viewModel.addGroup(name) else viewModel.renameGroup(current.id, name)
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

/** The group being named; a null [id] is a new one. */
private data class GroupSheet(val id: Int?, val name: String)

/** What is being dragged: a whole group, or one medicine. */
private sealed interface DragTarget {
    data class Group(val id: Int) : DragTarget
    data class Item(val item: OrganizerFillItem) : DragTarget
}

/**
 * Where every row is and what is being dragged.
 *
 * Rows are measured where the layout puts them; the dragged ones are drawn at
 * [draggedTop] instead, so the list can reorder under the finger without a jump.
 */
@Stable
private class DragState(val scroll: ScrollState) {
    val tops = mutableStateMapOf<DragTarget, Float>()
    val heights = mutableStateMapOf<DragTarget, Float>()
    var dragging by mutableStateOf<DragTarget?>(null)
    var draggedTop by mutableFloatStateOf(0f)
    var viewportHeight by mutableIntStateOf(0)

    fun start(target: DragTarget) {
        draggedTop = tops[target] ?: return
        dragging = target
    }

    fun stop() {
        dragging = null
    }

    /** How far the dragged rows are drawn from their place in the list. */
    fun translation(): Float {
        val target = dragging ?: return 0f
        return draggedTop - (tops[target] ?: draggedTop)
    }

    fun bottomOf(target: DragTarget): Float = (tops[target] ?: 0f) + (heights[target] ?: 0f)

    /** The top and bottom of a whole group: its header through its last medicine. */
    fun span(group: DraftFillGroup): ClosedFloatingPointRange<Float> {
        val header = DragTarget.Group(group.id)
        val last = group.items.lastOrNull()?.let { DragTarget.Item(it.item) } ?: header
        val top = tops[header] ?: 0f
        return top..maxOf(top, bottomOf(last))
    }

    /**
     * [groups] with the dragged thing moved one place when it has passed the
     * middle of its neighbour, else [groups] itself.
     */
    fun reorder(groups: List<DraftFillGroup>): List<DraftFillGroup> = when (val target = dragging) {
        null -> groups
        is DragTarget.Group -> {
            val index = groups.indexOfFirst { it.id == target.id }
            val height = groups.getOrNull(index)?.let(::span)?.let { it.endInclusive - it.start } ?: 0f
            val previous = groups.getOrNull(index - 1)?.let { middle(span(it)) }
            val next = groups.getOrNull(index + 1)?.let { middle(span(it)) }
            when {
                index < 0 -> groups
                previous != null && draggedTop < previous -> groups.moveGroup(target.id, down = false)
                next != null && draggedTop + height > next -> groups.moveGroup(target.id, down = true)
                else -> groups
            }
        }
        is DragTarget.Item -> {
            val rows = groups.flatMap { group ->
                listOf(DragTarget.Group(group.id)) + group.items.map { DragTarget.Item(it.item) }
            }
            val index = rows.indexOf(target)
            val height = heights[target] ?: 0f
            val previous = rows.getOrNull(index - 1)?.let { middle((tops[it] ?: 0f)..bottomOf(it)) }
            val next = rows.getOrNull(index + 1)?.let { middle((tops[it] ?: 0f)..bottomOf(it)) }
            when {
                index < 0 -> groups
                previous != null && draggedTop < previous -> groups.moveItem(target.item, down = false)
                next != null && draggedTop + height > next -> groups.moveItem(target.item, down = true)
                else -> groups
            }
        }
    }

    private fun middle(span: ClosedFloatingPointRange<Float>): Float =
        (span.start + span.endInclusive) / 2f
}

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
    val drag = remember(scroll) { DragState(scroll) }
    val shown by rememberUpdatedState(uiState.groups)
    val change by rememberUpdatedState(onGroupsChange)
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    val step = with(LocalDensity.current) { 8.dp.toPx() }

    // Once a frame, so each move is laid out before the next is considered.
    LaunchedEffect(drag.dragging) {
        while (drag.dragging != null) {
            withFrameNanos { }
            val y = drag.draggedTop - scroll.value
            val scrolled = when {
                y < edge -> scroll.scrollBy(-step)
                y > drag.viewportHeight - edge * 2 -> scroll.scrollBy(step)
                else -> 0f
            }
            drag.draggedTop += scrolled
            val next = drag.reorder(shown)
            if (next !== shown) change(next)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { drag.viewportHeight = it.height }
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = stringResource(R.string.organizer_groups_intro, uiState.patientName.orEmpty()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
        )
        // One flat column of rows, so a medicine that changes group is the same
        // row moving and its drag goes on.
        Column(modifier = Modifier.fillMaxWidth()) {
            uiState.groups.forEach { group ->
                val groupTarget = DragTarget.Group(group.id)
                val groupDragged = drag.dragging == groupTarget
                val name = group.name
                    ?: group.compartmentIndex?.let(compartmentNames::getOrNull).orEmpty()
                key(groupTarget) {
                    GroupHeaderRow(
                        name = name,
                        last = group.items.isEmpty(),
                        dragged = groupDragged,
                        canWrite = uiState.canWrite,
                        drag = drag,
                        target = groupTarget,
                        onEdit = { onEdit(group, name) },
                        onMove = { down -> change(shown.moveGroup(group.id, down)) },
                    )
                }
                group.items.forEachIndexed { index, item ->
                    val itemTarget = DragTarget.Item(item.item)
                    key(itemTarget) {
                        GroupItemRow(
                            item = item,
                            compartment = compartmentNames
                                .getOrNull(item.item.compartmentIndex).orEmpty(),
                            last = index == group.items.lastIndex,
                            groupDragged = groupDragged,
                            dragged = drag.dragging == itemTarget,
                            canWrite = uiState.canWrite,
                            drag = drag,
                            target = itemTarget,
                            onMove = { down -> change(shown.moveItem(item.item, down)) },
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
private fun Modifier.trackRow(drag: DragState, target: DragTarget): Modifier = onPlaced {
    drag.tops[target] = it.positionInParent().y
    drag.heights[target] = it.size.height.toFloat()
}

/** Draws a row where it is being dragged to, while [active]. */
private fun Modifier.followDrag(drag: DragState, active: Boolean): Modifier =
    if (active) graphicsLayer { translationY = drag.translation() } else this

@Composable
private fun GroupHeaderRow(
    name: String,
    last: Boolean,
    dragged: Boolean,
    canWrite: Boolean,
    drag: DragState,
    target: DragTarget,
    onEdit: () -> Unit,
    onMove: (down: Boolean) -> Unit,
) {
    val bottom = if (last) 16.dp else 0.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragged) 1f else 0f)
            .trackRow(drag, target)
            .followDrag(drag, dragged)
            .padding(top = 10.dp)
            .background(
                color = cardColor(dragged),
                shape = RoundedCornerShape(16.dp, 16.dp, bottom, bottom),
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canWrite) {
            DragHandle(name = name, drag = drag, target = target, onMove = onMove)
        }
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp, vertical = 12.dp),
        )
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

@Composable
private fun GroupItemRow(
    item: DraftFillItem,
    compartment: String,
    last: Boolean,
    groupDragged: Boolean,
    dragged: Boolean,
    canWrite: Boolean,
    drag: DragState,
    target: DragTarget,
    onMove: (down: Boolean) -> Unit,
) {
    val bottom = if (last) 16.dp else 0.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragged || groupDragged) 1f else 0f)
            .trackRow(drag, target)
            .followDrag(drag, groupDragged)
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
                .followDrag(drag, dragged),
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
                    Text(
                        text = compartment,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (canWrite) {
                    DragHandle(name = title, drag = drag, target = target, onMove = onMove)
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
) {
    val description = stringResource(R.string.organizer_move, name)
    val up = stringResource(R.string.organizer_move_up)
    val down = stringResource(R.string.organizer_move_down)
    Box(
        modifier = Modifier
            .size(48.dp)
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
                detectVerticalDragGestures(
                    onDragStart = { drag.start(target) },
                    onDragEnd = drag::stop,
                    onDragCancel = drag::stop,
                ) { change, amount ->
                    change.consume()
                    drag.draggedTop += amount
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

/** Names a new or existing group, or deletes it. */
@Composable
private fun GroupNameSheet(
    sheet: GroupSheet,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember(sheet) { mutableStateOf(sheet.name) }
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
                    onClick = { onDone(name) },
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
