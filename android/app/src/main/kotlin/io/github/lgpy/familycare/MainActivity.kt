package io.github.lgpy.familycare

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.reminders.ReminderContract
import io.github.lgpy.familycare.navigation.FamilyCareApp
import io.github.lgpy.familycare.ui.AuthGate
import io.github.lgpy.familycare.ui.OrderedPatientColors
import io.github.lgpy.familycare.ui.circle.CircleGate
import io.github.lgpy.familycare.ui.circle.RecordAppOpened
import io.github.lgpy.familycare.ui.profile.ProfileLanguageSync

/** Pending values are merged, rather than cleared by an unrelated intent. */
internal data class PendingIntents(
    val route: String? = null,
    val backendLink: String? = null,
)

internal fun mergePendingIntents(
    current: PendingIntents,
    route: String?,
    backendLink: String?,
): PendingIntents = current.copy(
    route = route ?: current.route,
    backendLink = backendLink ?: current.backendLink,
)

/**
 * Single-activity Compose host.
 */
class MainActivity : ComponentActivity() {

    /**
     * A route from a dose notification's content intent (M4), consumed once by
     * the navigation graph after the gates have been passed.
     */
    private var pendingRoute by mutableStateOf<String?>(null)
    private var pendingBackendLink by mutableStateOf<String?>(null)

    /**
     * Reads a Family Care link once and removes its data from the activity
     * intent. Other intents (including notification routes) are left alone.
     * The raw value is never logged; the parser treats it as untrusted input.
     */
    private fun consumeBackendLink(intent: Intent?): String? {
        val uri = intent?.data ?: return null
        if (uri.scheme?.equals("familycare", ignoreCase = true) != true) return null
        val raw = uri.toString()
        intent.data = null
        return raw
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingBackendLink = consumeBackendLink(intent)
        pendingRoute = intent?.getStringExtra(ReminderContract.EXTRA_ROUTE)

        // Health data must never show in the Recents thumbnail. Deliberately
        // not FLAG_SECURE: screenshots inside the app stay allowed.
        setRecentsScreenshotEnabled(false)

        // Edge-to-edge is enforced at targetSdk 36; declare it explicitly so
        // the system bar icons follow the theme (dark icons on light screens,
        // light icons in dark theme). Without this the icons stay white and
        // are invisible on the light background.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )

        setContent {
            FamilyCareTheme {
                // D12: the Supabase session comes first, then the care-circle
                // gate (M2). A signed-out user, or one who belongs to no
                // family, never sees app content.
                AuthGate(
                    activity = this@MainActivity,
                    pendingBackendLink = pendingBackendLink,
                    onBackendLinkConsumed = { pendingBackendLink = null },
                ) {
                    // D32: the patient palette needs the configured data layer,
                    // so compose it only inside the server/auth gates. This
                    // keeps a public first launch on the setup screen instead
                    // of requesting PatientRepository before a server exists.
                    OrderedPatientColors {
                        // D8: a new phone follows the account's language until
                        // the user chooses one here.
                        ProfileLanguageSync()
                        // D42: the circle sees which version this phone runs.
                        RecordAppOpened()
                        CircleGate {
                            FamilyCareApp(
                                initialRoute = pendingRoute,
                                onInitialRouteOpened = { pendingRoute = null },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val backendLink = consumeBackendLink(intent)
        setIntent(intent)
        val merged = mergePendingIntents(
            current = PendingIntents(pendingRoute, pendingBackendLink),
            route = intent.getStringExtra(ReminderContract.EXTRA_ROUTE),
            backendLink = backendLink,
        )
        pendingRoute = merged.route
        pendingBackendLink = merged.backendLink
    }
}
