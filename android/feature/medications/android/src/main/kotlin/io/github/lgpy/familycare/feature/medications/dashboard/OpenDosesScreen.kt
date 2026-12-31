package io.github.lgpy.familycare.feature.medications.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.DoseSlot
import io.github.lgpy.familycare.core.ui.components.DoseSlotHeading
import io.github.lgpy.familycare.core.ui.components.DoseSlotState
import io.github.lgpy.familycare.core.ui.components.DoseSlotUi
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PatientAvatar
import io.github.lgpy.familycare.feature.medications.MedicationsRoutes
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.messageRes
import io.github.lgpy.familycare.feature.medications.ui.rememberNow
import java.time.LocalDateTime
import org.koin.compose.viewmodel.koinViewModel

/**
 * One person's doses to confirm, behind their line on Today's attention card:
 * who it is once, then a card per time with its pill pictures, given in one tap
 * or opened for the names and to give part of it.
 */
@Composable
fun OpenDosesScreen(
    patientId: String,
    onBack: () -> Unit,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<NeedsAttentionViewModel>()
    val uiState by viewModel.uiState.collectAsState()
    val groups = uiState.groups.filter { it.patientId.value == patientId }
    val now by rememberNow()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = FcIcons.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                )
            }
            Text(
                text = stringResource(R.string.meds_open_doses_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        }

        Column(
            modifier = Modifier.padding(start = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            uiState.error?.let { error ->
                Text(
                    text = stringResource(error.messageRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            when {
                !uiState.loaded -> CircularProgressIndicator()

                groups.isEmpty() -> Text(
                    text = stringResource(R.string.meds_open_doses_empty),
                    style = MaterialTheme.typography.bodyLarge,
                )

                else -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val person = groups.first()
                        PatientAvatar(patientId = person.patientId, name = person.patientName, size = 40.dp)
                        Text(
                            text = person.patientName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    groups.sortedBy { it.scheduledLocal }.forEach { group ->
                        DoseSlot(
                            group.toSlot(
                                now = now,
                                canWrite = uiState.canWrite,
                                onGive = { viewModel.give(group.patientId, group.scheduledLocal) },
                                onNavigate = onNavigate,
                            ),
                        )
                    }
                }
            }
        }
    }
    uiState.warning?.let { warning ->
        AlreadyGivenDialog(
            group = warning,
            onDismiss = viewModel::dismissWarning,
            onConfirm = viewModel::giveAnyway,
        )
    }
}

@Composable
private fun DoseGroupUi.toSlot(
    now: LocalDateTime,
    canWrite: Boolean,
    onGive: () -> Unit,
    onNavigate: (String) -> Unit,
): DoseSlotUi {
    val action = showsGiveAction(canWrite, allConfirmed)
    return DoseSlotUi(
        patientId = patientId,
        patientName = patientName,
        meta = pluralStringResource(R.plurals.meds_slot_pills, doseCount, doseCount),
        state = DoseSlotState.NEXT,
        heading = DoseSlotHeading(
            time = formatTime(time),
            secondary = if (fromEarlierDay) {
                stringResource(R.string.meds_missed_yesterday)
            } else {
                lateSpan(now, scheduledLocal)?.let { lateText(it) }
            },
        ),
        pills = pills,
        actionLabel = if (action) {
            pluralStringResource(R.plurals.meds_give_all, openCount, openCount)
        } else {
            null
        },
        onAction = if (action) onGive else null,
        onClick = { onNavigate(MedicationsRoutes.doseSlot(patientId.value, scheduledLocal)) },
    )
}