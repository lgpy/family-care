# Domain: Medications

Feature module. Depends only on the core (patients, access, notifications, audit).

## Overview

```
Medication ──< Regimen (versioned) ──> dose slots (computed)
    │                                       │
    │                                       ▼
    └──< Stock movements  <── dose taken ── Dose log (taken / skipped)
```

## Medication — what it is
- Patient, name, active ingredient, strength (e.g. 500 mg), form (tablet, drops, injection…).
- **Stock unit:** what stock is counted in (tablet, ml, pen…).
- Instructions/notes (e.g. "take with food").
- `requires_prescription` flag; optional current prescription validity date.
- Low-stock threshold **in days** (default 7).
- Optional **review date**: from that day a caregiver is asked to keep going, stop, or be reminded tomorrow. It never stops doses (D41).
- Optional reminder-policy override (see [care-circle](care-circle.md)).

## Regimen — when and how much
- MVP schedule types:
  - fixed times every day
  - specific weekdays at fixed times
  - every N days at fixed times
- Start date and optional length: a number of days, or a last day. `last_dose_at` marks a course that ends partway through a day (D41).
- **Quantity per time slot**, which can differ (e.g. 1 at 08:00, ½ at 21:00). Fractions allowed.
- Times stored as **local wall-clock time + time zone** (e.g. 08:00 Europe/Lisbon).
- **Versioned:** a regimen is never edited in place, except to move the end of a course that is still running (D41). A dose change ends the current regimen and starts a new one. History stays accurate ("5 mg until 3 March, 10 mg since").
- A version the app cannot read (a newer schedule type) is kept as unreadable, never skipped or replaced by an older version (D42). A new `ScheduleType` must set `minAppVersion`.
- Deferred: "as needed" (PRN), tapering, every-N-hours.

## Dose slots — when each dose is due
- **Computed from the regimen, not stored.**
- The phone computes the next few days to schedule local reminders.
- A slot is identified by `(regimen_id, scheduled_local_datetime)`.
- A medicine added with today as its start date begins at its next dose. Earlier times that day were never due, so they are not overdue, missed or escalated.

## Dose log — what happened
Each entry:
- slot identity (regimen + scheduled time)
- outcome: `taken` or `skipped` (+ reason: refused, not needed, unavailable, other)
- actual time, actual quantity
- confirmed by (user), given by (user / "someone else" + optional name)

Rules:
- **Append-only.** Corrections are new entries, not edits.
- **"Missed" is derived, never stored:** a slot past the missed window with no log entry. A late-syncing "taken" from an offline phone therefore simply resolves the slot. No conflict.
- **Double confirmation:** two entries for one slot show as one dose confirmed twice. Before saving, the app warns: "Already given by Mom at 08:04. Did you give another one?" (safety check against double dosing).
- **Group confirmation:** the UI confirms all doses of a patient's time slot in one tap; storage still has one entry per medication.

## Dose status (derived)

| Status | Condition |
|---|---|
| upcoming | before scheduled time |
| due | scheduled time passed, within escalation delay |
| overdue | past escalation delay, not confirmed (the other caregivers' phones alert them if the policy says so, D37) |
| missed | past missed window, not confirmed |
| taken / skipped | log entry exists |

## Stock — a ledger
Current stock = the latest stocktake + what came in − what went out since (D28):

| Movement | Effect | Source |
|---|---|---|
| count | sets the baseline ("there are N now") | Opening balance in the medication form, or a recount |
| refill | + | Shopping list purchase or manual entry |
| discard | − | Expired / lost (reason) |
| dose | − | **Not a row:** the effective `taken` quantities in the dose log after the latest count |

- Never a single number overwritten by two phones.
- **Days remaining** = current stock ÷ scheduled daily consumption from the active regimen (exact rules: `shared/test-vectors/README.md`).
- **Low stock** when days remaining ≤ threshold, unless there is enough to finish the course → dashboard card + shopping list entry.

## Refills and shopping list
- A low-stock medication appears on the shopping list:
  - **Needs prescription first** if `requires_prescription` and the prescription is missing or expired → task "request prescription from GP".
  - **Ready to buy** otherwise (shows prescription validity).
- Ticking an item asks "How many did you buy?" and creates a `refill` stock movement.
- Portugal context: e-prescriptions have validity dates; refill lead time must include obtaining a new one.

## Pill organizer
The physical pill organizer a patient uses, and the "by time of day" grouping on the Medicines tab (D35).

### What is stored
One row per patient in `meds.pill_organizers` with `id = patient_id`, edited in place and last write wins; synced to every member. Only an owner or caregiver writes it (viewers read it; only an owner deletes).

- **`days`** — how many days one fill covers, 1..31. The setup screen has a number-of-days field (digits only, 1 to 31; outside that the field shows the error and Save waits), and a choice of 1 to 4 compartments a day. The default starts are 1 → 05:00; 2 → 05:00, 16:00; 3 → 05:00, 11:00, 17:00; 4 → 05:00, 11:00, 16:00, 21:00. Changing the number of days keeps the compartments; changing the compartment count replaces them with that count's defaults.
- **`compartments`** — a jsonb array of 1..4 sections of the day, each `{"starts":"HH:MM","label":string 1..40 or null}`. Starts are local wall-clock HH:MM and strictly ascending and unique; the immutable `meds.organizer_compartments_are_valid(jsonb)` validator enforces the shape in a CHECK constraint. A null `label` means the app shows its own localized default name for that position: for 1 "Every day"; for 2 Morning/Evening; for 3 Morning/Midday/Evening; for 4 Breakfast/Lunch/Dinner/Bedtime.
- **`week_start`** — no longer used by the app (D39): new rows get 1 and existing values are left alone.
- **`fill_groups`** — the user's filling groups (below), or null when they were never edited.
- **`filled_from`, `filled_through`, `filled_at`, `filled_by`** — no longer read or written by the app (D39); older versions stamped a fill here. `created_at`/`created_by`/`updated_at`/`updated_by` follow the other tables.

### Compartment mapping
Unless its filling group has its own space (below), a dose time belongs to the **last compartment whose `starts` <= its time**. A time **before the first start belongs to the LAST compartment** — the overnight wrap: with starts 05:00, 11:00, 16:00, 21:00, 04:30 goes in the 21:00 Bedtime compartment, not in Breakfast. Each compartment's displayed range runs from its start to one minute before the next start, with the last wrapping over midnight ("05:00 to 10:59", "21:00 to 04:59").

### Eligible forms
Only **tablet** and **capsule** medications go into the organizer. Drops, liquid, injection, inhaler, patch, cream and other forms are **"kept out of the organizer"**: the setup and fill screens list them separately when they have doses in the box, and the Medicines by-time view shows a form chip and "not in the organizer" when an organizer is set.

### Fill plan
The box is drawn with no dates, no weekday names and no weeks to move between (D39). The plan is computed on the phone from the organizer and the patient's medications and regimens:

- It covers the next `days` days, starting tomorrow. The user is not told a range: it only makes a course about to end, a changed dose or a stop come out right.
- A box of whole weeks (7, 14, 21 or 28 days) puts each day in its own weekday's column, Monday first, so a Monday pill is in the first column whatever day the box is filled. Any other box starts with tomorrow in its first column, and says so when something in it is not taken every day.
- `DoseSlotRules` expands each medication's regimens over those days. Each dose lands in its compartment by the mapping above, keyed `(column, compartmentIndex)`. Entries for the same medication in one cell are merged.
- **Amounts** are for the whole box and always have their unit. When a dose is fractional the row says how many to cut: `ceil(sum of fractional parts)` (e.g. ½ a tablet each day for 7 days = cut 4, keep the spare half).
- **Short stock** is shown only for tracked stock. The box is filled from its first column, and doses beyond the stock are left out: a dashed circle in the grid, one "Not enough for 7 days" card with how much of each medicine is missing (needed minus stock), and the same amount on the row. Doses still due today are not set aside.
- Medicines that do not go in every column are listed first, under "Only on some days", with their compartment and days.
### Filling groups
The list and the one-at-a-time walk follow groups the user names and orders ("Jejum", "Resto da manhã", "Almoço", "Jantar"), edited from **Edit groups** in the menu (D38). There are 1..20 groups with a name of 1..40 characters; until they are edited there is one per compartment, under the compartment's name.

- A group holds `(medication, compartment)` items, so a medicine taken in the morning and at dinner is two rows that can sit in different groups, each with its own quantity.
- A group has a space: a compartment all its pills go in, or "by time". The grid, the list and the one-at-a-time walk all follow it; reminder times never change. A group saved without one uses the compartment it is named after, else goes by time. A space the organizer no longer has goes by time.
- An item that no longer matches a dose is skipped. A dose nobody placed yet (a new medicine, a changed time) always goes where its time belongs: the last group with that space, else a by-time group with something for that compartment or the same medicine, else a group of its own at the end.
- A compartment is written out only when a group has another name than its compartment, or goes by time.
- In the list, half tablets carry over between the rows of one medicine: ½ in the morning and ½ at dinner for 7 days is "cut 4, keep the spare half" and then "cut 3 and use the spare half".
- The one-at-a-time walk has one step per medicine, where the groups first have it: every compartment it goes in is lit, with one line per different quantity ("Put 1 in each Breakfast compartment", "Put ½ in each Dinner compartment"). The last step returns to the overview to check the box.

### Filling is not recorded
The organizer is a guide to what goes where (D39): there is no "filled" button, no fill date and no tick boxes, and stock is not touched. Stock goes down as each dose is given, through the effective `taken` entries in `meds.dose_log` after the latest count (D6/D28); deducting at fill would count every dose twice.

## Events emitted
- `DoseConfirmed`, `DoseOverdue`, `StockLow`, `RegimenChanged`, `MedicationStopped`.

## Extension-point contributions
- Dashboard: "Needs attention" items, "Doses today", "Low stock".
- Tasks: request prescription, buy medication.
- Timeline: regimen started/changed/stopped.
- Notifications: dose reminder, medicine review.
