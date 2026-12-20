package io.github.lgpy.familycare.ui

import io.github.lgpy.familycare.core.data.auth.EmailAuthException
import io.github.lgpy.familycare.core.data.auth.EmailAuthFailure
import io.github.lgpy.familycare.core.data.auth.EmailSignUpOutcome
import io.github.lgpy.familycare.core.domain.auth.AuthState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Email sign-in and sign-up on a self-hosted server (D36), against a fake repository. */
@OptIn(ExperimentalCoroutinesApi::class)
class EmailSignInViewModelTest {

    private lateinit var repository: FakeAuthRepository
    private lateinit var viewModel: SignInViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        repository = FakeAuthRepository()
        viewModel = SignInViewModel(repository)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `an empty form is rejected before calling the server`() {
        viewModel.onEmailSignIn("", "")
        assertEquals(EmailAuthFailure.InvalidInput, viewModel.uiState.value.emailFailure)
        assertNull(repository.lastEmailSignIn)
    }

    @Test
    fun `a malformed email is rejected locally`() {
        viewModel.onEmailSignIn("not-an-email", "secret123")
        assertEquals(EmailAuthFailure.InvalidInput, viewModel.uiState.value.emailFailure)
        assertNull(repository.lastEmailSignIn)
    }

    @Test
    fun `sign in trims the email and signs the user in`() = runTest {
        viewModel.onEmailSignIn("  ana@example.com ", "secret123")

        assertEquals("ana@example.com" to "secret123", repository.lastEmailSignIn)
        assertNull(viewModel.uiState.value.emailFailure)
        assertFalse(viewModel.uiState.value.emailBusy)
        assertTrue(viewModel.authState.value is AuthState.SignedIn)
    }

    @Test
    fun `a wrong password is reported as invalid credentials`() = runTest {
        repository.emailSignInResult = Result.failure(
            EmailAuthException(EmailAuthFailure.InvalidCredentials),
        )
        viewModel.onEmailSignIn("ana@example.com", "wrong-password")

        assertEquals(EmailAuthFailure.InvalidCredentials, viewModel.uiState.value.emailFailure)
        assertFalse(viewModel.uiState.value.emailBusy)
    }

    @Test
    fun `an unexpected error is reported as unknown`() = runTest {
        repository.emailSignInResult = Result.failure(IllegalStateException("boom"))
        viewModel.onEmailSignIn("ana@example.com", "secret123")

        assertEquals(EmailAuthFailure.Unknown, viewModel.uiState.value.emailFailure)
    }

    @Test
    fun `sign up with confirmation on reports where the email was sent`() = runTest {
        repository.emailSignUpResult = Result.success(EmailSignUpOutcome.ConfirmationRequired)

        viewModel.onEmailSignUp("new@example.com", "secret123")

        assertEquals("new@example.com" to "secret123", repository.lastEmailSignUp)
        assertEquals("new@example.com", viewModel.uiState.value.confirmationSentTo)
        assertNull(viewModel.uiState.value.emailFailure)
        assertFalse(viewModel.uiState.value.emailBusy)
    }

    @Test
    fun `sign up with confirmation off signs in at once`() = runTest {
        repository.emailSignUpResult = Result.success(EmailSignUpOutcome.SignedIn)

        viewModel.onEmailSignUp("new@example.com", "secret123")

        assertNull(viewModel.uiState.value.confirmationSentTo)
        assertTrue(viewModel.authState.value is AuthState.SignedIn)
    }

    @Test
    fun `a short password on sign up is weak`() {
        viewModel.onEmailSignUp("new@example.com", "12345")
        assertEquals(EmailAuthFailure.WeakPassword, viewModel.uiState.value.emailFailure)
        assertNull(repository.lastEmailSignUp)
    }

    @Test
    fun `an existing account on sign up is reported`() = runTest {
        repository.emailSignUpResult = Result.failure(EmailAuthException(EmailAuthFailure.EmailAlreadyExists))
        viewModel.onEmailSignUp("ana@example.com", "secret123")

        assertEquals(EmailAuthFailure.EmailAlreadyExists, viewModel.uiState.value.emailFailure)
    }

    @Test
    fun `every failure has a message`() {
        EmailAuthFailure.entries.forEach { failure ->
            assertTrue(emailFailureMessage(failure) != 0)
        }
    }
}
