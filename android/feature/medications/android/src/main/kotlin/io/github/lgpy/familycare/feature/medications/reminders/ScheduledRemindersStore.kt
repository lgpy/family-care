package io.github.lgpy.familycare.feature.medications.reminders

import android.content.Context

/**
 * The small local index of alarms this phone has scheduled (docs/build-plan.md
 * M4). It exists only so a reschedule can cancel the alarms it no longer wants:
 * the source of truth is always the freshly computed plan.
 *
 * Request codes are stored as decimal strings because a `StringSet` preference
 * is the cheapest durable store and the set stays tiny (a day or two of dose
 * times per patient). Never backed up (`allowBackup=false`) and never synced:
 * alarms are device-local (D4).
 */
class ScheduledRemindersStore(context: Context) {

    private val preferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** Request codes currently scheduled. */
    fun scheduled(): Set<Int> = preferences.getStringSet(KEY_SCHEDULED, emptySet())
        .orEmpty()
        .mapNotNull { it.toIntOrNull() }
        .toSet()

    /** Replaces the scheduled set, dropping stale entries. */
    fun replaceScheduled(codes: Set<Int>) {
        preferences.edit()
            .putStringSet(KEY_SCHEDULED, codes.map { it.toString() }.toSet())
            .apply()
    }

    /** Notification ids currently showing for dose reminders. */
    fun posted(): Set<Int> = preferences.getStringSet(KEY_POSTED, emptySet())
        .orEmpty()
        .mapNotNull { it.toIntOrNull() }
        .toSet()

    fun addPosted(id: Int) {
        preferences.edit()
            .putStringSet(KEY_POSTED, (posted() + id).map { it.toString() }.toSet())
            .apply()
    }

    fun removePosted(id: Int) {
        preferences.edit()
            .putStringSet(KEY_POSTED, (posted() - id).map { it.toString() }.toSet())
            .apply()
    }

    // --- Missed-dose alerts (D37). A receiver, the recheck job and a reschedule
    // can run together, so every read-modify-write holds the lock. ------------

    /** Alarm codes of the missed-dose checks scheduled now. */
    fun scheduledAlerts(): Set<Int> = ids(KEY_ALERTS)

    /** Checks that already ran; a reschedule does not run them a second time. */
    fun handledAlerts(): Set<Int> = ids(KEY_HANDLED_ALERTS)

    /** Alerts showing now. */
    fun postedAlerts(): Set<Int> = ids(KEY_POSTED_ALERTS)

    /** The showing alerts that say "couldn't check". */
    fun unsureAlerts(): Set<Int> = ids(KEY_UNSURE_ALERTS)

    fun addHandledAlert(id: Int) = change(KEY_HANDLED_ALERTS) { it + id }

    fun addPostedAlert(id: Int, unsure: Boolean) {
        change(KEY_POSTED_ALERTS) { it + id }
        change(KEY_UNSURE_ALERTS) { if (unsure) it + id else it - id }
    }

    fun removePostedAlert(id: Int) {
        change(KEY_POSTED_ALERTS) { it - id }
        change(KEY_UNSURE_ALERTS) { it - id }
    }

    /** Records the scheduled checks and forgets handled ones that are over. */
    fun replaceScheduledAlerts(scheduled: Set<Int>, current: Set<Int>) {
        change(KEY_ALERTS) { scheduled }
        change(KEY_HANDLED_ALERTS) { it intersect current }
    }

    // --- Review questions (D41), the same three sets. --------------------------

    fun scheduledReviews(): Set<Int> = ids(KEY_REVIEWS)

    /** Questions already asked; a reschedule does not ask them a second time. */
    fun handledReviews(): Set<Int> = ids(KEY_HANDLED_REVIEWS)

    fun postedReviews(): Set<Int> = ids(KEY_POSTED_REVIEWS)

    fun addHandledReview(id: Int) = change(KEY_HANDLED_REVIEWS) { it + id }

    fun addPostedReview(id: Int) = change(KEY_POSTED_REVIEWS) { it + id }

    fun removePostedReview(id: Int) = change(KEY_POSTED_REVIEWS) { it - id }

    fun replaceScheduledReviews(scheduled: Set<Int>, current: Set<Int>) {
        change(KEY_REVIEWS) { scheduled }
        change(KEY_HANDLED_REVIEWS) { it intersect current }
    }

    private fun ids(key: String): Set<Int> = preferences.getStringSet(key, emptySet())
        .orEmpty()
        .mapNotNull { it.toIntOrNull() }
        .toSet()

    private fun change(key: String, transform: (Set<Int>) -> Set<Int>) {
        synchronized(ALERT_LOCK) {
            preferences.edit()
                .putStringSet(key, transform(ids(key)).map { it.toString() }.toSet())
                .commit()
        }
    }

    /** A pending snooze alarm and the group (notification id) it belongs to. */
    data class Snooze(val groupCode: Int, val requestCode: Int)

    /** Snooze alarms set and not yet cancelled by a reschedule. */
    fun snoozes(): List<Snooze> = preferences.getStringSet(KEY_SNOOZES, emptySet())
        .orEmpty()
        .mapNotNull { line ->
            val parts = line.split(ENTRY_SEPARATOR)
            val group = parts.getOrNull(0)?.toIntOrNull()
            val request = parts.getOrNull(1)?.toIntOrNull()
            if (parts.size == 2 && group != null && request != null) Snooze(group, request) else null
        }

    /**
     * The read-modify-write of the snooze set is atomic: a receiver thread and
     * a reschedule both change it. The lock is process-wide ([SNOOZE_LOCK]),
     * because the store is constructed more than once; `commit()` makes the
     * write visible to the next read before the lock is released.
     */
    fun addSnooze(groupCode: Int, requestCode: Int) {
        synchronized(SNOOZE_LOCK) {
            preferences.edit()
                .putStringSet(
                    KEY_SNOOZES,
                    (snoozes().map { snoozeLine(it) } + snoozeLine(Snooze(groupCode, requestCode))).toSet(),
                )
                .commit()
        }
    }

    fun removeSnooze(requestCode: Int) {
        synchronized(SNOOZE_LOCK) {
            preferences.edit()
                .putStringSet(
                    KEY_SNOOZES,
                    snoozes().filter { it.requestCode != requestCode }.map { snoozeLine(it) }.toSet(),
                )
                .commit()
        }
    }

    private fun snoozeLine(snooze: Snooze): String =
        "${snooze.groupCode}$ENTRY_SEPARATOR${snooze.requestCode}"

    /** The earliest alarm the last scheduling pass wrote, or null. */
    fun nextAlarmAt(): Long? =
        preferences.getLong(KEY_NEXT_ALARM, 0L).takeIf { it > 0L }

    fun setNextAlarmAt(epochMillis: Long?) {
        preferences.edit().putLong(KEY_NEXT_ALARM, epochMillis ?: 0L).apply()
    }

    /** Whether a reschedule has completed at least once (health check wording). */
    fun hasScheduled(): Boolean = preferences.contains(KEY_SCHEDULED)

    private companion object {
        /** Shared by every instance of the store. */
        val SNOOZE_LOCK = Any()
        val ALERT_LOCK = Any()

        const val PREFERENCES_NAME = "dose_reminder_alarms"
        const val KEY_SCHEDULED = "scheduled_ids"
        const val KEY_POSTED = "posted_ids"
        const val KEY_SNOOZES = "snoozes"
        const val KEY_ALERTS = "alert_ids"
        const val KEY_HANDLED_ALERTS = "handled_alert_ids"
        const val KEY_POSTED_ALERTS = "posted_alert_ids"
        const val KEY_UNSURE_ALERTS = "unsure_alert_ids"
        const val KEY_REVIEWS = "review_ids"
        const val KEY_HANDLED_REVIEWS = "handled_review_ids"
        const val KEY_POSTED_REVIEWS = "posted_review_ids"
        const val KEY_NEXT_ALARM = "next_alarm_epoch_ms"

        /** Unit separator: never part of a number. */
        const val ENTRY_SEPARATOR = "\u001F"
    }
}
