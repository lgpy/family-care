package io.github.lgpy.familycare.ui.backend

import io.github.lgpy.familycare.core.data.backend.BackendConfig
import io.github.lgpy.familycare.core.data.backend.BackendConnectionLink
import io.github.lgpy.familycare.core.data.backend.BackendConfigDraft
import io.github.lgpy.familycare.core.data.backend.BackendConfigStore
import io.github.lgpy.familycare.core.data.backend.BackendField
import io.github.lgpy.familycare.core.data.backend.BackendSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

private const val TEST_KEY = "sb_publishable_testtesttesttesttest"

@OptIn(ExperimentalCoroutinesApi::class)
class BackendSetupViewModelTest {

    private val validDraft = BackendConfigDraft(
        supabaseUrl = "https://abc.supabase.co",
        supabasePublishableKey = TEST_KEY,
        powerSyncUrl = "https://abc.powersync.journeyapps.com",
    )

    private class MemoryStore(var saved: BackendConfig? = null) : BackendConfigStore {
        override fun load(): BackendConfig? = saved
        override fun save(config: BackendConfig) { saved = config }
        override fun clear() { saved = null }
    }

    private class FakeProbe(var result: BackendProbeResult = BackendProbeResult.Reachable) : BackendProbe {
        var calls = 0
        override suspend fun check(config: BackendConfig): BackendProbeResult {
            calls += 1
            return result
        }
    }

    private class BlockingProbe : BackendProbe {
        val finish = CompletableDeferred<BackendProbeResult>()
        override suspend fun check(config: BackendConfig): BackendProbeResult = finish.await()
    }

    private lateinit var store: MemoryStore
    private lateinit var probe: FakeProbe
    private lateinit var ioDispatcher: TestDispatcher

    private fun viewModel(
        initial: BackendConfig?,
        settings: BackendSettings,
        probe: BackendProbe = this.probe,
        wipe: (String) -> Unit = {},
    ) = BackendSetupViewModel(initial, settings, probe, wipe, ioDispatcher)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        store = MemoryStore()
        probe = FakeProbe()
        ioDispatcher = UnconfinedTestDispatcher()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `an invalid form is not sent to the server`() {
        val vm = viewModel(null, BackendSettings(store, null), probe)
        vm.onDraftChange(BackendConfigDraft(supabaseUrl = "nope"))
        vm.submit()

        assertEquals(
            setOf(BackendField.SUPABASE_URL, BackendField.SUPABASE_KEY, BackendField.POWERSYNC_URL),
            vm.uiState.value.errors,
        )
        assertEquals(0, probe.calls)
        assertFalse(vm.uiState.value.saved)
        assertNull(store.saved)
    }

    @Test
    fun `a valid form is checked and then saved as the active server`() = runTest {
        val settings = BackendSettings(store, null)
        val vm = viewModel(null, settings, probe)
        vm.onDraftChange(validDraft)
        vm.submit()

        assertEquals(1, probe.calls)
        assertTrue(vm.uiState.value.saved)
        assertFalse(vm.uiState.value.needsRestart)
        assertEquals("https://abc.supabase.co", store.saved?.supabaseUrl)
        assertEquals(store.saved, settings.current.value)
        assertTrue(settings.isCustom)
    }

    @Test
    fun `an unreachable server is reported and nothing is saved`() = runTest {
        probe.result = BackendProbeResult.Unreachable
        val settings = BackendSettings(store, null)
        val vm = viewModel(null, settings, probe)
        vm.onDraftChange(validDraft)
        vm.submit()

        assertEquals(BackendSaveProblem.UNREACHABLE, vm.uiState.value.problem)
        assertFalse(vm.uiState.value.saved)
        assertFalse(vm.uiState.value.checking)
        assertNull(store.saved)
        assertNull(settings.current.value)
    }

    @Test
    fun `a refused key is reported`() = runTest {
        probe.result = BackendProbeResult.InvalidKey
        val vm = viewModel(null, BackendSettings(store, null), probe)
        vm.onDraftChange(validDraft)
        vm.submit()

        assertEquals(BackendSaveProblem.INVALID_KEY, vm.uiState.value.problem)
        assertNull(store.saved)
    }

    @Test
    fun `changing a custom server wipes the old one and asks for a restart`() = runTest {
        val old = BackendConfig("https://old.supabase.co", TEST_KEY, "https://p.example.com")
        store.saved = old
        val wiped = mutableListOf<String>()
        val settings = BackendSettings(store, null)
        val vm = viewModel(old, settings, probe, wipe = { wiped += it })
        vm.onDraftChange(validDraft)
        vm.submit()

        assertEquals(listOf(old.storageKey), wiped)
        assertEquals("https://abc.supabase.co", store.saved?.supabaseUrl)
        assertTrue(vm.uiState.value.saved)
        assertTrue(vm.uiState.value.needsRestart)
    }

    @Test
    fun `the form starts prefilled when changing a server`() {
        val current = BackendConfig(
            "https://old.supabase.co",
            "k".repeat(30),
            "https://p.example.com",
            "123.apps.googleusercontent.com",
        )
        val vm = viewModel(current, BackendSettings(store, null), probe)

        assertEquals("https://old.supabase.co", vm.uiState.value.draft.supabaseUrl)
        assertEquals("123.apps.googleusercontent.com", vm.uiState.value.draft.googleWebClientId)
    }

    @Test
    fun `saving the same server again is not a restart`() = runTest {
        val current = BackendConfig("https://abc.supabase.co", TEST_KEY, "https://abc.powersync.journeyapps.com")
        store.saved = current
        val settings = BackendSettings(store, null)
        val vm = viewModel(current, settings, probe)
        vm.onDraftChange(validDraft)
        vm.submit()

        assertTrue(vm.uiState.value.saved)
        assertFalse(vm.uiState.value.needsRestart)
    }

    @Test
    fun `a valid connection link only prefills and has no side effects`() {
        val old = BackendConfig("https://old.supabase.co", TEST_KEY, "https://p.example.com")
        store.saved = old
        val wiped = mutableListOf<String>()
        val vm = viewModel(old, BackendSettings(store, null), probe, wipe = { wiped += it })

        vm.onConnectionLink(BackendConnectionLink.Valid(validDraft))

        assertEquals(validDraft, vm.uiState.value.draft)
        assertEquals(BackendLinkUiState.RECEIVED, vm.uiState.value.linkState)
        assertEquals(0, probe.calls)
        assertEquals(old, store.saved)
        assertTrue(wiped.isEmpty())
        assertFalse(vm.uiState.value.saved)
    }

    @Test
    fun `an invalid connection link shows errors without probing or wiping`() {
        val old = BackendConfig("https://old.supabase.co", TEST_KEY, "https://p.example.com")
        store.saved = old
        val wiped = mutableListOf<String>()
        val vm = viewModel(old, BackendSettings(store, null), probe, wipe = { wiped += it })
        val invalid = BackendConnectionLink.Invalid(
            draft = BackendConfigDraft(supabaseUrl = "not a url"),
            errors = setOf(BackendField.SUPABASE_URL),
        )

        vm.onConnectionLink(invalid)

        assertEquals(BackendLinkUiState.INVALID, vm.uiState.value.linkState)
        assertEquals(setOf(BackendField.SUPABASE_URL), vm.uiState.value.errors)
        assertEquals(0, probe.calls)
        assertEquals(old, store.saved)
        assertTrue(wiped.isEmpty())
    }

    @Test
    fun `editing a linked draft clears the stale link notice`() {
        val vm = viewModel(null, BackendSettings(store, null), probe)
        vm.onConnectionLink(BackendConnectionLink.Valid(validDraft))
        vm.onDraftChange(validDraft.copy(supabaseUrl = "https://manual.supabase.co"))

        assertEquals(BackendLinkUiState.NONE, vm.uiState.value.linkState)
        assertEquals("https://manual.supabase.co", vm.uiState.value.draft.supabaseUrl)
        assertEquals(0, probe.calls)
        assertNull(store.saved)
    }

    @Test
    fun `the explicit submit action is still required after a link`() = runTest {
        val vm = viewModel(null, BackendSettings(store, null), probe)
        vm.onConnectionLink(BackendConnectionLink.Valid(validDraft))
        assertEquals(0, probe.calls)
        assertNull(store.saved)

        vm.submit()

        assertEquals(1, probe.calls)
        assertTrue(vm.uiState.value.saved)
        assertEquals("https://abc.supabase.co", store.saved?.supabaseUrl)
    }

    @Test
    fun `detailed preflight failures block both save and old-server wipe`() = runTest {
        val old = BackendConfig("https://old.supabase.co", TEST_KEY, "https://p.example.com")
        store.saved = old
        val wiped = mutableListOf<String>()
        val failure = BackendProbeFailure(
            component = BackendProbeComponent.POSTGREST_SCHEMA,
            issue = BackendProbeIssue.SCHEMA_NOT_EXPOSED,
            schema = "meds",
            statusCode = 400,
        )
        probe.result = BackendProbeResult.Failed(listOf(failure))
        val vm = viewModel(old, BackendSettings(store, null), probe, wipe = { wiped += it })
        vm.onDraftChange(validDraft)

        vm.submit()

        assertEquals(listOf(failure), vm.uiState.value.probeFailures)
        assertNull(vm.uiState.value.problem)
        assertFalse(vm.uiState.value.checking)
        assertFalse(vm.uiState.value.saved)
        assertEquals(old, store.saved)
        assertTrue(wiped.isEmpty())
    }

    @Test
    fun `an empty detailed failure report still fails closed`() = runTest {
        probe.result = BackendProbeResult.Failed(emptyList())
        val vm = viewModel(null, BackendSettings(store, null), probe)
        vm.onDraftChange(validDraft)

        vm.submit()

        assertEquals(BackendSaveProblem.UNREACHABLE, vm.uiState.value.problem)
        assertFalse(vm.uiState.value.saved)
        assertNull(store.saved)
    }

    @Test
    fun `changing only non-url fields never wipes the same storage scope`() = runTest {
        val old = BackendConfig(
            "https://abc.supabase.co",
            TEST_KEY,
            "https://old.powersync.example.com",
            null,
        )
        store.saved = old
        val wiped = mutableListOf<String>()
        val settings = BackendSettings(store, null)
        val vm = viewModel(old, settings, probe, wipe = { wiped += it })
        val changed = validDraft.copy(
            supabasePublishableKey = "sb_publishable_" + "n".repeat(30),
            powerSyncUrl = "https://new.powersync.example.com",
            googleWebClientId = "1234.apps.googleusercontent.com",
        )
        vm.onDraftChange(changed)

        vm.submit()

        assertTrue(wiped.isEmpty())
        assertTrue(vm.uiState.value.saved)
        assertTrue(vm.uiState.value.needsRestart)
        assertEquals(changed.powerSyncUrl, store.saved?.powerSyncUrl)
        assertEquals(changed.supabasePublishableKey, store.saved?.supabasePublishableKey)
    }

    @Test
    fun `a link during a probe stays pending and can be reviewed afterwards`() = runTest {
        val blocking = BlockingProbe()
        val settings = BackendSettings(store, null)
        val vm = viewModel(null, settings, blocking)
        vm.onDraftChange(validDraft)
        vm.submit()
        assertTrue(vm.uiState.value.checking)
        val link = BackendConnectionLink.Valid(
            validDraft.copy(supabaseUrl = "https://linked.supabase.co"),
        )

        assertFalse(vm.onConnectionLink(link))
        assertEquals(validDraft, vm.uiState.value.draft)
        blocking.finish.complete(BackendProbeResult.Unreachable)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.checking)

        assertTrue(vm.onConnectionLink(link))
        assertEquals(link.draft, vm.uiState.value.draft)
        assertNull(store.saved)
    }

    @Test
    fun `a link after save is a new draft and never a second automatic save`() = runTest {
        val settings = BackendSettings(store, null)
        val vm = viewModel(null, settings, probe)
        vm.onDraftChange(validDraft)
        vm.submit()
        assertTrue(vm.uiState.value.saved)
        val link = BackendConnectionLink.Valid(
            validDraft.copy(supabaseUrl = "https://linked.supabase.co"),
        )

        assertTrue(vm.onConnectionLink(link))

        assertFalse(vm.uiState.value.saved)
        assertEquals(link.draft, vm.uiState.value.draft)
        assertEquals(1, probe.calls)
        assertEquals(validDraft.supabaseUrl, store.saved?.supabaseUrl)
    }

    @Test
    fun `editing clears detailed preflight failures`() = runTest {
        val failure = BackendProbeFailure(
            component = BackendProbeComponent.POWERSYNC,
            issue = BackendProbeIssue.NETWORK_ERROR,
        )
        probe.result = BackendProbeResult.Failed(listOf(failure))
        val vm = viewModel(null, BackendSettings(store, null), probe)
        vm.onDraftChange(validDraft)
        vm.submit()
        assertEquals(listOf(failure), vm.uiState.value.probeFailures)

        vm.onDraftChange(validDraft.copy(powerSyncUrl = "https://new.powersync.journeyapps.com"))

        assertTrue(vm.uiState.value.probeFailures.isEmpty())
        assertNull(vm.uiState.value.problem)
    }
}
