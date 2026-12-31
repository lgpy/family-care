package io.github.lgpy.familycare.feature.medications.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PatientAvatar
import io.github.lgpy.familycare.core.ui.components.PillTile
import io.github.lgpy.familycare.core.ui.components.StockMeter
import io.github.lgpy.familycare.core.ui.components.inlineIconSize
import io.github.lgpy.familycare.core.ui.components.stockMeterFraction
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.data.MedicationWithRegimens
import io.github.lgpy.familycare.feature.medications.domain.DoseLogEntry
import io.github.lgpy.familycare.feature.medications.domain.DoseOutcome
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.Regimen
import io.github.lgpy.familycare.feature.medications.domain.SkipReason
import io.github.lgpy.familycare.feature.medications.domain.StockSummary
import io.github.lgpy.familycare.feature.medications.ui.FieldError
import io.github.lgpy.familycare.feature.medications.ui.MedsInstructionsItem
import io.github.lgpy.familycare.feature.medications.ui.MedsMetaItem
import io.github.lgpy.familycare.feature.medications.ui.MedsSectionTitle
import io.github.lgpy.familycare.feature.medications.ui.PillLookSheet
import io.github.lgpy.familycare.feature.medications.ui.PrescriptionState
import io.github.lgpy.familycare.feature.medications.ui.RefillSheet
import io.github.lgpy.familycare.feature.medications.ui.amountWithUnit
import io.github.lgpy.familycare.feature.medications.ui.enoughToFinishText
import io.github.lgpy.familycare.feature.medications.ui.formatQuantity
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.labelRes
import io.github.lgpy.familycare.feature.medications.ui.localizedDate
import io.github.lgpy.familycare.feature.medications.ui.localizedMonthYear
import io.github.lgpy.familycare.feature.medications.ui.localizedShortDate
import io.github.lgpy.familycare.feature.medications.ui.messageRes
import io.github.lgpy.familycare.feature.medications.ui.prescriptionState
import io.github.lgpy.familycare.feature.medications.ui.regimenDaysText
import io.github.lgpy.familycare.feature.medications.ui.regimenDoseLines
import io.github.lgpy.familycare.feature.medications.ui.regimenSummary
import io.github.lgpy.familycare.feature.medications.ui.stockUnitLabel
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * One medication: the pill picture with its palette badge, the name and strength,
 * the patient and form, then the icon-headed sections **When**, **Stock** and
 * **Prescription**, the earlier schedule versions and the recent doses.
 *
 * The pill picture is the way into the same look customizer the new-medication
 * form uses ([PillLookSheet]); saving it goes through the repository's update,
 * so every other field of the medication stays as it was.
 *
 * Every action the older screen had is still reachable: the top bar holds
 * "Edit details", the overflow menu holds "Change dose or schedule", "Discard
 * stock" and "Stop", and the stock card holds "Bought" and "Count" — the same
 * dialogs, with the same validation. Viewers see the same information without
 * the actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MedicationDetailScreen(
    medicationId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onChangeSchedule: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<MedicationDetailViewModel>(
        parameters = { parametersOf(medicationId) },
    )
    val uiState by viewModel.uiState.collectAsState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val now = Instant.now()
        val stopped = uiState.medication?.medication?.isStoppedAt(now) == true
        DetailTopBar(
            canWrite = uiState.canWrite,
            stopped = stopped,
            canDiscard = uiState.stock != null,
            scheduleUnreadable = uiState.medication?.scheduleUnreadable == true,
            onBack = onBack,
            onEdit = onEdit,
            onChangeSchedule = onChangeSchedule,
            onDiscard = viewModel::requestDiscard,
            onStop = viewModel::requestStop,
        )

        when {
            !uiState.loaded -> CircularProgressIndicator()
            uiState.notFound || uiState.medication == null -> Text(
                text = stringResource(R.string.meds_not_found),
                style = MaterialTheme.typography.bodyLarge,
            )

            else -> {
                val item = uiState.medication!!
                val medication = item.medication
                val canAct = uiState.canWrite && !medication.isStoppedAt(now)

                if (medication.isStoppedAt(now)) {
                    medication.stoppedAt?.let { stoppedAt ->
                        Text(
                            text = stringResource(
                                R.string.meds_detail_stopped,
                                localizedDate(stoppedAt.atZone(ZoneId.systemDefault()).toLocalDate()),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else if (!uiState.canWrite) {
                    Text(
                        text = stringResource(R.string.patient_read_only),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                MedicationHero(
                    item = item,
                    canWrite = canAct,
                    onOpenLook = viewModel::requestPillLook,
                )

                if (uiState.reviewDue && canAct) {
                    ReviewCard(
                        patientName = item.patient.displayName,
                        saving = uiState.savingCourse,
                        onKeepGoing = viewModel::keepGoing,
                        onStop = viewModel::requestStop,
                        onLater = viewModel::reviewTomorrow,
                    )
                }
                uiState.course?.takeIf { !medication.isStoppedAt(now) }?.let { course ->
                    CourseSection(
                        course = course,
                        extension = uiState.extension,
                        canExtend = uiState.canExtend,
                        saving = uiState.savingCourse,
                        onExtend = viewModel::requestExtension,
                        onDaysChanged = viewModel::onExtensionDaysChanged,
                        onDaysStep = viewModel::onExtensionDaysStep,
                        onConfirm = viewModel::confirmExtension,
                        onCancel = viewModel::dismissExtension,
                    )
                }

                WhenSection(
                    regimen = item.currentRegimen,
                    stockUnit = medication.stockUnit,
                    unreadable = item.scheduleUnreadable,
                    foodNote = medication.instructions,
                    reviewOn = medication.reviewOn?.takeIf { !uiState.reviewDue && medication.stoppedAt == null },
                    canEdit = canAct && item.currentRegimen != null,
                    onChange = onChangeSchedule,
                )

                uiState.stock?.let { overview ->
                    // An untracked ledger has no stock state to show; a reader
                    // who cannot record the first movement gets no empty
                    // section either (StockOverview.tracked).
                    if (overview.tracked || canAct) {
                        StockSection(
                            summary = overview.summary,
                            adding = uiState.extension?.added?.quantity ?: BigDecimal.ZERO,
                            tracked = overview.tracked,
                            scheduleUnreadable = item.scheduleUnreadable,
                            stockUnit = medication.stockUnit,
                            canWrite = canAct,
                            onRefill = viewModel::requestRefill,
                            onCount = viewModel::requestRecount,
                        )
                    }
                }

                if (medication.requiresPrescription || medication.prescriptionValidUntil != null) {
                    PrescriptionSection(medication = medication)
                }

                if (uiState.history.isNotEmpty()) {
                    HistorySection(history = uiState.history, stockUnit = medication.stockUnit)
                }

                LogSection(entries = uiState.recentEntries)

                uiState.error?.let { error ->
                    Text(
                        text = stringResource(error.messageRes()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }

    if (uiState.showPillLook) {
        PillLookSheet(
            initial = uiState.medication?.medication?.pillLook,
            onDismiss = viewModel::dismissPillLook,
            onDone = viewModel::savePillLook,
        )
    }

    if (uiState.showStop) {
        StopDialog(
            uiState = uiState,
            onDismiss = viewModel::dismissStop,
            onLastDayChanged = viewModel::onLastDayChanged,
            onConfirm = viewModel::confirmStop,
        )
    }

    uiState.stockAction?.let { action ->
        val medicine = uiState.medication?.medication
        if (action == StockAction.REFILL && medicine != null) {
            RefillSheet(
                medicine = listOfNotNull(medicine.name, medicine.strength).joinToString(" "),
                stockUnit = medicine.stockUnit,
                current = uiState.stock?.takeIf { it.tracked }?.summary?.displayStock,
                saving = uiState.recordingStock,
                errors = uiState.stockErrors,
                onQuantityChanged = viewModel::onStockQuantityChanged,
                onDismiss = viewModel::dismissStock,
                onConfirm = viewModel::confirmStock,
            )
            return@let
        }
        StockDialog(
            uiState = uiState,
            discard = action == StockAction.DISCARD,
            onDismiss = viewModel::dismissStock,
            onQuantityChanged = viewModel::onStockQuantityChanged,
            onReasonChanged = viewModel::onStockReasonChanged,
            onConfirm = viewModel::confirmStock,
        )
    }
}

/**
 * Back, edit and the overflow: the actions that do not deserve a section of
 * their own stay one tap away without crowding the mockup's header.
 */
@Composable
private fun DetailTopBar(
    canWrite: Boolean,
    stopped: Boolean,
    canDiscard: Boolean,
    /** A schedule this app cannot read cannot be changed or stopped here (D42). */
    scheduleUnreadable: Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onChangeSchedule: () -> Unit,
    onDiscard: () -> Unit,
    onStop: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val canChangeSchedule = !stopped && !scheduleUnreadable
    val hasMenu = canWrite && (canChangeSchedule || canDiscard)

    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = FcIcons.ArrowBack,
                contentDescription = stringResource(R.string.back),
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        if (canWrite && !stopped) {
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = FcIcons.Edit,
                    contentDescription = stringResource(R.string.meds_detail_edit),
                )
            }
        }
        if (hasMenu) {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = FcIcons.MoreVert,
                        contentDescription = stringResource(R.string.meds_detail_actions),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (canChangeSchedule) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.meds_detail_change)) },
                            leadingIcon = { Icon(imageVector = FcIcons.Schedule, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onChangeSchedule()
                            },
                        )
                    }
                    if (canDiscard) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.meds_stock_discard)) },
                            leadingIcon = { Icon(imageVector = FcIcons.Inventory2, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onDiscard()
                            },
                        )
                    }
                    if (canChangeSchedule) {
                        // Apart from the others, so it is not pressed for one of them.
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.meds_detail_stop)) },
                            leadingIcon = { Icon(imageVector = FcIcons.Warning, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onStop()
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The large pill tile with its palette badge, then the name with the strength
 * as one title, and the meta row: the patient (avatar, 18 dp), and the form when
 * the amounts below do not already say it ("1 tablet").
 *
 * The badge is a 30 dp circle inside a 48 dp target, so it is comfortable to
 * tap without growing the tile. The title never truncates: a long name wraps
 * and the header grows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MedicationHero(
    item: MedicationWithRegimens,
    canWrite: Boolean,
    onOpenLook: () -> Unit,
) {
    val medication = item.medication
    val lookLabel = stringResource(R.string.meds_detail_change_look)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            PillTile(look = medication.pillLook, size = 84.dp, contentDescription = null)
            if (canWrite) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onOpenLook)
                        .semantics { contentDescription = lookLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = FcIcons.Palette,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = medication.strength
                    ?.let { "${medication.name} $it" }
                    ?: medication.name,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PatientAvatar(
                        patientId = medication.patientId,
                        name = item.patient.displayName,
                        size = 18.dp,
                    )
                    Text(
                        text = item.patient.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val formToken = medication.form.name.lowercase().removeSuffix("s")
                if (formToken != medication.stockUnit.trim().lowercase()) {
                    MedsMetaItem(
                        icon = FcIcons.Pill,
                        text = stringResource(medication.form.labelRes()),
                    )
                }
            }
        }
    }
}

/**
 * **When**: the amount and times, then the days, each said once, and the food
 * note when the medication has instructions. The whole row opens the existing change-regimen screen.
 */
@Composable
private fun WhenSection(
    regimen: Regimen?,
    stockUnit: String,
    unreadable: Boolean,
    foodNote: String?,
    reviewOn: LocalDate?,
    canEdit: Boolean,
    onChange: () -> Unit,
) {
    MedsSectionTitle(
        icon = FcIcons.Schedule,
        title = stringResource(R.string.meds_when_section),
    )
    SectionCard(onClick = if (canEdit) onChange else null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (regimen == null) {
                    Text(
                        text = stringResource(
                            if (unreadable) R.string.meds_unreadable_body else R.string.meds_stock_no_schedule,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                } else {
                    regimenDoseLines(regimen, stockUnit).forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        text = regimenDaysText(regimen),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                foodNote?.let { note -> MedsInstructionsItem(note) }
                reviewOn?.let {
                    MedsMetaItem(
                        icon = FcIcons.Event,
                        text = stringResource(R.string.meds_review_on, localizedShortDate(it)),
                    )
                }
            }
            if (canEdit) {
                Icon(
                    imageVector = FcIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * **Stock**: the count and unit large, the days left in [StockMeter], and the
 * two common movements as buttons — "Bought" (one refill) and "Count" (one
 * recount). Discarding stays in the overflow, since it is rare.
 *
 * While the ledger is untracked ([tracked] false) no stock state is shown: the
 * domain starts an uncounted ledger at 0, which would read as "0 tablets,
 * 0 days left", but the app was never told what is in the box. The buttons
 * stay, since they are how tracking starts.
 *
 * For a treatment that ends, the line says whether the stock covers the doses
 * left, [adding] included while "Add more days" is open; the days left only
 * matter when it does not.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StockSection(
    summary: StockSummary,
    adding: BigDecimal,
    tracked: Boolean,
    /** How long the stock lasts is then unknown: only the count is shown (D42). */
    scheduleUnreadable: Boolean,
    stockUnit: String,
    canWrite: Boolean,
    onRefill: () -> Unit,
    onCount: () -> Unit,
) {
    val days = summary.daysRemaining
    MedsSectionTitle(
        icon = FcIcons.Inventory2,
        title = stringResource(R.string.meds_step_stock),
    )
    SectionCard {
        if (tracked) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = formatQuantity(summary.displayStock),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stockUnitLabel(
                        unit = stockUnit,
                        count = summary.displayStock.max(BigDecimal.ZERO).toInt(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }

            val needed = summary.neededToFinish?.plus(adding).takeUnless { scheduleUnreadable }
            val covered = needed != null && summary.displayStock >= needed
            // Nothing left to take and nothing left over needs no line.
            if (needed != null && (needed.signum() > 0 || summary.displayStock.signum() > 0)) {
                Text(
                    text = enoughToFinishText(summary.displayStock, needed, stockUnit),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (covered) null else FontWeight.Bold,
                )
            }
            if (scheduleUnreadable) {
                Unit
            } else if (days != null && !covered) {
                StockMeter(
                    daysLeft = pluralStringResource(R.plurals.meds_stock_days_left, days, days),
                    fraction = stockMeterFraction(days),
                    low = summary.low,
                )
            } else if (needed == null) {
                Text(
                    text = stringResource(R.string.meds_stock_no_schedule),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (canWrite) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onRefill,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = FcIcons.AddShoppingCart,
                        contentDescription = null,
                        modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.shopping_bought))
                }
                OutlinedButton(
                    onClick = onCount,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = FcIcons.Tally3,
                        contentDescription = null,
                        modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.labelLarge)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.meds_stock_count))
                }
            }
        }
    }
}

/**
 * **Prescription**: one consistent line for the medication's own flags — "No
 * prescription needed", "Valid until <month year>", or a call to action when a
 * required prescription is missing or expired.
 */
@Composable
private fun PrescriptionSection(medication: Medication) {
    val validUntil = medication.prescriptionValidUntil
    val state = prescriptionState(
        requiresPrescription = medication.requiresPrescription,
        prescriptionValidUntil = validUntil,
        today = LocalDate.now(),
    )
    MedsSectionTitle(
        icon = FcIcons.Prescriptions,
        title = stringResource(R.string.meds_detail_prescription_section),
    )
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = FcIcons.ReceiptLong, contentDescription = null)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = when (state) {
                        PrescriptionState.NOT_REQUIRED ->
                            stringResource(R.string.meds_detail_no_prescription)

                        PrescriptionState.NEEDED ->
                            stringResource(R.string.meds_detail_prescription_needed)

                        PrescriptionState.VALID -> stringResource(
                            R.string.meds_detail_prescription_valid_until,
                            validUntil?.let { localizedMonthYear(it) }.orEmpty(),
                        )
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = when (state) {
                        PrescriptionState.NEEDED -> FamilyCareTheme.colors.attentionAccent
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
                if (state == PrescriptionState.NEEDED) {
                    Text(
                        text = stringResource(R.string.meds_detail_prescription_needed_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** **Earlier schedules**, oldest first; the history is kept when a version ends. */
@Composable
private fun HistorySection(history: List<Regimen>, stockUnit: String) {
    MedsSectionTitle(
        icon = FcIcons.History,
        title = stringResource(R.string.meds_detail_history),
    )
    SectionCard {
        history.forEach { regimen ->
            Text(
                text = historyLine(regimen, stockUnit),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** The recent doses, newest first, exactly as the ledger recorded them. */
@Composable
private fun LogSection(entries: List<DoseLogEntry>) {
    MedsSectionTitle(
        icon = FcIcons.Medication,
        title = stringResource(R.string.meds_detail_log),
    )
    SectionCard {
        if (entries.isEmpty()) {
            Text(
                text = stringResource(R.string.meds_detail_log_empty),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        entries.forEach { entry ->
            val whenText = localizedDate(entry.scheduledLocal.toLocalDate()) +
                stringResource(R.string.meds_list_separator) +
                formatTime(entry.scheduledLocal.toLocalTime())
            val what = if (entry.skipReason == SkipReason.NOT_RECORDED) {
                // Cleared from the missed list: nobody said it was skipped (D40).
                stringResource(R.string.meds_log_not_recorded)
            } else stringResource(
                if (entry.outcome == DoseOutcome.TAKEN) {
                    R.string.meds_status_taken
                } else {
                    R.string.meds_status_skipped
                },
            ).let { outcomeText ->
                entry.skipReason?.let { reason ->
                    stringResource(
                        R.string.meds_log_what_with_reason,
                        outcomeText,
                        stringResource(reason.labelRes()),
                    )
                } ?: outcomeText
            }
            Text(
                text = stringResource(R.string.meds_log_line, whenText, what),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * The mockup's list card: `surfaceContainerLow`, 20 dp corners, 14 dp inside.
 * With [onClick] it is the whole row's button (the When card); without, it is
 * a plain container and its content owns any interaction.
 */
@Composable
internal fun SectionCard(
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val color = MaterialTheme.colorScheme.surfaceContainerLow
    if (onClick == null) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = shape,
            color = color,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    } else {
        Surface(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            shape = shape,
            color = color,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

/** "1 tablet at 08:00, every day until 3 Mar 2027" / "… since 10 Mar 2027". */
@Composable
private fun historyLine(regimen: Regimen, stockUnit: String): String {
    val summary = regimenSummary(regimen, stockUnit)
    val end = regimen.endDate
    return if (end == null) {
        stringResource(R.string.meds_history_since, summary, localizedDate(regimen.startDate))
    } else {
        stringResource(R.string.meds_history_until, summary, localizedDate(end))
    }
}

/** Recount and discard: one quantity, plus a reason for a discard. A refill is [RefillSheet]. */
@Composable
private fun StockDialog(
    uiState: MedicationDetailUiState,
    discard: Boolean,
    onDismiss: () -> Unit,
    onQuantityChanged: (String) -> Unit,
    onReasonChanged: (String) -> Unit,
    onConfirm: () -> Unit,
) {
    val stockUnit = uiState.medication?.medication?.stockUnit.orEmpty()
    val current = uiState.stock?.takeIf { it.tracked }?.summary?.displayStock
    val largeText = LocalDensity.current.fontScale > 1.3f
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (discard) R.string.meds_stock_discard_title else R.string.meds_stock_recount_title,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = when {
                        discard -> stringResource(R.string.meds_stock_discard_body)
                        current != null -> stringResource(
                            R.string.meds_stock_recount_body,
                            amountWithUnit(current, stockUnit),
                        )

                        else -> stringResource(R.string.meds_stock_recount_uncounted)
                    },
                )
                OutlinedTextField(
                    value = uiState.stockQuantity,
                    onValueChange = onQuantityChanged,
                    label = { Text(text = stringResource(R.string.meds_stock_quantity_label)) },
                    // Large text leaves no room for the unit inside the field.
                    trailingIcon = if (largeText) {
                        null
                    } else {
                        {
                            Text(
                                text = stockUnitLabel(stockUnit, 2),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .widthIn(max = 140.dp)
                                    .padding(horizontal = 12.dp),
                            )
                        }
                    },
                    supportingText = if (largeText) {
                        { Text(text = stockUnitLabel(stockUnit, 2)) }
                    } else {
                        null
                    },
                    isError = MedicationField.STOCK_QUANTITY in uiState.stockErrors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                )
                FieldError(
                    MedicationField.STOCK_QUANTITY in uiState.stockErrors,
                    if (discard) R.string.meds_error_stock_quantity_positive else R.string.meds_error_stock_quantity,
                )
                if (discard) {
                    OutlinedTextField(
                        value = uiState.stockReason,
                        onValueChange = onReasonChanged,
                        label = { Text(text = stringResource(R.string.meds_stock_reason_label)) },
                        isError = MedicationField.STOCK_REASON in uiState.stockErrors,
                        singleLine = true,
                    )
                    FieldError(
                        MedicationField.STOCK_REASON in uiState.stockErrors,
                        R.string.meds_error_stock_reason,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !uiState.recordingStock) {
                Text(
                    text = stringResource(
                        if (discard) R.string.meds_stock_discard_action else R.string.meds_stock_recount_action,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun StopDialog(
    uiState: MedicationDetailUiState,
    onDismiss: () -> Unit,
    onLastDayChanged: (String) -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    R.string.meds_stop_title,
                    uiState.medication?.medication?.name.orEmpty(),
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = stringResource(R.string.meds_stop_body))
                OutlinedTextField(
                    value = uiState.stopLastDay,
                    onValueChange = onLastDayChanged,
                    label = { Text(text = stringResource(R.string.meds_stop_last_day)) },
                    supportingText = { Text(text = stringResource(R.string.meds_date_helper)) },
                    singleLine = true,
                    isError = uiState.stopDateInvalid,
                )
                if (uiState.stopDateInvalid) {
                    Text(
                        text = stringResource(R.string.meds_error_end),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !uiState.stopping) {
                Text(text = stringResource(R.string.meds_stop_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.cancel))
            }
        },
    )
}
