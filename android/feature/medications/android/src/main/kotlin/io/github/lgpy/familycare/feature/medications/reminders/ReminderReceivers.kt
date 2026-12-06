package io.github.lgpy.familycare.feature.medications.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.auth.settledState
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.domain.ReminderPlanning
import io.github.lgpy.familycare.feature.medications.domain.TimeSlotGroup
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

/**
 * The alarm fires: post the reminder for the group it carries.
 *
 * Uses `goAsync` and a short coroutine. The alarm often starts the process, so
 * the receiver first waits for the stored session ([settledState]) instead of
 * reading the state at once, which in a new process is still Loading.
 *
 * The rule is **remind unless there is a known reason not to**: a reminder for
 * a dose already given is noise, a dose nobody is reminded of is harm.
 *
 * - Signed out: no reminder.
 * - Every slot already has an entry in the local dose log (confirmed while the
 *   alarm was pending, a snoozed alarm in particular): no reminder. A partly
 *   confirmed group still reminds for the open ones.
 * - Anything else posts, including a session that is still not known after the
 *   wait and a dose log that cannot be read in time. The alarm exists only
 *   because a signed-in caregiver scheduled it, and signing out cancels it.
 *
 * An unparsable intent is ignored and never crashes the process.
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
                val koin = GlobalContext.getOrNull() ?: return@launch
                val auth = koin.get<AuthRepository>().settledState()
                if (auth is AuthState.SignedOut) return@launch

                // Local reads, and only worth making for a known session: the
                // repositories show nothing to anyone else.
                val checks = if (auth is AuthState.SignedIn) {
                    withTimeoutOrNull(DATA_WAIT) { readChecks(koin.get(), koin.get(), group) }
                } else {
                    null
                }
                if (checks != null && !checks.hasOpenSlot) return@launch

                ReminderNotifications.post(
                    appContext,
                    group,
                    patientName,
                    store,
                    checks?.pillLooks.orEmpty(),
                )
            } catch (_: Exception) {
                // A receiver must not crash the process; the next reschedule and
                // the server escalation remain the safety nets.
            } finally {
                pending.finish()
            }
        }
    }

    /** What the local database says about [group]; null when it cannot be read. */
    private suspend fun readChecks(
        doseLog: DoseLogRepository,
        medicationRepository: MedicationRepository,
        group: TimeSlotGroup,
    ): Checks? = try {
        val entries = doseLog.observeEntries(
            regimenIds = group.slots.map { it.regimenId },
            from = group.scheduledLocal.toLocalDate(),
            to = group.scheduledLocal.toLocalDate(),
        ).first()
        // The notification's large icon is a picture of this group's pills
        // (D33): load the looks here, on Dispatchers.IO, so the builder never
        // touches a repository on the main thread.
        val medications = medicationRepository.activeMedications
            .first()
            .associateBy { it.medication.id.value }
        Checks(
            hasOpenSlot = ReminderPlanning.openSlots(group.slots, entries).isNotEmpty(),
            pillLooks = group.slots.map { slot ->
                medications[slot.medicationId.value]?.medication?.pillLook
            },
        )
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }

    private class Checks(val hasOpenSlot: Boolean, val pillLooks: List<PillLook?>)

    private companion object {
        /**
         * With the session wait this stays inside a broadcast receiver's
         * 10-second limit.
         */
        val DATA_WAIT = 3.seconds
    }
}

/**
 * "Given ✓" and "Snooze 15 min" from the notification, without opening the app
 * (docs/ux/screens.md §2).
 *
 * **Given**: confirms exactly the slots of the group with no effective entry
 * (some may have been confirmed in the app or by someone else through sync; a
 * second entry for them would read as a double dose), in one
 * [io.github.lgpy.familycare.feature.medications.data.DoseLogRepository.confirm]
 * call, one entry per medication. When every slot already has an entry nothing
 * is written. The notification is cancelled only after a successful write or
 * when every slot was already confirmed; if the write cannot happen (no Koin
 * container, not signed in, or it fails) the notification stays. The session is
 * awaited ([settledState]), so a tap that starts the process is not lost.
 *
 * **Snooze**: local only. It schedules a one-off alarm-clock alarm 15 minutes
 * later and clears the current notification; it never delays server escalation
 * (docs/domain/care-circle.md).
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
                val id = io.github.lgpy.familycare.feature.medications.domain.ReminderIds
                    .requestCode(group.patientId, group.slots.minOf { it.instant })

                when (action) {
                    ReminderContract.ACTION_GIVE -> {
                        if (koin == null) return@launch
                        // The tap may have started the process: wait for the
                        // stored session rather than reading the state at once.
                        val signedIn = koin.get<AuthRepository>().settledState() is AuthState.SignedIn
                        if (!signedIn) return@launch
                        val doseLog = koin.get<io.github.lgpy.familycare.feature.medications.data.DoseLogRepository>()
                        val entries = doseLog.observeEntries(
                            regimenIds = group.slots.map { it.regimenId },
                            from = group.scheduledLocal.toLocalDate(),
                            to = group.scheduledLocal.toLocalDate(),
                        ).first()
                        val open = io.github.lgpy.familycare.feature.medications.domain.ReminderPlanning
                            .openSlots(group.slots, entries)
                        if (open.isNotEmpty()) {
                            val result = doseLog.confirm(
                                group = group.copy(slots = open),
                                givenBy = io.github.lgpy.familycare.feature.medications.data.GivenBy.Me,
                            )
                            if (result !is io.github.lgpy.familycare.feature.medications.data.MedsResult.Success<*>) {
                                return@launch
                            }
                        }
                        ReminderNotifications.cancel(appContext, id, store)
                    }

                    ReminderContract.ACTION_SNOOZE -> {
                        if (koin != null) {
                            val scheduler = koin.get<DoseReminderScheduler>()
                            scheduler.snooze(group, patientName)
                        }
                        ReminderNotifications.cancel(appContext, id, store)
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
                    // Signed out? reschedule() computes a null plan and cancels
                    // everything, which is exactly what should happen. A session
                    // that is not read yet changes nothing.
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
