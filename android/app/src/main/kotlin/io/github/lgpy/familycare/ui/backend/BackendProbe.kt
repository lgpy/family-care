package io.github.lgpy.familycare.ui.backend

import io.github.lgpy.familycare.core.data.backend.BackendConfig
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What checking a server before saving it found. */
sealed interface BackendProbeResult {
    data object Reachable : BackendProbeResult
    /** The server answered, but refused the key. */
    data object InvalidKey : BackendProbeResult
    /** No answer, wrong address or not a Supabase project. */
    data object Unreachable : BackendProbeResult
}

/** Checks that a configured server can be reached with its key before saving it. */
fun interface BackendProbe {
    suspend fun check(config: BackendConfig): BackendProbeResult
}

/**
 * Calls Supabase's auth health endpoint with the publishable key as the
 * `apikey` header: 2xx means the project exists and accepts the key, 401/403
 * means the key is wrong for that project. Never throws; a network error is
 * [BackendProbeResult.Unreachable]. Nothing about the user is sent.
 */
class HttpBackendProbe : BackendProbe {

    override suspend fun check(config: BackendConfig): BackendProbeResult = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(config.supabaseUrl.trimEnd('/') + "/auth/v1/health")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("apikey", config.supabasePublishableKey)
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            when (code) {
                in 200..299 -> BackendProbeResult.Reachable
                401, 403 -> BackendProbeResult.InvalidKey
                else -> BackendProbeResult.Unreachable
            }
        } catch (_: Exception) {
            BackendProbeResult.Unreachable
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000
    }
}
