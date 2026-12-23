package io.github.lgpy.familycare.core.data.backend

import java.net.URI
import java.net.URLDecoder

/**
 * The result of reading an untrusted `familycare://connect` payload.
 *
 * A [Valid] result is only a draft for the existing setup form. Neither result
 * is allowed to save a server, probe a server, or wipe local data; the explicit
 * Connect/Save action remains the only path to those effects.
 */
sealed interface BackendConnectionLink {
    data class Valid(val draft: BackendConfigDraft) : BackendConnectionLink
    data class Invalid(
        val draft: BackendConfigDraft,
        /** Empty when the envelope itself was malformed, rather than a field. */
        val errors: Set<BackendField>,
    ) : BackendConnectionLink
}

/** Strict, side-effect-free parsing for the public connection-link format. */
object BackendConnectionLinkParser {

    private const val SCHEME = "familycare"
    private const val HOST = "connect"
    private const val MAX_RAW_LENGTH = 8192
    private const val MAX_VALUE_LENGTH = 2048
    private const val MAX_KEY_LENGTH = 1024

    private val REQUIRED = setOf("supabase_url", "supabase_key", "powersync_url")
    private val ALLOWED = REQUIRED + "google_client_id"

    /** Null means there was no link; every non-null result is safe to prefill only. */
    fun parse(raw: String?): BackendConnectionLink? {
        if (raw == null) return null
        if (raw.length > MAX_RAW_LENGTH) return BackendConnectionLink.Invalid(BackendConfigDraft(), emptySet())
        val uri = try {
            URI(raw)
        } catch (_: Exception) {
            return BackendConnectionLink.Invalid(BackendConfigDraft(), emptySet())
        }
        if (
            uri.scheme?.equals(SCHEME, ignoreCase = true) != true ||
            uri.rawAuthority?.equals(HOST, ignoreCase = true) != true ||
            uri.userInfo != null || uri.port != -1 || uri.rawFragment != null ||
            (uri.path != "" && uri.path != "/")
        ) {
            return BackendConnectionLink.Invalid(BackendConfigDraft(), emptySet())
        }
        val values = parseQuery(uri.rawQuery) ?: return BackendConnectionLink.Invalid(BackendConfigDraft(), emptySet())
        val draft = BackendConfigDraft(
            supabaseUrl = values["supabase_url"].orEmpty(),
            supabasePublishableKey = values["supabase_key"].orEmpty(),
            powerSyncUrl = values["powersync_url"].orEmpty(),
            googleWebClientId = values["google_client_id"].orEmpty(),
        )
        val errors = BackendConfigRules.errors(draft).toMutableSet()
        // A link is a new, strict input path. Do not let a service/secret key or
        // a legacy JWT be smuggled through it. Legacy keys are accepted only
        // when reading an already-stored private configuration for migration.
        if (!isPublicPublishableKey(draft.supabasePublishableKey)) {
            errors += BackendField.SUPABASE_KEY
        }
        return if (errors.isEmpty()) BackendConnectionLink.Valid(draft) else BackendConnectionLink.Invalid(draft, errors)
    }

    private fun isPublicPublishableKey(value: String): Boolean =
        value.length <= MAX_KEY_LENGTH &&
            value.startsWith("sb_publishable_") &&
            value.none { it.isWhitespace() }

    private fun parseQuery(rawQuery: String?): Map<String, String>? {
        if (rawQuery.isNullOrEmpty()) return null
        val values = linkedMapOf<String, String>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) return null
            val pieces = part.split("=", limit = 2)
            if (pieces.size != 2) return null
            val name = decode(pieces[0]) ?: return null
            val value = decode(pieces[1]) ?: return null
            if (name !in ALLOWED || values.containsKey(name)) return null
            if (value.length > MAX_VALUE_LENGTH) return null
            values[name] = value
        }
        if (REQUIRED.any { !values.containsKey(it) }) return null
        return values
    }

    private fun decode(value: String): String? = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        null
    }
}
