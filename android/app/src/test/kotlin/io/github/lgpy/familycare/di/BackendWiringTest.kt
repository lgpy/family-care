package io.github.lgpy.familycare.di

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Regression guards for failures that only appear when Android builds the real graph. */
class BackendWiringTest {

    @Test
    fun `setup collaborators are registered by the types their consumers request`() {
        val module = source("app/src/main/kotlin/io/github/lgpy/familycare/di/AppModule.kt")

        assertTrue(
            "BackendSettings must have a Koin definition before Application.onCreate requests it",
            Regex("""single\s*\{\s*BackendSettings\s*\(""").containsMatchIn(module),
        )
        assertTrue(
            "BackendSetupViewModel requests BackendProbe, not only its concrete implementation",
            Regex("""single\s*<\s*BackendProbe\s*>\s*\{\s*HttpBackendProbe\s*\(\s*\)""")
                .containsMatchIn(module),
        )
    }

    @Test
    fun `patient colors are composed inside the server gate`() {
        val activity = source("app/src/main/kotlin/io/github/lgpy/familycare/MainActivity.kt")
        val gate = activity.indexOf("AuthGate(")
        val palette = activity.indexOf("OrderedPatientColors {")

        assertTrue("MainActivity must contain the AuthGate", gate >= 0)
        assertTrue("MainActivity must contain the patient palette", palette >= 0)
        assertTrue(
            "OrderedPatientColors requests PatientRepository and must not run before a server exists",
            palette > gate,
        )
    }

    @Test
    fun `warm link consumption latches the change screen before clearing the pending link`() {
        val gate = source("app/src/main/kotlin/io/github/lgpy/familycare/ui/AuthGate.kt")
        val callback = gate.indexOf("onConnectionLinkConsumed = {")
        val latch = gate.indexOf("changingServer = true", callback)
        val clear = gate.indexOf("onBackendLinkConsumed()", callback)

        assertTrue("AuthContent must consume the link with a state-latching callback", callback >= 0)
        assertTrue("changingServer must be latched inside that callback", latch > callback)
        assertTrue("the pending link must be cleared only after the latch", clear > latch)
        val parentEffect = Regex("""(?m)^\s*LaunchedEffect\(connectionLink\)""")
        assertTrue(
            "a parent LaunchedEffect(connectionLink) can be cancelled by the child's consumption",
            !parentEffect.containsMatchIn(gate),
        )
    }

    @Test
    fun `server restart is owned by the process observer rather than a disposable screen`() {
        val application = source("app/src/main/kotlin/io/github/lgpy/familycare/FamilyCareApplication.kt")
        val screen = source("app/src/main/kotlin/io/github/lgpy/familycare/ui/backend/BackendSetupScreen.kt")

        assertTrue(
            "Application must request a restart when the configured server changes",
            Regex("onServerChanged\\s*=\\s*\\{\\s*RestartApp\\.restart").containsMatchIn(application),
        )
        assertTrue(
            "The setup screen must not be the sole owner of the restart",
            !screen.contains("RestartApp.restart("),
        )
        assertTrue(
            "Runtime success is latched only after initialization",
            application.indexOf("started = true") > application.indexOf("koin.get<PatientExporter>()"),
        )
    }

    @Test
    fun `cleartext defaults off with documented local exceptions`() {
        val file = File(androidRoot(), "app/src/main/res/xml/network_security_config.xml")
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val base = document.getElementsByTagName("base-config").item(0) as Element
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"))

        val domains = document.getElementsByTagName("domain")
        val hosts = (0 until domains.length).map { index ->
            val domain = domains.item(index) as Element
            assertEquals("true", domain.parentNode.let { (it as Element).getAttribute("cleartextTrafficPermitted") })
            assertEquals("false", domain.getAttribute("includeSubdomains"))
            domain.textContent.trim()
        }.toSet()
        assertTrue(hosts.containsAll(setOf("localhost", "127.0.0.1")))
        // 10.0.2.2 is intentionally retained for the shared public-APK
        // emulator workflow. This XML list is not a device-attestation
        // boundary; BackendConfigRules performs the runtime emulator gate.
        // Do not turn this test into an assertion that XML proves device type.
    }

    private fun source(relative: String): String = File(androidRoot(), relative).readText()

    private fun androidRoot(): File {
        var directory: File? = File("").absoluteFile
        while (directory != null && !File(directory, "settings.gradle.kts").exists()) {
            directory = directory.parentFile
        }
        return requireNotNull(directory) { "android/ root (settings.gradle.kts) not found" }
    }
}
