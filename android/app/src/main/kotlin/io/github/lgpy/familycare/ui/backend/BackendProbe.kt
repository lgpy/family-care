package io.github.lgpy.familycare.ui.backend

import io.github.lgpy.familycare.core.data.backend.BackendConfig
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** The setup component a failed preflight check belongs to. */
enum class BackendProbeComponent {
    AUTH,
    POSTGREST_SCHEMA,
    JWKS,
    POWERSYNC,
}

/** A safe, localizable reason for a failed check; never contains a response body. */
enum class BackendProbeIssue {
    NETWORK_ERROR,
    SCHEMA_NOT_EXPOSED,
    HTTP_STATUS,
    REDIRECT,
}

/** One failed preflight check. [schema] and [statusCode] are public diagnostic metadata. */
data class BackendProbeFailure(
    val component: BackendProbeComponent,
    val issue: BackendProbeIssue,
    val schema: String? = null,
    val statusCode: Int? = null,
)

/** What checking a server before saving it found. */
sealed interface BackendProbeResult {
    data object Reachable : BackendProbeResult
    /** The server answered, but refused the key. */
    data object InvalidKey : BackendProbeResult
    /** No answer, wrong address or not a Supabase project. */
    data object Unreachable : BackendProbeResult
    /** One or more named setup checks failed; nothing may be saved. */
    data class Failed(val failures: List<BackendProbeFailure>) : BackendProbeResult
}

/** Checks that a configured server can be reached with its key before saving it. */
fun interface BackendProbe {
    suspend fun check(config: BackendConfig): BackendProbeResult
}

/**
 * Read-only preflight for a bring-your-own backend. Auth keeps its original
 * [BackendProbeResult.InvalidKey] and [BackendProbeResult.Unreachable] results.
 * Once Auth answers successfully, all four PostgREST schemas, the JWKS endpoint,
 * and PowerSync liveness must also pass before [BackendProbeResult.Reachable]
 * is returned.
 *
 * Every request is a bounded GET with redirects disabled. Schema probes request
 * a deliberately nonexistent table with `Accept-Profile`: PGRST205 means the
 * schema is exposed, while PGRST106 means it is not. This avoids the admin-only
 * root OpenAPI route and reads no table rows. Response bodies are capped and
 * never logged or returned to the UI. A reachable service still does not prove
 * JWT audience, replication grants, Sync Streams, RLS, or an authenticated sync
 * round-trip.
 */
class HttpBackendProbe(
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : BackendProbe {

    init {
        require(timeoutMs > 0) { "timeoutMs must be positive" }
    }

    override suspend fun check(config: BackendConfig): BackendProbeResult = withContext(Dispatchers.IO) {
        val supabaseUrl = config.supabaseUrl.trimEnd('/')
        val auth = get(
            supabaseUrl + "/auth/v1/health",
            mapOf(
                "apikey" to config.supabasePublishableKey,
                "Accept" to "application/json",
            ),
        )
        if (auth.status == null) return@withContext BackendProbeResult.Unreachable
        if (auth.status == 401 || auth.status == 403) return@withContext BackendProbeResult.InvalidKey
        if (auth.status !in 200..299) {
            return@withContext BackendProbeResult.Failed(
                listOf(auth.httpFailure(BackendProbeComponent.AUTH)),
            )
        }

        coroutineScope {
            val schemaChecks = SCHEMAS.map { schema ->
                async {
                    val result = get(
                        supabaseUrl + "/rest/v1/" + SCHEMA_PROBE_TABLE + "?select=id&limit=0",
                        mapOf(
                            "apikey" to config.supabasePublishableKey,
                            "Accept" to "application/json",
                            "Accept-Profile" to schema,
                        ),
                    )
                    result.schemaFailure(schema)
                }
            }
            val jwksCheck = async {
                get(supabaseUrl + "/auth/v1/.well-known/jwks.json", mapOf("Accept" to "application/json"))
                    .httpFailureOrNull(BackendProbeComponent.JWKS)
            }
            val powerSyncCheck = async {
                get(config.powerSyncUrl.trimEnd('/') + "/probes/liveness", mapOf("Accept" to "application/json"))
                    .httpFailureOrNull(BackendProbeComponent.POWERSYNC)
            }

            val failures = buildList {
                schemaChecks.forEach { check -> check.await()?.let(::add) }
                jwksCheck.await()?.let(::add)
                powerSyncCheck.await()?.let(::add)
            }
            if (failures.isEmpty()) {
                BackendProbeResult.Reachable
            } else {
                BackendProbeResult.Failed(failures)
            }
        }
    }

    private fun HttpResponse.schemaFailure(schema: String): BackendProbeFailure? {
        if (status == null) {
            return BackendProbeFailure(BackendProbeComponent.POSTGREST_SCHEMA, BackendProbeIssue.NETWORK_ERROR, schema)
        }
        if (body.contains("PGRST106")) {
            return BackendProbeFailure(
                BackendProbeComponent.POSTGREST_SCHEMA,
                BackendProbeIssue.SCHEMA_NOT_EXPOSED,
                schema,
                status,
            )
        }
        // The probe table is intentionally absent. PostgREST reports PGRST205
        // after accepting the schema, which is a pass; a 2xx is also accepted
        // for compatible gateways that answer the probe differently.
        if (status in 200..299 || body.contains("PGRST205")) return null
        return httpFailure(BackendProbeComponent.POSTGREST_SCHEMA, schema)
    }

    private fun HttpResponse.httpFailureOrNull(component: BackendProbeComponent): BackendProbeFailure? {
        if (status != null && status in 200..299) return null
        return httpFailure(component)
    }

    private fun HttpResponse.httpFailure(
        component: BackendProbeComponent,
        schema: String? = null,
    ): BackendProbeFailure {
        val issue = when {
            status == null -> BackendProbeIssue.NETWORK_ERROR
            status in 300..399 -> BackendProbeIssue.REDIRECT
            else -> BackendProbeIssue.HTTP_STATUS
        }
        return BackendProbeFailure(component, issue, schema, status)
    }

    private fun get(url: String, headers: Map<String, String>): HttpResponse {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                useCaches = false
                headers.forEach(::setRequestProperty)
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val body = try {
                stream?.use(::readLimited).orEmpty()
            } catch (_: Exception) {
                ""
            }
            HttpResponse(status, body)
        } catch (_: Exception) {
            HttpResponse(null, "")
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun readLimited(stream: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (output.size() < MAX_BODY_BYTES) {
            val count = stream.read(buffer, 0, minOf(buffer.size, MAX_BODY_BYTES - output.size()))
            if (count <= 0) break
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private data class HttpResponse(val status: Int?, val body: String)

    private companion object {
        val SCHEMAS = listOf("core", "meds", "appointments", "info")
        const val SCHEMA_PROBE_TABLE = "__familycare_schema_probe__"
        const val DEFAULT_TIMEOUT_MS = 10_000
        const val MAX_BODY_BYTES = 4096
    }
}
