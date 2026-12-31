# Shared test vectors

Language-neutral fixtures for the dose-slot calculation and the derived dose
status. The Kotlin app, `android/feature/medications/domain` (M3), reads them.
The TypeScript server implementation was removed with server push (D37), so
only the app implementation remains today; the fixtures stay neutral for any
future port.

The app's tests read these files from the Gradle test classpath. **Do not
generate them from an implementation**: add a case by hand, compute its
expected values independently (paper, a zone table, a different library), and
change the implementation until it matches. A vector that was produced by
dumping an implementation's output only tests that the implementation is
stable, not that it is right.

## Files

| File | What it covers |
|---|---|
| `dose-slots.json` | regimen versions → the slots due in a date range |
| `dose-status.json` | one slot + its log entries + a clock → the derived status |
| `stock.json` | ledger + dose log + regimens + a date → stock, days remaining, low stock, shopping status (M5) |

## Encoding

- **Dates** are ISO-8601 local dates: `YYYY-MM-DD`.
- **Local slot times** are ISO-8601 local date-times with **minute precision and
  no zone**: `YYYY-MM-DDTHH:MM`. (A slot's identity is
  `(regimen_id, scheduled_local)`; it never carries an offset.)
- **Instants** are ISO-8601 UTC with a trailing `Z` and seconds:
  `YYYY-MM-DDTHH:MM:SSZ`.
- **Quantities** are JSON **numbers** in plain decimal notation with at most
  three decimal places, never strings and never exponent form: `1`, `0.5`,
  `0.125`. `1` and `1.0` are the same quantity; compare numerically, not as
  text. The database column is `numeric(6,3)` and the valid range is
  `0 < quantity ≤ 100`.
- Enums use the database values: `daily` / `weekdays` / `every_n_days`,
  `taken` / `skipped`, `refused` / `not_needed` / `unavailable` / `other`.
- Unknown fields must be ignored by a reader; unknown enum values are a test
  failure, not a default. The point of the vectors is to catch silent drift.

## `dose-slots.json`

`cases[]`:

| Field | Meaning |
|---|---|
| `name` | Unique, descriptive, stable (referenced in failures). |
| `regimens[]` | Regimen versions, already normalized (times sorted, quantities plain). |
| `from`, `to` | Local dates, **both inclusive**. |
| `expected[]` | Every slot, in the required order (below). |

A regimen object:

| Field | Meaning |
|---|---|
| `id`, `medication_id` | String ids; the medication is only carried through to the slot. |
| `schedule_type` | `daily`, `weekdays`, `every_n_days`. |
| `weekdays` | ISO bitmask, Monday = 1, Tuesday = 2, …, Sunday = 64; `1..127`; `null` unless `weekdays`. |
| `interval_days` | `2..365`, anchored on `start_date`; `null` unless `every_n_days`. |
| `start_date`, `end_date` | Local dates in `time_zone`; `end_date` inclusive or `null`. |
| `time_zone` | IANA zone id, e.g. `Europe/Lisbon`. |
| `times[]` | `{ "time": "HH:MM", "quantity": number }`, 1–12 entries, unique times, sorted. |
| `first_dose_at` | Optional instant. No slot exists before it; a slot exactly at it counts. |
| `last_dose_at` | Optional instant, only with an `end_date`. No slot exists after it; a slot exactly at it counts. |

An expected slot: `regimen_id`, `scheduled_local`, `instant`, `quantity`.

### Rules the vectors assume

- **Schedule:** `weekdays` occurs when the bit for the date's ISO weekday is
  set. `every_n_days` occurs when
  `(date − start_date) in days % interval_days == 0`; the anchor is the start
  date, not the range start.
- **Bounds:** a regimen applies from `start_date` through `end_date`, both
  inclusive. Dates outside produce nothing.
- **Regimen dates are local dates in the regimen's `time_zone`.**
- **Slot identity is the local wall-clock time.** Each configured time on a
  qualifying date produces exactly one slot, even when a DST change makes two
  wall-clock times resolve to the same instant.
- **Ordering:** by `instant`, then `medication_id`, then `scheduled_local`, then
  `regimen_id`. (The first key is what the product needs; the rest make ties
  deterministic.)
- **Gap (spring forward):** a wall-clock time that does not exist is moved
  **forward by the length of the gap**. `Europe/Lisbon` 2026-03-29 01:30 (WET →
  WEST at 01:00, one-hour gap) becomes 02:30+01:00, so its instant is
  `2026-03-29T01:30:00Z`. Its `scheduled_local` stays `2026-03-29T01:30`.
- **Overlap (fall back):** an ambiguous wall-clock time uses the **earlier
  offset**. `Europe/Lisbon` 2026-10-25 01:30 (WEST → WET at 02:00) is
  01:30+01:00, so its instant is `2026-10-25T00:30:00Z`, not `01:30:00Z`.
- **Zones without DST in 2026** (e.g. `America/Sao_Paulo`, UTC−3) simply use
  their fixed offset; the vectors include one to catch a hard-coded Lisbon.

The Lisbon transitions in 2026 are 29 March 01:00 WET → 02:00 WEST and
25 October 02:00 WEST → 01:00 WET.

## `dose-status.json`

Top-level `escalation_delay_minutes` and `missed_window_minutes` are the
defaults (a patient's settings; 30 and 120 minutes). A case may override
either. A case has:

| Field | Meaning |
|---|---|
| `slot` | `regimen_id`, `medication_id`, `scheduled_local`, `instant`, `quantity`. |
| `entries[]` | Zero or more dose-log entries (database field names, below). |
| `now` | The clock, an instant. |
| `expected` | `{ "state": "...", "confirmation_count": n, "confirmed_twice": bool }`. |

Entries use the database `meds.dose_log` shape: `id`, `regimen_id`, `medication_id`,
`scheduled_local`, `outcome`, `skip_reason`, `note`, `actual_at`,
`actual_quantity`, `confirmed_by`, `given_by_user_id`, `given_by_other`,
`given_by_name`, `corrects_entry_id`.

States: `upcoming`, `due`, `overdue`, `missed`, `taken`, `skipped`.

### Corrections

An entry named by another entry's `corrects_entry_id` is **void** and never
counts. The correcting entry counts. Corrections are new rows; nothing is edited
(D6). If two non-void entries remain, the slot is a double confirmation.

### Boundary rules (inclusive)

With `s = slot.instant`, `e = escalation_delay_minutes`, `m =
missed_window_minutes`:

| Condition | State |
|---|---|
| `now < s` | `upcoming` |
| `now == s` | `due` |
| `now <= s + e` | `due` (so `now == s + e` is still due) |
| `now == s + e + 1s` | `overdue` |
| `now <= s + m` | `overdue` (so `now == s + m` is still overdue) |
| `now == s + m + 1s` | `missed` |
| effective entry exists | `taken` / `skipped`, whatever the clock says |

The missed window is evaluated **before** the escalation delay, so a patient
whose missed window is shorter than the escalation delay still becomes `missed`
once the window has passed (see the last case). With the documented defaults
(30 < 120) the two orders agree.

When several effective entries exist, the state is the outcome of the **latest**
by `actual_at` (ties by `id`); `confirmation_count` counts all of them and
`confirmed_twice` is `confirmation_count > 1`. The UI shows one dose, plus
"Already given by …" / "confirmed twice".

## `stock.json` (M5)

A case has `name`, `today` (local date), `medication`
(`low_stock_threshold_days`, `requires_prescription`,
`prescription_valid_until`), `regimens[]` (as above), `movements[]`
(`meds.stock_movements` shape: `id`, `kind`, `quantity`, `occurred_at`),
`dose_log[]` (the `meds.dose_log` shape above) and
`expected { stock, daily_consumption, days_remaining, needed_to_finish, low, shopping_status }`
(`needed_to_finish` may be left out when it is `null`).
Compare numbers with a tolerance of `1e-9`.

### Rules

- **Movement kinds:** `count` (a stocktake: "there are N now", also the opening
  balance), `refill` (+N), `discard` (−N). Quantities are positive except a
  `count`, which may be `0`. There is no "dose" movement row: doses come from
  the dose log (D6 — the dose log already *is* an append-only ledger).
- **Baseline:** the `count` with the latest `occurred_at` (ties by `id`, the
  greater wins). Without any count the baseline is `0` at the beginning of time.
- **Stock** = in time order, baseline + Σ refills − Σ discards with `occurred_at` **after** the
  baseline − Σ taken quantities of the **effective** dose-log entries with
  `actual_at` **after** the baseline. Movements/doses at or before the baseline
  instant are already reflected in the count.
- **Effective entries:** as in `dose-status.json` — an entry named by another
  entry's `corrects_entry_id` is void. Every non-void `taken` entry deducts, so
  a double confirmation deducts twice (the dose was really given twice).
  `skipped` never deducts. A `taken` entry with `actual_quantity = null`
  deducts its slot's quantity: the regimen's `times[]` entry whose `time`
  equals the time part of `scheduled_local` (0 if none).
- **A refill starts from at least 0:** before adding a refill, a negative running
  stock becomes `0`, so doses recorded before anyone counted never eat into the
  box just bought. At the same instant, doses and discards come before refills.
- Stock is otherwise **not** clamped; it can go negative (doses recorded without a
  count). The UI shows `max(stock, 0)`.
- **Active regimen:** the regimen with `start_date ≤ today ≤ end_date` (or no
  end date); if several, the latest `start_date`. None ⇒ consumption `0`.
- **Daily consumption** of the active regimen, with `Q = Σ times[].quantity`:
  `daily` → `Q`; `weekdays` → `Q × popcount(weekdays) / 7`;
  `every_n_days` → `Q / interval_days`.
- **Days remaining:** `null` when consumption is `0`; `0` when stock `≤ 0`;
  otherwise `floor(stock × P / (Q × K))` with `P` the period in days and `K`
  the occurrences per period (`daily`: P=1, K=1; `weekdays`: P=7,
  K=popcount; `every_n_days`: P=interval_days, K=1). **Multiply before
  dividing**: `18 × 7 / 3` is exactly 42, whereas `18 / (3/7)` in floating
  point can floor to 41.
- **Needed to finish:** `null` while any regimen has no end date. Otherwise the
  sum of the quantities of the slots from `today` to the last end date that have
  no effective dose-log entry, taken or skipped.
- **Low** when `days_remaining` is not `null` and `≤ low_stock_threshold_days`,
  except when the stock is at least `needed_to_finish`: a treatment that will end
  before the stock does is never low.
- **Shopping status** (only when low, else `null`): `needs_prescription` when
  `requires_prescription` and the validity date is `null` or **before** `today`
  (valid through the date itself); otherwise `ready_to_buy`.

## Adding a vector

1. Pick a name that says what rule it pins (`spring-forward-lisbon…`, not
   `case-7`).
2. Compute the expected values by hand, from the zone's rules — not by running
   the code under test.
3. Append the case to the file. Keep `expected[]` in the required order.
4. Run the Kotlin tests (`./gradlew :feature:medications:domain:test` from
   `android/`).
5. If the implementation disagrees, fix the implementation unless the vector
   itself is wrong — and then say why in the commit.

Do not renumber or rename existing cases: failures elsewhere point at them by
name.
