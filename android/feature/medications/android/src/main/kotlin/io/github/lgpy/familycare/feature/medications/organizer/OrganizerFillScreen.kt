@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package io.github.lgpy.familycare.feature.medications.organizer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PillImage
import io.github.lgpy.familycare.core.ui.components.PillTile
import io.github.lgpy.familycare.core.ui.components.ScreenHeader
import io.github.lgpy.familycare.core.ui.components.inlineIconSize
import io.github.lgpy.familycare.core.ui.components.pillDescription
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCellKey
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerDose
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillCell
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillRow
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillSection
import io.github.lgpy.familycare.feature.medications.ui.formatQuantity
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.messageRes
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * Fill the pill organizer (D35): the day-by-compartment grid with tiny drawn
 * pills, the compartment sheet on tapping a cell, shortage banners, the
 * "Take out of the boxes" checklist and "Organizer filled".
 *
 * Viewers get the same read-only screens without checkboxes, the one-at-a-time
 * action or the filled button. The step mode is the same plan walked one
 * medicine at a time, lighting up only the compartments that medicine goes in.
 * Both follow the user's filling groups (D38), edited from "Edit groups".
 */
@Composable
fun OrganizerFillScreen(
    patientId: String,
    onBack: () -> Unit,
    onChangeOrganizer: () -> Unit,
    onEditGroups: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<OrganizerFillViewModel>(
        parameters = { parametersOf(patientId) },
    )
    val uiState by viewModel.uiState.collectAsState()
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.filled) {
        if (uiState.filled) {
            viewModel.consumeFilled()
            onBack()
        }
    }

    val separator = stringResource(R.string.meds_list_separator)
    val range = if (uiState.from != null && uiState.plan != null) {
        formatOrganizerRange(uiState.from!!, uiState.plan!!.through)
    } else {
        null
    }
    val organizerType = uiState.organizer?.let { organizer ->
        organizerTypeLabel(organizer.days, organizer.compartments.size)
    }
    val subtitle = if (uiState.stepMode && range != null) {
        listOfNotNull(uiState.patientName, range).joinToString(separator)
    } else {
        listOfNotNull(uiState.patientName, organizerType).joinToString(separator)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = FcIcons.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                ScreenHeader(
                    title = stringResource(R.string.organizer_fill_title),
                    subtitle = subtitle.takeIf { it.isNotEmpty() },
                )
            }
            if (uiState.canWrite) {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = FcIcons.MoreVert,
                            contentDescription = stringResource(R.string.organizer_more),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.organizer_change)) },
                            onClick = {
                                menuExpanded = false
                                onChangeOrganizer()
                            },
                        )
                    }
                }
            }
        }

        when {
            !uiState.loaded -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            uiState.organizer == null || uiState.plan == null -> EmptyOrganizerState(
                canWrite = uiState.canWrite,
                onChangeOrganizer = onChangeOrganizer,
            )

            uiState.stepMode && uiState.step != null -> OrganizerStepContent(
                uiState = uiState,
                plan = uiState.plan!!,
                step = uiState.step!!,
                viewModel = viewModel,
            )

            else -> OrganizerFillContent(
                uiState = uiState,
                viewModel = viewModel,
                onEditGroups = onEditGroups,
            )
        }
    }
}

@Composable
private fun EmptyOrganizerState(
    canWrite: Boolean,
    onChangeOrganizer: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.organizer_fill_empty_title),
            style = MaterialTheme.typography.titleMedium,
        )
        if (canWrite) {
            Spacer(modifier = Modifier.height(12.dp))
            Button(onClick = onChangeOrganizer) {
                Text(text = stringResource(R.string.organizer_fill_empty_action))
            }
        }
    }
}

@Composable
private fun OrganizerFillContent(
    uiState: OrganizerFillUiState,
    viewModel: OrganizerFillViewModel,
    onEditGroups: () -> Unit,
) {
    val plan = uiState.plan ?: return
    var selectedCellKey by remember { mutableStateOf<OrganizerCellKey?>(null) }
    LaunchedEffect(plan.from) { selectedCellKey = null }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            RangeSelector(
                from = plan.from,
                through = plan.through,
                onPrevious = viewModel::previousRange,
                onNext = viewModel::nextRange,
            )
            Spacer(modifier = Modifier.height(8.dp))
            OrganizerGridFrame(
                from = plan.from,
                days = plan.organizer.days,
                compartments = plan.organizer.compartments,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) { date, compartmentIndex ->
                val cell = plan.cell(date, compartmentIndex)
                OrganizerFillCellView(
                    cell = cell,
                    selected = selectedCellKey == OrganizerCellKey(date, compartmentIndex),
                    onClick = { cell?.let { tapped -> selectedCellKey = tapped.key } },
                )
            }
            GridLegend(plan.hasShortage)
            if (uiState.canWrite && plan.medications.any { it.isFilled }) {
                FilledTonalButton(
                    onClick = viewModel::startStepMode,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
                ) {
                    Icon(
                        imageVector = FcIcons.Checklist,
                        contentDescription = null,
                        modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.organizer_one_at_a_time))
                }
            }
            if (plan.hasShortage) {
                ShortageBanners(plan)
            }
            Checklist(
                plan = plan,
                uiState = uiState,
                onToggle = viewModel::toggleChecked,
                onEditGroups = onEditGroups,
            )
            if (plan.keptOut.isNotEmpty()) {
                KeptOutNote(
                    medications = plan.keptOut,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                )
            }
            uiState.error?.let { error ->
                Text(
                    text = stringResource(error.messageRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        OrganizerFillBottomBar(uiState = uiState, onMarkFilled = viewModel::markFilled)
    }

    val selectedCell = selectedCellKey?.let { key -> plan.cell(key.date, key.compartmentIndex) }
    if (selectedCell != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { selectedCellKey = null },
            sheetState = sheetState,
        ) {
            CompartmentSheet(
                plan = plan,
                cell = selectedCell,
            )
        }
    }
}

@Composable
private fun RangeSelector(
    from: LocalDate,
    through: LocalDate,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious) {
            Icon(
                imageVector = FcIcons.ChevronRight,
                contentDescription = stringResource(R.string.organizer_range_prev),
                modifier = Modifier.rotate(180f),
            )
        }
        Text(
            text = formatOrganizerRange(from, through),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onNext) {
            Icon(
                imageVector = FcIcons.ChevronRight,
                contentDescription = stringResource(R.string.organizer_range_next),
            )
        }
    }
}

@Composable
private fun GridLegend(hasShortage: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (hasShortage) {
            ShortPlaceholder()
        }
        Text(
            text = stringResource(
                if (hasShortage) {
                    R.string.organizer_short_legend
                } else {
                    R.string.organizer_legend_tap
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ShortPlaceholder(modifier: Modifier = Modifier) {
    val color = FamilyCareTheme.colors.attentionAccent
    Canvas(modifier = modifier.size(12.dp)) {
        val stroke = 1.5.dp.toPx()
        drawCircle(
            color = color,
            radius = size.minDimension / 2f - stroke / 2f,
            style = Stroke(
                width = stroke,
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(2.5.dp.toPx(), 2.5.dp.toPx()),
                ),
            ),
        )
    }
}

/**
 * The day-by-compartment grid. Days up to a week share the width equally; a
 * month organizer scrolls horizontally with fixed-width cells.
 */
@Composable
private fun OrganizerGridFrame(
    from: LocalDate,
    days: Int,
    compartments: List<OrganizerCompartment>,
    modifier: Modifier = Modifier,
    cell: @Composable (date: LocalDate, compartmentIndex: Int) -> Unit,
) {
    val dates = remember(from, days) { List(days) { offset -> from.plusDays(offset.toLong()) } }
    if (days <= 7) {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                dates.forEach { date ->
                    DayHeader(date = date, modifier = Modifier.weight(1f))
                }
            }
            compartments.forEachIndexed { index, _ ->
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompartmentDot(index)
                    Text(
                        text = compartmentName(compartments, index),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    dates.forEach { date ->
                        Box(modifier = Modifier.weight(1f)) {
                            cell(date, index)
                        }
                    }
                }
            }
        }
    } else {
        val cellWidth = 48.dp
        val gap = 4.dp
        val totalWidth = cellWidth * days + gap * (days - 1)
        Box(modifier = modifier.horizontalScroll(rememberScrollState())) {
            Column(
                modifier = Modifier.width(totalWidth),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    dates.forEach { date ->
                        DayHeader(date = date, modifier = Modifier.width(cellWidth))
                    }
                }
                compartments.forEachIndexed { index, _ ->
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompartmentDot(index)
                        Text(
                            text = compartmentName(compartments, index),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        dates.forEach { date ->
                            Box(modifier = Modifier.width(cellWidth)) {
                                cell(date, index)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(date: LocalDate, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = weekdayShortName(date.dayOfWeek),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = date.dayOfMonth.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun OrganizerFillCellView(
    cell: OrganizerFillCell?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val borderWidth = if (selected) 2.dp else 1.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(BorderStroke(borderWidth, borderColor), shape)
            .clickable(enabled = cell != null, onClick = onClick)
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) {
        val current = cell ?: return@Box
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        ) {
            current.entries.forEach { entry ->
                val whole = entry.quantity
                    .setScale(0, RoundingMode.DOWN)
                    .toInt()
                    .coerceAtLeast(0)
                repeat(whole) {
                    PillImage(
                        look = entry.medication.pillLook,
                        size = 13.dp,
                        contentDescription = null,
                    )
                }
                if (hasFractionalPart(entry.quantity)) {
                    PillImage(
                        look = entry.medication.pillLook,
                        size = 13.dp,
                        contentDescription = null,
                        half = true,
                    )
                }
            }
            if (current.short) {
                ShortPlaceholder()
            }
        }
    }
}

@Composable
private fun ShortageBanners(plan: OrganizerFillPlan) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        plan.medications.filter { it.hasShortage }.forEach { medPlan ->
            val colors = FamilyCareTheme.colors
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.attentionContainer,
                contentColor = colors.onAttentionContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = FcIcons.Warning,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(
                                R.string.organizer_short_title,
                                medPlan.medication.name,
                                medPlan.shortCount,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = shortageBody(plan, medPlan),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Checklist(
    plan: OrganizerFillPlan,
    uiState: OrganizerFillUiState,
    onToggle: (OrganizerFillItem) -> Unit,
    onEditGroups: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.organizer_checklist_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(
                    R.string.organizer_checklist_done,
                    uiState.doneCount,
                    uiState.totalCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (uiState.canWrite) {
            TextButton(onClick = onEditGroups) {
                Icon(
                    imageVector = FcIcons.SwapVert,
                    contentDescription = null,
                    modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = stringResource(R.string.organizer_groups_edit))
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        uiState.sections.forEach { section ->
            SectionHeading(plan = plan, uiState = uiState, section = section)
            section.rows.forEach { row ->
                ChecklistRow(
                    plan = plan,
                    row = row,
                    checked = row.item in uiState.checked,
                    canWrite = uiState.canWrite,
                    onToggle = { onToggle(row.item) },
                )
            }
        }
    }
}

/** A filling group's name and how much of it is done. */
@Composable
private fun SectionHeading(
    plan: OrganizerFillPlan,
    uiState: OrganizerFillUiState,
    section: OrganizerFillSection,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = sectionName(plan.organizer.compartments, section),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        Text(
            text = stringResource(
                R.string.organizer_checklist_done,
                uiState.doneCount(section),
                section.rows.size,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChecklistRow(
    plan: OrganizerFillPlan,
    row: OrganizerFillRow,
    checked: Boolean,
    canWrite: Boolean,
    onToggle: () -> Unit,
) {
    val medPlan = row.plan
    val medication = medPlan.medication
    val half = medPlan.tabletsToSplit > 0 || medPlan.filledDoses.any { hasFractionalPart(it.quantity) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            PillTile(
                look = medication.pillLook,
                size = 40.dp,
                contentDescription = null,
                half = half,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = medication.strength?.let { "${medication.name} $it" }
                        ?: medication.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (checked) TextDecoration.LineThrough else null,
                    color = if (checked) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    text = checklistMeta(plan, row),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (medPlan.hasShortage) {
                    Text(
                        text = stringResource(
                            R.string.organizer_row_short,
                            medPlan.shortCount,
                            shortDatesLabel(medPlan),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = FamilyCareTheme.colors.attentionAccent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Text(
                text = formatQuantity(medPlan.totalQuantity),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (canWrite) {
                ChecklistBox(checked = checked, onToggle = onToggle)
            }
        }
    }
}

@Composable
private fun ChecklistBox(checked: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(shape)
            .background(
                if (checked) MaterialTheme.colorScheme.primary else Color.Transparent,
            )
            .border(
                width = 2.dp,
                color = if (checked) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                shape = shape,
            )
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(
                imageVector = FcIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun KeptOutNote(medications: List<Medication>, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = FcIcons.Remove,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.organizer_kept_out_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = keptOutLine(medications),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.organizer_kept_out_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun OrganizerFillBottomBar(
    uiState: OrganizerFillUiState,
    onMarkFilled: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (uiState.canWrite) {
                Button(
                    onClick = onMarkFilled,
                    enabled = !uiState.markingFilled && uiState.plan != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = FcIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.organizer_filled))
                }
                Text(
                    text = stringResource(R.string.organizer_filled_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else {
                Text(
                    text = stringResource(R.string.patient_read_only),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CompartmentSheet(
    plan: OrganizerFillPlan,
    cell: OrganizerFillCell,
) {
    val compartment = compartmentName(plan.organizer.compartments, cell.compartmentIndex)
    val total = cell.entries.fold(BigDecimal.ZERO) { sum, entry -> sum + entry.quantity }
    val totalCount = if (total > BigDecimal.ONE) 2 else 1

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CompartmentDot(cell.compartmentIndex)
            Text(
                text = stringResource(
                    R.string.organizer_sheet_header,
                    formatOrganizerDate(cell.date, "EEEd"),
                    compartment,
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = pluralStringResource(
                    R.plurals.organizer_tablets,
                    totalCount,
                    formatQuantity(total),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        val sheetKey = OrganizerCellKey(cell.date, cell.compartmentIndex)
        cell.entries.forEach { entry ->
            val medPlan = plan.medications.firstOrNull { it.medication.id == entry.medication.id }
            val doses = medPlan?.filledDoses
                ?.filter { it.date == sheetKey.date && it.compartmentIndex == sheetKey.compartmentIndex }
                .orEmpty()
            val half = hasFractionalPart(entry.quantity) ||
                doses.any { hasFractionalPart(it.quantity) }
            val medication = entry.medication
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PillTile(
                    look = medication.pillLook,
                    size = 36.dp,
                    contentDescription = null,
                    half = half,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = medication.strength?.let { "${medication.name} $it" }
                            ?: medication.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = sheetMeta(
                            quantity = entry.quantity,
                            instructions = medication.instructions,
                            times = doses.map { it.scheduledTime },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun OrganizerStepContent(
    uiState: OrganizerFillUiState,
    plan: OrganizerFillPlan,
    step: OrganizerFillRow,
    viewModel: OrganizerFillViewModel,
) {
    val stepPlan = step.plan
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Spacer(modifier = Modifier.height(6.dp))
            StepProgress(total = uiState.stepTotal, current = uiState.stepIndex)
            Spacer(modifier = Modifier.height(12.dp))
            uiState.stepSection?.let { section ->
                val steps = section.rows.filter { it.plan.isFilled }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = sectionName(plan.organizer.compartments, section),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(
                            R.string.organizer_step_in_group,
                            steps.indexOf(step) + 1,
                            steps.size,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
            val medication = stepPlan.medication
            val half = stepPlan.tabletsToSplit > 0 ||
                stepPlan.filledDoses.any { hasFractionalPart(it.quantity) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                PillTile(
                    look = medication.pillLook,
                    size = 64.dp,
                    contentDescription = null,
                    half = half,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = medication.strength?.let { "${medication.name} $it" }
                            ?: medication.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    val description = pillDescription(medication.pillLook)
                    if (description.isNotBlank()) {
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (stepPlan.tabletsToSplit > 0) {
                        InstructionLine(
                            icon = FcIcons.ContentCut,
                            text = pluralStringResource(
                                R.plurals.organizer_step_cut,
                                stepPlan.tabletsToSplit,
                                stepPlan.tabletsToSplit,
                            ),
                        )
                    }
                    InstructionLine(
                        icon = FcIcons.Inventory2,
                        text = stepPutInstruction(plan, stepPlan),
                    )
                    if (step.usesSpareHalf) {
                        InstructionLine(
                            icon = FcIcons.ContentCut,
                            text = stringResource(R.string.organizer_step_use_half),
                        )
                    }
                    if (step.leavesSpareHalf) {
                        Text(
                            text = stringResource(R.string.organizer_step_keep_half),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            val targetCompartments = stepPlan.doses.map { it.compartmentIndex }.distinct()
            OrganizerGridFrame(
                from = plan.from,
                days = plan.organizer.days,
                compartments = plan.organizer.compartments,
                modifier = Modifier.fillMaxWidth(),
            ) { date, compartmentIndex ->
                OrganizerStepCellView(
                    target = compartmentIndex in targetCompartments,
                    doses = stepPlan.filledDoses.filter {
                        it.date == date && it.compartmentIndex == compartmentIndex
                    },
                    look = medication.pillLook,
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = viewModel::stepBack,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = stringResource(R.string.back))
                }
                Button(
                    onClick = viewModel::stepDone,
                    modifier = Modifier.weight(2f),
                ) {
                    Icon(
                        imageVector = FcIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.organizer_step_done_next))
                }
            }
        }
    }
}

@Composable
private fun InstructionLine(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun StepProgress(total: Int, current: Int) {
    val description = stringResource(R.string.organizer_step_count, current + 1, total)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        repeat(total) { index ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        if (index <= current) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                    ),
            )
        }
    }
}

@Composable
private fun OrganizerStepCellView(
    target: Boolean,
    doses: List<OrganizerDose>,
    look: io.github.lgpy.familycare.core.domain.medication.PillLook?,
) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .alpha(if (target) 1f else 0.35f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = if (target) 2.dp else 1.dp,
                color = if (target) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                shape = shape,
            )
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        ) {
            doses.forEach { dose ->
                val whole = dose.quantity
                    .setScale(0, RoundingMode.DOWN)
                    .toInt()
                    .coerceAtLeast(0)
                repeat(whole) {
                    PillImage(
                        look = look,
                        size = 18.dp,
                        contentDescription = null,
                    )
                }
                if (hasFractionalPart(dose.quantity)) {
                    PillImage(
                        look = look,
                        size = 18.dp,
                        contentDescription = null,
                        half = true,
                    )
                }
            }
        }
    }
}
