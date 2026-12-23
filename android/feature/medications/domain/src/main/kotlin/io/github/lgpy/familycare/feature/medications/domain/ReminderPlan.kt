package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.Patient
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRules
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime

/**
 * The medications and regimen versions of one medication, as the reminder
 * planner needs them.
 *
 * The data layer's `MedicationWithRegimens` is deliberately not reused: that
 * type belongs to the module's data layer, and the planner must stay pure
 * Kotlin (D22).
 */
data class ReminderSource(
    val medication: Medication,
    val regimens: List<Regimen>,
)

/**
 * One patient's reminder for one wall-clock slot: every medication due at the
 * same local time, so one notification and one "Given ✓" cover the group.
 *
 * The identity the alarm and the notification use is
 * [ReminderIds.requestCode], derived from [patientId] and [instant]. On a DST
 * gap day two different wall-clock groups can share an instant (see
 * [DoseSlotRules]); they remain separate groups because [scheduledLocal] is
 * part of the key, and their request codes differ only if their instants do —
 * the request code is therefore collision-tolerant rather than an identity.
 *
 * @param instant When the alarm should fire (the earliest slot instant of the
 *   group; all slots of a wall-clock group share it in practice).
 * @param slots The slots to confirm when the notification's "Given ✓" is used.
 */
data class ReminderGroup(
    val patientId: PatientId,
    val scheduledLocal: LocalDateTime,
    val instant: Instant,
    val slots: List<DoseSlot>,
) {

    /** How many medications are due in this group. */
    val slotCount: Int get() = slots.size
}

/**
 * A check this phone makes for a dose someone else was reminded of (D37).
 *
 * @param group The unconfirmed slots of the time-slot group.
 * @param alertAt When to check: the scheduled time plus the patient's escalation delay.
 * @param until The last instant the alert is still worth showing.
 * @param primaryCaregiverId Who was reminded, or null when nobody was or the
 *   group's medications have different primaries.
 */
data class MissedDoseAlert(
    val group: ReminderGroup,
    val alertAt: Instant,
    val until: Instant,
    val primaryCaregiverId: String?,
)

/**
 * The local reminder plan for the next [DEFAULT_HORIZON]: which time-slot
 * groups to schedule on this phone, already filtered by routing and by doses
 * that are effectively confirmed.
 *
 * ### What is excluded
 * - Stopped medications and archived patients.
 * - A patient with no synced row (the medication is visible but its routing
 *   settings are not): dropping the reminder is the safe choice until the row
 *   arrives.
 * - Any group on which every slot already has an effective entry
 *   ([DoseLogRules.effectiveEntries]). A partly confirmed group is still
 *   planned, so the remaining medications are reminded.
 * - Slots before [now] and after the horizon.
 *
 * ### DST
 * Slot instants come from [DoseSlotRules.slotsDueBetween], which widens each
 * regimen's local range by a day on both sides. A spring-forward slot therefore
 * keeps its configured wall-clock identity while its instant moves to the
 * instant after the gap.
 */
object ReminderPlanning {

    /** The default scheduling horizon (docs/build-plan.md M4: the next 48 h). */
    val DEFAULT_HORIZON: Duration = Duration.ofHours(48)

    /** The shortest time a missed-dose alert stays relevant. */
    val MIN_ALERT_DURATION: Duration = Duration.ofHours(1)

    /**
     * @param now The instant "the next 48 h" starts from; also the upper bound
     *   of entries the caller passes.
     * @param entries Entries of any slots in the window; confirmed/skipped slots
     *   are removed from the plan.
     */
    fun plan(
        now: Instant,
        sources: List<ReminderSource>,
        patients: Map<PatientId, Patient>,
        entries: List<DoseLogEntry>,
        myUserId: String?,
        myRole: MemberRole?,
        horizon: Duration = DEFAULT_HORIZON,
    ): List<ReminderGroup> {
        if (horizon.isNegative || horizon.isZero) return emptyList()
        return groups(now, now.plus(horizon), sources, patients, entries) { patient, medication ->
            ReminderRouting.shouldRemindOnThisDevice(patient, medication, myUserId, myRole)
        }
    }

    /**
     * The missed-dose checks for this phone (D37), soonest first: the upcoming
     * ones, and those whose `alertAt` has passed while the dose is still
     * unconfirmed and its alert still worth showing.
     *
     * An alert stands until the missed window ends, and for at least
     * [MIN_ALERT_DURATION] after `alertAt`, so a patient whose delay is close to
     * (or longer than) the missed window is still alerted about.
     *
     * @param entries Entries covering at least the last two days before [now].
     */
    fun missedDoseAlerts(
        now: Instant,
        sources: List<ReminderSource>,
        patients: Map<PatientId, Patient>,
        entries: List<DoseLogEntry>,
        myUserId: String?,
        myRole: MemberRole?,
        horizon: Duration = DEFAULT_HORIZON,
    ): List<MissedDoseAlert> {
        val medications = sources.associate { it.medication.id to it.medication }
        val from = now.minus(Duration.ofMinutes(PatientRules.MAX_MISSED_WINDOW_MINUTES.toLong()))
            .minus(MIN_ALERT_DURATION)
        return groups(from, now.plus(horizon), sources, patients, entries) { patient, medication ->
            ReminderRouting.shouldAlertOnThisDevice(patient, medication, myUserId, myRole)
        }.mapNotNull { group ->
            val patient = patients[group.patientId] ?: return@mapNotNull null
            val alertAt = group.instant.plusSeconds(patient.escalationDelayMinutes * 60L)
            val missedAt = group.instant.plusSeconds(patient.missedWindowMinutes * 60L)
            MissedDoseAlert(
                group = group,
                alertAt = alertAt,
                until = maxOf(missedAt, alertAt.plus(MIN_ALERT_DURATION)),
                primaryCaregiverId = group.slots
                    .mapNotNull { medications[it.medicationId] }
                    .map { ReminderRouting.effectivePrimaryCaregiverId(patient, it) }
                    .distinct()
                    .singleOrNull(),
            )
        }.filter { !now.isAfter(it.until) }.sortedBy { it.alertAt }
    }

    /**
     * The groups whose time has passed but whose reminder must still stand: at
     * least one slot has no effective entry and the patient's missed window
     * after the scheduled time has not ended (the window that turns OVERDUE into
     * MISSED, see [DoseStatusRules]). The same routing exclusions as [plan]
     * apply, so a slot after the medication's stop, an archived patient or a
     * user who is no longer reminded yields nothing.
     *
     * A posted (or snoozed) reminder is kept by a reschedule exactly while its
     * group is in [plan] or in this list.
     *
     * @param entries Entries covering at least the last
     *   [PatientRules.MAX_MISSED_WINDOW_MINUTES] before [now].
     */
    fun openGroups(
        now: Instant,
        sources: List<ReminderSource>,
        patients: Map<PatientId, Patient>,
        entries: List<DoseLogEntry>,
        myUserId: String?,
        myRole: MemberRole?,
    ): List<ReminderGroup> {
        val from = now.minus(Duration.ofMinutes(PatientRules.MAX_MISSED_WINDOW_MINUTES.toLong()))
        return groups(from, now, sources, patients, entries) { patient, medication ->
            ReminderRouting.shouldRemindOnThisDevice(patient, medication, myUserId, myRole)
        }
            .filter { group ->
                val patient = patients[group.patientId] ?: return@filter false
                !now.isAfter(group.instant.plusSeconds(patient.missedWindowMinutes * 60L))
            }
    }

    /**
     * The slots of a group with no effective entry (given or skipped) in
     * [entries]. "Given ✓" on a notification confirms exactly these, and a
     * reminder is posted (first alert or snooze) exactly when this is not empty.
     */
    fun openSlots(slots: List<DoseSlot>, entries: List<DoseLogEntry>): List<DoseSlot> =
        slots.filter { DoseLogRules.effectiveEntries(it.slotId, entries).isEmpty() }

    /**
     * What a reschedule may cancel out of [candidateIds] (scheduled alarms or
     * showing notifications): everything that is neither in the forward [planned]
     * list nor in the [open] list of groups that are due but not yet confirmed
     * or missed.
     */
    fun idsToCancel(
        candidateIds: Collection<Int>,
        planned: List<ReminderGroup>,
        open: List<ReminderGroup>,
    ): Set<Int> {
        val keep = (planned + open).mapTo(hashSetOf()) { ReminderIds.requestCode(it) }
        return candidateIds.filterNotTo(linkedSetOf()) { it in keep }
    }

    private fun groups(
        from: Instant,
        to: Instant,
        sources: List<ReminderSource>,
        patients: Map<PatientId, Patient>,
        entries: List<DoseLogEntry>,
        includes: (Patient, Medication) -> Boolean,
    ): List<ReminderGroup> {
        val grouped = linkedMapOf<Pair<PatientId, LocalDateTime>, MutableList<DoseSlot>>()

        sources.forEach { source ->
            val medication = source.medication
            val patient = patients[medication.patientId] ?: return@forEach
            if (patient.isArchived) return@forEach
            if (!includes(patient, medication)) return@forEach

            val slots = DoseSlotRules.slotsDueBetween(source.regimens, from, to)
                .filter { slot ->
                    slot.medicationId == medication.id &&
                        // A stop takes effect at `stoppedAt`: slots up to it still
                        // belong to the course, later ones never. (Callers pass
                        // only medications not yet stopped, so this matters for a
                        // stop that is still pending.)
                        (medication.stoppedAt == null || !slot.instant.isAfter(medication.stoppedAt)) &&
                        DoseLogRules.effectiveEntries(slot.slotId, entries).isEmpty()
                }
            slots.forEach { slot ->
                grouped.getOrPut(medication.patientId to slot.scheduledLocal) { mutableListOf() } += slot
            }
        }

        return grouped.map { (key, slots) ->
            ReminderGroup(
                patientId = key.first,
                scheduledLocal = key.second,
                instant = slots.minOf { it.instant },
                slots = slots.sortedWith(
                    compareBy({ it.medicationId.value }, { it.regimenId.value }),
                ),
            )
        }
            .sortedWith(
                compareBy(
                    { it.instant },
                    { it.patientId.value },
                    { it.scheduledLocal },
                ),
            )
            .filter { !it.instant.isBefore(from) && !it.instant.isAfter(to) }
    }
}

/**
 * Identifier rules shared by the alarm, the notification and the pending
 * intents.
 *
 * A 32-bit request code cannot be a collision-free identity for arbitrary
 * patient ids and instants; the plan is small (a day or two of dose times), so
 * the derived code is stable and collisions are practically impossible. The
 * cancelled/scheduled index stores the same codes, which keeps cancellation in
 * step with scheduling.
 */
object ReminderIds {

    /** The stable request code (and notification id) of [patientId] at [instant]. */
    fun requestCode(patientId: PatientId, instant: Instant): Int =
        "${patientId.value}|${instant.epochSecond}".hashCode() and 0x7fffffff

    /** The same rule for a planned group. */
    fun requestCode(group: ReminderGroup): Int = requestCode(group.patientId, group.instant)

    /**
     * The code of the missed-dose alert (D37) for the same group. Separate from
     * [requestCode], because one phone can hold both: its own reminder and an
     * alert for a medication someone else is reminded of.
     */
    fun alertCode(patientId: PatientId, instant: Instant): Int =
        "alert|${patientId.value}|${instant.epochSecond}".hashCode() and 0x7fffffff
}
