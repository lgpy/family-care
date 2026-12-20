package io.github.lgpy.familycare.core.data.backend

/**
 * Persists the server the user entered on the setup screen ("bring your own
 * backend"). Only public identifiers are stored: the Supabase URL and
 * publishable key, the PowerSync URL and the optional Google client id.
 */
interface BackendConfigStore {

    /** The saved configuration, or null when none was ever saved. */
    fun load(): BackendConfig?

    fun save(config: BackendConfig)

    fun clear()
}
