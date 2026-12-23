package io.github.lgpy.familycare.core.data.backend

import android.content.Context

/**
 * [BackendConfigStore] in a private SharedPreferences file. Writes use
 * `commit` on purpose: saving is immediately followed by opening the database
 * for the new server (or by a process restart), and the next read must see it.
 */
class SharedPreferencesBackendConfigStore(context: Context) : BackendConfigStore {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): BackendConfig? {
        val supabaseUrl = preferences.getString(KEY_SUPABASE_URL, null) ?: return null
        val key = preferences.getString(KEY_SUPABASE_KEY, null) ?: return null
        val powerSyncUrl = preferences.getString(KEY_POWERSYNC_URL, null) ?: return null
        val config = BackendConfig(
            supabaseUrl = supabaseUrl,
            supabasePublishableKey = key,
            powerSyncUrl = powerSyncUrl,
            googleWebClientId = preferences.getString(KEY_GOOGLE_CLIENT_ID, null),
        )
        // A hand-edited or half-written file must not open a broken backend:
        // treat it as "not configured" and show the setup screen again.
        val draft = BackendConfigRules.draftOf(config)
        // Existing private prefs may contain a legacy key from before the
        // publishable-only input rule. Keep them readable so the operator can
        // rotate to a publishable key without losing the storage scope.
        return if (BackendConfigRules.errors(draft, allowLegacyKey = true).isEmpty()) config else null
    }

    override fun save(config: BackendConfig) {
        preferences.edit()
            .putString(KEY_SUPABASE_URL, config.supabaseUrl)
            .putString(KEY_SUPABASE_KEY, config.supabasePublishableKey)
            .putString(KEY_POWERSYNC_URL, config.powerSyncUrl)
            .putString(KEY_GOOGLE_CLIENT_ID, config.googleWebClientId)
            .commit()
    }

    override fun clear() {
        preferences.edit().clear().commit()
    }

    private companion object {
        const val PREFERENCES_NAME = "familycare-backend"
        const val KEY_SUPABASE_URL = "supabase_url"
        const val KEY_SUPABASE_KEY = "supabase_key"
        const val KEY_POWERSYNC_URL = "powersync_url"
        const val KEY_GOOGLE_CLIENT_ID = "google_client_id"
    }
}
