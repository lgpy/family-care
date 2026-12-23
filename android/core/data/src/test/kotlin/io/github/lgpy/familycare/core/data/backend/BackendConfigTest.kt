package io.github.lgpy.familycare.core.data.backend

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TEST_KEY = "sb_publishable_testtesttesttesttest"

class BackendConfigTest {

    private val validDraft = BackendConfigDraft(
        supabaseUrl = "https://abc.supabase.co",
        supabasePublishableKey = TEST_KEY,
        powerSyncUrl = "https://abc.powersync.journeyapps.com",
    )

    @Test
    fun `a full form has no errors`() {
        assertTrue(BackendConfigRules.errors(validDraft).isEmpty())
        assertTrue(
            BackendConfigRules.errors(validDraft.copy(googleWebClientId = "1234-x.apps.googleusercontent.com"))
                .isEmpty(),
        )
    }

    @Test
    fun `urls must be https with a host, except a local test server`() {
        assertTrue(BackendConfigRules.isValidUrl("https://abc.supabase.co"))
        assertTrue(BackendConfigRules.isValidUrl("https://abc.supabase.co/"))
        assertTrue(BackendConfigRules.isValidUrl("http://localhost:54321"))
        assertTrue(BackendConfigRules.isValidUrl("http://10.0.2.2:8080", isEmulator = true))
        assertFalse(BackendConfigRules.isValidUrl("http://10.0.2.2:8080", isEmulator = false))
        assertTrue(BackendConfigRules.isValidUrl("http://127.0.0.1:8000"))
        assertFalse(BackendConfigRules.isValidUrl("http://abc.supabase.co"))
        assertFalse(BackendConfigRules.isValidUrl("abc.supabase.co"))
        assertFalse(BackendConfigRules.isValidUrl("https://"))
        assertFalse(BackendConfigRules.isValidUrl("https://my powersync"))
        assertFalse(BackendConfigRules.isValidUrl("https://abc.supabase.co/rest?x=1"))
        assertFalse(BackendConfigRules.isValidUrl("https://abc.supabase.co:99999"))
        assertFalse(BackendConfigRules.isValidUrl("https://abc.supabase.co:bad"))
        assertFalse(BackendConfigRules.isValidUrl(""))
    }

    @Test
    fun `new input requires a publishable key but stored legacy configs remain readable`() {
        val legacy = "k".repeat(30)
        assertTrue(BackendConfigRules.isValidKey(TEST_KEY))
        assertFalse(BackendConfigRules.isValidKey(legacy))
        assertFalse(BackendConfigRules.isValidKey("sb_secret_" + "x".repeat(30)))
        assertEquals(
            setOf(BackendField.SUPABASE_KEY),
            BackendConfigRules.errors(validDraft.copy(supabasePublishableKey = legacy)),
        )
        assertTrue(
            BackendConfigRules.errors(
                validDraft.copy(supabasePublishableKey = legacy),
                allowLegacyKey = true,
            ).isEmpty(),
        )
    }

    @Test
    fun `missing fields are reported per field`() {
        assertEquals(
            setOf(BackendField.SUPABASE_URL, BackendField.POWERSYNC_URL),
            BackendConfigRules.errors(BackendConfigDraft(supabasePublishableKey = TEST_KEY)),
        )
        assertEquals(
            setOf(BackendField.SUPABASE_KEY),
            BackendConfigRules.errors(validDraft.copy(supabasePublishableKey = "short")),
        )
    }

    @Test
    fun `the google client id is optional but must be a google client`() {
        assertTrue(BackendConfigRules.isValidGoogleClientId(""))
        assertTrue(BackendConfigRules.isValidGoogleClientId("   "))
        assertTrue(BackendConfigRules.isValidGoogleClientId("123.apps.googleusercontent.com"))
        assertFalse(BackendConfigRules.isValidGoogleClientId("not-a-google-client"))
        assertEquals(
            setOf(BackendField.GOOGLE_CLIENT_ID),
            BackendConfigRules.errors(validDraft.copy(googleWebClientId = "nope")),
        )
    }

    @Test
    fun `normalize trims values and drops trailing slashes`() {
        val config = BackendConfigRules.normalize(
            BackendConfigDraft(
                supabaseUrl = "  https://abc.supabase.co/ ",
                supabasePublishableKey = " $TEST_KEY ",
                powerSyncUrl = "https://abc.powersync.journeyapps.com///",
                googleWebClientId = "  ",
            ),
        )
        assertEquals("https://abc.supabase.co", config.supabaseUrl)
        assertEquals(TEST_KEY, config.supabasePublishableKey)
        assertEquals("https://abc.powersync.journeyapps.com", config.powerSyncUrl)
        assertNull(config.googleWebClientId)
        assertFalse(config.googleSignInAvailable)
        assertEquals("abc.supabase.co", config.host)
    }

    @Test
    fun `the storage key is stable per server and differs between servers`() {
        val a = BackendConfig("https://abc.supabase.co", TEST_KEY, "https://p.example.com")
        val b = BackendConfig("https://abc.supabase.co/", "k".repeat(30), "https://p.example.com")
        val c = BackendConfig("https://def.supabase.co", "k".repeat(30), "https://p.example.com")
        assertEquals(a.storageKey, b.storageKey)
        assertNotEquals(a.storageKey, c.storageKey)
        assertEquals(12, a.storageKey.length)
        assertTrue(a.storageKey.all { it in "0123456789abcdef" })
    }

    @Test
    fun `settings prefer a saved custom server over the built-in one`() {
        val builtIn = BackendConfig("https://builtin.supabase.co", "k".repeat(30), "https://p.example.com")
        val custom = BackendConfig(
            "https://custom.supabase.co",
            "k".repeat(30),
            "https://p.example.com",
            "123.apps.googleusercontent.com",
        )
        val store = MemoryBackendConfigStore()
        val settings = BackendSettings(store, builtIn)
        assertEquals(builtIn, settings.current.value)
        assertFalse(settings.isCustom)

        settings.saveCustom(custom)
        assertEquals(custom, settings.current.value)
        assertTrue(settings.isCustom)
        assertEquals(custom, store.saved)
        assertTrue(settings.current.value!!.googleSignInAvailable)
    }

    @Test
    fun `a public build without a built-in server has no current server until saved`() {
        val store = MemoryBackendConfigStore()
        val settings = BackendSettings(store, builtIn = null)
        assertNull(settings.current.value)
        assertFalse(settings.isCustom)

        val custom = BackendConfig("https://abc.supabase.co", "k".repeat(30), "https://p.example.com")
        settings.saveCustom(custom)
        assertEquals(custom, settings.current.value)
        assertTrue(settings.isCustom)
    }

    @Test
    fun `a stored custom server wins at start-up`() {
        val custom = BackendConfig("https://custom.supabase.co", "k".repeat(30), "https://p.example.com")
        val store = MemoryBackendConfigStore(saved = custom)
        val settings = BackendSettings(store, builtIn = null)
        assertEquals(custom, settings.current.value)
        assertTrue(settings.isCustom)
    }

    @Test
    fun `a built-in server keeps the original storage names and a custom one is isolated`() {
        assertEquals("familycare.db", BackendStorage.databaseFileName(null))
        assertEquals("familycare-sync-database-key", BackendStorage.keyAlias(null))
        assertEquals("sync-database-key", BackendStorage.keyBlobFileName(null))
        assertEquals("sync-local-owner", BackendStorage.ownerFileName(null))
        assertNull(BackendStorage.sessionPreferencesName(null))

        val scope = "abcdef123456"
        assertEquals("familycare-abcdef123456.db", BackendStorage.databaseFileName(scope))
        assertEquals("familycare-sync-database-key-abcdef123456", BackendStorage.keyAlias(scope))
        assertEquals("sync-database-key-abcdef123456", BackendStorage.keyBlobFileName(scope))
        assertEquals("sync-local-owner-abcdef123456", BackendStorage.ownerFileName(scope))
        assertEquals("familycare-session-abcdef123456", BackendStorage.sessionPreferencesName(scope))
    }
}

private class MemoryBackendConfigStore(var saved: BackendConfig? = null) : BackendConfigStore {
    override fun load(): BackendConfig? = saved
    override fun save(config: BackendConfig) { saved = config }
    override fun clear() { saved = null }
}
