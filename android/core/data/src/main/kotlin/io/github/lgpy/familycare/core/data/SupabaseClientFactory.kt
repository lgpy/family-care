package io.github.lgpy.familycare.core.data

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest

/**
 * Creates the single Supabase client for the app.
 *
 * The URL and the publishable key come from the build environment (see
 * android/environments/dev.properties and the app module's BuildConfig).
 * They are public identifiers: RLS policies, not secrecy, protect the data.
 */
object SupabaseClientFactory {

    /**
     * @param sessionManager where the session is kept; null uses the library's
     *   default (the built-in family servers). A custom server passes its own
     *   so two servers on one phone never share a session.
     */
    fun create(
        supabaseUrl: String,
        publishableKey: String,
        sessionManager: SessionManager? = null,
    ): SupabaseClient {
        require(supabaseUrl.isNotBlank()) { "A Supabase URL is required" }
        require(publishableKey.isNotBlank()) { "A Supabase publishable key is required" }

        return createSupabaseClient(
            supabaseUrl = supabaseUrl,
            supabaseKey = publishableKey,
        ) {
            install(Auth) {
                // By default supabase-kt drops the session from memory (status
                // back to Initializing) and stops refreshing it whenever the app
                // leaves the foreground. This app does its most important work
                // there: alarms are rescheduled, reminders are posted and
                // "Given ✓" is written and uploaded with no screen open. The
                // session is still loaded from storage at start and refreshed by
                // the library; only the foreground/background switch is off.
                enableLifecycleCallbacks = false
                if (sessionManager != null) this.sessionManager = sessionManager
            }
            // Installed so sync uploads and the core repositories can use this
            // client instead of building a second one.
            install(Postgrest)
        }
    }
}
