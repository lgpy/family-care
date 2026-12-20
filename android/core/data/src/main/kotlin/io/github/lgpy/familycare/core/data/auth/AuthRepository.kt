package io.github.lgpy.familycare.core.data.auth

import io.github.lgpy.familycare.core.domain.auth.AuthState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app's view of the signed-in user (D12). Supabase is the only
 * implementation today; tests inject a fake.
 *
 * Sign-in failures are returned as [Result.failure] instead of thrown, so the
 * UI must decide what to show and no exception text reaches the screen.
 */
interface AuthRepository {

    /** Current session state, observed by the sign-in gate and Settings. */
    val state: StateFlow<AuthState>

    /**
     * Exchanges a Google ID token for a Supabase session.
     *
     * @param idToken the ID token Credential Manager returned.
     * @param rawNonce the *unhashed* nonce whose SHA-256 was given to Google.
     *   Supabase hashes it again and compares it with the token's `nonce` claim.
     */
    suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String): Result<Unit>

    /**
     * Signs in with an email address and a password (a self-hosted Supabase
     * project's built-in Email provider). Failures are an [EmailAuthException]
     * whose [EmailAuthFailure] the screen maps to a message.
     */
    suspend fun signInWithEmail(email: String, password: String): Result<Unit> =
        Result.failure(EmailAuthException(EmailAuthFailure.Unknown))

    /**
     * Creates an account with an email address and a password. The server may
     * sign the user in at once or ask them to confirm the address first.
     */
    suspend fun signUpWithEmail(email: String, password: String): Result<EmailSignUpOutcome> =
        Result.failure(EmailAuthException(EmailAuthFailure.Unknown))

    /** Ends the local session (and revokes the refresh token Supabase-side). */
    suspend fun signOut(): Result<Unit>

    /**
     * Signs out of **every** device: Supabase revokes all of the user's refresh
     * tokens, so each session, this one included, ends (D30, docs/domain/
     * patient-lifecycle.md §Account).
     *
     * The default falls back to [signOut] for an implementation that cannot
     * revoke other sessions; the app's repository always can.
     */
    suspend fun signOutEverywhere(): Result<Unit> = signOut()
}

/** Why email sign-in or sign-up failed, in the app's terms. */
enum class EmailAuthFailure {
    InvalidInput,
    InvalidCredentials,
    EmailNotConfirmed,
    WeakPassword,
    EmailAlreadyExists,
    RateLimited,
    SignUpDisabled,
    EmailProviderDisabled,
    Unknown,
}

/** The failure of an email sign-in or sign-up, carrying the typed reason. */
class EmailAuthException(
    val failure: EmailAuthFailure,
    cause: Throwable? = null,
) : Exception(cause)

/** What a successful sign-up call produced. */
enum class EmailSignUpOutcome {

    /** The server signed the new user in at once (email confirmation is off). */
    SignedIn,

    /** The server sent a confirmation email; the user signs in after confirming. */
    ConfirmationRequired,
}

/**
 * [AuthRepository.state] once the stored session has been read.
 *
 * Code that runs without a screen (an alarm, a boot or push receiver, a
 * notification action) often starts in a process that is a few milliseconds
 * old, where the state is still [AuthState.Loading]. Reading `state.value`
 * there and treating "not signed in yet" as "signed out" drops the reminder, so
 * such code waits here instead.
 *
 * Returns [AuthState.Loading] only when [timeout] passes first; the caller then
 * knows nothing about the session and must not act as if it had ended. The
 * default leaves a broadcast receiver room inside its 10-second limit.
 */
suspend fun AuthRepository.settledState(timeout: Duration = 5.seconds): AuthState =
    withTimeoutOrNull(timeout) { state.first { it !is AuthState.Loading } } ?: state.value
