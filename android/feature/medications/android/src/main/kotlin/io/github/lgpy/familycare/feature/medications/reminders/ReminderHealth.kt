package io.github.lgpy.familycare.feature.medications.reminders

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import io.github.lgpy.familycare.feature.medications.domain.ReminderIds
import java.time.Instant

/** One thing the reminder health check found wanting. */
enum class ReminderProblem {
    NOTIFICATIONS,

    /** The dose-reminders channel exists but is blocked. */
    CHANNEL,

    EXACT_ALARMS,

    BATTERY_OPTIMISATION,

    /** The alarms scheduled on the phone do not match the plan. */
    ALARMS,

    /** Nobody is told when a dose is forgotten: the alerts channel (D37) is blocked. */
    MISSED_DOSE_ALERTS,
}

/**
 * What the health check found (docs/build-plan.md §M4, D19).
 *
 * @param scheduledCount How many of the planned groups have their alarm. The
 *   local index also keeps the alarms of doses that are due and still open, so its
 *   size alone would look like a mismatch whenever a dose is late.
 * @param plannedCount Groups the plan wants right now.
 * @param nextAlarmAt The earliest alarm the last pass wrote.
 * @param missedDoseAlertsOn Whether the missed-dose alerts' own switch (D37) is
 *   on. It counts as one of the [problems], but this phone's own reminders work
 *   without it, so it is not part of [isHealthy].
 */
data class ReminderHealth(
    val notificationsAllowed: Boolean,
    val channelEnabled: Boolean,
    val exactAlarmsAllowed: Boolean,
    val batteryOptimisationIgnored: Boolean,
    val scheduledCount: Int,
    val plannedCount: Int,
    val nextAlarmAt: Instant?,
    val missedDoseAlertsOn: Boolean = true,
) {

    /** Whether the phone should reliably remind as planned. */
    val alarmsInSync: Boolean get() = scheduledCount == plannedCount

    /** Whether this phone's own reminders work; [missedDoseAlertsOn] is not needed for that. */
    val isHealthy: Boolean
        get() = notificationsAllowed &&
            channelEnabled &&
            exactAlarmsAllowed &&
            batteryOptimisationIgnored &&
            alarmsInSync

    /** Everything to fix, in the order shown; More shows how many there are. */
    val problems: List<ReminderProblem> = buildList {
        if (!notificationsAllowed) add(ReminderProblem.NOTIFICATIONS)
        if (!channelEnabled) add(ReminderProblem.CHANNEL)
        if (!exactAlarmsAllowed) add(ReminderProblem.EXACT_ALARMS)
        if (!batteryOptimisationIgnored) add(ReminderProblem.BATTERY_OPTIMISATION)
        if (!alarmsInSync) add(ReminderProblem.ALARMS)
        if (!missedDoseAlertsOn) add(ReminderProblem.MISSED_DOSE_ALERTS)
    }
}

/**
 * Checks the settings the app can verify, plus whether the scheduled alarms
 * match the plan. Everything else in the setup guide is a manual checklist.
 *
 * Called on every app start (Application starts the coordinator, the health card
 * reads this) and whenever the setup screen refreshes.
 */
class ReminderHealthChecker(
    context: Context,
    private val scheduler: DoseReminderScheduler,
    private val store: ScheduledRemindersStore,
) {

    private val applicationContext = context.applicationContext

    suspend fun check(): ReminderHealth {
        val notifications = NotificationManagerCompat.from(applicationContext)
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        // A missing channel is not a problem: the next reschedule creates it.
        fun channelOn(id: String) = manager.getNotificationChannel(id)?.importance !=
            NotificationManager.IMPORTANCE_NONE
        val plan = runCatching { scheduler.currentPlan() }.getOrNull()

        return ReminderHealth(
            notificationsAllowed = notifications.areNotificationsEnabled(),
            channelEnabled = channelOn(ReminderContract.CHANNEL_ID),
            missedDoseAlertsOn = channelOn(ReminderContract.ALERT_CHANNEL_ID),
            exactAlarmsAllowed = runCatching {
                applicationContext
                    .getSystemService(AlarmManager::class.java)
                    .canScheduleExactAlarms()
            }.getOrDefault(false),
            batteryOptimisationIgnored = runCatching {
                applicationContext
                    .getSystemService(PowerManager::class.java)
                    .isIgnoringBatteryOptimizations(applicationContext.packageName)
            }.getOrDefault(false),
            scheduledCount = store.scheduled().let { set ->
                plan.orEmpty().count { ReminderIds.requestCode(it) in set }
            },
            plannedCount = plan.orEmpty().size,
            nextAlarmAt = store.nextAlarmAt()?.let(Instant::ofEpochMilli),
        )
    }
}
