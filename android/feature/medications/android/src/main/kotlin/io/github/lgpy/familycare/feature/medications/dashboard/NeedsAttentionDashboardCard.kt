package io.github.lgpy.familycare.feature.medications.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.AttentionCard
import io.github.lgpy.familycare.core.ui.components.AttentionItem
import io.github.lgpy.familycare.core.ui.components.AttentionPatient
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.dashboard.DashboardActions
import io.github.lgpy.familycare.core.ui.dashboard.DashboardCard
import io.github.lgpy.familycare.feature.medications.MedicationsRoutes
import io.github.lgpy.familycare.feature.medications.data.RECENT_DOSE_DAYS
import io.github.lgpy.familycare.feature.medications.reminders.ReminderHealth
import io.github.lgpy.familycare.feature.medications.reminders.ReminderProblem
import io.github.lgpy.familycare.feature.medications.reminders.ReminderRoutes
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.joinNames
import org.koin.compose.viewmodel.koinViewModel

/**
 * Today's single "Needs attention" card (dashboard order 0): every amber row of
 * the medicines module in one light card.
 *
 * The card merges what used to be three separate cards, in this order:
 *
 * 0. **Update this phone** ([AppVersionsViewModel]) — first of all, because this
 *    phone will not ring for the medicines it names (D42). It opens Family
 *    circle, where the versions are.
 * 1. **Unconfirmed doses** ([NeedsAttentionViewModel]) — overdue and missed
 *    groups, one line per person however many times are open ("15 doses to
 *    confirm · 08:00, 13:00"). It opens [OpenDosesScreen], or the dose slot
 *    itself when only one time is open.
 * 2. **Missed earlier** — one row while doses of the days before today are
 *    still missed ("4 missed doses · Last 7 days"); it opens the missed-doses
 *    list, where each can be marked given or not given, or all cleared.
 *    Below it, one row per person whose phone is too old to remind them about a
 *    medicine; it opens Family circle too.
 * 3. **Reviews** — one row per medicine whose review date has come, until someone
 *    keeps it going or stops it (D41); it opens the medicine.
 * 4. **Low stock** ([LowStockViewModel]) — one row naming the medication when
 *    a single one is low, otherwise one summary row ("21 medicines are running
 *    low", with whose they are). Either opens the Shopping tab, which holds
 *    the full list; the card stays a digest, not a second shopping list.
 * 5. **Reminder health** ([ReminderHealthViewModel]) — only while the phone's
 *    reminder setup is broken; the detail names what to turn on and the row
 *    opens More → Reminders.
 *
 * With nothing to say the card draws nothing at all. Every write and every
 * route stays the module's own, so the shell imports neither the screens nor
 * the view models (D5).
 */
class NeedsAttentionDashboardCard : DashboardCard {

    override val order: Int = ORDER

    @Composable
    override fun Content(actions: DashboardActions) {
        val dosesViewModel = koinViewModel<NeedsAttentionViewModel>()
        val stockViewModel = koinViewModel<LowStockViewModel>()
        val reminderViewModel = koinViewModel<ReminderHealthViewModel>()

        val doses by dosesViewModel.uiState.collectAsState()
        val stock by stockViewModel.uiState.collectAsState()
        val health by reminderViewModel.state.collectAsState()
        val versions by koinViewModel<AppVersionsViewModel>().uiState.collectAsState()

        val rows = attentionRows(doses = doses, stock = stock, health = health, versions = versions)

        if (rows.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AttentionCard(
                    items = rows.map { row ->
                        row.toItem(actions)
                    },
                )
            }
        }
    }

    companion object {

        /** Needs-attention items sort above every other card. */
        const val ORDER: Int = 0
    }
}

/**
 * One row of the merged card, before it is turned into text and colours.
 *
 * Keeping the merge as plain data (no composables, no resources) makes the
 * card's ordering and its "nothing to say" rule testable without a device.
 */
internal sealed interface AttentionRow {

    /** This phone cannot read these medicines, so it will not remind about them (D42). */
    data class UpdateThisPhone(val medicines: List<MedicineOf>) : AttentionRow

    /** Someone else's phone is too old to remind them (D42). */
    data class OutdatedPhone(val line: OutdatedPhoneLine) : AttentionRow

    /** One person's doses to confirm, most urgent time first. */
    data class Patient(val groups: List<DoseGroupUi>) : AttentionRow {
        val patientId: PatientId get() = groups.first().patientId
        val patientName: String get() = groups.first().patientName

        /** Medicines still to confirm, over every time. */
        val doseCount: Int get() = groups.sumOf { it.openCount }
    }

    /** Doses missed on earlier days: how many medicines. */
    data class MissedEarlier(val count: Int) : AttentionRow

    /** A medicine to keep going with or stop (D41). */
    data class Review(val line: ReviewLine) : AttentionRow

    /** One medication of [LowStockViewModel] about to run out. */
    data class LowStock(val line: LowStockLine) : AttentionRow

    /** Several low medications as one row: how many, and whose (most urgent first). */
    data class LowStockSummary(val count: Int, val patientNames: List<String>) : AttentionRow

    /** The phone's reminder setup, when the check found something wrong. */
    data class Reminders(val problems: List<ReminderProblem>) : AttentionRow
}

/**
 * The merged card's rows, in the mockup's order: this phone's update first, then
 * doses (most urgent), the earlier days' missed doses, other people's old phones, reviews, then low stock (one row, whatever the count), then the reminder health row.
 *
 * A healthy reminder setup and an empty stock digest contribute nothing, so an
 * empty result means the card is hidden.
 */
internal fun attentionRows(
    doses: NeedsAttentionUiState,
    stock: LowStockUiState,
    health: ReminderHealth?,
    versions: AppVersionsUiState = AppVersionsUiState(),
): List<AttentionRow> = buildList {
    if (versions.notReminded.isNotEmpty()) add(AttentionRow.UpdateThisPhone(versions.notReminded))
    doses.groups.groupBy { it.patientId }.values.forEach { add(AttentionRow.Patient(it)) }
    if (doses.missedEarlier.isNotEmpty()) {
        add(AttentionRow.MissedEarlier(count = doses.missedEarlier.sumOf { it.doseCount }))
    }
    versions.outdatedPhones.forEach { add(AttentionRow.OutdatedPhone(it)) }
    doses.reviews.forEach { add(AttentionRow.Review(it)) }
    when (stock.lines.size) {
        0 -> Unit
        1 -> add(AttentionRow.LowStock(stock.lines.single()))
        else -> add(
            AttentionRow.LowStockSummary(
                count = stock.lines.size,
                patientNames = stock.lines.map { it.patientName }.distinct(),
            ),
        )
    }
    if (health != null && !health.isHealthy) add(AttentionRow.Reminders(health.problems))
}

/**
 * Whether a dose row offers its one-tap confirm button: only a member who may
 * write, and only while something is still open. A read-only viewer and a
 * fully confirmed group keep the chevron (the row still opens the dose slot).
 *
 * Separated from the composable so the rule is testable without a device; the
 * plural wording itself lives in `meds_give_all`.
 */
internal fun showsGiveAction(canWrite: Boolean, allConfirmed: Boolean): Boolean =
    canWrite && !allConfirmed

@Composable
private fun AttentionRow.toItem(actions: DashboardActions): AttentionItem = when (this) {
    is AttentionRow.UpdateThisPhone -> AttentionItem(
        icon = FcIcons.NotificationsOff,
        title = stringResource(R.string.meds_attention_update_title),
        supportingText = stringResource(R.string.meds_attention_update_body, medicineList(medicines)),
        onClick = actions.onOpenFamilyCircle,
    )

    is AttentionRow.OutdatedPhone -> {
        val name = line.name ?: stringResource(R.string.family_circle_member_unnamed)
        AttentionItem(
            icon = FcIcons.NotificationsOff,
            title = stringResource(R.string.meds_attention_phone_title, name),
            supportingText = stringResource(R.string.meds_attention_phone_body, name, medicineList(line.medicines)),
            onClick = actions.onOpenFamilyCircle,
        )
    }

    is AttentionRow.Patient -> {
        val times = groups.map { groupTime(it) }.joinToString(stringResource(R.string.meds_list_comma))
        AttentionItem(
            icon = FcIcons.MedicationFilled,
            patient = AttentionPatient(id = patientId, name = patientName),
            title = patientName,
            supportingText = pluralStringResource(R.plurals.meds_attention_to_confirm, doseCount, doseCount) +
                stringResource(R.string.meds_list_separator) + times,
            onClick = { actions.onNavigate(patientRoute(this)) },
        )
    }

    is AttentionRow.MissedEarlier -> AttentionItem(
        icon = FcIcons.Schedule,
        title = pluralStringResource(R.plurals.meds_attention_missed_title, count, count),
        supportingText = stringResource(R.string.meds_attention_missed_body, RECENT_DOSE_DAYS),
        onClick = { actions.onNavigate(MedicationsRoutes.MISSED_DOSES) },
    )

    is AttentionRow.Review -> AttentionItem(
        icon = FcIcons.Event,
        title = stringResource(R.string.meds_attention_review_title, line.medicine),
        supportingText = stringResource(R.string.meds_attention_review_body, line.patientName),
        onClick = {
            actions.onNavigate(MedicationsRoutes.medicationDetail(line.patientId.value, line.medicationId.value))
        },
    )

    is AttentionRow.LowStock -> AttentionItem(
        icon = FcIcons.Inventory2,
        title = stringResource(
            R.string.meds_attention_low_stock_title,
            medicationLabel(line),
        ),
        supportingText = lowStockSupporting(line),
        onClick = { actions.onNavigate(MedicationsRoutes.SHOPPING) },
    )

    is AttentionRow.LowStockSummary -> AttentionItem(
        icon = FcIcons.Inventory2,
        title = pluralStringResource(R.plurals.meds_attention_low_stock_summary, count, count),
        supportingText = joinNames(patientNames),
        onClick = { actions.onNavigate(MedicationsRoutes.SHOPPING) },
    )

    is AttentionRow.Reminders -> AttentionItem(
        icon = FcIcons.NotificationsOff,
        title = stringResource(R.string.reminders_health_card_title),
        supportingText = stringResource(
            R.string.reminders_health_card_body,
            problemList(problems),
        ),
        onClick = { actions.onNavigate(ReminderRoutes.SETUP) },
    )
}

/** "Medicine E (Rosa) and Medicine F (Rosa)". */
@Composable
private fun medicineList(medicines: List<MedicineOf>): String = joinNames(
    medicines.map { stringResource(R.string.meds_medicine_of, it.medicine, it.patientName) },
)

/** Where a person's line goes: their one open dose, or the list of several. */
internal fun patientRoute(row: AttentionRow.Patient): String =
    row.groups.singleOrNull()
        ?.let { MedicationsRoutes.doseSlot(it.patientId.value, it.scheduledLocal) }
        ?: MedicationsRoutes.openDoses(row.patientId.value)

/** "08:00", or "yesterday 23:00" for a group of an earlier day. */
@Composable
private fun groupTime(group: DoseGroupUi): String =
    if (group.fromEarlierDay) {
        stringResource(R.string.meds_attention_yesterday_time, formatTime(group.time))
    } else {
        formatTime(group.time)
    }

/** "Metformin 850 mg": the name and its strength, never truncated. */
@Composable
private fun medicationLabel(line: LowStockLine): String =
    listOfNotNull(line.medicationName, line.strength).joinToString(" ")

/**
 * "António, 5 days left · needs prescription", or without the prescription
 * note; "António, out of stock" when nothing is left.
 */
@Composable
private fun lowStockSupporting(line: LowStockLine): String {
    if (line.daysRemaining <= 0) {
        val out = if (line.needsPrescription) {
            R.string.meds_attention_out_of_stock_prescription
        } else {
            R.string.meds_attention_out_of_stock
        }
        return stringResource(out, line.patientName)
    }
    val resource = if (line.needsPrescription) {
        R.plurals.meds_attention_low_stock_prescription
    } else {
        R.plurals.meds_attention_low_stock
    }
    return pluralStringResource(resource, line.daysRemaining, line.patientName, line.daysRemaining)
}

/**
 * The problems as one phrase: "notifications and battery exemption",
 * "notifications, exact alarms and scheduled alarms". Built from the same
 * [ReminderHealth.problems] the checks found, so the sentence never lists
 * something that is fine.
 */
@Composable
private fun problemList(problems: List<ReminderProblem>): String =
    joinNames(problems.map { problemLabel(it) })

@Composable
private fun problemLabel(problem: ReminderProblem): String = stringResource(
    when (problem) {
        ReminderProblem.NOTIFICATIONS,
        ReminderProblem.CHANNEL,
        -> R.string.reminders_health_notifications

        ReminderProblem.EXACT_ALARMS -> R.string.reminders_health_exact_alarms
        ReminderProblem.BATTERY_OPTIMISATION -> R.string.reminders_health_battery
        ReminderProblem.ALARMS -> R.string.reminders_health_alarms
    },
)
