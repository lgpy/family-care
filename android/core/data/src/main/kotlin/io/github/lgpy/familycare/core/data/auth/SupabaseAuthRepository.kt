package io.github.lgpy.familycare.core.data.auth

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.SignOutScope
import io.github.jan.supabase.auth.exception.AuthErrorCode
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.auth.user.UserInfo
import io.github.lgpy.familycare.core.domain.auth.AuthState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

/**
 * Supabase Auth behind [AuthRepository].
 *
 * Session persistence and refresh are supabase-kt's defaults, which is what M1
 * needs (decision 5), except that the session is kept while the app is in the
 * background (see [io.github.lgpy.familycare.core.data.SupabaseClientFactory]).
 *
 * TODO(T1, security-and-privacy §4): those defaults keep the session, including
 * the refresh token, in app-private storage **unencrypted** (the default
 * SettingsSessionManager over SharedPreferences). Move it to Keystore-backed
 * encrypted storage before real health data is synced.
 */
class SupabaseAuthRepository(
    supabase: SupabaseClient,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : AuthRepository {

    private val auth = supabase.auth

    override val state: StateFlow<AuthState> = flow {
        var previous: AuthState = AuthState.Loading
        auth.sessionStatus.collect { status ->
            // Only a failed refresh with nothing known yet (a start with an
            // expired token and no network) needs the session on disk.
            val stored = if (status is SessionStatus.RefreshFailure && previous !is AuthState.SignedIn) {
                storedUser()
            } else {
                null
            }
            previous = status.toAuthState(previous = previous, storedUser = stored)
            emit(previous)
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        // A failed refresh needs the stored session, which is a suspend read:
        // the flow above settles it a moment later.
        initialValue = when (val status = auth.sessionStatus.value) {
            is SessionStatus.RefreshFailure -> AuthState.Loading
            else -> status.toAuthState()
        },
    )

    /**
     * The user of the session supabase-kt keeps in storage. During a refresh
     * failure the library holds no session in memory (`currentSessionOrNull()`
     * is null unless the status is Authenticated), but it leaves the stored one
     * in place and keeps retrying.
     */
    private suspend fun storedUser(): UserInfo? = try {
        auth.sessionManager.loadSessionOrNull()?.user
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }

    override suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String): Result<Unit> =
        runAuth {
            auth.signInWith(IDToken) {
                this.idToken = idToken
                provider = Google
                nonce = rawNonce
            }
        }

    override suspend fun signInWithEmail(email: String, password: String): Result<Unit> =
        runEmailAuth {
            auth.signInWith(Email) {
                this.email = email
                this.password = password
            }
        }

    override suspend fun signUpWithEmail(email: String, password: String): Result<EmailSignUpOutcome> =
        runEmailAuth {
            auth.signUpWith(Email) {
                this.email = email
                this.password = password
            }
            // With "Confirm email" off the server returns a session and the
            // library stores it; with it on there is no session until the user
            // opens the link in the email.
            if (auth.currentSessionOrNull() != null) {
                EmailSignUpOutcome.SignedIn
            } else {
                EmailSignUpOutcome.ConfirmationRequired
            }
        }

    override suspend fun signOut(): Result<Unit> = runAuth { auth.signOut() }

    override suspend fun signOutEverywhere(): Result<Unit> =
        runAuth { auth.signOut(SignOutScope.GLOBAL) }
}

/**
 * Maps the Supabase session onto the app's own vocabulary.
 *
 * Only [SessionStatus.NotAuthenticated] ends a session. The two "not usable
 * right now" statuses keep a caregiver who was signed in ([previous]) signed
 * in, because the app is offline-first (D3) and must keep working, reminders
 * included, without a connection:
 *
 * - a refresh failure is a network or server error while refreshing (an
 *   invalid refresh token ends in NotAuthenticated instead). supabase-kt keeps
 *   the stored session and retries. With no [previous] user (the app started
 *   with an expired token and no network) [storedUser] is that stored
 *   session's user;
 * - initializing is the state at start, before the stored session is read. It
 *   is Loading then, and never turns a signed-in caregiver back into Loading:
 *   treating that as "not signed in" once cancelled every dose alarm.
 *
 * A session without a user id cannot be attributed to a caregiver, so it is
 * treated as signed out rather than half-signed-in.
 */
internal fun SessionStatus.toAuthState(
    previous: AuthState = AuthState.Loading,
    storedUser: UserInfo? = null,
): AuthState = when (this) {
    SessionStatus.Initializing -> previous as? AuthState.SignedIn ?: AuthState.Loading
    is SessionStatus.NotAuthenticated -> AuthState.SignedOut
    is SessionStatus.Authenticated -> session.user.toAuthState()
    is SessionStatus.RefreshFailure -> previous as? AuthState.SignedIn ?: storedUser.toAuthState()
}

private fun UserInfo?.toAuthState(): AuthState {
    val userId = this?.id?.takeIf(String::isNotBlank) ?: return AuthState.SignedOut
    return AuthState.SignedIn(
        userId = userId,
        email = email?.takeIf(String::isNotBlank),
    )
}

private suspend fun <T> runEmailAuth(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Exception) {
    Result.failure(emailAuthException(error))
}

/** Maps a supabase-kt email auth error onto the app's [EmailAuthFailure]. */
internal fun emailAuthException(error: Throwable): EmailAuthException {
    if (error is EmailAuthException) return error
    val code = (error as? AuthRestException)?.errorCode
    val failure = when (code) {
        AuthErrorCode.InvalidCredentials -> EmailAuthFailure.InvalidCredentials
        AuthErrorCode.EmailNotConfirmed -> EmailAuthFailure.EmailNotConfirmed
        AuthErrorCode.WeakPassword -> EmailAuthFailure.WeakPassword
        AuthErrorCode.EmailExists -> EmailAuthFailure.EmailAlreadyExists
        AuthErrorCode.OverEmailSendRateLimit, AuthErrorCode.OverRequestRateLimit ->
            EmailAuthFailure.RateLimited

        AuthErrorCode.SignupDisabled -> EmailAuthFailure.SignUpDisabled
        AuthErrorCode.EmailProviderDisabled -> EmailAuthFailure.EmailProviderDisabled
        AuthErrorCode.EmailAddressInvalid, AuthErrorCode.ValidationFailed ->
            EmailAuthFailure.InvalidInput

        else -> EmailAuthFailure.Unknown
    }
    return EmailAuthException(failure, error)
}

private suspend fun <T> runAuth(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Exception) {
    Result.failure(error)
}
