package io.github.lgpy.familycare.feature.medications.reminders

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.auth.settledState
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.feature.medications.data.DoseLogRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.domain.ReminderGroup
import io.github.lgpy.familycare.feature.medications.domain.ReminderIds
import io.github.lgpy.familycare.feature.medications.domain.ReminderPlanning
import io.github.lgpy.familycare.feature.medications.domain.ReminderSource
import io.github.lgpy.familycare.feature.medications.domain.TimeSlotGroup
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * The device's dose-reminder scheduler (D4, D19, D25).
 *
 * One alarm-clock alarm per planned time-slot group
 * (`ReminderPlanning.plan`), so the status bar shows the alarm icon and phone
 * makers are least willing to defer it. Every pass:
 *
 * 1. recomputes the plan from the local database (routing, confirmations, the
 *    next 48 h);
 * 2. cancels alarms the previous pass scheduled that are no longer wanted;
 * 3. schedules the new ones, replacing same-identity alarms;
 * 4. cancels notifications whose group is gone (confirmed by sync or removed);
 * 5. records the next alarm time for the health check.
 *
 * **Signed out, or no circle/role**: the plan is null and everything is
 * cancelled. A receiver must never crash in that state.
 *
 * **Not known yet**: a pass in a process that has just started may run before
 * the stored session is read. It waits for it ([settledState]); if the session
 * still is not known, or the local data cannot be read, the pass changes
 * nothing. Only a session that has really ended cancels alarms: an alarm
 * cancelled by mistake is a dose nobody is reminded of.
 *
 * **Exactness**: [AlarmManager.setAlarmClock] is used when
 * `canScheduleExactAlarms()` allows it (D25: `USE_EXACT_ALARM`, granted at
 * install for a sideloaded reminder app). When a system build refuses it, an
 * inexact `setAndAllowWhileIdle` fallback still reminds, and the health check
 * reports the problem.
 */
class DoseReminderScheduler(
    private val context: Context,
    private val medicationRepository: MedicationRepository,
    private val doseLogRepository: DoseLogRepository,
    private val patientRepository: PatientRepository,
    private val careCircleRepository: CareCircleRepository,
    private val authRepository: AuthRepository,
    private val store: ScheduledRemindersStore,
    private val alarmManager: AlarmManager,
    private val now: () -> Instant = { Instant.now() },
) {

    private val applicationContext: Context = context.applicationContext

    /**
     * The current plan, or null when signed out / not in a circle. Reads the
     * same flows the screens do, so a reminder cannot point at data the user
     * cannot see.
     */
    suspend fun currentPlan(): List<ReminderGroup>? {
        val inputs = loadInputs(authRepository.settledState()) ?: return null
        return ReminderPlanning.plan(
            now = inputs.now,
            sources = inputs.sources,
            patients = inputs.patients,
            entries = inputs.entries,
            myUserId = inputs.userId,
            myRole = inputs.role,
        )
    }

    private class PlanInputs(
        val now: Instant,
        val userId: String,
        val role: io.github.lgpy.familycare.core.domain.circle.MemberRole,
        val sources: List<ReminderSource>,
        val patients: Map<io.github.lgpy.familycare.core.domain.circle.PatientId,
            io.github.lgpy.familycare.core.domain.circle.Patient>,
        val entries: List<io.github.lgpy.familycare.feature.medications.domain.DoseLogEntry>,
    )

    private suspend fun loadInputs(auth: AuthState): PlanInputs? {
        if (auth !is AuthState.SignedIn) return null
        val role = careCircleRepository.myRole.first() ?: return null

        val medications = medicationRepository.activeMedications.first()
        val patients = patientRepository.patients.first().associateBy { it.id }
        val sources = medications.map {
            ReminderSource(medication = it.medication, regimens = it.regimens)
        }
        val regimenIds = medications.flatMap { it.regimens }.map { it.id }
        val nowInstant = now()
        val today = nowInstant.atZone(ZoneId.systemDefault()).toLocalDate()
        val entries = if (regimenIds.isEmpty()) {
            emptyList()
        } else {
            // Wide enough for a 48 h horizon even when the regimen's zone
            // differs from the phone's, and for the longest missed window
            // (24 h back); observeEntries works on local dates.
            doseLogRepository.observeEntries(
                regimenIds = regimenIds,
                from = today.minusDays(2),
                to = today.plusDays(4),
            ).first()
        }
        return PlanInputs(nowInstant, auth.userId, role, sources, patients, entries)
    }

    /** Recomputes the plan and rewrites the alarms and shown notifications. */
    suspend fun reschedule() {
        // The session is not known yet: leave every alarm and notification as
        // it is. The coordinator runs another pass when the state settles.
        val auth = authRepository.settledState()
        if (auth is AuthState.Loading) return

        // A null plan means "signed out, or no role in a circle" and cancels
        // everything. A failure to read the data or to plan is not that: the
        // pass ends here and the alarms already set stay.
        val inputs: PlanInputs?
        val plan: List<ReminderGroup>?
        try {
            inputs = loadInputs(auth)
            plan = inputs?.let {
                ReminderPlanning.plan(
                    now = it.now,
                    sources = it.sources,
                    patients = it.patients,
                    entries = it.entries,
                    myUserId = it.userId,
                    myRole = it.role,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return
        }
        // Groups already due whose reminder must stand: a dose slot is still
        // unconfirmed and the patient's missed window has not ended. If working
        // that out fails (null), posted notifications and snooze alarms are left
        // as they are on this pass; future alarms are still scheduled.
        val open: List<ReminderGroup>? = if (inputs == null || plan == null) {
            emptyList()
        } else {
            runCatching {
                ReminderPlanning.openGroups(
                    now = inputs.now,
                    sources = inputs.sources,
                    patients = inputs.patients,
                    entries = inputs.entries,
                    myUserId = inputs.userId,
                    myRole = inputs.role,
                )
            }.getOrNull()
        }
        val previous = store.scheduled()
        val planned = plan.orEmpty()
        val plannedIds = planned.map { ReminderIds.requestCode(it) }.toSet()
        val keptIds: Set<Int>? = open?.let { plannedIds + it.map { group -> ReminderIds.requestCode(group) } }
        val names = runCatching {
            patientRepository.patients.first().associate { it.id to it.displayName }
        }.getOrDefault(emptyMap())

        // Alarms that are no longer part of the plan.
        (previous - plannedIds).forEach { cancelAlarm(it) }
        // Snooze alarms follow the notification rule: they stand while the
        // group is open.
        if (keptIds != null) {
            store.snoozes().filterNot { it.groupCode in keptIds }.forEach {
                cancelAlarm(it.requestCode)
                store.removeSnooze(it.requestCode)
            }
        }
        // Notifications whose group is closed: every slot confirmed (synced or
        // here), the medication/patient went away, this user is no longer
        // reminded, the missed window ended, or the phone is signed out. A
        // group that is due but still open keeps its notification.
        if (keptIds != null) {
            store.posted().filterNot { it in keptIds }.forEach { cancelNotification(it) }
        }

        if (plan == null) {
            store.replaceScheduled(emptySet())
            store.setNextAlarmAt(null)
            return
        }

        ensureChannel()

        planned.forEach { group ->
            scheduleGroup(group, names[group.patientId].orEmpty())
        }
        store.replaceScheduled(plannedIds)
        store.setNextAlarmAt(planned.firstOrNull()?.instant?.toEpochMilli())
        scheduleDailySafety()
    }

    /** Schedules a one-off reminder [minutes] after [now] (local snooze, D26). */
    fun snooze(group: TimeSlotGroup, patientName: String, minutes: Long = SNOOZE_MINUTES) {
        val triggerAt = now().plusSeconds(minutes * 60L)
        val groupCode = ReminderIds.requestCode(group.patientId, group.instantOfGroup())
        val requestCode = snoozeRequestCode(groupCode, triggerAt)
        store.addSnooze(groupCode, requestCode)
        schedule(
            requestCode = requestCode,
            triggerAtMillis = triggerAt.toEpochMilli(),
            intent = alarmIntent(group, patientName, requestCode),
        )
    }

    /** Cancels every alarm and posted reminder, e.g. on sign-out. */
    suspend fun cancelAll() {
        store.scheduled().forEach { cancelAlarm(it) }
        store.snoozes().forEach {
            cancelAlarm(it.requestCode)
            store.removeSnooze(it.requestCode)
        }
        store.posted().forEach { cancelNotification(it) }
        store.replaceScheduled(emptySet())
        store.setNextAlarmAt(null)
    }

    private fun scheduleGroup(group: ReminderGroup, patientName: String) {
        val timeSlotGroup = TimeSlotGroup(
            patientId = group.patientId,
            scheduledLocal = group.scheduledLocal,
            slots = group.slots,
        )
        val requestCode = ReminderIds.requestCode(group)
        schedule(
            requestCode = requestCode,
            triggerAtMillis = group.instant.toEpochMilli(),
            intent = alarmIntent(timeSlotGroup, patientName, requestCode),
        )
    }

    private fun schedule(requestCode: Int, triggerAtMillis: Long, intent: Intent) {
        val operation = alarmPendingIntent(intent, requestCode)
        val exactAllowed =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (exactAllowed) {
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent(intent, requestCode)),
                operation,
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                operation,
            )
        }
    }

    private fun alarmIntent(
        group: TimeSlotGroup,
        patientName: String,
        requestCode: Int,
    ): Intent = Intent(applicationContext, DoseReminderReceiver::class.java)
        .setAction(ReminderContract.ACTION_REMIND)
        .setData(Uri.parse("familycare://dose-reminder/$requestCode"))
        .also { ReminderContract.putGroup(it, group, patientName) }

    private fun alarmPendingIntent(intent: Intent, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            applicationContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Tapping the alarm-clock icon opens the dose-slot screen. */
    private fun showIntent(intent: Intent, requestCode: Int): PendingIntent {
        val group = ReminderContract.groupFrom(intent)
        val open = Intent()
            .setClassName(applicationContext, MAIN_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (group != null) open.putExtra(ReminderContract.EXTRA_ROUTE, ReminderContract.routeFor(group))
        return PendingIntent.getActivity(
            applicationContext,
            requestCode,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelAlarm(requestCode: Int) {
        val intent = Intent(applicationContext, DoseReminderReceiver::class.java)
            .setAction(ReminderContract.ACTION_REMIND)
            .setData(Uri.parse("familycare://dose-reminder/$requestCode"))
        val operation = PendingIntent.getBroadcast(
            applicationContext,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (operation != null) {
            alarmManager.cancel(operation)
            operation.cancel()
        }
    }

    private fun cancelNotification(id: Int) {
        NotificationManagerCompat.from(applicationContext).cancel(id)
        store.removePosted(id)
        store.forgetNotification(id)
    }

    /**
     * A daily inexact alarm so a missed system broadcast cannot leave the phone
     * without alarms for long. It is not an alarm-clock alarm: it must not show
     * the alarm icon or ring, and it only reschedules.
     */
    private fun scheduleDailySafety() {
        val intent = Intent(applicationContext, ReminderRescheduleReceiver::class.java)
            .setAction(ReminderContract.ACTION_RESCHEDULE)
        val operation = PendingIntent.getBroadcast(
            applicationContext,
            DAILY_SAFETY_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            now().plusSeconds(DAILY_SAFETY_SECONDS).toEpochMilli(),
            operation,
        )
    }

    /** Creates the D26 channel once; re-creating it does not change user settings. */
    fun ensureChannel() {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            ReminderContract.CHANNEL_ID,
            applicationContext.getString(io.github.lgpy.familycare.core.ui.R.string.reminder_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = applicationContext.getString(
                io.github.lgpy.familycare.core.ui.R.string.reminder_channel_description,
            )
            enableVibration(true)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
    }

    private fun TimeSlotGroup.instantOfGroup(): Instant =
        slots.minOfOrNull { it.instant } ?: Instant.now()

    private companion object {
        const val MAIN_ACTIVITY = "io.github.lgpy.familycare.MainActivity"
        const val SNOOZE_MINUTES = 15L
        const val DAILY_SAFETY_REQUEST_CODE = 0x46434A53
        const val DAILY_SAFETY_SECONDS = 24L * 60 * 60

        /**
         * A snooze alarm must not replace the original group alarm, and a second
         * snooze of the same group must not replace the first. Deriving the code
         * from the group and the snooze instant satisfies both.
         */
        fun snoozeRequestCode(groupCode: Int, triggerAt: Instant): Int =
            "snooze|$groupCode|${triggerAt.epochSecond}".hashCode() and 0x7fffffff
    }
}
