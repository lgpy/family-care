package io.github.lgpy.familycare.ui.patients

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.CircleMember
import io.github.lgpy.familycare.core.domain.circle.CoreField
import io.github.lgpy.familycare.core.domain.circle.PatientRules
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons

/**
 * Who is reminded about one person's doses, as three plain questions: who when a
 * dose is due, who that person is, and what happens when nobody records it.
 *
 * Shared by More → Who gets reminded and Add patient, so both ask the same way.
 */
@Composable
internal fun ReminderChoices(
    viewModel: PatientFormViewModel,
    uiState: PatientFormUiState,
) {
    val canWrite = uiState.canWrite
    val delay = uiState.escalationDelay.trim().toIntOrNull()
        ?: PatientRules.DEFAULT_ESCALATION_DELAY_MINUTES
    val missed = uiState.missedWindow.trim().toIntOrNull()
        ?: PatientRules.DEFAULT_MISSED_WINDOW_MINUTES
    var choosingDelay by rememberSaveable { mutableStateOf(false) }
    var choosingMissed by rememberSaveable { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        QuestionTitle(R.string.patient_policy_label)
        ReminderPolicy.offered.forEach { policy ->
            val selected = uiState.reminderPolicy == policy
            val escalates = policy == ReminderPolicy.PRIMARY_WITH_ESCALATION
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChoiceRow(
                    selected = selected,
                    enabled = canWrite,
                    label = stringResource(policy.choiceRes()),
                    detail = if (escalates) {
                        stringResource(R.string.reminded_everyone_after, durationText(delay))
                    } else {
                        null
                    },
                    onSelect = { viewModel.onReminderPolicyChanged(policy) },
                    modifier = Modifier.weight(1f),
                )
                if (escalates && selected && canWrite) {
                    TextButton(onClick = { choosingDelay = true }) {
                        Text(text = stringResource(R.string.reminded_change_delay))
                    }
                }
            }
        }
        FormError(CoreField.PATIENT_REMINDER_POLICY in uiState.errors, R.string.patient_error_policy)
        FormError(
            CoreField.PATIENT_ESCALATION_DELAY in uiState.errors,
            R.string.patient_error_escalation,
        )

        if (uiState.reminderPolicy == ReminderPolicy.PRIMARY_WITH_ESCALATION ||
            uiState.reminderPolicy == ReminderPolicy.PRIMARY_ONLY
        ) {
            QuestionTitle(R.string.patient_primary_label)
            if (uiState.isSelfManaged) {
                // PatientRules: a patient who uses the app is their own first contact.
                val linked = uiState.members.firstOrNull { it.userId == uiState.linkedUserId }
                Text(
                    text = stringResource(
                        R.string.patient_linked_user_self_primary,
                        linked?.let { memberName(it) } ?: uiState.displayName,
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            } else {
                uiState.members.filter { it.role.canWrite }.forEach { member ->
                    ChoiceRow(
                        selected = uiState.primaryCaregiverId == member.userId,
                        enabled = canWrite,
                        label = memberName(member),
                        onSelect = { viewModel.onPrimaryCaregiverChanged(member.userId) },
                    )
                }
            }
            FormError(
                CoreField.PATIENT_PRIMARY_CAREGIVER in uiState.errors,
                R.string.patient_error_primary,
            )
        }

        QuestionTitle(R.string.reminded_nobody_records)
        MissedCard(
            text = stringResource(R.string.reminded_missed_after, durationText(missed)),
            onClick = { choosingMissed = true }.takeIf { canWrite },
        )
        FormError(CoreField.PATIENT_MISSED_WINDOW in uiState.errors, R.string.patient_error_missed)
    }

    if (choosingDelay) {
        DurationDialog(
            title = R.string.reminded_delay_title,
            body = R.string.patient_escalation_helper,
            choices = listOf(15, 30, 60, 120),
            current = delay,
            onChosen = { viewModel.onEscalationDelayChanged(it.toString()) },
            onDismiss = { choosingDelay = false },
        )
    }
    if (choosingMissed) {
        DurationDialog(
            title = R.string.reminded_missed_title,
            body = R.string.patient_missed_helper,
            choices = listOf(60, 120, 180, 240, 360),
            current = missed,
            onChosen = { viewModel.onMissedWindowChanged(it.toString()) },
            onDismiss = { choosingMissed = false },
        )
    }
}

@Composable
private fun QuestionTitle(@StringRes text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(top = 20.dp, bottom = 6.dp)
            .semantics { heading() },
    )
}

@Composable
private fun MissedCard(text: String, onClick: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainerLow)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .heightIn(min = 56.dp)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        if (onClick != null) {
            Icon(
                imageVector = FcIcons.ChevronRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
        }
    }
}

/** Picks one length of time; a stored one that is not in [choices] stays offered. */
@Composable
private fun DurationDialog(
    @StringRes title: Int,
    @StringRes body: Int,
    choices: List<Int>,
    current: Int,
    onChosen: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(body),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                (choices + current).distinct().sorted().forEach { minutes ->
                    ChoiceRow(
                        selected = minutes == current,
                        enabled = true,
                        label = durationText(minutes),
                        onSelect = {
                            onChosen(minutes)
                            onDismiss()
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.cancel)) }
        },
    )
}

/** "30 minutes" or "2 hours": hours only when they are whole. */
@Composable
internal fun durationText(minutes: Int): String = if (minutes >= 60 && minutes % 60 == 0) {
    pluralStringResource(R.plurals.duration_hours, minutes / 60, minutes / 60)
} else {
    pluralStringResource(R.plurals.duration_minutes, minutes, minutes)
}

@StringRes
private fun ReminderPolicy.choiceRes(): Int = when (this) {
    ReminderPolicy.PRIMARY_WITH_ESCALATION -> R.string.reminded_one_first
    ReminderPolicy.PRIMARY_ONLY -> R.string.patients_policy_primary_only
    ReminderPolicy.ALL_CAREGIVERS -> R.string.reminded_everyone
    ReminderPolicy.ROTA -> R.string.patients_policy_unavailable
}

/** One radio choice, with an optional second line. */
@Composable
internal fun ChoiceRow(
    selected: Boolean,
    enabled: Boolean,
    label: String,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            detail?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FormError(show: Boolean, @StringRes message: Int) {
    if (!show) return
    Text(
        text = stringResource(message),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
}

/** "Rita (you)", or "Member" while the name is not known. */
@Composable
internal fun memberName(member: CircleMember): String {
    val name = member.displayName ?: stringResource(R.string.family_circle_member_unnamed)
    return if (member.isMe) stringResource(R.string.family_circle_member_you, name) else name
}
