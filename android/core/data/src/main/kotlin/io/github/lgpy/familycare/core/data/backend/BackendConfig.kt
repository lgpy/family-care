package io.github.lgpy.familycare.core.data.backend

import java.net.URI
import java.security.MessageDigest

/**
 * Where a Family Care build keeps its data: one Supabase project (auth and
 * PostgREST) and one PowerSync instance.
 *
 * All values are public identifiers that ship in the app (the publishable key
 * grants no more than row-level security allows; the service-role key must
 * never be put here). Two sources fill a [BackendConfig]:
 *
 * - the build's environment (`android/environments/`), compiled into
 *   `BuildConfig`: the family's own builds (dev and prod);
 * - the setup screen, for the public build that has no server compiled in
 *   ("bring your own backend"): the user enters the values once.
 *
 * @param googleWebClientId Optional Google OAuth web client id for "Sign in
 *   with Google" on a self-hosted server. Null or blank when only email and
 *   password sign-in is available.
 */
data class BackendConfig(
    val supabaseUrl: String,
    val supabasePublishableKey: String,
    val powerSyncUrl: String,
    val googleWebClientId: String? = null,
) {

    /** The host shown on the sign-in screen ("xyz.supabase.co"). */
    val host: String get() = hostOf(supabaseUrl)

    /**
     * Short, stable id of this backend derived from the Supabase URL, used as
     * the suffix of the local database file, its key and the stored session so
     * two servers configured on one phone never share rows or a session.
     */
    val storageKey: String get() = storageKeyOf(supabaseUrl)

    /** Whether "Sign in with Google" is available on this backend. */
    val googleSignInAvailable: Boolean get() = !googleWebClientId.isNullOrBlank()

    companion object {

        internal fun hostOf(url: String): String =
            runCatching { URI(url.trim()).host }.getOrNull().orEmpty()

        internal fun storageKeyOf(supabaseUrl: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(supabaseUrl.trim().trimEnd('/').toByteArray(Charsets.UTF_8))
            return digest.take(STORAGE_KEY_BYTES).joinToString("") { "%02x".format(it) }
        }

        private const val STORAGE_KEY_BYTES = 6
    }
}

/** What the setup form holds, as typed (not yet trimmed). */
data class BackendConfigDraft(
    val supabaseUrl: String = "",
    val supabasePublishableKey: String = "",
    val powerSyncUrl: String = "",
    val googleWebClientId: String = "",
)

/** The fields of the setup form, for showing errors next to the right one. */
enum class BackendField {
    SUPABASE_URL,
    SUPABASE_KEY,
    POWERSYNC_URL,
    GOOGLE_CLIENT_ID,
}

/**
 * Validation and normalization of the setup form. Pure Kotlin so it is unit
 * tested; the screen only shows what [errors] returns.
 *
 * A URL must be an absolute http(s) address with a host. Plain http is
 * accepted only for a phone-local test server (localhost, 127.0.0.1, the
 * emulator's 10.0.2.2): tokens and health data cross this address, so anything
 * else has to be https. A trailing slash is dropped, as both clients add their
 * own paths.
 */
object BackendConfigRules {

    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

    private const val GOOGLE_CLIENT_SUFFIX = ".apps.googleusercontent.com"

    /** The form's fields that are not valid. Empty means it can be saved. */
    fun errors(draft: BackendConfigDraft): Set<BackendField> {
        val errors = mutableSetOf<BackendField>()
        if (!isValidUrl(draft.supabaseUrl)) errors += BackendField.SUPABASE_URL
        if (!isValidKey(draft.supabasePublishableKey)) errors += BackendField.SUPABASE_KEY
        if (!isValidUrl(draft.powerSyncUrl)) errors += BackendField.POWERSYNC_URL
        if (!isValidGoogleClientId(draft.googleWebClientId)) errors += BackendField.GOOGLE_CLIENT_ID
        return errors
    }

    /** The stored configuration for a valid form: trimmed, without trailing slashes. */
    fun normalize(draft: BackendConfigDraft): BackendConfig = BackendConfig(
        supabaseUrl = trimUrl(draft.supabaseUrl),
        supabasePublishableKey = draft.supabasePublishableKey.trim(),
        powerSyncUrl = trimUrl(draft.powerSyncUrl),
        googleWebClientId = draft.googleWebClientId.trim().takeIf { it.isNotEmpty() },
    )

    /** The form prefilled from a stored configuration (for "Change server"). */
    fun draftOf(config: BackendConfig?): BackendConfigDraft = if (config == null) {
        BackendConfigDraft()
    } else {
        BackendConfigDraft(
            supabaseUrl = config.supabaseUrl,
            supabasePublishableKey = config.supabasePublishableKey,
            powerSyncUrl = config.powerSyncUrl,
            googleWebClientId = config.googleWebClientId.orEmpty(),
        )
    }

    fun trimUrl(raw: String): String = raw.trim().trimEnd('/')

    fun isValidUrl(raw: String): Boolean {
        val value = trimUrl(raw)
        if (value.isEmpty() || value.any { it.isWhitespace() }) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return false
        return when (scheme) {
            "https" -> true
            "http" -> host.lowercase() in LOCAL_HOSTS
            else -> false
        }
    }

    fun isValidKey(raw: String): Boolean {
        val value = raw.trim()
        return value.length >= MIN_KEY_LENGTH && value.none { it.isWhitespace() }
    }

    /** The Google client id is optional; when given it has Google's fixed suffix. */
    fun isValidGoogleClientId(raw: String): Boolean {
        val value = raw.trim()
        return value.isEmpty() || (value.endsWith(GOOGLE_CLIENT_SUFFIX) && value.none { it.isWhitespace() })
    }

    /** Shortest plausible Supabase key (the publishable and anon keys are far longer). */
    private const val MIN_KEY_LENGTH = 20
}
