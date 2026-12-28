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
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.feature.medications.MedicationsRoutes
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.ReviewReminder
import io.github.lgpy.familycare.feature.medications.domain.ReviewRules
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

/** What the review alarm and its notification carry (D41). */
internal data class ReviewNotice(
    val id: Int,
    val patientId: String,
    val medicationId: String,
    val medicine: String,
    val patientName: String,
) {
    constructor(reminder: ReviewReminder, patientName: String) : this(
        id = reminder.id,
        patientId = reminder.medication.patientId.value,
        medicationId = reminder.medication.id.value,
        medicine = listOfNotNull(reminder.medication.name, reminder.medication.strength).joinToString(" "),
        patientName = patientName,
    )

    fun intent(context: Context, action: String): Intent =
        Intent(context, ReviewReminderReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("familycare://review/$action/$id"))
            .putExtra(EXTRA_ID, id)
            .putExtra(ReminderContract.EXTRA_PATIENT_ID, patientId)
            .putExtra(ReminderContract.EXTRA_PATIENT_NAME, patientName)
            .putExtra(EXTRA_MEDICATION_ID, medicationId)
            .putExtra(EXTRA_MEDICINE, medicine)

    companion object {
        private const val EXTRA_ID = "reviewId"
        private const val EXTRA_MEDICATION_ID = "medicationId"
        private const val EXTRA_MEDICINE = "medicine"

        fun from(intent: Intent): ReviewNotice? = ReviewNotice(
            id = intent.getIntExtra(EXTRA_ID, 0).takeIf { it != 0 } ?: return null,
            patientId = intent.getStringExtra(ReminderContract.EXTRA_PATIENT_ID) ?: return null,
            medicationId = intent.getStringExtra(EXTRA_MEDICATION_ID) ?: return null,
            medicine = intent.getStringExtra(EXTRA_MEDICINE) ?: return null,
            patientName = intent.getStringExtra(ReminderContract.EXTRA_PATIENT_NAME).orEmpty(),
        )
    }
}

/**
 * "Time to review Medicine A": asks once whether to keep going. The row on Today
 * stays until someone chooses, so the notification does not need to insist.
 *
 * Privacy is the dose reminder's (D26): the lock screen names nobody.
 */
internal object ReviewNotifications {

    private const val CHANNEL_ID = "medicine_reviews"

    /** Creates the channel; re-creating it never changes the user's settings. */
    fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.meds_review_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.meds_review_channel_description)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            },
        )
    }

    @SuppressLint("MissingPermission")
    fun post(context: Context, notice: ReviewNotice, store: ScheduledRemindersStore) {
        val manager = NotificationManagerCompat.from(context)
        ensureChannel(context)
        if (!manager.areNotificationsEnabled()) return

        val text = context.getString(R.string.meds_review_notification_text, notice.patientName)
        val open = PendingIntent.getActivity(
            context,
            notice.id,
            Intent()
                .setClassName(context, "io.github.lgpy.familycare.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(
                    ReminderContract.EXTRA_ROUTE,
                    MedicationsRoutes.medicationDetail(notice.patientId, notice.medicationId),
                ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val later = PendingIntent.getBroadcast(
            context,
            notice.id,
            notice.intent(context, ReminderContract.ACTION_REVIEW_LATER),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(context.getString(R.string.meds_review_notification_public_title))
            .build()
        manager.notify(
            notice.id,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(context.getString(R.string.meds_review_notification_title, notice.medicine))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setContentIntent(open)
                .addAction(0, context.getString(R.string.meds_review_open), open)
                .addAction(0, context.getString(R.string.meds_review_later), later)
                .build(),
        )
        store.addHandledReview(notice.id)
        store.addPostedReview(notice.id)
    }

    fun cancel(context: Context, id: Int, store: ScheduledRemindersStore) {
        NotificationManagerCompat.from(context).cancel(id)
        store.removePostedReview(id)
    }
}

/** The review alarm, and "Remind me tomorrow" on its notification. */
class ReviewReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val notice = ReviewNotice.from(intent) ?: return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val koin = GlobalContext.getOrNull() ?: return@launch
                val store = ScheduledRemindersStore(appContext)
                val auth = ReminderDecisions.resolveAuth(koin.get<AuthRepository>().state)
                val medications = koin.get<MedicationRepository>()
                val id = MedicationId(notice.medicationId)
                when (intent.action) {
                    ReminderContract.ACTION_REVIEW -> {
                        // Someone may have chosen on another phone. When that
                        // cannot be read, asking is the smaller mistake.
                        val answered = withTimeoutOrNull(READ_TIMEOUT_MILLIS) {
                            runCatching {
                                medications.observeMedication(id).first()
                                    ?.let { !ReviewRules.isDue(it.medication, LocalDate.now()) }
                            }.getOrNull()
                        }
                        if (ReminderDecisions.shouldPost(auth, alreadyConfirmed = answered)) {
                            ReviewNotifications.post(appContext, notice, store)
                        }
                    }

                    ReminderContract.ACTION_REVIEW_LATER -> {
                        // A failed write leaves the notification showing.
                        if (medications.setReview(id, LocalDate.now().plusDays(1)) is MedsResult.Success) {
                            ReviewNotifications.cancel(appContext, notice.id, store)
                            koin.get<DoseReminderScheduler>().reschedule()
                        }
                    }
                }
            } catch (_: Exception) {
                // A receiver must not crash the process; Today still asks.
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val READ_TIMEOUT_MILLIS = 2_000L
    }
}