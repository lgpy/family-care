package io.github.lgpy.familycare.feature.medications.organizer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.ScreenHeader
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.ui.TimePickerDialog
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.messageRes
import java.time.LocalTime
import kotlin.math.min
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** The fixed compartment dot colours of the mockup (yellow, orange, blue, purple). */
private val CompartmentColors = listOf(
    Color(0xFFE8C34A),
    Color(0xFFE59A57),
    Color(0xFF7FA6D9),
    Color(0xFFB39DDB),
)

/** The dot that identifies compartment [index] in the setup rows and the fill grid. */
@Composable
fun CompartmentDot(index: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(12.dp)
            .background(
                color = CompartmentColors[index % CompartmentColors.size],
                shape = RoundedCornerShape(4.dp),
            ),
    )
}

/**
 * Set up the pill organizer (docs/ux/mockups/pill-organizer.html screen 2):
 * the six preset cards with their mini grid drawings, the compartments with
 * their dose range and a rename/start-time editor, the week start for week
 * organizers, the kept-out note and Save.
 *
 * A viewer sees the same screen without Save and with an empty-room note; the
 * repository refuses a write anyway.
 */
@Composable
fun OrganizerSetupScreen(
    patientId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<OrganizerSetupViewModel>(
        parameters = { parametersOf(patientId) },
    )
    val uiState by viewModel.uiState.collectAsState()
    var editingIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(uiState.saved) {
        if (uiState.saved) {
            viewModel.consumeSaved()
            onBack()
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = FcIcons.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                )
            }
            ScreenHeader(
                title = stringResource(R.string.organizer_setup_title),
                subtitle = uiState.patientName,
            )
        }

        if (!uiState.loaded) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Column
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!uiState.canWrite) {
                Text(
                    text = stringResource(R.string.patient_read_only),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionLabel(stringResource(R.string.organizer_setup_what))
            PresetGrid(
                selected = uiState.preset,
                enabled = uiState.canWrite,
                onSelect = viewModel::selectPreset,
            )

            SectionLabel(stringResource(R.string.organizer_compartments_label))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    uiState.compartments.forEachIndexed { index, compartment ->
                        if (index > 0) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                        CompartmentRow(
                            index = index,
                            compartment = compartment,
                            compartments = uiState.compartments,
                            doseTimes = uiState.doseTimesByCompartment[index].orEmpty(),
                            canEdit = uiState.canWrite,
                            onEdit = { editingIndex = index },
                        )
                    }
                }
            }
            if (uiState.validationErrors.contains(MedicationField.ORGANIZER_COMPARTMENT_STARTS)) {
                ErrorText(stringResource(R.string.organizer_compartment_times_error))
            }
            if (uiState.validationErrors.contains(MedicationField.ORGANIZER_COMPARTMENT_LABEL)) {
                ErrorText(stringResource(R.string.organizer_compartment_name_error))
            }
            if (uiState.validationErrors.any {
                    it != MedicationField.ORGANIZER_COMPARTMENT_STARTS &&
                        it != MedicationField.ORGANIZER_COMPARTMENT_LABEL
                }
            ) {
                ErrorText(stringResource(R.string.meds_error_invalid))
            }

            if (uiState.days == 7) {
                SectionLabel(stringResource(R.string.organizer_week_starts))
                Surface(
                    onClick = viewModel::nextWeekStart,
                    enabled = uiState.canWrite,
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = weekStartLabel(uiState.weekStart),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = FcIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            if (uiState.keptOut.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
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
                                text = keptOutLine(uiState.keptOut),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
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

            uiState.error?.let { error ->
                ErrorText(stringResource(error.messageRes()))
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (uiState.canWrite) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
            ) {
                Button(
                    onClick = viewModel::save,
                    enabled = !uiState.saving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Text(text = stringResource(R.string.organizer_save))
                }
            }
        }
    }

    editingIndex?.let { index ->
        val compartment = uiState.compartments.getOrNull(index) ?: return@let
        CompartmentEditDialog(
            index = index,
            compartment = compartment,
            compartments = uiState.compartments,
            onDismiss = { editingIndex = null },
            onConfirm = { starts, label ->
                viewModel.updateCompartment(index, starts, label)
                editingIndex = null
            },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun ErrorText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun PresetGrid(
    selected: OrganizerPreset?,
    enabled: Boolean,
    onSelect: (OrganizerPreset) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OrganizerPreset.entries.chunked(3).forEach { rowPresets ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowPresets.forEach { preset ->
                    PresetCard(
                        preset = preset,
                        selected = preset == selected,
                        enabled = enabled,
                        onClick = { onSelect(preset) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetCard(
    preset: OrganizerPreset,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            Color.Transparent
        },
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PresetMiniGrid(preset = preset, selected = selected)
            Text(
                text = presetTitle(preset),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = presetSubtitle(preset),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun presetTitle(preset: OrganizerPreset): String = stringResource(
    when (preset) {
        OrganizerPreset.WEEK_1_A_DAY,
        OrganizerPreset.WEEK_2_A_DAY,
        OrganizerPreset.WEEK_3_A_DAY,
        OrganizerPreset.WEEK_4_A_DAY -> R.string.organizer_preset_week
        OrganizerPreset.MONTH_31_DAYS -> R.string.organizer_preset_month
        OrganizerPreset.ONE_DAY_4_A_DAY -> R.string.organizer_preset_one_day
    },
)

@Composable
private fun presetSubtitle(preset: OrganizerPreset): String = when (preset) {
    OrganizerPreset.WEEK_1_A_DAY -> stringResource(R.string.organizer_preset_per_day, 1)
    OrganizerPreset.WEEK_2_A_DAY -> stringResource(R.string.organizer_preset_per_day, 2)
    OrganizerPreset.WEEK_3_A_DAY -> stringResource(R.string.organizer_preset_per_day, 3)
    OrganizerPreset.WEEK_4_A_DAY,
    OrganizerPreset.ONE_DAY_4_A_DAY -> stringResource(R.string.organizer_preset_per_day, 4)
    OrganizerPreset.MONTH_31_DAYS -> stringResource(R.string.organizer_preset_month_days)
}

/** The small drawing on a preset card: its columns and rows of compartments. */
@Composable
private fun PresetMiniGrid(preset: OrganizerPreset, selected: Boolean) {
    val columns: Int
    val rows: Int
    when (preset) {
        OrganizerPreset.MONTH_31_DAYS -> {
            columns = 14
            rows = 2
        }
        OrganizerPreset.ONE_DAY_4_A_DAY -> {
            columns = 1
            rows = 4
        }
        else -> {
            columns = 7
            rows = preset.compartmentsPerDay
        }
    }
    val fill = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    Canvas(modifier = Modifier.size(width = 64.dp, height = 32.dp)) {
        val gap = 2.dp.toPx()
        val cell = min(
            (size.width - gap * (columns - 1)) / columns,
            (size.height - gap * (rows - 1)) / rows,
        )
        if (cell <= 0f) return@Canvas
        val gridWidth = cell * columns + gap * (columns - 1)
        val gridHeight = cell * rows + gap * (rows - 1)
        val startX = (size.width - gridWidth) / 2f
        val startY = (size.height - gridHeight) / 2f
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                val left = startX + column * (cell + gap)
                val top = startY + row * (cell + gap)
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(left, top),
                    size = Size(cell, cell),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
            }
        }
    }
}

@Composable
private fun CompartmentRow(
    index: Int,
    compartment: OrganizerCompartment,
    compartments: List<OrganizerCompartment>,
    doseTimes: List<LocalTime>,
    canEdit: Boolean,
    onEdit: () -> Unit,
) {
    val starts = formatTime(compartment.starts)
    val ends = formatTime(compartmentEndTime(compartments, index))
    val range = if (doseTimes.isEmpty()) {
        stringResource(R.string.organizer_compartment_range, starts, ends)
    } else {
        stringResource(
            R.string.organizer_compartment_range_times,
            starts,
            ends,
            doseTimes.joinToString(", ") { formatTime(it) },
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CompartmentDot(index)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = compartmentName(compartments, index),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = range,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (canEdit) {
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = FcIcons.Edit,
                    contentDescription = stringResource(R.string.organizer_compartment_edit_title),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** The last minute of compartment [index] given its list (overnight wrap for the last). */
private fun compartmentEndTime(compartments: List<OrganizerCompartment>, index: Int): LocalTime {
    if (compartments.isEmpty()) return LocalTime.MIDNIGHT
    val next = compartments[(index + 1) % compartments.size].starts
    return next.minusMinutes(1L)
}

@Composable
private fun CompartmentEditDialog(
    index: Int,
    compartment: OrganizerCompartment,
    compartments: List<OrganizerCompartment>,
    onDismiss: () -> Unit,
    onConfirm: (LocalTime, String?) -> Unit,
) {
    var name by remember(compartment) { mutableStateOf(compartment.label.orEmpty()) }
    var starts by remember(compartment) { mutableStateOf(compartment.starts) }
    var showTimePicker by remember { mutableStateOf(false) }
    var nameError by remember { mutableStateOf(false) }
    var timeError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.organizer_compartment_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        nameError = false
                    },
                    label = { Text(stringResource(R.string.organizer_compartment_name)) },
                    placeholder = { Text(stringResource(R.string.organizer_compartment_name_hint)) },
                    singleLine = true,
                    isError = nameError,
                    supportingText = if (nameError) {
                        {
                            Text(
                                text = stringResource(R.string.organizer_compartment_name_error),
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Surface(
                    onClick = { showTimePicker = true },
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.organizer_compartment_starts),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatTime(starts),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (timeError) {
                    Text(
                        text = stringResource(R.string.organizer_compartment_times_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = name.trim()
                    val validName = trimmed.length <= 40
                    val previous = compartments.getOrNull(index - 1)?.starts
                    val next = compartments.getOrNull(index + 1)?.starts
                    val validTime = (previous == null || starts.isAfter(previous)) &&
                        (next == null || starts.isBefore(next))
                    nameError = !validName
                    timeError = !validTime
                    if (validName && validTime) {
                        onConfirm(starts, trimmed.takeIf { it.isNotEmpty() })
                    }
                },
            ) {
                Text(text = stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.cancel))
            }
        },
    )

    if (showTimePicker) {
        TimePickerDialog(
            title = stringResource(R.string.organizer_compartment_starts),
            onDismiss = { showTimePicker = false },
            onConfirm = { hour, minute ->
                starts = LocalTime.of(hour, minute)
                timeError = false
                showTimePicker = false
            },
            initial = starts,
        )
    }
}
