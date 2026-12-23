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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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
    INVALID_RESPONSE,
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
 * a deliberately nonexistent table with `Accept-Profile`: PGRST205 with 404
 * means the schema is exposed, while PGRST106 with 406 means it is not. A 2xx
 * is accepted only for the expected empty JSON array. Auth, JWKS and PowerSync
 * responses must also have their service-shaped JSON bodies; JWKS must contain
 * only public key material (no oct/k/d or RSA private fields). This avoids the
 * admin-only root OpenAPI route and reads no table rows. Response bodies are
 * capped and never logged or returned to the UI. A reachable service still does
 * not prove JWT audience, replication grants, Sync Streams, RLS, or an
 * authenticated sync round-trip.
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
        if (!auth.hasGoTrueHealthBody()) {
            return@withContext BackendProbeResult.Failed(
                listOf(auth.invalidResponse(BackendProbeComponent.AUTH)),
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
                    .jwksFailure()
            }
            val powerSyncCheck = async {
                get(config.powerSyncUrl.trimEnd('/') + "/probes/liveness", mapOf("Accept" to "application/json"))
                    .powerSyncFailure()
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
        val code = ERROR_CODE.find(body)?.value
        if (status == 406 && code == "PGRST106") {
            return BackendProbeFailure(
                BackendProbeComponent.POSTGREST_SCHEMA,
                BackendProbeIssue.SCHEMA_NOT_EXPOSED,
                schema,
                status,
            )
        }
        // The probe table is intentionally absent. PostgREST reports PGRST205
        // with 404 after accepting the schema. A compatible gateway may return
        // 2xx, but only an empty JSON array proves the expected query shape.
        if (status == 404 && code == "PGRST205") return null
        if (status in 200..299) {
            return if (hasEmptyJsonArrayBody()) {
                null
            } else {
                invalidResponse(BackendProbeComponent.POSTGREST_SCHEMA, schema)
            }
        }
        return httpFailure(BackendProbeComponent.POSTGREST_SCHEMA, schema)
    }

    private fun HttpResponse.jwksFailure(): BackendProbeFailure? {
        if (status != null && status in 200..299) {
            return if (hasNonEmptyJwksBody()) {
                null
            } else {
                invalidResponse(BackendProbeComponent.JWKS)
            }
        }
        return httpFailure(BackendProbeComponent.JWKS)
    }

    private fun HttpResponse.powerSyncFailure(): BackendProbeFailure? {
        if (status != null && status in 200..299) {
            return if (hasPowerSyncProbeStateBody()) {
                null
            } else {
                invalidResponse(BackendProbeComponent.POWERSYNC)
            }
        }
        return httpFailure(BackendProbeComponent.POWERSYNC)
    }

    private fun HttpResponse.invalidResponse(
        component: BackendProbeComponent,
        schema: String? = null,
    ): BackendProbeFailure = BackendProbeFailure(
        component,
        BackendProbeIssue.INVALID_RESPONSE,
        schema,
        status,
    )

    private fun HttpResponse.hasGoTrueHealthBody(): Boolean {
        val obj = jsonObject() ?: return false
        return obj.string("name") == "GoTrue" && !obj.string("version").isNullOrBlank()
    }

    private fun HttpResponse.hasNonEmptyJwksBody(): Boolean {
        val obj = jsonObject() ?: return false
        val keys = obj["keys"] as? JsonArray ?: return false
        if (keys.isEmpty()) return false
        return keys.all { key ->
            val jwk = key as? JsonObject
            val kty = jwk?.string("kty")
            jwk != null && !kty.isNullOrBlank() && kty != "oct" &&
                PRIVATE_JWK_FIELDS.none { jwk.containsKey(it) }
        }
    }

    private fun HttpResponse.hasPowerSyncProbeStateBody(): Boolean {
        val obj = jsonObject() ?: return false
        val started = obj["started"] as? JsonPrimitive ?: return false
        // JsonPrimitive.contentOrNull is also "true" for the JSON string
        // "true". Require a boolean literal, matching verify_setup.py.
        return !started.isString && (started.contentOrNull == "true" || started.contentOrNull == "false") &&
            !obj.string("touched_at").isNullOrBlank()
    }

    private fun HttpResponse.hasEmptyJsonArrayBody(): Boolean =
        (parseJson() as? JsonArray)?.isEmpty() == true

    private fun HttpResponse.jsonObject(): JsonObject? = parseJson() as? JsonObject

    private fun HttpResponse.parseJson() = runCatching {
        JSON.parseToJsonElement(body)
    }.getOrNull()

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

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
        val PRIVATE_JWK_FIELDS = setOf("k", "d", "p", "q", "dp", "dq", "qi", "oth")
        val JSON = Json { ignoreUnknownKeys = true }
        val ERROR_CODE = Regex("PGRST[0-9]+")
        const val SCHEMA_PROBE_TABLE = "__familycare_schema_probe__"
        const val DEFAULT_TIMEOUT_MS = 10_000
        const val MAX_BODY_BYTES = 4096
    }
}
