package io.github.lgpy.familycare.core.domain.circle

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppVersionRulesTest {

    private val today = LocalDate.of(2026, 12, 28)

    private fun phone(id: String, code: Int, openedDaysAgo: Long = 0, userId: String = "rui") =
        AppInstall(id, userId, code, "0.$code.0", today.minusDays(openedDaysAgo))

    @Test
    fun `someone whose phones never reported has no version`() {
        assertNull(AppVersionRules.furthestBehind(listOf(phone("a", 15, userId = "ana")), "rui", today))
    }

    @Test
    fun `an old phone still in use is not hidden by a newer one`() {
        val old = phone("old", 15, openedDaysAgo = 30)
        assertEquals(old, AppVersionRules.furthestBehind(listOf(phone("new", 16), old), "rui", today))
    }

    @Test
    fun `an old phone put away no longer counts`() {
        val new = phone("new", 16)
        assertEquals(new, AppVersionRules.furthestBehind(listOf(phone("old", 15, 31), new), "rui", today))
    }

    @Test
    fun `when no phone was opened lately the last one counts`() {
        val last = phone("last", 16, openedDaysAgo = 40)
        assertEquals(last, AppVersionRules.furthestBehind(listOf(phone("older", 15, 90), last), "rui", today))
    }

    @Test
    fun `a phone needs an update when anyone in the circle runs a newer version`() {
        val old = phone("old", 15)
        val new = phone("new", 16, userId = "ana")
        assertTrue(AppVersionRules.needsUpdate(old, listOf(old, new)))
        assertFalse(AppVersionRules.needsUpdate(new, listOf(old, new)))
        assertFalse(AppVersionRules.needsUpdate(old, listOf(old)))
    }
}