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

    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1")
    private const val EMULATOR_HOST = "10.0.2.2"
    private const val PUBLISHABLE_PREFIX = "sb_publishable_"

    private const val GOOGLE_CLIENT_SUFFIX = ".apps.googleusercontent.com"

    /**
     * The form's fields that are not valid. Empty means it can be saved.
     * [allowLegacyKey] is only for reading an existing private preference;
     * new form and link input always requires the publishable-key format.
     */
    fun errors(
        draft: BackendConfigDraft,
        allowLegacyKey: Boolean = false,
        isEmulator: Boolean = isEmulatorDevice(),
    ): Set<BackendField> {
        val errors = mutableSetOf<BackendField>()
        if (!isValidUrl(draft.supabaseUrl, isEmulator)) errors += BackendField.SUPABASE_URL
        val keyValid = if (allowLegacyKey) {
            isValidLegacyKey(draft.supabasePublishableKey)
        } else {
            isValidKey(draft.supabasePublishableKey)
        }
        if (!keyValid) errors += BackendField.SUPABASE_KEY
        if (!isValidUrl(draft.powerSyncUrl, isEmulator)) errors += BackendField.POWERSYNC_URL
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

    fun isValidUrl(raw: String, isEmulator: Boolean = isEmulatorDevice()): Boolean {
        val value = trimUrl(raw)
        if (value.isEmpty() || value.any { it.isWhitespace() }) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return false
        // Non-numeric ports such as ':bad' make URI.host null (handled
        // above); numeric out-of-range ports parse and are rejected here.
        val port = uri.port
        if (port != -1 && port !in 1..65535) return false
        return when (scheme) {
            "https" -> true
            "http" -> host.lowercase() in LOCAL_HOSTS ||
                (isEmulator && host.lowercase() == EMULATOR_HOST)
            else -> false
        }
    }

    /** New form and link input must use the public publishable-key format. */
    fun isValidKey(raw: String): Boolean {
        val value = raw.trim()
        return value.length in MIN_KEY_LENGTH..MAX_KEY_LENGTH &&
            value.startsWith(PUBLISHABLE_PREFIX) &&
            value.none { it.isWhitespace() }
    }

    /** Only the private stored-config reader may accept a legacy key. */
    private fun isValidLegacyKey(raw: String): Boolean {
        val value = raw.trim()
        return value.length in MIN_KEY_LENGTH..MAX_KEY_LENGTH && value.none { it.isWhitespace() }
    }

    /**
     * Runtime signal used only for the emulator's host-loopback alias.
     *
     * This core file is also compiled by the plain-JVM integration module, so
     * it cannot import android.os.Build. Reflection keeps that source set
     * pure; a missing class/field fails closed (not an emulator), never open.
     */
    internal fun isEmulatorDevice(): Boolean {
        val build = runCatching { Class.forName("android.os.Build") }.getOrNull() ?: return false
        fun field(name: String): String =
            runCatching { build.getField(name).get(null) as? String }.getOrNull().orEmpty()
        val fingerprint = field("FINGERPRINT")
        val model = field("MODEL")
        val product = field("PRODUCT")
        val hardware = field("HARDWARE")
        val manufacturer = field("MANUFACTURER")
        return fingerprint.startsWith("generic") ||
            fingerprint.contains("sdk_gphone") ||
            model.contains("sdk_gphone") ||
            model.contains("Emulator", ignoreCase = true) ||
            product.contains("sdk_gphone") ||
            product.contains("google_sdk") ||
            hardware.contains("ranchu") ||
            hardware.contains("goldfish") ||
            manufacturer.contains("Genymotion", ignoreCase = true)
    }

    /** The Google client id is optional; when given it has Google's fixed suffix. */
    fun isValidGoogleClientId(raw: String): Boolean {
        val value = raw.trim()
        return value.isEmpty() || (value.endsWith(GOOGLE_CLIENT_SUFFIX) && value.none { it.isWhitespace() })
    }

    private const val MIN_KEY_LENGTH = 20
    private const val MAX_KEY_LENGTH = 1024
}
