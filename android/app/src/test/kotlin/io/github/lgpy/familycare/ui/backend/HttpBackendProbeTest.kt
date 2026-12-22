package io.github.lgpy.familycare.ui.backend

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.lgpy.familycare.core.data.backend.BackendConfig
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpBackendProbeTest {

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val apiKey: String?,
        val acceptProfile: String?,
    )

    private lateinit var server: HttpServer
    private lateinit var executor: ExecutorService
    private val requests = Collections.synchronizedList(mutableListOf<RecordedRequest>())
    private var route: (HttpExchange) -> Unit = ::defaultRoute

    @Before
    fun startServer() {
        requests.clear()
        route = ::defaultRoute
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/") { exchange ->
            requests += RecordedRequest(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
                apiKey = exchange.requestHeaders.getFirst("apikey"),
                acceptProfile = exchange.requestHeaders.getFirst("Accept-Profile"),
            )
            route(exchange)
        }
        server.start()
    }

    @After
    fun stopServer() {
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun `all checks pass with GETs and four schema profiles`() = runTest {
        val result = probe().check(config())

        assertEquals(BackendProbeResult.Reachable, result)
        assertTrue(requests.all { it.method == "GET" })
        assertEquals(
            setOf("core", "meds", "appointments", "info"),
            requests.filter { it.path == SCHEMA_PROBE_PATH }.map { it.acceptProfile }.toSet(),
        )
        assertEquals(TEST_KEY, requests.single { it.path == "/auth/v1/health" }.apiKey)
        assertTrue(requests.filter { it.path == SCHEMA_PROBE_PATH }.all { it.apiKey == TEST_KEY })
        assertEquals(null, requests.single { it.path == "/auth/v1/.well-known/jwks.json" }.apiKey)
        assertEquals(null, requests.single { it.path == "/probes/liveness" }.apiKey)
        assertEquals(4, requests.count { it.path == SCHEMA_PROBE_PATH })
        assertTrue(requests.none { it.path == "/rest/v1/" })
    }

    @Test
    fun `PGRST106 identifies the exact missing schema`() = runTest {
        route = { exchange ->
            if (exchange.requestURI.path == SCHEMA_PROBE_PATH &&
                exchange.requestHeaders.getFirst("Accept-Profile") == "meds"
            ) {
                respond(exchange, 406, "{\"code\":\"PGRST106\",\"message\":\"Invalid schema\"}")
            } else {
                defaultRoute(exchange)
            }
        }

        val result = probe().check(config())

        val failure = (result as BackendProbeResult.Failed).failures.single()
        assertEquals(
            BackendProbeFailure(
                component = BackendProbeComponent.POSTGREST_SCHEMA,
                issue = BackendProbeIssue.SCHEMA_NOT_EXPOSED,
                schema = "meds",
                statusCode = 406,
            ),
            failure,
        )
    }

    @Test
    fun `JWKS failure is named without claiming audience was verified`() = runTest {
        route = { exchange ->
            if (exchange.requestURI.path == "/auth/v1/.well-known/jwks.json") {
                respond(exchange, 500, "unavailable")
            } else {
                defaultRoute(exchange)
            }
        }

        val result = probe().check(config())

        val failure = (result as BackendProbeResult.Failed).failures.single()
        assertEquals(BackendProbeComponent.JWKS, failure.component)
        assertEquals(BackendProbeIssue.HTTP_STATUS, failure.issue)
        assertEquals(500, failure.statusCode)
    }

    @Test
    fun `PowerSync liveness failure is named`() = runTest {
        route = { exchange ->
            if (exchange.requestURI.path == "/probes/liveness") {
                respond(exchange, 400, "not alive")
            } else {
                defaultRoute(exchange)
            }
        }

        val result = probe().check(config())

        val failure = (result as BackendProbeResult.Failed).failures.single()
        assertEquals(BackendProbeComponent.POWERSYNC, failure.component)
        assertEquals(BackendProbeIssue.HTTP_STATUS, failure.issue)
        assertEquals(400, failure.statusCode)
    }

    @Test
    fun `Auth redirect is not followed and the key is not forwarded`() = runTest {
        route = { exchange ->
            if (exchange.requestURI.path == "/auth/v1/health") {
                respond(exchange, 302, location = baseUrl() + "/stolen")
            } else {
                respond(exchange, 200, "{}")
            }
        }

        val result = probe().check(config())

        val failure = (result as BackendProbeResult.Failed).failures.single()
        assertEquals(BackendProbeComponent.AUTH, failure.component)
        assertEquals(BackendProbeIssue.REDIRECT, failure.issue)
        assertEquals(302, failure.statusCode)
        assertTrue(requests.none { it.path == "/stolen" })
        assertEquals(1, requests.size)
    }

    @Test
    fun `PowerSync redirect is not followed`() = runTest {
        route = { exchange ->
            when (exchange.requestURI.path) {
                "/probes/liveness" -> respond(exchange, 302, location = baseUrl() + "/redirected")
                "/redirected" -> respond(exchange, 200, "{}")
                else -> defaultRoute(exchange)
            }
        }

        val result = probe().check(config())

        val failure = (result as BackendProbeResult.Failed).failures.single()
        assertEquals(BackendProbeComponent.POWERSYNC, failure.component)
        assertEquals(BackendProbeIssue.REDIRECT, failure.issue)
        assertTrue(requests.none { it.path == "/redirected" })
    }

    @Test
    fun `Auth rejection keeps the legacy result and stops further probes`() = runTest {
        route = { exchange ->
            if (exchange.requestURI.path == "/auth/v1/health") {
                respond(exchange, 401, "{}")
            } else {
                defaultRoute(exchange)
            }
        }

        val result = probe().check(config())

        assertEquals(BackendProbeResult.InvalidKey, result)
        assertEquals(listOf("/auth/v1/health"), requests.map { it.path })
    }

    private fun probe() = HttpBackendProbe(timeoutMs = 2_000)

    private fun config() = BackendConfig(
        supabaseUrl = baseUrl(),
        supabasePublishableKey = TEST_KEY,
        powerSyncUrl = baseUrl(),
    )

    private fun baseUrl() = "http://127.0.0.1:${server.address.port}"

    private fun defaultRoute(exchange: HttpExchange) {
        when (exchange.requestURI.path) {
            "/auth/v1/health" -> respond(exchange, 200, "{}")
            SCHEMA_PROBE_PATH -> respond(exchange, 404, "{\"code\":\"PGRST205\",\"message\":\"probe table is absent\"}")
            "/auth/v1/.well-known/jwks.json" -> respond(exchange, 200, "{\"keys\":[]}")
            "/probes/liveness" -> respond(exchange, 200, "{}")
            else -> respond(exchange, 404, "{}")
        }
    }

    private fun respond(
        exchange: HttpExchange,
        status: Int,
        body: String = "{}",
        location: String? = null,
    ) {
        if (location != null) exchange.responseHeaders.add("Location", location)
        if (status in 300..399) {
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
            return
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private companion object {
        const val TEST_KEY = "sb_publishable_testtesttesttesttest"
        const val SCHEMA_PROBE_PATH = "/rest/v1/__familycare_schema_probe__"
    }
}
