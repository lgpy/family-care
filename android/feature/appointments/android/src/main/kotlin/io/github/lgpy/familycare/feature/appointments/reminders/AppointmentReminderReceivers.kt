package io.github.lgpy.familycare.feature.appointments.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.auth.settledState
import io.github.lgpy.familycare.core.domain.auth.AuthState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

/**
 * The alarm fires: post the reminder it carries.
 *
 * The plans are computed when the alarms are scheduled, so this needs no
 * database read: the intent already holds the localized text and the route.
 * Signed out means no reminder. The alarm often starts the process, so the
 * receiver waits for the stored session instead of reading the state at once;
 * if the session still is not known it reminds, because the alarm exists only
 * when a signed-in caregiver scheduled it and signing out cancels it. An
 * unparsable intent is ignored and never crashes the process.
 */
class AppointmentReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AppointmentReminderContract.ACTION_REMIND) return
        val content = AppointmentReminderContract.contentFrom(intent) ?: return
        val id = AppointmentReminderContract.notificationIdFrom(intent) ?: return
        val koin = GlobalContext.getOrNull() ?: return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val auth = koin.get<AuthRepository>().settledState()
                if (auth is AuthState.SignedOut) return@launch

                AppointmentReminderNotifications.post(appContext, content, id)
                AppointmentRemindersStore(appContext).addPosted(id)
            } catch (_: Exception) {
                // A receiver must not crash the process.
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Every reschedule trigger that is a broadcast: boot, time/time-zone changes,
 * an app update and the daily safety alarm. The app's own data changes and app
 * start are handled by [AppointmentReminderCoordinator].
 *
 * `LOCKED_BOOT_COMPLETED` is deliberately **not** handled: the encrypted
 * database and the Keystore key are not available before the first unlock, so a
 * reschedule there would fail; `BOOT_COMPLETED` follows the unlock. The alarms
 * themselves do not survive a reboot, which is why this receiver exists.
 */
class AppointmentRescheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val koin = GlobalContext.getOrNull()
                if (koin != null) {
                    // Signed out? reschedule() computes a null plan and cancels
                    // everything, which is exactly what should happen. A session
                    // that is not read yet changes nothing.
                    koin.get<AppointmentReminderScheduler>().reschedule()
                }
            } catch (_: Exception) {
                // A crash here would lose the reschedule; the next trigger retries.
            } finally {
                pending.finish()
            }
        }
    }
}
