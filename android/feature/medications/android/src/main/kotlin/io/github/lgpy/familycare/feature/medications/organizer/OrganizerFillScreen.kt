@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package io.github.lgpy.familycare.feature.medications.organizer

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PillImage
import io.github.lgpy.familycare.core.ui.components.PillTile
import io.github.lgpy.familycare.core.ui.components.ScreenHeader
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCellKey
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerDose
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillCell
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerMedicationPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillRow
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillSection
import io.github.lgpy.familycare.feature.medications.ui.amountWithUnit
import java.math.BigDecimal
import java.math.RoundingMode
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * Fill the pill organizer (D35): the box drawn with tiny pills and no
 * dates, the compartment sheet on tapping a cell, one warning for what is short,
 * the list of what to take out and the button into the one-at-a-time walk.
 * Nothing about filling is saved (D39).
 *
 * Viewers get the overview without the one-at-a-time button. The step mode is the same plan walked one
 * medicine at a time, lighting up only the compartments that medicine goes in.
 * Both follow the user's filling groups (D38), edited from the menu.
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

    // One medicine at a time: back is the previous one, then the box, then out.
    BackHandler(enabled = uiState.stepMode, onBack = viewModel::stepBack)

    val organizerType = uiState.organizer?.let { organizer ->
        organizerTypeLabel(organizer.days, organizer.compartments.size)
    }
    val subtitle = listOfNotNull(uiState.patientName, organizerType)
        .joinToString(stringResource(R.string.meds_list_separator))

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { if (uiState.stepMode) viewModel.stepBack() else onBack() }) {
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
                        if (uiState.organizer != null) {
                            DropdownMenuItem(
                                text = { Text(text = stringResource(R.string.organizer_groups_edit)) },
                                onClick = {
                                    menuExpanded = false
                                    onEditGroups()
                                },
                            )
                        }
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
) {
    val plan = uiState.plan ?: return
    var selectedCellKey by remember { mutableStateOf<OrganizerCellKey?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            OrganizerGridFrame(
                days = plan.organizer.days,
                compartments = plan.organizer.compartments,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) { day, compartmentIndex ->
                val cell = plan.cell(day, compartmentIndex)
                OrganizerFillCellView(
                    cell = cell,
                    selected = selectedCellKey == OrganizerCellKey(day, compartmentIndex),
                    onClick = { cell?.let { tapped -> selectedCellKey = tapped.key } },
                )
            }
            GridLegend(plan.hasShortage)
            if (plan.startsTomorrow) {
                Text(
                    text = stringResource(R.string.organizer_starts_tomorrow),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }
            if (plan.hasShortage) {
                ShortageBanner(plan)
            }
            Checklist(plan = plan, sections = uiState.sections)
            if (plan.keptOut.isNotEmpty()) {
                KeptOutNote(
                    medications = plan.keptOut,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        OrganizerFillBottomBar(uiState = uiState, onStart = viewModel::startStepMode)
    }

    val selectedCell = selectedCellKey?.let { key -> plan.cell(key.day, key.compartmentIndex) }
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
 * The box: columns by compartments, with no dates (D39). Up to seven columns
 * share the width equally; a longer box scrolls sideways with fixed-width cells.
 */
@Composable
private fun OrganizerGridFrame(
    days: Int,
    compartments: List<OrganizerCompartment>,
    modifier: Modifier = Modifier,
    cell: @Composable (day: Int, compartmentIndex: Int) -> Unit,
) {
    val fits = days <= 7
    val cellWidth = 48.dp
    val gap = 4.dp
    val scroll = rememberScrollState()
    Box(modifier = if (fits) modifier else modifier.horizontalScroll(scroll)) {
        Column(
            modifier = if (fits) {
                Modifier.fillMaxWidth()
            } else {
                Modifier.width(cellWidth * days + gap * (days - 1))
            },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            compartments.indices.forEach { index ->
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
                    repeat(days) { day ->
                        Box(modifier = if (fits) Modifier.weight(1f) else Modifier.width(cellWidth)) {
                            cell(day, index)
                        }
                    }
                }
            }
        }
    }
}

/** A pill small enough for a compartment, with an outline that shows a white one on white. */
@Composable
private fun CellPill(look: PillLook?, size: Dp, half: Boolean = false) {
    PillImage(
        look = look,
        size = size,
        contentDescription = null,
        half = half,
        outline = MaterialTheme.colorScheme.outline,
        outlineWidth = 1.2.dp,
    )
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
                    CellPill(look = entry.medication.pillLook, size = 13.dp)
                }
                if (hasFractionalPart(entry.quantity)) {
                    CellPill(look = entry.medication.pillLook, size = 13.dp, half = true)
                }
            }
            repeat(current.short.size) { ShortPlaceholder() }
        }
    }
}

/** One warning for everything a full box needs that is not in stock. */
@Composable
private fun ShortageBanner(plan: OrganizerFillPlan) {
    val colors = FamilyCareTheme.colors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.attentionContainer,
        contentColor = colors.onAttentionContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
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
                    text = pluralStringResource(
                        R.plurals.organizer_short_title,
                        plan.organizer.days,
                        plan.organizer.days,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                plan.medications.filter { it.hasShortage }.forEach { medPlan ->
                    Text(
                        text = stringResource(
                            R.string.organizer_short_line,
                            medPlan.medication.name,
                            shortText(medPlan),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/**
 * What to take out for the whole box: first what goes in on only some days,
 * then the rest in the user's filling groups.
 */
@Composable
private fun Checklist(
    plan: OrganizerFillPlan,
    sections: List<OrganizerFillSection>,
) {
    val someDays = sections.flatMap { it.rows }.filterNot { plan.isEveryDay(it.plan) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (someDays.isNotEmpty()) {
            ChecklistHeading(text = stringResource(R.string.organizer_some_days_title))
            someDays.forEach { row ->
                ChecklistRow(row = row, meta = checklistMeta(plan, row, showCompartment = true))
            }
        }
        sections.forEach { section ->
            val rows = section.rows.filter { plan.isEveryDay(it.plan) }
            if (rows.isEmpty()) return@forEach
            val name = sectionName(plan.organizer.compartments, section)
            val space = sectionSpace(plan, section)
            ChecklistHeading(
                text = if (space == null) {
                    name
                } else {
                    name + stringResource(R.string.meds_list_separator) +
                        compartmentName(plan.organizer.compartments, space)
                },
            )
            // A group filled by time can hold several compartments: each row then says its own.
            val mixed = section.rows.flatMap { it.plan.compartments }.distinct().size > 1
            rows.forEach { row ->
                ChecklistRow(row = row, meta = checklistMeta(plan, row, showCompartment = mixed))
            }
        }
    }
}

@Composable
private fun ChecklistHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(top = 14.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun ChecklistRow(
    row: OrganizerFillRow,
    meta: String?,
) {
    val medPlan = row.plan
    val medication = medPlan.medication
    val half = medPlan.doses.any { hasFractionalPart(it.quantity) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PillTile(
                look = medication.pillLook,
                size = 40.dp,
                contentDescription = null,
                half = half,
            )
            // The amount goes under the name when large text leaves no room beside it.
            val stacked = LocalDensity.current.fontScale > 1.3f
            val amount = @Composable {
                Text(
                    text = amountWithUnit(medPlan.neededQuantity, medication.stockUnit),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = medication.strength?.let { "${medication.name} $it" }
                        ?: medication.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                meta?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (medPlan.hasShortage) ShortText(medPlan)
                if (stacked) amount()
            }
            if (!stacked) amount()
        }
    }
}
@Composable
private fun ShortText(medPlan: OrganizerMedicationPlan) {
    Text(
        text = shortText(medPlan),
        style = MaterialTheme.typography.bodyMedium,
        color = FamilyCareTheme.colors.attentionAccent,
        fontWeight = FontWeight.SemiBold,
    )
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
    onStart: () -> Unit,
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
                    onClick = onStart,
                    enabled = uiState.steps.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(R.string.organizer_fill_one_at_a_time))
                }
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
    val total = cell.entries.fold(BigDecimal.ZERO) { sum, entry -> sum + entry.quantity }
    // Tablets and capsules together have no one unit to count in.
    val unit = cell.entries.map { it.medication.stockUnit }.distinct().singleOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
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
                text = compartmentName(plan.organizer.compartments, cell.compartmentIndex),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (unit != null) {
                Text(
                    text = amountWithUnit(total, unit),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        cell.entries.forEach { entry ->
            val doses = plan.medications
                .firstOrNull { it.medication.id == entry.medication.id }
                ?.filledDoses
                ?.filter { it.key == cell.key }
                .orEmpty()
            SheetRow(
                medication = entry.medication,
                half = doses.any { hasFractionalPart(it.quantity) },
                detail = sheetMeta(entry, doses.map { it.scheduledTime }),
                detailColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        cell.short.forEach { medication ->
            SheetRow(
                medication = medication,
                half = false,
                detail = stringResource(R.string.organizer_sheet_short),
                detailColor = FamilyCareTheme.colors.attentionAccent,
            )
        }
    }
}

@Composable
private fun SheetRow(
    medication: Medication,
    half: Boolean,
    detail: String,
    detailColor: Color,
) {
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
                text = medication.strength?.let { "${medication.name} $it" } ?: medication.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = detailColor,
            )
        }
    }
}
@Composable
private fun OrganizerStepContent(
    uiState: OrganizerFillUiState,
    plan: OrganizerFillPlan,
    step: OrganizerMedicationPlan,
    viewModel: OrganizerFillViewModel,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Spacer(modifier = Modifier.height(6.dp))
            StepProgress(total = uiState.steps.size, current = uiState.stepIndex)
            Spacer(modifier = Modifier.height(12.dp))
            val groupNames = mutableListOf<String>()
            for (section in uiState.stepSections) {
                groupNames += sectionName(plan.organizer.compartments, section)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = groupNames.joinToString(stringResource(R.string.meds_list_comma)),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(
                        R.string.organizer_step_position,
                        uiState.stepIndex + 1,
                        uiState.steps.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            val medication = step.medication
            val half = step.tabletsToSplit > 0 ||
                step.filledDoses.any { hasFractionalPart(it.quantity) }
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
                    Text(
                        text = stringResource(
                            R.string.organizer_step_take_out,
                            amountWithUnit(step.totalQuantity, medication.stockUnit),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    someDaysText(plan, step)?.let { days ->
                        Text(
                            text = days.replaceFirstChar { it.titlecase() },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (step.hasShortage) ShortText(step)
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
                    if (step.tabletsToSplit > 0) {
                        InstructionLine(
                            icon = FcIcons.ContentCut,
                            text = pluralStringResource(
                                R.plurals.organizer_step_cut,
                                step.tabletsToSplit,
                                step.tabletsToSplit,
                            ),
                        )
                    }
                    step.placements.forEach { placement ->
                        InstructionLine(
                            icon = FcIcons.Inventory2,
                            text = stepPutInstruction(plan, medication, placement),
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
            OrganizerGridFrame(
                days = plan.organizer.days,
                compartments = plan.organizer.compartments,
                modifier = Modifier.fillMaxWidth(),
            ) { day, compartmentIndex ->
                OrganizerStepCellView(
                    doses = step.filledDoses.filter {
                        it.day == day && it.compartmentIndex == compartmentIndex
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
                    onClick = viewModel::nextStep,
                    modifier = Modifier.weight(2f),
                ) {
                    Text(
                        text = stringResource(
                            if (uiState.stepIndex >= uiState.steps.lastIndex) {
                                R.string.organizer_step_last
                            } else {
                                R.string.organizer_step_next
                            },
                        ),
                    )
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
    doses: List<OrganizerDose>,
    look: PillLook?,
) {
    // Only the compartments it goes in light up, so a skipped one stands out.
    val target = doses.isNotEmpty()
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
                    CellPill(look = look, size = 18.dp)
                }
                if (hasFractionalPart(dose.quantity)) {
                    CellPill(look = look, size = 18.dp, half = true)
                }
            }
        }
    }
}
