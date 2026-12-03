# Handoff: dose reliability fixes (2026-11-22)

## State

- All changes are **uncommitted in the working tree on `main`** (39 modified files, 3 new under `android/`, plus this file). Nothing is committed or pushed. Branch before committing.
- `.gitleaks.toml` (modified) and `site/` (untracked) changed during the session and are **not part of this work**. Leave them out of the commit.
- Checks, run from `android/`: `./gradlew test :app:assembleDebug --continue` → BUILD SUCCESSFUL, 960 test results, 0 failures, 16 skipped (they need the local Supabase stack).
- Nothing was run on a phone. Backend (`backend/`) was not touched.

## What changed

Code is under `android/feature/medications/` unless a path says otherwise.

1. **A fired reminder survives a reschedule.** A dose notification (first alert or snoozed) stays while any slot of its group has no effective dose-log entry and the patient's missed window is open. Appointment notifications stay until the appointment starts.
   - `domain/.../ReminderPlan.kt`: new `openGroups`, `openSlots`; `plan` unchanged in behaviour.
   - `android/.../reminders/DoseReminderScheduler.kt`, `ScheduledRemindersStore.kt`: keep rule, snooze bookkeeping (locked, `commit()`).
   - `android/feature/appointments/`: `AppointmentReminderPlan.kt` (`postedToKeep`; the request code now includes the start instant, so a same-day move cancels the old notification), `AppointmentReminderScheduler.kt`.
2. **"Given ✓" on a notification confirms only the open slots** (`reminders/ReminderReceivers.kt`). It cancels the notification only after a successful write or when every slot was already confirmed. The reminder receiver posts while at least one slot is open.
3. **Late dose after midnight.** An earlier-day group with an open slot and no MISSED slot is in the attention card's rows with a Give button (`dashboard/NeedsAttentionViewModel.kt`). Rows carry `fromEarlierDay`; the card picks the title from it. New string `meds_attention_group_title_yesterday` in both `strings.xml` files (EN "%1$s’s %2$s yesterday not confirmed", pt-PT "%1$s às %2$s de ontem por confirmar"). **This text was added without a mockup.**
4. **Give on a partly confirmed group** confirms only the open slots, no warning; the button counts open doses (`dashboard/DosesTodayViewModel.kt`, `NeedsAttentionViewModel.kt`, both cards). All confirmed: the double-dose warning as before.
5. **Stop medicine keeps doses through the last day.** `stopped_at` is the moment the stop takes effect and may be in the future.
   - `data/.../PowerSyncMedicationRepository.stop()`: last day before today → now; today or later → last second of that day. "Today" and the last second are in the **regimen's** zone.
   - `Medication.isStopped` is gone; use `Medication.isStoppedAt(now)`. Callers: `ReminderPlan` (per-slot: no slot after `stoppedAt`), `list/PatientMedicationsViewModel`, `detail/MedicationDetailScreen`, `profile/MedicationsTimelineSource`, app `ui/patients/export/PatientExportSources.kt`.
   - `LocalMedsSql.kt`: `SELECT_ACTIVE_MEDICATIONS` renamed `SELECT_CIRCLE_MEDICATIONS`, no `stopped_at` filter (the column holds text in two formats). The stopped check is in Kotlin: `activeMedications`, and `groupsOfDays` in `PowerSyncDoseLogRepository` (per tick).
   - `MedsRows.kt`: a non-blank `stopped_at` that cannot be parsed counts as stopped (`Instant.EPOCH`).
6. **Notification permission prompt, once per phone.**
   - New `reminders/NotificationPermissionRequest.kt`: `shouldOpenNotificationSettings` (denied with rationale false before and after → open app notification settings), `rememberNotificationPermissionRequester`.
   - `reminders/FirstMedicineReminderPrompt.kt`: `ReminderSetupPromptHost` (hosted in app `navigation/FamilyCareApp.kt`) offers the existing dialogs when the circle has an active medicine, the member is owner or caregiver, this phone was not offered before, and no medicine form is open. Flag `prompt_offered` in the `first_medicine_reminder_prompt` preferences.
   - App `ui/reminders/RemindersScreen.kt`: Fix uses the requester; health refreshes on resume.

## Known limits of these fixes

- **Server follow-up needed.** The backend treats any non-null `stopped_at` as stopped: `backend/supabase/migrations/20261120120000_push_and_escalation.sql:245`, `20261123120000_patient_lifecycle.sql:213` (`where m.stopped_at is null`) and `backend/supabase/functions/stock-low/index.ts:138` (`.is('stopped_at', null)`). With a pending stop, escalation pushes and low-stock alerts end when Stop is pressed. Fix: a new migration redefining both views with `(m.stopped_at is null or m.stopped_at > now())`, and the same condition in `stock-low`.
- **Pending stop is invisible** on the medicine detail screen, and cannot be cancelled. Design change: mockup first (see `docs/agent-notes/mockup-before-design-changes.md`).
- **An unconfirmed last-day dose** leaves every list once the stop takes effect (midnight) and cannot be caught up.
- Lists not on a ticker (medication list, stock) move a medicine to "stopped" at the next data emission after midnight.
- Existing users never offered the prompt see it once after updating.
- After the app update, an appointment notification already showing is cancelled once (its code changed).
- The receivers, both schedulers' `reschedule()`, the snooze store and the prompt host have no unit tests; their decisions are tested as pure functions (`OpenReminderGroupsTest`, `AppointmentReminderPlanningTest`, `ReminderPromptDecisionsTest`).

## Found in review, not fixed (pre-existing)

- `push/PushWorkers.kt` `PushClearWorker` → `ReminderNotifications.cancelSlot` cancels the whole group notification when one medicine was given on another phone, even if others are open.
- A dose missed while the phone was off gets no late reminder; a reschedule seconds after the due time cancels an alarm not yet delivered (`DoseReminderScheduler`, `previous - plannedIds`).
- Two fast taps on Give (or the card and rail buttons together) can write a dose twice: `saving` is cleared before the database emits.
- Unverified: an alarm firing into a cold process may be dropped while `AuthState` is still `Loading` (`ReminderReceivers.kt`).
- A group whose slots have different instants (regimens in different zones) gets a different id once partly confirmed, so its notification is not kept.
- A kept appointment notification keeps old title or place after an edit.

## Check on a phone

1. Let a reminder fire, open the app: the notification is still there. Give the dose: it goes.
2. Two medicines at one time: give one in the app, tap "Given ✓" on the notification: the second is recorded.
3. Leave a 23:00 dose unmarked; at 00:10 it is in the amber card with "yesterday" in the title.
4. Stop a medicine with last day today: tonight's dose still shows and rings; tomorrow the medicine is under "Stopped".
5. Join the circle from a second phone (Android 13+): the reminder prompt appears on Today, once. Deny twice, then More → Reminders → Fix opens the notification settings.

## Remaining backlog from the UX audit

Not started. Behaviour fixes need no mockup; design changes do.

- **Behaviour:** undo after Give (today ~6 taps and a false "skipped"); skipped groups fold into "All given"; one-tap Give on doses hours away; no next step after adding the first patient; pasting the whole invite message fails; appointment and patient-info forms lose input on back; new appointments default to today 09:00; cancelled appointments cannot be restored; doctor's PDF needs a connection (D30) and omits amounts; five medication date fields typed as `YYYY-MM-DD`; escalation push is one per medicine and is marked sent with no recipients; sign-out may discard unsynced changes (unverified).
- **Design (mockup first):** circle gate puts Create above Join and hides the signed-in account; no offline or sync status anywhere; dose notification lacks medicine names and "Not given"; overdue dose shown twice on Today, no patient filter; patient form asks reminder policy before first save; emergency contacts three taps deep; Delete next to Archive; no as-needed medicines.
- **Copy and accessibility:** "3 pills" counts medicines; pt-PT mixes pessoa/doente/utente, "você", "a cada N dias"; done times at 55% alpha fail contrast (2.78:1 light); no heading semantics; Give buttons unnamed for TalkBack; 44dp stepper buttons.
