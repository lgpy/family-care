package io.github.lgpy.familycare.core.data.auth

import io.github.lgpy.familycare.core.domain.auth.AuthState
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettledStateTest {

    private val signedIn = AuthState.SignedIn(userId = "user-1", email = null)

    @Test
    fun aKnownStateIsReturnedAtOnce() = runTest {
        assertEquals(signedIn, FakeAuth(signedIn).settledState())
        assertEquals(AuthState.SignedOut, FakeAuth(AuthState.SignedOut).settledState())
        assertEquals(0L, currentTime)
    }

    @Test
    fun loadingIsWaitedOutUntilTheStoredSessionIsRead() = runTest {
        val auth = FakeAuth(AuthState.Loading)
        val settled = async { auth.settledState(timeout = 5.seconds) }

        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(settled.isCompleted)

        auth.state.value = signedIn

        assertEquals(signedIn, settled.await())
    }

    @Test
    fun stillLoadingAfterTheTimeoutIsReportedAsLoadingNotAsSignedOut() = runTest {
        val auth = FakeAuth(AuthState.Loading)

        assertEquals(AuthState.Loading, auth.settledState(timeout = 5.seconds))
        assertEquals(5_000L, currentTime)
    }

    private class FakeAuth(initial: AuthState) : AuthRepository {
        override val state = MutableStateFlow(initial)

        override suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String): Result<Unit> =
            Result.success(Unit)

        override suspend fun signOut(): Result<Unit> = Result.success(Unit)
    }
}
