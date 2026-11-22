package io.github.lgpy.familycare.feature.medications

import io.github.lgpy.familycare.feature.medications.reminders.shouldOfferReminderPrompt
import io.github.lgpy.familycare.feature.medications.reminders.shouldOpenNotificationSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderPromptDecisionsTest {

    @Test
    fun settingsOpenOnlyWhenDeniedAndTheSystemStayedSilent() {
        // granted, before, after, expected
        val rows = listOf<List<Boolean>>(
            listOf(true, false, false, false),
            listOf(true, false, true, false),
            listOf(true, true, false, false),
            listOf(true, true, true, false),
            listOf(false, false, false, true), // permanently denied
            listOf(false, false, true, false), // first refusal
            listOf(false, true, false, false), // second refusal
            listOf(false, true, true, false),
        )
        rows.forEach { (g, b, a, e) ->
            assertEquals("granted=$g before=$b after=$a", e, shouldOpenNotificationSettings(g, b, a))
        }
    }

    @Test
    fun promptIsOfferedOnlyToARemindableMemberNotYetOfferedWithNoFormOpen() {
        // The one row that offers.
        assertEquals(true, shouldOfferReminderPrompt(true, true, false, false))
        // Each condition alone blocks it.
        assertEquals("no medicine", false, shouldOfferReminderPrompt(false, true, false, false))
        assertEquals("viewer", false, shouldOfferReminderPrompt(true, false, false, false))
        assertEquals("already offered", false, shouldOfferReminderPrompt(true, true, true, false))
        assertEquals("form open", false, shouldOfferReminderPrompt(true, true, false, true))
    }
}
