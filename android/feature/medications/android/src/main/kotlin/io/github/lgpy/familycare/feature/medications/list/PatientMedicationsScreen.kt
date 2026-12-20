package io.github.lgpy.familycare.feature.medications.list

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.EmptyStateAction
import io.github.lgpy.familycare.core.ui.components.EmptyStateCard
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PillTile
import io.github.lgpy.familycare.core.ui.components.ScreenHeader
import io.github.lgpy.familycare.core.ui.components.StockMeter
import io.github.lgpy.familycare.core.ui.components.inlineIconSize
import io.github.lgpy.familycare.core.ui.components.stockMeterFraction
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.domain.ScheduleType
import io.github.lgpy.familycare.feature.medications.ui.MedsInstructionsItem
import io.github.lgpy.familycare.feature.medications.ui.MedsMetaItem
import io.github.lgpy.familycare.feature.medications.ui.formatQuantity
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.labelRes
import io.github.lgpy.familycare.feature.medications.ui.regimenAmountTimesSummary
import io.github.lgpy.familycare.feature.medications.ui.stockUnitLabel
import io.github.lgpy.familycare.feature.medications.ui.weekdaysLabel
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * A patient's medications in the "screens v2" shape (docs/ux/screens.md §3,
 * docs/ux/mockups/pill-organizer-spec.md): ordered "By time of day" by default
 * — the organizer's compartments (or the four-compartment default), each group
 * listing the medicines whose current regimen has a time in it, with the
 * organizer card above them — or "A to Z", the flat list the tab showed before.
 * Stopped medicines stay collapsed behind their header in both orders.
 *
 * "Add medicine" exists for owners and caregivers only, the same rule the
 * repository enforces: an extended floating button, bottom-right, both here and
 * on the profile tab. On an empty profile the floating button gives way to the
 * empty state's own "Add their first medicine" action, so the first step is
 * where the user is already looking.
 *
 * The list itself ([PatientMedicationsSection]) is also the content of the
 * Medications tab of the patient profile (D29).
 */
@Composable
fun PatientMedicationsScreen(
    patientId: String,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpenMedication: (String) -> Unit,
    onSetUpOrganizer: () -> Unit = {},
    onFillOrganizer: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<PatientMedicationsViewModel>(
        parameters = { parametersOf(patientId) },
    )
    val uiState by viewModel.uiState.collectAsState()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            if (uiState.canWrite && !uiState.patientMissing) {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    icon = {
                        Icon(imageVector = FcIcons.Add, contentDescription = null)
                    },
                    text = { Text(text = stringResource(R.string.meds_list_add)) },
                )
            }
        },
    ) { padding ->
        PatientMedicationsList(
            uiState = uiState,
            onToggleStopped = viewModel::toggleStopped,
            onOrderChange = viewModel::setOrder,
            onOpenMedication = onOpenMedication,
            onSetUpOrganizer = onSetUpOrganizer,
            onFillOrganizer = onFillOrganizer,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            header = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = FcIcons.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ScreenHeader(
                            title = stringResource(R.string.meds_list_title),
                            subtitle = uiState.patientName,
                        )
                    }
                }
            },
        )
    }
}

/**
 * The Medications tab of the patient profile (D29): the same list, embedded
 * below the profile's own header and tabs.
 *
 * It has no Scaffold of its own: the profile owns the screen and gives the tab
 * the space below its tabs, so "Add medicine" floats bottom-right of that
 * space, where it sits on the Patients and Agenda tabs too, instead of pushing
 * the list down from the top.
 */
@Composable
fun PatientMedicationsSection(
    patientId: String,
    onAdd: () -> Unit,
    onOpenMedication: (String) -> Unit,
    onSetUpOrganizer: () -> Unit = {},
    onFillOrganizer: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<PatientMedicationsViewModel>(
        parameters = { parametersOf(patientId) },
    )
    val uiState by viewModel.uiState.collectAsState()

    val canAdd = uiState.canWrite && !uiState.patientMissing
    Box(modifier = modifier.fillMaxSize()) {
        PatientMedicationsList(
            uiState = uiState,
            onToggleStopped = viewModel::toggleStopped,
            onOrderChange = viewModel::setOrder,
            onOpenMedication = onOpenMedication,
            onSetUpOrganizer = onSetUpOrganizer,
            onFillOrganizer = onFillOrganizer,
            modifier = Modifier.fillMaxSize(),
            onAdd = onAdd.takeIf { canAdd },
        )
        // While the list is empty the empty state carries the action itself.
        if (canAdd && uiState.loaded && !uiState.isEmpty) {
            ExtendedFloatingActionButton(
                onClick = onAdd,
                icon = { Icon(imageVector = FcIcons.Add, contentDescription = null) },
                text = { Text(text = stringResource(R.string.meds_list_add)) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            )
        }
    }
}

@Composable
private fun PatientMedicationsList(
    uiState: PatientMedicationsUiState,
    onToggleStopped: () -> Unit,
    onOrderChange: (PatientMedicationsOrder) -> Unit,
    onOpenMedication: (String) -> Unit,
    onSetUpOrganizer: () -> Unit,
    onFillOrganizer: () -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    onAdd: (() -> Unit)? = null,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (header != null) {
            item { header() }
        }

        if (!uiState.loaded) {
            item { CircularProgressIndicator() }
        } else if (uiState.patientMissing) {
            item {
                Text(
                    text = stringResource(R.string.meds_patient_not_available),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        } else if (uiState.isEmpty) {
            item {
                EmptyStateCard(
                    title = stringResource(R.string.meds_list_empty),
                    action = onAdd?.let { add ->
                        EmptyStateAction(
                            label = stringResource(R.string.meds_list_add_first),
                            onClick = add,
                        )
                    },
                )
            }
        } else {
            item(key = "order") {
                OrderSegmentedControl(
                    order = uiState.order,
                    onOrderChange = onOrderChange,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }

            if (uiState.order == PatientMedicationsOrder.BY_TIME) {
                if (uiState.organizerCard.visible) {
                    item(key = "organizer-card") {
                        OrganizerCard(
                            card = uiState.organizerCard,
                            onSetUp = onSetUpOrganizer,
                            onFill = onFillOrganizer,
                        )
                    }
                }
                uiState.groups.forEachIndexed { groupIndex, group ->
                    item(key = "group-$groupIndex") {
                        TimeGroupHeader(group)
                    }
                    items(
                        items = group.entries,
                        key = { entry -> "entry-$groupIndex-${entry.medication.id.value}" },
                    ) { entry ->
                        TimeMedicationRow(
                            entry = entry,
                            hasOrganizer = uiState.hasOrganizer,
                            onClick = { onOpenMedication(entry.medication.id.value) },
                        )
                    }
                }
            } else {
                items(uiState.active, key = { it.medication.id.value }) { item ->
                    MedicationRow(
                        item = item,
                        onClick = { onOpenMedication(item.medication.id.value) },
                    )
                }
            }

            if (uiState.stopped.isNotEmpty()) {
                item(key = "stopped-toggle") {
                    TextButton(onClick = onToggleStopped) {
                        Icon(
                            imageVector = FcIcons.History,
                            contentDescription = null,
                            modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                R.string.meds_list_stopped,
                                uiState.stopped.size,
                            ),
                        )
                    }
                }
            }
            if (uiState.stoppedExpanded) {
                items(uiState.stopped, key = { "stopped-${it.medication.id.value}" }) { item ->
                    MedicationRow(
                        item = item,
                        onClick = { onOpenMedication(item.medication.id.value) },
                    )
                }
            }
        }
    }
}

/** The "By time of day | A to Z" segmented control at the top of the list. */
@Composable
private fun OrderSegmentedControl(
    order: PatientMedicationsOrder,
    onOrderChange: (PatientMedicationsOrder) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(50),
        color = Color.Transparent,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            OrderSegment(
                text = stringResource(R.string.meds_by_time_order_by_time),
                icon = FcIcons.Schedule,
                selected = order == PatientMedicationsOrder.BY_TIME,
                onClick = { onOrderChange(PatientMedicationsOrder.BY_TIME) },
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outline),
            )
            OrderSegment(
                text = stringResource(R.string.meds_by_time_order_az),
                icon = FcIcons.SortByAlpha,
                selected = order == PatientMedicationsOrder.A_TO_Z,
                onClick = { onOrderChange(PatientMedicationsOrder.A_TO_Z) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun OrderSegment(
    text: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val content = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = content,
            )
        }
    }
}

/**
 * The organizer card above the By-time groups: the icon and title, when the
 * organizer was last filled ("Filled until Sun 27 Dec" or "Not filled yet"),
 * and for writers the tonal "Set up" or "Fill week"/"Fill" action.
 */
@Composable
private fun OrganizerCard(
    card: OrganizerCardState,
    onSetUp: () -> Unit,
    onFill: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = FcIcons.Inventory2,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.meds_by_time_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = when {
                        !card.setUp -> stringResource(R.string.meds_by_time_card_set_up_hint)
                        card.filledThrough != null -> stringResource(
                            R.string.meds_by_time_card_filled_until,
                            localizedDayMonth(card.filledThrough),
                        )
                        else -> stringResource(R.string.meds_by_time_card_not_filled)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (card.canWrite) {
                FilledTonalButton(
                    onClick = if (card.setUp) onFill else onSetUp,
                ) {
                    Text(
                        text = when {
                            !card.setUp -> stringResource(R.string.meds_by_time_card_set_up)
                            card.fillIsWeek -> stringResource(R.string.meds_by_time_card_fill_week)
                            else -> stringResource(R.string.meds_by_time_card_fill)
                        },
                    )
                }
            }
        }
    }
}

/** "Sun 27 Dec" in the user's language for the "Filled until" line. */
@Composable
private fun localizedDayMonth(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(date, locale) {
        date.format(DateTimeFormatter.ofPattern("EEE d MMM", locale))
    }
}

/** The compartment's name, the actual dose times in it, and how many medicines. */
@Composable
private fun TimeGroupHeader(group: PatientMedicationGroup) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = groupTitleText(group.title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        if (group.times.isNotEmpty()) {
            val separator = stringResource(R.string.meds_list_separator)
            Text(
                text = group.times.joinToString(separator) { formatTime(it) },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        val count = group.entries.size
        Text(
            text = pluralStringResource(R.plurals.meds_by_time_medicines_count, count, count),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One medicine row in the By-time list: no stock meter, low-stock icon kept. */
@Composable
private fun TimeMedicationRow(
    entry: PatientMedicationTimeEntry,
    hasOrganizer: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PillTile(
                look = entry.medication.pillLook,
                size = 40.dp,
                contentDescription = null,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.medication.strength
                            ?.let { "${entry.medication.name} $it" }
                            ?: entry.medication.name,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TimeEntryChips(entry)
                }
                val meta = timeEntryMeta(entry, hasOrganizer)
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (entry.item.low) {
                Icon(
                    imageVector = FcIcons.ErrorFilled,
                    contentDescription = stringResource(R.string.meds_stock_low_badge),
                    tint = FamilyCareTheme.colors.attentionAccent,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

/** Form chip for kept-out medicines and the weekday chip ("3 days"/"weekly"). */
@Composable
private fun TimeEntryChips(entry: PatientMedicationTimeEntry) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!entry.inOrganizer) {
            MetaChip(stringResource(entry.medication.form.labelRes()))
        }
        if (entry.scheduleType == ScheduleType.WEEKDAYS && entry.weekdays.isNotEmpty()) {
            if (entry.weekly) {
                MetaChip(stringResource(R.string.meds_by_time_weekly_chip))
            } else {
                val days = entry.weekdays.size
                MetaChip(pluralStringResource(R.plurals.meds_by_time_days_chip, days, days))
            }
        }
    }
}

/** A small neutral tag beside a medicine's name. */
@Composable
private fun MetaChip(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * "1 · 07:30 · before breakfast · Mon, Wed, Fri · also at dinner ·
 * not in the organizer": the dose lines first, then instructions, the schedule
 * wording, the other compartments the medicine is in and (when an organizer
 * is set) the kept-out note for non-tablet/capsule forms.
 */
@Composable
private fun timeEntryMeta(entry: PatientMedicationTimeEntry, hasOrganizer: Boolean): String {
    val separator = stringResource(R.string.meds_list_separator)
    val comma = stringResource(R.string.meds_list_comma)
    val parts = mutableListOf<String>()

    if (entry.doses.isNotEmpty()) {
        val doseTexts = mutableListOf<String>()
        for (dose in entry.doses) {
            val amount = if (entry.inOrganizer) {
                formatQuantity(dose.quantity)
            } else {
                val count = if (dose.quantity > BigDecimal.ONE) 2 else 1
                formatQuantity(dose.quantity) + " " +
                    stockUnitLabel(entry.medication.stockUnit, count)
            }
            doseTexts += amount + separator + formatTime(dose.time)
        }
        parts += doseTexts.joinToString(comma)
    }

    entry.medication.instructions?.let { parts += it }

    when (entry.scheduleType) {
        ScheduleType.WEEKDAYS -> {
            if (entry.weekly) {
                entry.weekdays.firstOrNull()?.let { day ->
                    parts += stringResource(day.dayPluralLabelRes())
                }
            } else {
                entry.weekdayMask?.let { parts += weekdaysLabel(it) }
            }
        }

        ScheduleType.EVERY_N_DAYS -> entry.intervalDays?.let { interval ->
            parts += stringResource(R.string.meds_by_time_every_n_days, interval)
        }

        else -> Unit
    }

    if (entry.alsoAt.isNotEmpty()) {
        val names = mutableListOf<String>()
        for (title in entry.alsoAt) {
            val text = groupTitleText(title)
            // "also at dinner", not "also at Dinner"; a user's own label keeps its case.
            names += if (title is PatientMedicationGroupTitle.Default) {
                text.replaceFirstChar { it.lowercase() }
            } else {
                text
            }
        }
        parts += stringResource(R.string.meds_by_time_also_at, names.joinToString(comma))
    }

    if (!entry.inOrganizer && hasOrganizer) {
        parts += stringResource(R.string.meds_by_time_not_in_organizer)
    }

    return parts.joinToString(separator)
}

/** The text of a group heading (compartment label, its default or "No schedule"). */
@Composable
private fun groupTitleText(title: PatientMedicationGroupTitle): String = when (title) {
    is PatientMedicationGroupTitle.Custom -> title.label
    is PatientMedicationGroupTitle.Default -> stringResource(title.name.labelRes())
    PatientMedicationGroupTitle.NoSchedule -> stringResource(R.string.meds_by_time_no_schedule)
}

private fun DefaultCompartmentName.labelRes(): Int = when (this) {
    DefaultCompartmentName.EVERY_DAY -> R.string.meds_by_time_default_every_day
    DefaultCompartmentName.MORNING -> R.string.meds_by_time_default_morning
    DefaultCompartmentName.MIDDAY -> R.string.meds_by_time_default_midday
    DefaultCompartmentName.EVENING -> R.string.meds_by_time_default_evening
    DefaultCompartmentName.BREAKFAST -> R.string.meds_by_time_default_breakfast
    DefaultCompartmentName.LUNCH -> R.string.meds_by_time_default_lunch
    DefaultCompartmentName.DINNER -> R.string.meds_by_time_default_dinner
    DefaultCompartmentName.BEDTIME -> R.string.meds_by_time_default_bedtime
}

private fun DayOfWeek.dayPluralLabelRes(): Int = when (this) {
    DayOfWeek.MONDAY -> R.string.meds_by_time_weekday_mon_plural
    DayOfWeek.TUESDAY -> R.string.meds_by_time_weekday_tue_plural
    DayOfWeek.WEDNESDAY -> R.string.meds_by_time_weekday_wed_plural
    DayOfWeek.THURSDAY -> R.string.meds_by_time_weekday_thu_plural
    DayOfWeek.FRIDAY -> R.string.meds_by_time_weekday_fri_plural
    DayOfWeek.SATURDAY -> R.string.meds_by_time_weekday_sat_plural
    DayOfWeek.SUNDAY -> R.string.meds_by_time_weekday_sun_plural
}

/**
 * One medicine in the A-to-Z list: the 40 dp pill tile (the row's picture),
 * the name and strength as one wrapping title, the amount and times, the food
 * note from the medication's instructions and the stock meter with its icon —
 * the filled error symbol in amber when the stock is low.
 */
@Composable
private fun MedicationRow(item: PatientMedicationUi, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            PillTile(
                look = item.medication.pillLook,
                size = 40.dp,
                contentDescription = null,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.medication.strength
                        ?.let { "${item.medication.name} $it" }
                        ?: item.medication.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )

                item.item.currentRegimen?.let { regimen ->
                    MedsMetaItem(
                        icon = FcIcons.Schedule,
                        text = regimenAmountTimesSummary(regimen, item.medication.stockUnit),
                    )
                }

                item.medication.instructions?.let { note -> MedsInstructionsItem(note) }

                item.daysRemaining?.let { days ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StockMeter(
                            daysLeft = pluralStringResource(
                                if (item.low) {
                                    R.plurals.meds_stock_days_left_low
                                } else {
                                    R.plurals.meds_stock_days_left
                                },
                                days,
                                days,
                            ),
                            fraction = stockMeterFraction(days),
                            low = item.low,
                            modifier = Modifier.weight(1f),
                        )
                        // Only the low-stock warning carries an icon: a plain
                        // stock row does not need an unexplained box beside it
                        // (finding 15 of the UX audit).
                        if (item.low) {
                            Icon(
                                imageVector = FcIcons.ErrorFilled,
                                contentDescription = stringResource(R.string.meds_stock_low_badge),
                                tint = FamilyCareTheme.colors.attentionAccent,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}