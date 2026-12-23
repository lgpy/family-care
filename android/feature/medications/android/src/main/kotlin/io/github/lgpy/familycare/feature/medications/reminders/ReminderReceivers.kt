package io.github.lgpy.familycare.feature.medications.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.sync.SyncService
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.GivenBy
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.domain.DoseSlot
import io.github.lgpy.familycare.feature.medications.domain.ReminderPlanning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

/**
 * The alarm fires: post the reminder for the group it carries.
 *
 * Uses `goAsync` and a short coroutine. Before posting it re-checks the local
 * dose log: a slot may have been confirmed while the alarm was pending (a
 * snoozed alarm in particular), and a reminder for a dose already given is
 * noise. A resolved signed-out session means no reminder; a session still
 * loading in a fresh process is awaited, and if it is unresolved the reminder is
 * posted from the intent. An unparsable intent is ignored and
 * never crashes the process.
 */
class DoseReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderContract.ACTION_REMIND) return
        val group = ReminderContract.groupFrom(intent) ?: return
        val patientName = ReminderContract.patientNameFrom(intent).orEmpty()
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = ScheduledRemindersStore(appContext)
                val koin = GlobalContext.getOrNull()
                // A fresh process starts with the session still loading: wait
                // for it (bounded). Still loading after that, or no Koin at
                // all, posts from the intent: the alarm was scheduled while
                // signed in and failing to remind is the worse error.
                val auth = if (koin == null) {
                    AuthState.Loading
                } else {
                    ReminderDecisions.resolveAuth(koin.get<AuthRepository>().state)
                }
                if (!ReminderDecisions.shouldPost(auth, alreadyConfirmed = null)) return@launch

                // Re-check the dose log; when it cannot be read in time the
                // reminder is posted anyway.
                val openSlots: List<DoseSlot>? = if (koin == null) {
                    null
                } else {
                    withTimeoutOrNull(DOSE_LOG_TIMEOUT_MILLIS) {
                        runCatching {
                            val entries = koin.get<DoseLogRepository>().observeEntries(
                                regimenIds = group.slots.map { it.regimenId },
                                from = group.scheduledLocal.toLocalDate(),
                                to = group.scheduledLocal.toLocalDate(),
                            ).first()
                            ReminderPlanning.openSlots(group.slots, entries)
                        }.getOrNull()
                    }
                }
                if (!ReminderDecisions.shouldPost(auth, openSlots?.isEmpty())) return@launch
                val openGroup = if (openSlots == null) group else group.copy(slots = openSlots)

                // The notification's large icon is a picture of this group's
                // pills (D33): load the looks here, on Dispatchers.IO, so the
                // builder never touches a repository on the main thread.
                val pillLooks = if (koin == null) {
                    emptyList()
                } else {
                    withTimeoutOrNull(DOSE_LOG_TIMEOUT_MILLIS) {
                        runCatching {
                            val medications = koin.get<MedicationRepository>()
                                .activeMedications
                                .first()
                                .associateBy { it.medication.id.value }
                            openGroup.slots.map { slot ->
                                medications[slot.medicationId.value]?.medication?.pillLook
                            }
                        }.getOrNull()
                    }.orEmpty()
                }

                ReminderNotifications.post(appContext, openGroup, patientName, store, pillLooks)
            } catch (_: Exception) {
                // A receiver must not crash the process; the next reschedule
                // remains the safety net.
            } finally {
                pending.finish()
            }
        }
    }
}

/** Bound for each local read of the alarm receiver, inside the `goAsync()` window. */
private const val DOSE_LOG_TIMEOUT_MILLIS = 2_000L

/**
 * "Given" on a missed-dose alert waits this long for a sync, then uses local
 * data. With the wait for the session it must stay under the 10 seconds a
 * notification button has.
 */
private const val GIVE_SYNC_TIMEOUT_MILLIS = 3_000L

/**
 * "Given ✓" and "Snooze 15 min" from the notification, without opening the app
 * (docs/ux/screens.md §2).
 *
 * **Given** confirms only the slots with no effective entry: a second entry for
 * one that someone else confirmed (possibly through sync) would read as a double
 * dose. With none left the notification is cancelled and nothing is written.
 * Otherwise the open slots are confirmed in one [io.github.lgpy.familycare.feature.medications.data.DoseLogRepository.confirm]
 * call, one entry per medication, and the notification is cleared **only if
 * that write succeeded** — a failed write leaves it showing.
 *
 * **Snooze**: local only. It schedules a one-off alarm-clock alarm 15 minutes
 * later and clears the current notification.
 *
 * A missed-dose alert (D37) uses the same two actions. Its "Given" syncs first:
 * the alert is about a dose someone else may have recorded in the meantime.
 */
class DoseActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != ReminderContract.ACTION_GIVE && action != ReminderContract.ACTION_SNOOZE) {
            return
        }
        val group = ReminderContract.groupFrom(intent) ?: return
        val patientName = ReminderContract.patientNameFrom(intent).orEmpty()
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val koin = GlobalContext.getOrNull()
                val store = ScheduledRemindersStore(appContext)
                val notice = ReminderContract.noticeFrom(intent)
                val id = io.github.lgpy.familycare.feature.medications.domain.ReminderIds
                    .requestCode(group.patientId, group.slots.minOf { it.instant })
                fun cancelNotification() = if (notice == null) {
                    ReminderNotifications.cancel(appContext, id, store)
                } else {
                    MissedDoseNotifications.cancel(appContext, notice.id, store)
                }

                when (action) {
                    ReminderContract.ACTION_GIVE -> {
                        // The notification goes only when the dose is on record:
                        // the write succeeded or the group was already
                        // confirmed. A failed write (viewer, medication gone,
                        // validation, database) or no Koin leaves it showing.
                        if (koin != null) {
                            // A cold process may still be loading the session
                            // the write needs: wait for it (bounded).
                            ReminderDecisions.resolveAuth(koin.get<AuthRepository>().state)
                            if (notice != null) {
                                koin.get<SyncService>().refresh(GIVE_SYNC_TIMEOUT_MILLIS)
                            }
                            val doseLog = koin.get<DoseLogRepository>()
                            val entries = doseLog.observeEntries(
                                regimenIds = group.slots.map { it.regimenId },
                                from = group.scheduledLocal.toLocalDate(),
                                to = group.scheduledLocal.toLocalDate(),
                            ).first()
                            val open = ReminderPlanning.openSlots(group.slots, entries)
                            val alreadyGiven = open.isEmpty()
                            val write = if (alreadyGiven) {
                                null
                            } else {
                                doseLog.confirm(group = group.copy(slots = open), givenBy = GivenBy.Me)
                            }
                            if (ReminderDecisions.shouldCancelAfterGive(alreadyGiven, write)) {
                                cancelNotification()
                            }
                        }
                    }

                    ReminderContract.ACTION_SNOOZE -> {
                        // Without the scheduler no snooze alarm exists, so the
                        // notification must stay rather than vanish.
                        if (koin != null) {
                            val scheduler = koin.get<DoseReminderScheduler>()
                            if (notice == null) {
                                scheduler.snooze(group, patientName)
                            } else {
                                scheduler.snoozeAlert(notice)
                            }
                            cancelNotification()
                        }
                    }
                }
            } catch (_: Exception) {
                // Never crash from a notification action.
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Every reschedule trigger that is a broadcast: boot, time/time-zone changes,
 * an app update and the daily safety alarm. The app's own data changes and app
 * start are handled by [ReminderSchedulerCoordinator].
 *
 * `LOCKED_BOOT_COMPLETED` is deliberately **not** handled: the encrypted
 * database and the Keystore key are not available before the first unlock, so a
 * reschedule there would fail; `BOOT_COMPLETED` follows the unlock. The reminder
 * alarms themselves survive a reboot? They do not, which is why this receiver
 * exists.
 */
class ReminderRescheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val koin = GlobalContext.getOrNull()
                if (koin != null) {
                    // reschedule() waits for a session that is still loading
                    // (fresh process), cancels everything only when it resolves
                    // to signed out, and changes nothing on a failed read.
                    koin.get<DoseReminderScheduler>().reschedule()
                }
            } catch (_: Exception) {
                // A crash here would lose the reschedule; the next trigger retries.
            } finally {
                pending.finish()
            }
        }
    }
}
