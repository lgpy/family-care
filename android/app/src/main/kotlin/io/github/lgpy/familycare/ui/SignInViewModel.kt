package io.github.lgpy.familycare.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.auth.EmailAuthFailure
import io.github.lgpy.familycare.core.data.auth.EmailSignUpOutcome
import io.github.lgpy.familycare.core.domain.auth.AuthState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State of the sign-in screen itself. The session lives in [AuthState], which
 * this view model re-exposes so the screen and its unit tests read one thing.
 */
data class SignInUiState(
    /** A Google sheet is open or a token exchange is running. */
    val signingIn: Boolean = false,
    /** Show the localized "could not sign in" message (Google flow). */
    val failed: Boolean = false,
    /** Debug builds only: technical reason shown under the message. */
    val debugDetail: String? = null,
    /** An email sign-in or sign-up request is running. */
    val emailBusy: Boolean = false,
    /** Why the last email attempt failed, mapped to a message by the screen. */
    val emailFailure: EmailAuthFailure? = null,
    /** The server asked the new user to confirm their address by email. */
    val confirmationSentTo: String? = null,
)

/**
 * Drives the sign-in screen (D12, D36).
 *
 * The Google credential step needs an Activity, so the screen obtains the ID
 * token and hands it over; this view model only owns the Supabase exchange and
 * the resulting screen state, which makes it testable with a fake repository.
 * Email sign-in and sign-up (self-hosted servers) live here too.
 */
class SignInViewModel(private val authRepository: AuthRepository) : ViewModel() {

    val authState: StateFlow<AuthState> = authRepository.state

    private val _uiState = MutableStateFlow(SignInUiState())
    val uiState: StateFlow<SignInUiState> = _uiState.asStateFlow()

    /** The button was tapped; the account sheet is about to open. */
    fun onSignInStarted() {
        if (_uiState.value.signingIn) return
        _uiState.value = SignInUiState(signingIn = true)
    }

    /** The user dismissed the sheet: return to the idle button, no message. */
    fun onCredentialCancelled() {
        _uiState.value = SignInUiState()
    }

    /** No Google credential was available (no account, no Play Services). */
    fun onCredentialFailed(debugDetail: String? = null) {
        _uiState.value = SignInUiState(failed = true, debugDetail = debugDetail)
    }

    /** Exchanges the Google ID token for a Supabase session. */
    fun onIdTokenReceived(idToken: String, rawNonce: String, showDebugDetail: Boolean = false) {
        _uiState.value = SignInUiState(signingIn = true)
        viewModelScope.launch {
            val result = authRepository.signInWithGoogleIdToken(idToken, rawNonce)
            _uiState.update {
                it.copy(
                    signingIn = false,
                    failed = result.isFailure,
                    debugDetail = result.exceptionOrNull()
                        ?.takeIf { showDebugDetail }
                        ?.let { error -> "${error::class.simpleName}: ${error.message}" },
                )
            }
        }
    }

    /** Signs in with email and password on the active server. */
    fun onEmailSignIn(email: String, password: String) {
        if (_uiState.value.emailBusy) return
        val failure = validateEmailForm(email, password, requirePassword = true)
        if (failure != null) {
            _uiState.update { it.copy(emailFailure = failure, confirmationSentTo = null) }
            return
        }
        _uiState.update {
            it.copy(emailBusy = true, emailFailure = null, confirmationSentTo = null, failed = false)
        }
        viewModelScope.launch {
            val result = authRepository.signInWithEmail(email.trim(), password)
            _uiState.update {
                it.copy(
                    emailBusy = false,
                    emailFailure = result.exceptionOrNull()?.let(::failureOf),
                )
            }
        }
    }

    /**
     * Creates an account with email and password. With email confirmation off
     * the user is signed in at once; with it on, [SignInUiState.confirmationSentTo]
     * names the address the server emailed.
     */
    fun onEmailSignUp(email: String, password: String) {
        if (_uiState.value.emailBusy) return
        val failure = validateEmailForm(email, password, requirePassword = false)
        if (failure != null) {
            _uiState.update { it.copy(emailFailure = failure, confirmationSentTo = null) }
            return
        }
        _uiState.update {
            it.copy(emailBusy = true, emailFailure = null, confirmationSentTo = null, failed = false)
        }
        viewModelScope.launch {
            val result = authRepository.signUpWithEmail(email.trim(), password)
            _uiState.update {
                it.copy(
                    emailBusy = false,
                    emailFailure = result.exceptionOrNull()?.let(::failureOf),
                    confirmationSentTo = if (result.getOrNull() == EmailSignUpOutcome.ConfirmationRequired) {
                        email.trim()
                    } else {
                        null
                    },
                )
            }
        }
    }

    fun onErrorDismissed() {
        _uiState.update { it.copy(failed = false, debugDetail = null, emailFailure = null) }
    }

    private fun failureOf(error: Throwable): EmailAuthFailure =
        (error as? io.github.lgpy.familycare.core.data.auth.EmailAuthException)?.failure
            ?: EmailAuthFailure.Unknown

    companion object {
        /** The shortest password Supabase accepts by default (its own minimum is 6). */
        const val MIN_PASSWORD_LENGTH: Int = 6

        /**
         * The form's own checks before calling the server. [requirePassword]
         * is false for sign-up, where the server's policy decides; a too-short
         * password there is still reported as [EmailAuthFailure.WeakPassword].
         */
        fun validateEmailForm(email: String, password: String, requirePassword: Boolean): EmailAuthFailure? {
            val address = email.trim()
            if (address.isEmpty() || '@' !in address || address.any { it.isWhitespace() }) {
                return EmailAuthFailure.InvalidInput
            }
            if (password.isEmpty()) return EmailAuthFailure.InvalidInput
            if (requirePassword && password.length < MIN_PASSWORD_LENGTH) {
                return EmailAuthFailure.InvalidCredentials
            }
            if (!requirePassword && password.length < MIN_PASSWORD_LENGTH) {
                return EmailAuthFailure.WeakPassword
            }
            return null
        }
    }
}
