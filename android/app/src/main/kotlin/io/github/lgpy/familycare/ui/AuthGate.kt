package io.github.lgpy.familycare.ui

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.backend.BackendConfig
import io.github.lgpy.familycare.core.data.backend.BackendConnectionLink
import io.github.lgpy.familycare.core.data.backend.BackendConnectionLinkParser
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.lgpy.familycare.BackendRuntime
import io.github.lgpy.familycare.core.data.backend.BackendSettings
import io.github.lgpy.familycare.ui.backend.BackendSetupScreen
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.CapsuleCatLoader
import org.koin.compose.koinInject

/**
 * The signed-out gate (D12): this gate → the app shell.
 *
 * Content is not composed while the session is unknown or missing, so no
 * caregiver can reach a screen before signing in.
 */
@Composable
fun AuthGate(
    activity: Activity,
    pendingBackendLink: String? = null,
    onBackendLinkConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // D36: the server comes first. Without one (the public build on first
    // launch) the setup screen is shown and nothing below it is composed.
    val backendSettings = koinInject<BackendSettings>()
    val backend by backendSettings.current.collectAsState()
    val connectionLink = remember(pendingBackendLink) {
        BackendConnectionLinkParser.parse(pendingBackendLink)
    }

    val config = backend
    if (config == null) {
        BackendSetupScreen(
            initial = null,
            isChange = false,
            connectionLink = connectionLink,
            onConnectionLinkConsumed = onBackendLinkConsumed,
            onSaved = { BackendRuntime.startServices() },
            modifier = modifier,
        )
        return
    }

    // Keyed by the server: switching servers builds a fresh session state for
    // the new one instead of reusing the old AuthRepository.
    key(config.storageKey) {
        AuthContent(
            activity = activity,
            config = config,
            isCustom = backendSettings.isCustom,
            connectionLink = connectionLink,
            onBackendLinkConsumed = onBackendLinkConsumed,
            onServerSaved = { BackendRuntime.startServices() },
            modifier = modifier,
            content = content,
        )
    }
}

@Composable
private fun AuthContent(
    activity: Activity,
    config: BackendConfig,
    isCustom: Boolean,
    connectionLink: BackendConnectionLink?,
    onBackendLinkConsumed: () -> Unit,
    onServerSaved: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val authRepository = koinInject<AuthRepository>()
    val authState by authRepository.state.collectAsState()
    var changingServer by rememberSaveable { mutableStateOf(false) }

    // The link itself shows the setup screen for the first composition. Its
    // child effect consumes the link, so latch changingServer in that SAME
    // callback before clearing the activity's pending value. A parent
    // LaunchedEffect(connectionLink) races with that recomposition and can be
    // cancelled before it runs, dropping a warm VIEW intent back to content.
    if (changingServer || connectionLink != null) {
        BackendSetupScreen(
            initial = config,
            isChange = true,
            connectionLink = connectionLink,
            onConnectionLinkConsumed = {
                changingServer = true
                onBackendLinkConsumed()
            },
            onCancel = {
                changingServer = false
                onBackendLinkConsumed()
            },
            onSaved = {
                changingServer = false
                onServerSaved()
            },
            modifier = modifier,
        )
        return
    }

    when (authState) {
        AuthState.Loading -> LoadingScreen(modifier = modifier)
        AuthState.SignedOut -> SignInScreen(
            activity = activity,
            modifier = modifier,
            config = config,
            isCustom = isCustom,
            onChangeServer = { changingServer = true },
        )
        is AuthState.SignedIn -> content()
    }
}

@Composable
private fun LoadingScreen(modifier: Modifier = Modifier) {
    Surface(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(modifier = Modifier.height(24.dp))
            CapsuleCatLoader()
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.sign_in_loading),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
