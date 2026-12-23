package io.github.lgpy.familycare.feature.medications.reminders

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.feature.medications.ui.formatTime

/**
 * The missed-dose alerts of D37: "not confirmed", or "couldn't check" when the
 * phone could not sync. The second has no "Given ✓": the dose may already be on
 * record, and a second entry reads as a double dose.
 *
 * Privacy is the dose reminder's (D26): the lock screen names nobody.
 */
object MissedDoseNotifications {

    /** Creates the channel; re-creating it never changes the user's settings. */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Channels of the server pushes removed in D37.
        listOf("escalations", "stock_alerts", "appointment_updates")
            .forEach(manager::deleteNotificationChannel)
        manager.createNotificationChannel(
            NotificationChannel(
                ReminderContract.ALERT_CHANNEL_ID,
                context.getString(R.string.missed_alert_channel_name),
                // High, but not an alarm sound: the reminder was the alarm.
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.missed_alert_channel_description)
                enableVibration(true)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            },
        )
    }

    @SuppressLint("MissingPermission")
    fun post(context: Context, notice: MissedDoseNotice, store: ScheduledRemindersStore, sure: Boolean) {
        val manager = NotificationManagerCompat.from(context)
        ensureChannel(context)
        if (!manager.areNotificationsEnabled()) return

        val time = formatTime(notice.group.scheduledLocal.toLocalTime())
        val text = if (sure) sureText(context, notice, time) else unsureText(context, notice)
        val publicVersion = NotificationCompat.Builder(context, ReminderContract.ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(
                context.getString(
                    if (sure) R.string.missed_alert_public_title else R.string.missed_alert_unsure_public_title,
                ),
            )
            .build()
        val builder = NotificationCompat.Builder(context, ReminderContract.ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(
                context.getString(
                    if (sure) R.string.meds_attention_group_title else R.string.missed_alert_unsure_title,
                    notice.patientName,
                    time,
                ),
            )
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(false)
            // Checking again and still being offline must not ring again;
            // finding out that the dose was missed must.
            .setOnlyAlertOnce(!sure)
            .setContentIntent(contentIntent(context, notice))
        if (sure) {
            builder.addAction(
                0,
                context.getString(R.string.reminder_action_given),
                action(context, notice, ReminderContract.ACTION_GIVE, DoseActionReceiver::class.java),
            )
            builder.addAction(
                0,
                context.getString(R.string.reminder_action_snooze),
                action(context, notice, ReminderContract.ACTION_SNOOZE, DoseActionReceiver::class.java),
            )
        } else {
            builder.addAction(
                0,
                context.getString(R.string.missed_alert_check_again),
                action(context, notice, ReminderContract.ACTION_CHECK_AGAIN, MissedDoseReceiver::class.java),
            )
        }
        manager.notify(notice.id, builder.build())
        store.addPostedAlert(notice.id, unsure = !sure)
    }

    fun cancel(context: Context, id: Int, store: ScheduledRemindersStore) {
        NotificationManagerCompat.from(context).cancel(id)
        store.removePostedAlert(id)
    }

    private fun sureText(context: Context, notice: MissedDoseNotice, time: String): String {
        val count = notice.group.slots.size
        val medicines = context.resources.getQuantityString(
            R.plurals.reminder_notification_medications,
            count,
            count,
        )
        return if (notice.primaryName == null) {
            context.getString(R.string.missed_alert_text_nobody, medicines)
        } else {
            context.getString(R.string.missed_alert_text, medicines, notice.primaryName, time)
        }
    }

    private fun unsureText(context: Context, notice: MissedDoseNotice): String =
        if (notice.primaryName == null) {
            context.getString(R.string.missed_alert_unsure_text_nobody)
        } else {
            context.getString(R.string.missed_alert_unsure_text, notice.primaryName)
        }

    private fun contentIntent(context: Context, notice: MissedDoseNotice): PendingIntent =
        PendingIntent.getActivity(
            context,
            notice.id,
            Intent()
                .setClassName(context, "io.github.lgpy.familycare.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(ReminderContract.EXTRA_ROUTE, ReminderContract.routeFor(notice.group)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun action(
        context: Context,
        notice: MissedDoseNotice,
        action: String,
        receiver: Class<out BroadcastReceiver>,
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        "$action|${notice.id}".hashCode() and 0x7fffffff,
        ReminderContract.putNotice(
            Intent(context, receiver)
                .setAction(action)
                .setData(Uri.parse("familycare://missed-dose/$action/${notice.id}")),
            notice,
        ),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}