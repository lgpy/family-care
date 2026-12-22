package io.github.lgpy.familycare.core.data.backend

import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val LINK_KEY = "sb_publishable_testtesttesttesttest"

class BackendConnectionLinkTest {

    private fun link(vararg values: Pair<String, String>): String =
        "familycare://connect?" + values.joinToString("&") { (name, value) ->
            name + "=" + URLEncoder.encode(value, "UTF-8")
        }

    private fun validValues(): Array<Pair<String, String>> = arrayOf(
        "supabase_url" to "https://abc.supabase.co",
        "supabase_key" to LINK_KEY,
        "powersync_url" to "https://abc.powersync.journeyapps.com",
    )

    @Test
    fun `a complete encoded link becomes a draft only`() {
        val result = BackendConnectionLinkParser.parse(link(*validValues()))
        assertTrue(result is BackendConnectionLink.Valid)
        val draft = (result as BackendConnectionLink.Valid).draft
        assertEquals("https://abc.supabase.co", draft.supabaseUrl)
        assertEquals(LINK_KEY, draft.supabasePublishableKey)
        assertEquals("https://abc.powersync.journeyapps.com", draft.powerSyncUrl)
        assertEquals("", draft.googleWebClientId)
    }

    @Test
    fun `the optional google client is carried when present`() {
        val result = BackendConnectionLinkParser.parse(
            link(*validValues(), "google_client_id" to "1234.apps.googleusercontent.com"),
        )
        assertTrue(result is BackendConnectionLink.Valid)
        assertEquals(
            "1234.apps.googleusercontent.com",
            (result as BackendConnectionLink.Valid).draft.googleWebClientId,
        )
    }

    @Test
    fun `no link is distinct from an invalid link`() {
        assertNull(BackendConnectionLinkParser.parse(null))
        assertTrue(BackendConnectionLinkParser.parse("familycare://connect") is BackendConnectionLink.Invalid)
    }

    @Test
    fun `wrong envelopes and malformed queries are rejected`() {
        val invalid = listOf(
            "https://connect?supabase_url=https%3A%2F%2Fabc.supabase.co",
            "familycare://other?" + link(*validValues()).substringAfter('?'),
            "familycare://connect?supabase_url=%ZZ",
            link(*validValues(), "unknown" to "value"),
            link(*validValues(), "supabase_url" to "https://duplicate.supabase.co"),
            "familycare://connect?" + "x".repeat(9000),
        )
        invalid.forEach { raw ->
            assertTrue("expected invalid: $raw", BackendConnectionLinkParser.parse(raw) is BackendConnectionLink.Invalid)
        }
    }

    @Test
    fun `non https urls and secret shaped keys never become valid drafts`() {
        val nonHttps = BackendConnectionLinkParser.parse(
            link(*validValues().map { if (it.first == "supabase_url") it.first to "http://abc.supabase.co" else it }.toTypedArray()),
        )
        assertTrue(nonHttps is BackendConnectionLink.Invalid)
        assertTrue((nonHttps as BackendConnectionLink.Invalid).errors.contains(BackendField.SUPABASE_URL))

        val secret = BackendConnectionLinkParser.parse(
            link(*validValues().map { if (it.first == "supabase_key") it.first to "sb_secret_testtesttesttesttest" else it }.toTypedArray()),
        )
        assertTrue(secret is BackendConnectionLink.Invalid)
        assertTrue((secret as BackendConnectionLink.Invalid).errors.contains(BackendField.SUPABASE_KEY))
    }

    @Test
    fun `an invalid google client is reported on its field`() {
        val result = BackendConnectionLinkParser.parse(
            link(*validValues(), "google_client_id" to "not-a-google-client"),
        )
        assertTrue(result is BackendConnectionLink.Invalid)
        assertTrue((result as BackendConnectionLink.Invalid).errors.contains(BackendField.GOOGLE_CLIENT_ID))
    }
}
