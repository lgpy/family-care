package io.github.lgpy.familycare

import org.junit.Assert.assertEquals
import org.junit.Test

class PendingIntentsTest {

    @Test
    fun `a notification does not erase an unconsumed connection link`() {
        val current = PendingIntents(route = null, backendLink = "familycare://connect?draft")
        val merged = mergePendingIntents(current, route = "dose/42", backendLink = null)
        assertEquals("dose/42", merged.route)
        assertEquals("familycare://connect?draft", merged.backendLink)
    }

    @Test
    fun `a connection link does not erase an unconsumed notification route`() {
        val current = PendingIntents(route = "dose/42", backendLink = null)
        val merged = mergePendingIntents(current, route = null, backendLink = "familycare://connect?draft")
        assertEquals("dose/42", merged.route)
        assertEquals("familycare://connect?draft", merged.backendLink)
    }

    @Test
    fun `new values replace only their own pending slot`() {
        val current = PendingIntents(route = "old", backendLink = "old-link")
        val merged = mergePendingIntents(current, route = "new", backendLink = "new-link")
        assertEquals(PendingIntents(route = "new", backendLink = "new-link"), merged)
    }
}
