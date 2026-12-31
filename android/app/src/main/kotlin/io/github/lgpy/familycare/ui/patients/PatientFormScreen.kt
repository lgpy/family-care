package io.github.lgpy.familycare.ui.patients

import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.CoreField
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.DiscardChangesDialog
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.inlineIconSize
import io.github.lgpy.familycare.core.ui.components.SectionHeader
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * The patient screen (docs/ux/screens.md §3, screens v2): name, year of birth,
 * allergies on Add patient, linked app user and the optional agreement note. One
 * screen for adding and editing. Who gets reminded is asked when adding; after
 * that it is changed in More → Who gets reminded, unless nobody would be
 * reminded, because then the form cannot be saved without choosing.
 *
 * Screens v2 restyle: a close button and title in the top bar, labelled sections
 * with icons, and the save action as a full-width bar at the bottom. Viewers see
 * the same values without the ability to change them; the save bar is only shown
 * when [MemberRole.canWrite], and the repository refuses a write from a viewer
 * anyway. Closing with changes asks before throwing them away.
 */
@Composable
fun PatientFormScreen(
    patientId: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<PatientFormViewModel>(
        parameters = { parametersOf(patientId ?: "") },
    )
    val uiState by viewModel.uiState.collectAsState()
    var discardDialog by remember { mutableStateOf(false) }

    val requestClose = {
        if (uiState.isDirty) discardDialog = true else onBack()
    }

    // The system back gesture asks the same question as the close button.
    BackHandler(enabled = uiState.isDirty) { discardDialog = true }

    LaunchedEffect(uiState.saved) {
        if (uiState.saved) onBack()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = requestClose) {
                Icon(
                    imageVector = FcIcons.Close,
                    contentDescription = stringResource(R.string.close),
                )
            }
            Text(
                text = stringResource(
                    if (uiState.isNew) R.string.patient_new_title else R.string.patient_edit_title,
                ),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 4.dp),
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                !uiState.loaded -> CircularProgressIndicator(modifier = Modifier.padding(24.dp))
                uiState.notFound -> Text(
                    text = stringResource(R.string.patient_not_available),
                    style = MaterialTheme.typography.bodyLarge,
                )

                else -> PatientFormFields(viewModel = viewModel, uiState = uiState)
            }
            Spacer(modifier = Modifier.height(24.dp))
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

@Composable
private fun PatientFormFields(
    viewModel: PatientFormViewModel,
    uiState: PatientFormUiState,
) {
    val canWrite = uiState.canWrite

    if (!canWrite) {
        Text(
            text = stringResource(R.string.patient_read_only),
            style = MaterialTheme.typography.bodyMedium,
        )
    }

    if (uiState.needsPrimaryCaregiver) {
        // D24: the primary caregiver was removed; the reminder has no target.
        // Saving is refused below until one is chosen, so say why up front.
        Text(
            text = stringResource(R.string.patient_needs_primary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }

    OutlinedTextField(
        value = uiState.displayName,
        onValueChange = viewModel::onNameChanged,
        modifier = Modifier.fillMaxWidth(),
        enabled = canWrite,
        singleLine = true,
        label = { FieldLabel(R.string.patient_name_label, FcIcons.Person) },
        isError = CoreField.PATIENT_DISPLAY_NAME in uiState.errors,
        supportingText = errorSupport(
            show = CoreField.PATIENT_DISPLAY_NAME in uiState.errors,
            message = if (uiState.displayName.isBlank()) {
                R.string.error_name_empty
            } else {
                R.string.patient_error_name
            },
        ),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
    )

    // D33: only the year is stored; it is used to show the age and nothing else.
    OutlinedTextField(
        value = uiState.birthYear,
        onValueChange = viewModel::onBirthYearChanged,
        modifier = Modifier.fillMaxWidth(),
        enabled = canWrite,
        singleLine = true,
        label = { FieldLabel(R.string.patient_birth_year_label, FcIcons.CalendarToday) },
        isError = CoreField.PATIENT_BIRTH_YEAR in uiState.errors,
        supportingText = {
            if (CoreField.PATIENT_BIRTH_YEAR in uiState.errors) {
                ErrorText(stringResource(R.string.patient_error_birth_year))
            } else {
                Text(text = stringResource(R.string.patient_birth_year_helper))
            }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )

    // Add patient only: editing the record's allergies and conditions lives on
    // the profile's Info → Edit info screen, so it is not offered twice.
    if (uiState.isNew) {
        OutlinedTextField(
            value = uiState.allergies,
            onValueChange = viewModel::onAllergiesChanged,
            modifier = Modifier.fillMaxWidth(),
            enabled = canWrite && !uiState.noneKnown,
            singleLine = true,
            label = { FieldLabel(R.string.patient_allergies_label, FcIcons.Warning) },
            supportingText = {
                Text(text = stringResource(R.string.patient_allergies_helper))
            },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        )
        FilterChip(
            selected = uiState.noneKnown,
            onClick = { viewModel.onNoneKnownChanged(!uiState.noneKnown) },
            enabled = canWrite,
            label = { Text(text = stringResource(R.string.patient_allergies_none)) },
        )
    }

    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

    // "This patient is also an app user": a member, or nobody.
    SectionHeader(
        title = stringResource(R.string.patient_linked_user_label),
        icon = FcIcons.Contacts,
    )
    ChoiceRow(
        selected = uiState.linkedUserId == null,
        enabled = canWrite,
        label = stringResource(R.string.patient_linked_user_none),
        onSelect = { viewModel.onLinkedUserChanged(null) },
    )
    uiState.members.forEach { member ->
        ChoiceRow(
            selected = uiState.linkedUserId == member.userId,
            enabled = canWrite,
            label = memberName(member),
            onSelect = { viewModel.onLinkedUserChanged(member.userId) },
        )
    }
    if (CoreField.PATIENT_LINKED_USER in uiState.errors) {
        ErrorText(stringResource(R.string.patient_error_linked_user))
    }

    if (uiState.asksForReminders) {
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        ReminderChoices(viewModel = viewModel, uiState = uiState)
    }

    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

    OutlinedTextField(
        value = uiState.agreementNote,
        onValueChange = viewModel::onAgreementNoteChanged,
        modifier = Modifier.fillMaxWidth(),
        enabled = canWrite,
        minLines = 3,
        label = { FieldLabel(R.string.patient_note_label, FcIcons.StickyNote2) },
        isError = CoreField.PATIENT_AGREEMENT_NOTE in uiState.errors,
        supportingText = {
            if (CoreField.PATIENT_AGREEMENT_NOTE in uiState.errors) {
                ErrorText(stringResource(R.string.patient_error_note))
            } else {
                Text(text = stringResource(R.string.patient_note_helper))
            }
        },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )

    uiState.error?.let { error ->
        ErrorText(stringResource(error.messageRes()))
    }
}

/** The save action as a full-width bar, pinned below the scrolling fields. */
@Composable
internal fun PatientFormSaveBar(
    saving: Boolean,
    onSave: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
    ) {
        Button(
            onClick = onSave,
            enabled = !saving,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .heightIn(min = 52.dp),
        ) {
            Icon(
                imageVector = FcIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = stringResource(R.string.patient_save))
        }
    }
}

/** A field label with its icon, as the other one-screen forms have. */
@Composable
private fun FieldLabel(@StringRes text: Int, icon: ImageVector) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.bodyLarge)),
        )
        Text(text = stringResource(text))
    }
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
private fun errorSupport(
    show: Boolean,
    @StringRes message: Int,
): (@Composable () -> Unit)? = if (show) {
    { ErrorText(stringResource(message)) }
} else {
    null
}

@StringRes
internal fun PatientFormError.messageRes(): Int = when (this) {
    PatientFormError.Offline -> R.string.error_offline
    PatientFormError.NotAllowed -> R.string.error_not_allowed
    PatientFormError.NotFound -> R.string.error_not_found
    PatientFormError.Unknown -> R.string.error_unknown
    PatientFormError.AllergiesInvalid -> R.string.patient_info_error_allergies
}
