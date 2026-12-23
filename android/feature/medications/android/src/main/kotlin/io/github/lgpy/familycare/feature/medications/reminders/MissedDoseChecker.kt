package io.github.lgpy.familycare.feature.medications.reminders

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.sync.SyncService
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.feature.medications.domain.ReminderIds
import io.github.lgpy.familycare.feature.medications.domain.TimeSlotGroup
import io.github.lgpy.familycare.feature.medications.reminders.ReminderDecisions.AlertOutcome
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

/** What a missed-dose notification shows; [primaryName] is who was reminded, if known. */
data class MissedDoseNotice(
    val group: TimeSlotGroup,
    val patientName: String,
    val primaryName: String?,
) {
    /** The alarm, notification and store id. */
    val id: Int = ReminderIds.alertCode(group.patientId, group.slots.minOf { it.instant })
}

/**
 * Decides, on this phone, whether a dose someone else was reminded of was missed
 * (D37). There is no server push: the alarm wakes the phone after the escalation
 * delay, this syncs, and then
 *
 * - the dose is on record, or no longer concerns this phone: nothing is shown;
 * - it is still unconfirmed after a complete sync: "not confirmed";
 * - the sync did not complete: "couldn't check", and [MissedDoseRecheckJob] looks
 *   again as soon as there is a network. Silence would look like "all is well".
 */
class MissedDoseChecker(
    private val context: Context,
    private val scheduler: DoseReminderScheduler,
    private val syncService: SyncService,
    private val authRepository: AuthRepository,
    private val store: ScheduledRemindersStore,
) {

    /** The alarm for [notice] fired. [again] is a snoozed alert, which may repeat. */
    suspend fun check(notice: MissedDoseNotice, again: Boolean) {
        // A reschedule during the check can fire a second alarm for the same dose.
        if (!inProgress.add(notice.id)) return
        try {
            if (!again && notice.id in store.handledAlerts()) return
            val auth = ReminderDecisions.resolveAuth(authRepository.state)
            val synced = auth is AuthState.SignedIn && syncService.refresh(SYNC_TIMEOUT_MILLIS)
            val open = scheduler.dueAlerts()
            val current = open?.firstOrNull { it.id == notice.id }
            apply(
                notice = current ?: notice,
                outcome = ReminderDecisions.alertOutcome(auth, synced, open?.let { current != null }),
            )
            // Last, so a process killed during the check is asked again.
            store.addHandledAlert(notice.id)
        } finally {
            inProgress.remove(notice.id)
        }
    }

    /** Checks every "couldn't check" alert again; true when none is left. */
    suspend fun recheckUnsure(): Boolean {
        val unsure = store.unsureAlerts()
        if (unsure.isEmpty()) return true
        val auth = ReminderDecisions.resolveAuth(authRepository.state)
        val synced = auth is AuthState.SignedIn && syncService.refresh(SYNC_TIMEOUT_MILLIS)
        val open = scheduler.dueAlerts() ?: return false
        unsure.forEach { id ->
            val notice = open.firstOrNull { it.id == id }
            if (notice == null) {
                MissedDoseNotifications.cancel(context, id, store)
            } else {
                apply(notice, ReminderDecisions.alertOutcome(auth, synced, stillOpen = true))
            }
        }
        return store.unsureAlerts().isEmpty()
    }

    private fun apply(notice: MissedDoseNotice, outcome: AlertOutcome) {
        when (outcome) {
            AlertOutcome.NOTHING -> MissedDoseNotifications.cancel(context, notice.id, store)
            AlertOutcome.NOT_CONFIRMED -> MissedDoseNotifications.post(context, notice, store, sure = true)
            AlertOutcome.COULD_NOT_CHECK -> {
                MissedDoseNotifications.post(context, notice, store, sure = false)
                MissedDoseRecheckJob.schedule(context)
            }
        }
    }

    private companion object {
        /**
         * Long enough for the network to come up after deep sleep and for a
         * retry, well inside the time a background broadcast may take.
         */
        const val SYNC_TIMEOUT_MILLIS = 15_000L

        val inProgress: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    }
}

/** The missed-dose alarm, and "Check again" on a "couldn't check" alert. */
class MissedDoseReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == ReminderContract.ACTION_CHECK_AGAIN) {
            // A notification button has 10 seconds before Android reports the
            // app as not responding, less than a sync may take.
            MissedDoseRecheckJob.restart(context)
            return
        }
        if (action != ReminderContract.ACTION_ALERT) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val checker = GlobalContext.getOrNull()?.get<MissedDoseChecker>() ?: return@launch
                val notice = ReminderContract.noticeFrom(intent) ?: return@launch
                checker.check(notice, again = intent.getBooleanExtra(ReminderContract.EXTRA_AGAIN, false))
            } catch (_: Exception) {
                // Never crash from a broadcast. The alert is not marked as
                // handled, so the next reschedule asks again.
            } finally {
                pending.finish()
            }
        }
    }
}

/** Repeats the check once the phone has a network, until every alert is settled. */
class MissedDoseRecheckJob : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            val done = try {
                GlobalContext.getOrNull()?.get<MissedDoseChecker>()?.recheckUnsure() ?: true
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                false
            }
            jobFinished(params, !done)
        }
        return true
    }

    /** The network went away again: retry when it is back. */
    override fun onStopJob(params: JobParameters): Boolean = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 0x4643
        private const val RETRY_MILLIS = 30_000L

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            // Replacing a job that is running would stop it; it retries by itself.
            if (jobs.getPendingJob(JOB_ID) == null) restart(context)
        }

        /** Checks now instead of at the next retry, or as soon as there is a network. */
        fun restart(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            fun job(expedited: Boolean) =
                JobInfo.Builder(JOB_ID, ComponentName(context, MissedDoseRecheckJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setBackoffCriteria(RETRY_MILLIS, JobInfo.BACKOFF_POLICY_LINEAR)
                    .setExpedited(expedited)
                    .build()
            // Expedited jobs have a quota; an ordinary one still runs, later.
            if (jobs.schedule(job(expedited = true)) != JobScheduler.RESULT_SUCCESS) {
                jobs.schedule(job(expedited = false))
            }
        }
    }
}