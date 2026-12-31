package io.github.lgpy.familycare.ui.profile

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.PushedScreenHeader
import org.koin.compose.viewmodel.koinViewModel

/** More → Your name: the name the other members of the circle see. */
@Composable
fun YourNameScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = koinViewModel<YourNameViewModel>()
    val uiState by viewModel.uiState.collectAsState()

    Column(modifier = modifier.fillMaxSize()) {
        PushedScreenHeader(title = stringResource(R.string.your_name_title), onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.your_name_body),
                style = MaterialTheme.typography.bodyLarge,
            )

            OutlinedTextField(
                value = uiState.name,
                onValueChange = viewModel::onNameChanged,
                modifier = Modifier.fillMaxWidth(),
                enabled = uiState.loaded,
                singleLine = true,
                label = { Text(text = stringResource(R.string.your_name_label)) },
                isError = uiState.error == YourNameError.InvalidName,
                supportingText = {
                    if (uiState.error == YourNameError.InvalidName) {
                        Text(
                            text = stringResource(R.string.your_name_error),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            )

            uiState.error?.let { error ->
                if (error != YourNameError.InvalidName) {
                    Text(
                        text = stringResource(error.messageRes()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (uiState.saved) {
                Text(
                    text = stringResource(R.string.your_name_saved),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Button(
                onClick = viewModel::save,
                enabled = uiState.loaded && !uiState.saving,
            ) {
                Text(text = stringResource(R.string.your_name_save))
            }
        }
    }
}

@StringRes
private fun YourNameError.messageRes(): Int = when (this) {
    YourNameError.InvalidName -> R.string.your_name_error
    YourNameError.Offline -> R.string.error_offline
    YourNameError.NotSynced -> R.string.your_name_not_synced
    YourNameError.NotAllowed -> R.string.error_not_allowed
    YourNameError.Unknown -> R.string.error_unknown
}
