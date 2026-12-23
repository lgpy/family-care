package io.github.lgpy.familycare.ui.backend

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.data.backend.BackendConfig
import io.github.lgpy.familycare.core.data.backend.BackendConnectionLink
import io.github.lgpy.familycare.core.data.backend.BackendField
import io.github.lgpy.familycare.core.data.backend.BackendConfigRules
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.CapsuleCatLoader
import io.github.lgpy.familycare.core.ui.components.FcIcons
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** Where the self-hosting guide lives (docs/self-hosting.md in the repository). */
private const val SELF_HOSTING_GUIDE_URL = "https://github.com/lgpy/family-care/blob/main/docs/self-hosting.md"

/**
 * "Connect your server" (D36): the first screen of the public build, which
 * ships with no server. The user enters their own Supabase project (URL and
 * publishable key), their PowerSync instance URL and optionally a Google
 * sign-in client id. The server is checked before it is saved.
 *
 * Also used from the sign-in screen as "Change server" ([isChange]): it warns
 * that switching signs this phone out, and once saved the app restarts so the
 * new server's data layer is built from scratch.
 */
@Composable
fun BackendSetupScreen(
    initial: BackendConfig?,
    isChange: Boolean,
    onSaved: () -> Unit,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
    connectionLink: BackendConnectionLink? = null,
    onConnectionLinkConsumed: () -> Unit = {},
) {
    val viewModel = koinViewModel<BackendSetupViewModel>(parameters = { parametersOf(initial) })
    val state by viewModel.uiState.collectAsState()
    val uriHandler = LocalUriHandler.current

    // Process-lifetime observation in FamilyCareApplication owns server-change
    // restarts. This effect only handles the non-restart first-save callback;
    // a screen leaving composition cannot cancel the process restart.
    LaunchedEffect(state.saved) {
        if (state.saved && !state.needsRestart) onSaved()
    }

    // A link is a one-shot draft input. Consume it only when the ViewModel
    // applied it; during a probe the pending intent remains and this effect
    // retries when checking ends. It never calls submit or persistence/wipe.
    LaunchedEffect(connectionLink, state.checking) {
        if (connectionLink != null && !state.checking) {
            if (viewModel.onConnectionLink(connectionLink)) {
                onConnectionLinkConsumed()
            }
        }
    }

    Surface(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = stringResource(
                    if (isChange) R.string.backend_change_title else R.string.backend_setup_title,
                ),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(
                    if (isChange) R.string.backend_change_body else R.string.backend_setup_body,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.linkState == BackendLinkUiState.INVALID) {
                Spacer(modifier = Modifier.height(14.dp))
                LinkNotice(
                    text = stringResource(R.string.backend_link_invalid),
                    isError = true,
                )
            }

            if (isChange) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Text(
                        text = if (state.linkState == BackendLinkUiState.RECEIVED) {
                            stringResource(R.string.backend_change_warning_link, initial?.host.orEmpty())
                        } else {
                            stringResource(R.string.backend_change_warning)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (state.linkState == BackendLinkUiState.RECEIVED) {
                if (!isChange) {
                    Spacer(modifier = Modifier.height(14.dp))
                    LinkNotice(text = stringResource(R.string.backend_link_received))
                }
                Spacer(modifier = Modifier.height(14.dp))
                LinkTarget(
                    label = stringResource(
                        if (isChange) R.string.backend_link_new_target else R.string.backend_link_target,
                    ),
                    host = BackendConfigRules.normalize(state.draft).host,
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            SetupField(
                label = stringResource(R.string.backend_supabase_url),
                value = state.draft.supabaseUrl,
                onValueChange = { viewModel.onDraftChange(state.draft.copy(supabaseUrl = it)) },
                placeholder = stringResource(R.string.backend_supabase_url_hint),
                error = stringResource(R.string.backend_error_url)
                    .takeIf { BackendField.SUPABASE_URL in state.errors },
                keyboardType = KeyboardType.Uri,
                enabled = !state.checking,
            )
            SetupField(
                label = stringResource(R.string.backend_supabase_key),
                value = state.draft.supabasePublishableKey,
                onValueChange = { viewModel.onDraftChange(state.draft.copy(supabasePublishableKey = it)) },
                placeholder = stringResource(R.string.backend_supabase_key_hint),
                error = stringResource(R.string.backend_error_key)
                    .takeIf { BackendField.SUPABASE_KEY in state.errors },
                keyboardType = KeyboardType.Password,
                enabled = !state.checking,
            )
            SetupField(
                label = stringResource(R.string.backend_powersync_url),
                value = state.draft.powerSyncUrl,
                onValueChange = { viewModel.onDraftChange(state.draft.copy(powerSyncUrl = it)) },
                placeholder = stringResource(R.string.backend_powersync_url_hint),
                error = stringResource(R.string.backend_error_url)
                    .takeIf { BackendField.POWERSYNC_URL in state.errors },
                keyboardType = KeyboardType.Uri,
                enabled = !state.checking,
            )
            SetupField(
                label = stringResource(R.string.backend_google_client),
                value = state.draft.googleWebClientId,
                onValueChange = { viewModel.onDraftChange(state.draft.copy(googleWebClientId = it)) },
                placeholder = stringResource(R.string.backend_google_client_hint),
                error = stringResource(R.string.backend_error_google)
                    .takeIf { BackendField.GOOGLE_CLIENT_ID in state.errors },
                helper = stringResource(
                    if (state.linkState == BackendLinkUiState.RECEIVED) {
                        R.string.backend_link_edit_helper
                    } else {
                        R.string.backend_google_client_helper
                    },
                ),
                keyboardType = KeyboardType.Uri,
                enabled = !state.checking,
            )

            if (state.probeFailures.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                ProbeFailures(failures = state.probeFailures)
            } else {
                state.problem?.let { problem ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            when (problem) {
                                BackendSaveProblem.UNREACHABLE -> R.string.backend_error_unreachable
                                BackendSaveProblem.INVALID_KEY -> R.string.backend_error_invalid_key
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            TextButton(
                onClick = { uriHandler.openUri(SELF_HOSTING_GUIDE_URL) },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(
                    text = stringResource(R.string.backend_guide_link),
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            if (state.checking) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CapsuleCatLoader()
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.backend_checking),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else if (isChange && onCancel != null) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(text = stringResource(R.string.backend_cancel))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        onClick = viewModel::submit,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(text = stringResource(R.string.backend_save))
                    }
                }
            } else {
                Button(
                    onClick = viewModel::submit,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(R.string.backend_connect))
                }
            }

            when (state.linkState) {
                BackendLinkUiState.RECEIVED -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(
                            if (isChange) R.string.backend_link_change_note else R.string.backend_link_review_note,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BackendLinkUiState.INVALID -> {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.backend_link_invalid_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BackendLinkUiState.NONE -> Unit
            }
        }
    }
}

@Composable
private fun ProbeFailures(failures: List<BackendProbeFailure>) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = stringResource(R.string.backend_probe_failed_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
            failures.forEach { failure ->
                Text(
                    text = "• " + probeFailureText(failure),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Text(
                text = stringResource(R.string.backend_probe_manual_note),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun probeFailureText(failure: BackendProbeFailure): String {
    val status = failure.statusCode?.toString() ?: stringResource(R.string.backend_probe_status_unknown)
    val schema = failure.schema.orEmpty()
    return when (failure.component) {
        BackendProbeComponent.AUTH -> when (failure.issue) {
            BackendProbeIssue.REDIRECT -> stringResource(
                R.string.backend_probe_redirect,
                stringResource(R.string.backend_probe_component_auth),
                status,
            )
            else -> stringResource(R.string.backend_probe_auth_http, status)
        }
        BackendProbeComponent.POSTGREST_SCHEMA -> when (failure.issue) {
            BackendProbeIssue.NETWORK_ERROR -> stringResource(R.string.backend_probe_schema_network, schema)
            BackendProbeIssue.SCHEMA_NOT_EXPOSED -> stringResource(
                R.string.backend_probe_schema_not_exposed,
                schema,
            )
            BackendProbeIssue.REDIRECT -> stringResource(
                R.string.backend_probe_redirect,
                stringResource(R.string.backend_probe_component_schema, schema),
                status,
            )
            BackendProbeIssue.HTTP_STATUS, BackendProbeIssue.INVALID_RESPONSE -> stringResource(
                R.string.backend_probe_schema_http,
                schema,
                status,
            )
        }
        BackendProbeComponent.JWKS -> when (failure.issue) {
            BackendProbeIssue.NETWORK_ERROR -> stringResource(R.string.backend_probe_jwks_network)
            BackendProbeIssue.REDIRECT -> stringResource(
                R.string.backend_probe_redirect,
                stringResource(R.string.backend_probe_component_jwks),
                status,
            )
            else -> stringResource(R.string.backend_probe_jwks_http, status)
        }
        BackendProbeComponent.POWERSYNC -> when (failure.issue) {
            BackendProbeIssue.NETWORK_ERROR -> stringResource(R.string.backend_probe_powersync_network)
            BackendProbeIssue.REDIRECT -> stringResource(
                R.string.backend_probe_redirect,
                stringResource(R.string.backend_probe_component_powersync),
                status,
            )
            else -> stringResource(R.string.backend_probe_powersync_http, status)
        }
    }
}

@Composable
private fun LinkNotice(
    text: String,
    isError: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isError) colors.errorContainer else colors.primaryContainer,
        contentColor = if (isError) colors.onErrorContainer else colors.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = if (isError) FcIcons.Warning else FcIcons.Check,
                contentDescription = null,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LinkTarget(
    label: String,
    host: String,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = host,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SetupField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    error: String?,
    keyboardType: KeyboardType,
    enabled: Boolean,
    helper: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(text = label) },
        placeholder = { Text(text = placeholder) },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = (error ?: helper)?.let { text -> { Text(text = text) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
    )
}

/**
 * Restarts the app after the active server changed: the process is replaced
 * so the data layer, session and sync are built for the new server, never
 * carrying anything from the old one.
 */
object RestartApp {
    fun restart(context: Context) {
        val intent: Intent? = context.packageManager.getLaunchIntentForPackage(context.packageName)
        intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent != null) context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }
}
