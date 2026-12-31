package io.github.lgpy.familycare.feature.medications.dashboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.AttentionCard
import io.github.lgpy.familycare.core.ui.components.AttentionItem
import io.github.lgpy.familycare.core.ui.components.AttentionPatient
import io.github.lgpy.familycare.core.ui.components.AttentionShortcut
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.dashboard.DashboardActions
import io.github.lgpy.familycare.core.ui.dashboard.DashboardCard
import io.github.lgpy.familycare.feature.medications.MedicationsRoutes
import io.github.lgpy.familycare.feature.medications.reminders.ReminderHealth
import io.github.lgpy.familycare.feature.medications.reminders.ReminderRoutes
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.joinNames
import org.koin.compose.viewmodel.koinViewModel

/**
 * Today's single "Needs attention" card (dashboard order 0).
 *
 * Full rows, in this order:
 *
 * 1. **Update this phone** ([AppVersionsViewModel]): this phone will not ring
 *    for the medicines it names (D42). It opens Family circle.
 * 2. **Doses to confirm** ([NeedsAttentionViewModel]): one line per person
 *    ("Maria · 11 doses since 08:00"). It opens [OpenDosesScreen], or the dose
 *    slot itself when only one time is open.
 * 3. **Someone else's old phone** (D42), then **reviews** (D41).
 *
 * Under them, small buttons for what can wait: "50 missed" (the missed-doses
 * list), "5 low" (the Shopping tab) and "Fix reminders" (More → Reminders).
 *
 * With nothing to say the card draws nothing at all. Every write and every
 * route stays the module's own, so the shell imports neither the screens nor
 * the view models (D5).
 */class NeedsAttentionDashboardCard : DashboardCard {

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

        val content = attentionContent(doses = doses, stock = stock, health = health, versions = versions)

        if (!content.isEmpty) {
            AttentionCard(
                items = content.rows.map { it.toItem(actions) },
                shortcuts = content.toShortcuts(actions),
            )
        }
    }

    companion object {

        /** Needs-attention items sort above every other card. */
        const val ORDER: Int = 0
    }
}

/**
 * What the card says, before it is turned into text and colours.
 *
 * Keeping the merge as plain data (no composables, no resources) makes the
 * card's ordering and its "nothing to say" rule testable without a device.
 */
internal data class AttentionContent(
    val rows: List<AttentionRow> = emptyList(),
    /** Doses missed on earlier days: how many medicines. */
    val missed: Int = 0,
    /** Medicines running low. */
    val low: Int = 0,
    /** The phone's reminder setup has something wrong. */
    val fixReminders: Boolean = false,
) {
    val isEmpty: Boolean get() = rows.isEmpty() && missed == 0 && low == 0 && !fixReminders
}

/** One full-width row of the card. */
internal sealed interface AttentionRow {

    /** This phone cannot read these medicines, so it will not remind about them (D42). */
    data class UpdateThisPhone(val medicines: List<MedicineOf>) : AttentionRow

    /** Someone else's phone is too old to remind them (D42). */
    data class OutdatedPhone(val line: OutdatedPhoneLine) : AttentionRow

    /** One person's doses to confirm, oldest time first. */
    data class Patient(val groups: List<DoseGroupUi>) : AttentionRow {
        val patientId: PatientId get() = groups.first().patientId
        val patientName: String get() = groups.first().patientName

        /** The dose that has waited longest. */
        val oldest: DoseGroupUi get() = groups.first()

        /** Medicines still to confirm, over every time. */
        val doseCount: Int get() = groups.sumOf { it.openCount }
    }

    /** A medicine to keep going with or stop (D41). */
    data class Review(val line: ReviewLine) : AttentionRow
}

/**
 * The merged card: this phone's update first, then the people with doses to
 * confirm (longest waiting first, then most doses), other people's old phones
 * and reviews. Missed doses, low stock and the reminder setup are counts for
 * the small buttons.
 */
internal fun attentionContent(
    doses: NeedsAttentionUiState,
    stock: LowStockUiState,
    health: ReminderHealth?,
    versions: AppVersionsUiState = AppVersionsUiState(),
): AttentionContent = AttentionContent(
    rows = buildList {
        if (versions.notReminded.isNotEmpty()) add(AttentionRow.UpdateThisPhone(versions.notReminded))
        doses.groups
            .groupBy { it.patientId }
            .values
            .map { groups -> AttentionRow.Patient(groups.sortedBy { it.scheduledLocal }) }
            .sortedWith(
                compareBy<AttentionRow.Patient> { it.oldest.scheduledLocal }
                    .thenByDescending { it.doseCount }
                    .thenBy { it.patientName.lowercase() },
            )
            .forEach(::add)
        versions.outdatedPhones.forEach { add(AttentionRow.OutdatedPhone(it)) }
        doses.reviews.forEach { add(AttentionRow.Review(it)) }
    },
    missed = doses.missedEarlier.sumOf { it.doseCount },
    low = stock.lines.size,
    fixReminders = health != null && !health.isHealthy,
)

/**
 * Whether a dose card offers its one-tap confirm button: only a member who may
 * write, and only while something is still open.
 */
internal fun showsGiveAction(canWrite: Boolean, allConfirmed: Boolean): Boolean =
    canWrite && !allConfirmed

@Composable
private fun AttentionContent.toShortcuts(actions: DashboardActions): List<AttentionShortcut> = buildList {
    if (missed > 0) {
        add(
            AttentionShortcut(
                icon = FcIcons.Schedule,
                label = stringResource(R.string.meds_attention_missed_short, missed),
                description = pluralStringResource(R.plurals.meds_attention_missed_title, missed, missed),
                onClick = { actions.onNavigate(MedicationsRoutes.MISSED_DOSES) },
            ),
        )
    }
    if (low > 0) {
        add(
            AttentionShortcut(
                icon = FcIcons.Inventory2,
                label = stringResource(R.string.meds_attention_low_short, low),
                description = pluralStringResource(R.plurals.meds_attention_low_stock_summary, low, low),
                onClick = { actions.onNavigate(MedicationsRoutes.SHOPPING) },
            ),
        )
    }
    if (fixReminders) {
        val label = stringResource(R.string.reminders_health_card_action)
        add(
            AttentionShortcut(
                icon = FcIcons.NotificationsOff,
                label = label,
                description = label,
                onClick = { actions.onNavigate(ReminderRoutes.SETUP) },
            ),
        )
    }
}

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

    is AttentionRow.Patient -> AttentionItem(
        icon = FcIcons.MedicationFilled,
        patient = AttentionPatient(id = patientId, name = patientName),
        title = patientName,
        detail = pluralStringResource(
            if (oldest.fromEarlierDay) {
                R.plurals.meds_attention_doses_since_yesterday
            } else {
                R.plurals.meds_attention_doses_since
            },
            doseCount,
            doseCount,
            formatTime(oldest.time),
        ),
        onClick = { actions.onNavigate(patientRoute(this)) },
    )

    is AttentionRow.Review -> AttentionItem(
        icon = FcIcons.Event,
        title = stringResource(R.string.meds_attention_review_title, line.medicine),
        supportingText = stringResource(R.string.meds_attention_review_body, line.patientName),
        onClick = {
            actions.onNavigate(MedicationsRoutes.medicationDetail(line.patientId.value, line.medicationId.value))
        },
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
