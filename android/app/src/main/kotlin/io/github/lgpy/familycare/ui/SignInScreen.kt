package io.github.lgpy.familycare.ui

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.BuildConfig
import io.github.lgpy.familycare.auth.GoogleSignIn
import io.github.lgpy.familycare.auth.GoogleSignInOutcome
import io.github.lgpy.familycare.core.data.auth.EmailAuthFailure
import io.github.lgpy.familycare.core.data.backend.BackendConfig
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.CapsuleCatLoader
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

/**
 * Signed-out screen (D12): app name, what signing in is for, and the ways to
 * sign in.
 *
 * The Credential Manager sheet is requested here, from the Activity the app
 * lock already owns; the Supabase exchange happens in [SignInViewModel].
 *
 * D36: "Sign in with Google" is shown only when the active server has a Google
 * client id (the family's builds, or a custom server where the user entered
 * one). Email and password work on any self-hosted Supabase project's built-in
 * Email provider, so they are always offered; on the family's servers they are
 * not needed but harmless. A custom server shows its host and a "Change
 * server" link under the form.
 */
@Composable
fun SignInScreen(
    activity: Activity,
    modifier: Modifier = Modifier,
    config: BackendConfig? = null,
    isCustom: Boolean = false,
    onChangeServer: (() -> Unit)? = null,
) {
    val viewModel = koinViewModel<SignInViewModel>()
    val googleSignIn = koinInject<GoogleSignIn>()
    val uiState by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()

    val showGoogle = config?.googleSignInAvailable ?: true
    val showEmail = config == null || isCustom || !showGoogle

    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }

    Surface(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.sign_in_body),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(24.dp))

            if (uiState.signingIn) {
                CapsuleCatLoader()
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.sign_in_in_progress),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            } else if (showGoogle) {
                Button(
                    onClick = {
                        viewModel.onSignInStarted()
                        scope.launch {
                            when (val outcome = googleSignIn.requestIdToken(activity)) {
                                is GoogleSignInOutcome.IdToken ->
                                    viewModel.onIdTokenReceived(
                                        outcome.idToken,
                                        outcome.rawNonce,
                                        showDebugDetail = BuildConfig.DEBUG,
                                    )

                                // Dismissing the sheet is a normal choice, not an error.
                                GoogleSignInOutcome.Cancelled -> viewModel.onCredentialCancelled()

                                is GoogleSignInOutcome.Failed -> viewModel.onCredentialFailed(outcome.debugDetail)
                            }
                        }
                    },
                ) {
                    Text(text = stringResource(R.string.sign_in_with_google))
                }
            }

            if (uiState.failed) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.sign_in_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                uiState.debugDetail?.let { detail ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            if (showEmail) {
                if (showGoogle) {
                    Spacer(modifier = Modifier.height(20.dp))
                    HorizontalDivider(modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.sign_in_or),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                EmailSignInForm(
                    email = email,
                    onEmailChange = { email = it; viewModel.onErrorDismissed() },
                    password = password,
                    onPasswordChange = { password = it; viewModel.onErrorDismissed() },
                    busy = uiState.emailBusy,
                    failure = uiState.emailFailure,
                    confirmationSentTo = uiState.confirmationSentTo,
                    onSignIn = { viewModel.onEmailSignIn(email, password) },
                    onSignUp = { viewModel.onEmailSignUp(email, password) },
                )
            }

            if (isCustom && config != null) {
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    text = stringResource(R.string.sign_in_server, config.host),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (onChangeServer != null) {
                    TextButton(onClick = onChangeServer) {
                        Text(text = stringResource(R.string.sign_in_change_server))
                    }
                }
            }
        }
    }
}

@Composable
private fun EmailSignInForm(
    email: String,
    onEmailChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    busy: Boolean,
    failure: EmailAuthFailure?,
    confirmationSentTo: String?,
    onSignIn: () -> Unit,
    onSignUp: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = email,
            onValueChange = onEmailChange,
            label = { Text(text = stringResource(R.string.sign_in_email)) },
            singleLine = true,
            enabled = !busy,
            isError = failure == EmailAuthFailure.InvalidInput,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = { Text(text = stringResource(R.string.sign_in_password)) },
            singleLine = true,
            enabled = !busy,
            isError = failure == EmailAuthFailure.InvalidCredentials ||
                failure == EmailAuthFailure.WeakPassword,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )

        if (failure != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(emailFailureMessage(failure)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (confirmationSentTo != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.sign_in_confirmation_sent, confirmationSentTo),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        if (busy) {
            CapsuleCatLoader()
        } else {
            Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) {
                Text(text = stringResource(R.string.sign_in_action))
            }
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedButton(onClick = onSignUp, modifier = Modifier.fillMaxWidth()) {
                Text(text = stringResource(R.string.sign_in_create_account))
            }
        }
    }
}

/** The message for an email sign-in failure, in the app's terms. */
internal fun emailFailureMessage(failure: EmailAuthFailure): Int = when (failure) {
    EmailAuthFailure.InvalidInput -> R.string.sign_in_error_invalid_input
    EmailAuthFailure.InvalidCredentials -> R.string.sign_in_error_invalid_credentials
    EmailAuthFailure.EmailNotConfirmed -> R.string.sign_in_error_email_not_confirmed
    EmailAuthFailure.WeakPassword -> R.string.sign_in_error_weak_password
    EmailAuthFailure.EmailAlreadyExists -> R.string.sign_in_error_email_exists
    EmailAuthFailure.RateLimited -> R.string.sign_in_error_rate_limited
    EmailAuthFailure.SignUpDisabled -> R.string.sign_in_error_signup_disabled
    EmailAuthFailure.EmailProviderDisabled -> R.string.sign_in_error_provider_disabled
    EmailAuthFailure.Unknown -> R.string.sign_in_failed
}
