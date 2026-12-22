package io.github.lgpy.familycare

import io.github.lgpy.familycare.core.data.backend.BackendConfig
import io.github.lgpy.familycare.core.data.backend.BackendConfigStore
import io.github.lgpy.familycare.core.data.backend.BackendSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class BackendRuntimeTest {

    @Test
    fun `saving the first server starts services without a setup-screen callback`() = runTest {
        val settings = BackendSettings(MemoryBackendConfigStore(), builtIn = null)
        var starts = 0
        val job = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            .observeBackendSettings(settings) { starts++ }

        assertEquals(0, starts)
        settings.saveCustom(config("https://first.supabase.co"))

        assertEquals(1, starts)
        job.cancel()
    }

    @Test
    fun `a server stored before process start starts services immediately`() = runTest {
        val saved = config("https://stored.supabase.co")
        val settings = BackendSettings(MemoryBackendConfigStore(saved), builtIn = null)
        var starts = 0
        val job = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            .observeBackendSettings(settings) { starts++ }

        assertEquals(1, starts)
        job.cancel()
    }

    private fun config(url: String) = BackendConfig(
        supabaseUrl = url,
        supabasePublishableKey = "sb_publishable_" + "k".repeat(30),
        powerSyncUrl = "https://powersync.example.com",
    )
}

private class MemoryBackendConfigStore(private var saved: BackendConfig? = null) : BackendConfigStore {
    override fun load(): BackendConfig? = saved
    override fun save(config: BackendConfig) { saved = config }
    override fun clear() { saved = null }
}
