package io.github.lgpy.familycare.ui.patients

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.DiscardChangesDialog
import io.github.lgpy.familycare.core.ui.components.PatientAvatar
import io.github.lgpy.familycare.core.ui.components.PushedScreenHeader
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * More → Who gets reminded → one person: only who is reminded about their doses.
 * Their name, birth year and the rest stay in Edit patient.
 *
 * It saves through the same [PatientFormViewModel], so the rules for who can be
 * reminded are checked in one place.
 */
@Composable
fun PersonRemindersScreen(
    patientId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<PatientFormViewModel>(
        parameters = { parametersOf(patientId) },
    )
    val uiState by viewModel.uiState.collectAsState()
    var discardDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = uiState.isDirty) { discardDialog = true }
    LaunchedEffect(uiState.saved) {
        if (uiState.saved) onBack()
    }

    Column(modifier = modifier.fillMaxSize()) {
        PushedScreenHeader(
            title = stringResource(R.string.more_who_reminded),
            onBack = { if (uiState.isDirty) discardDialog = true else onBack() },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            when {
                !uiState.loaded -> CircularProgressIndicator(modifier = Modifier.padding(24.dp))
                uiState.notFound -> Text(
                    text = stringResource(R.string.patient_not_available),
                    style = MaterialTheme.typography.bodyLarge,
                )

                else -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PatientAvatar(
                            patientId = PatientId(patientId),
                            name = uiState.displayName,
                            size = 36.dp,
                        )
                        Text(
                            text = uiState.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (!uiState.canWrite) {
                        Text(
                            text = stringResource(R.string.patient_read_only),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                    ReminderChoices(viewModel = viewModel, uiState = uiState)
                    uiState.error?.let { error ->
                        Text(
                            text = stringResource(error.messageRes()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }
        }
        if (uiState.loaded && !uiState.notFound && uiState.canWrite) {
            PatientFormSaveBar(saving = uiState.saving, onSave = viewModel::save)
        }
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
