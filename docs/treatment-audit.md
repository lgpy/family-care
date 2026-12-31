# Treatment audit

How treatments are prescribed, what the app can record today, and what to build. Written 2026-12-28 against app version 0.11.0. The audit itself changed no app code.

**Status:** the decisions and build order were agreed on 2026-12-28. Steps 1 (D41), 2 (D42) and 3 (D43) of the [build order](#build-order) are built; the rest is not. The audit was widened to everyday treatments the same day, and the three questions that raised are settled too. The session pills are treated as taken [at the clinic](#session-pills).

**The rule behind everything here:** the app records what was prescribed. It never suggests a dose, a time or what to do about a missed one. When an instruction is unclear, it asks a person.

The cases are common ways a medicine is prescribed. This repository is no place for anyone's health details.

## Summary

- The app handles medicines taken at fixed times, every day, on set weekdays or every N days. That covers most long-term tablets.
- It is weak wherever the instruction is anything else:
  - **Courses:** a 7-day course can be entered, but gives a false low-stock warning, cannot be extended and never shows as finished.
  - **Amounts that vary:** no range ("1 or 2"), no different amount on different weekdays, and no way to record an amount other than the planned one. This affects insulin, warfarin and pain relief.
  - **As needed:** cannot be recorded at all.
  - **Starting, stopping and pausing:** no pause, and no "until it gets better" or "until the pack ends".
  - **Events:** no doses tied to meals, symptoms, procedures or dialysis sessions.
- **An older app version silently ignores a schedule type it does not know**: no reminder, no missed-dose alert, no error. This must be solved before any new schedule type is used.
- The build order starts with three example cases, then widens to the patterns above.

## Three example cases

These are built first because fixed times handle them worst. They are not the whole audit: see [every pattern](#every-pattern).

| Case | Instruction | Meaning |
|---|---|---|
| 1 | A medicine for 7 days, then it ends | A course by days |
| 2 | A pill with each dialysis session, no end date | Taken **after** each session, no end |
| 3 | A pill with dialysis, "for 3 days of dialysis" | Taken **after** each session, for **3 sessions** |

When a session is **moved**, its doses move with it. When a session is **missed**, the app asks a caregiver what the clinic said and does nothing by itself.

### Entering them until this is built

- **Case 1:** set the end date to the start date plus 6 days. Expect a false low-stock warning if only the course's tablets are counted in.
- **Case 2:** weekdays, at the usual time after the session. If a session moves, the reminder will be on the wrong day.
- **Case 3:** weekdays, **without** an end date, and stop the medicine on the day of the third dose. An end date cannot be moved later if a session moves.

## What the app does today

Each claim was checked against the code.

| Claim | Evidence |
|---|---|
| Three schedule types: daily, weekdays, every N days | `Regimen.kt:16`, and the `meds.schedule_type` enum in `20261119120000_meds.sql:33` |
| Up to 12 fixed times, each with its own quantity | `RegimenRules.kt:32`, `meds.times_are_valid` |
| Optional inclusive end date | `Regimen.kt:128` |
| The new-medicine form sets it, the change screen does not | `MedicationFormScreen.kt:881`, `ChangeRegimenScreen.kt:134` (which also hides the dates, `showDates = false`) |
| A version is never edited in place | `RegimenRules.kt:120`, and the `meds.check_regimen` trigger |
| As needed, tapering and every N hours are deferred | `docs/domain/medications.md:31` |
| Nothing for a dialysis day or N sessions | No match in the app, backend or docs |

### Problems found

1. **False low stock on short courses.** Days left is stock divided by daily use, and "low" is at or below the threshold (7 days by default). Seven tablets for a 7-day course is "7 days left", so it goes on the shopping list on day one. The end date is never considered (`StockSummary.kt:258`, `:285`).
2. **A course cannot be extended.** The end date may only move earlier, on the phone and on the server. A change must take effect on or before the old end date, and the new version inherits that date (`RegimenRules.kt:139`, `:157`). The server would accept a new version that starts the day after the old one ends; only the app prevents it.
3. **A finished course does not look finished.** Doses stop, but the medicine is only "stopped" when someone stops it. It stays in the active list, and History shows no end.
4. **One medicine cannot have two schedules at once.** The server refuses overlapping date ranges for one medicine. This also rules out alternating doses. Entering the medicine twice splits its stock.
5. **A planned change is shown as the current schedule.** `MedicationWithRegimens.currentRegimen` picks the newest open version, even one that starts in the future. This matters for tapering.
6. **Unknown schedule types vanish.** `RegimenRow.toRegimen` returns null and the row is dropped. There is no minimum-version check anywhere.
7. **Only the planned amount can be recorded.** The dose log has a column for the actual amount, but the app always fills it with the planned one (`DoseSlotViewModel.kt:289`, `PowerSyncDoseLogRepository.kt:153`).
8. **A dose given at a clinic lowers home stock.** Every dose recorded as taken is deducted, whoever gave it (`StockSummary.kt:141`).
9. **Sessions have no home.** Appointments do not repeat, and the build fails if the medicines module depends on the appointments module (D5).

## What the research says

### How prescriptions are written

- **WHO** asks for how much, how often and any specific instructions, and says of "as required": "the maximum dose and minimum dose interval should be indicated" [1].
- **Portugal, electronic prescriptions.** Posology is a mandatory structured field made of quantity, frequency and duration [2]. Since Portaria 263/2023, quantity and frequency are mandatory and duration is optional; it is filled in automatically for long-term medicines [3].
  - Duration is a number of days, weeks, months or years, or one of: *duração prolongada*, *até próxima consulta*, *até final da embalagem*, *até melhoria dos sintomas* [2].
  - A published copy of the frequency list includes every N hours, alternate days, weekly, set weekdays, fasting, before and after meals, *toma única*, and SOS with an interval [4]. It has **no option for a dialysis session**, a taper or an on/off cycle, and SOS has no daily maximum. The list comes from a doctors' union, not an official publication.
  - So instructions like cases 2 and 3 probably reach a caregiver verbally or on paper. *This is an inference.*
- **Validity.** Prescriptions last 12 months, except short and medium-term medicines and handwritten prescriptions, which last 30 days [5]. The app already stores a validity date.

### HL7 FHIR

FHIR is the standard for exchanging health data. It is a useful checklist, not a format the app needs to adopt.

- `Timing.repeat` covers bounds (dates or a duration), a count of repetitions, frequency and period, days of the week, times of day, and meals with an offset in minutes [6][7].
- `Dosage` adds a sequence for steps, as needed, and a maximum dose per period, for example "2 tablets every 4 hours to a maximum of 8/day" [8].
- The event codes cover meals, waking and sleep. **There is no code for a dialysis session** [7]. A count of 3 means three repetitions, not three sessions. Even the standard needs free text for cases 2 and 3.

| Pattern | FHIR |
|---|---|
| Course by days / by doses | `boundsDuration` / `count` |
| By sessions, or after a session | Not expressible; free text plus `count` |
| As needed with a maximum | `asNeeded[x]`, `maxDosePerPeriod` |
| Taper | Several `Dosage` entries in `sequence` |
| Two schedules, alternating doses | Several `Dosage` entries |
| Every N hours | `frequency`, `period`, `periodUnit` |
| Food | `when` (AC before, C with, PC after a meal); `offset` only with before or after |
| One-off dose | `timing.event` |
| On/off cycle, pause | No dedicated element in `Timing` |

### Everyday treatments

These show which *instructions exist*. They are not advice.

| Kind | Published example |
|---|---|
| Bigger first dose | "200 mg on the first day then 100 mg once a day" [26] |
| Course that may be extended | "can be increased to 7 days based on clinical judgement" [27] |
| Start only if needed | "to use if symptoms do not start to improve within 48 hours or worsen at any time" [28] |
| Reducing in steps | "slowly reduce the dose to zero in a step-wise fashion" [29] |
| Range, gap and maximum | "One to two tablets every 6 hours when necessary up to a maximum of 8 tablets in 24 hours" [30] |
| Repeat within an attack | "repeat this at 5-minute intervals for a maximum of three sprays in total" [31] |
| After an event | "one capsule after each loose stool" [32] |
| Set by a blood test | Warfarin: the dose "depends on the prothrombin time, usually reported as the INR" [33] |
| Adjusted at home by a reading | Insulin: "2 units or 10% of insulin dose every 3 to 4 days" [34] |
| Before food | "on an empty stomach 30 to 60 minutes before your first meal of the day" [35] |
| Apart from other medicines | "at least two hours before or after iron salts" [36] |
| Patch | "change the patch every 3 days", on a different area of skin [37] |
| Eye drops | "leave a five minute gap between drops" of different kinds [38] |
| Every 6 months | "a single subcutaneous injection once every 6 months" [39] |
| Monthly | "1 capsule" per month [40] |
| Weekly pair | Folic acid weekly "on a different day to the methotrexate dose" [41] |
| Hold when ill, then restart | "temporarily withholding medication … and restarting once the individual is well" [42] |
| Stop before surgery | "at least 48 hours prior to elective surgery" [43] |
| Refused, then offered again | "consider waiting a short while before offering it again" [44] |
| Minimum gap, Portugal | "o intervalo mínimo entre duas tomas consecutivas é de 4 horas" [45] |

### Medicines around dialysis

These show which *instructions exist*. They are not advice.

| Instruction | Published example |
|---|---|
| Daily, but after the session on dialysis days | "administer the daily dose … after completion of hemodialysis treatment" [9] |
| Non-dialysis days only | "should only be dosed on non-dialysis days" [10] |
| A different dose on dialysis days | 100% of the dose after each session, a reduced dose on other days [11] |
| A short course by sessions | "30 mg after every hemodialysis cycle. Treatment duration not to exceed 5 days" [12] |
| With food | Exact timing "before, with or after food" [13] |

- **There is no single rule for a missed session.** Two medicines given at the clinic say to give the usual dose at the next session, and one adds a rule for a fourth weekly session [14][15]. No general rule for home medicines was found. One hospital's advice is to call the dialysis unit [16]. This supports asking a caregiver.
- **Mistakes in medicine lists are common.** One unit found 512 discrepancies across 228 dialysis patients [17]. An accurate, shareable history is worth protecting.

### Other apps

Taken from help pages, store listings and source code; none were tested.

| Feature | Example |
|---|---|
| Dialysis days | Dialysis Live: doses on the dialysis days saved in the profile [18]. Moved and missed sessions are not described |
| Course counted in sessions | None found |
| As needed with a minimum gap and 24-hour limit | As Needed [19]; Dosecast has the limit [20] |
| On/off cycles | MedTimer [21], Medisafe [22] |
| Pause | Medisafe, but not for as-needed medicines [23] |
| Tapering | Dosecast: "Not currently, no" [24] |
| Different doses at different times | Dosecast suggests entering the medicine twice, and warns that this confuses stock [24] |

Reviews of user feedback name inflexible schedules as a recurring complaint [25].

## Every pattern

"Matters" is this audit's estimate. "Step" refers to the [build order](#build-order); "Note" means it stays free text.

### Regular doses

| Pattern | Example | Today | How to enter it today | Matters | Step |
|---|---|---|---|---|---|
| Daily, weekly, every N days | Every Sunday | Yes | The three schedule types | Covered | |
| Different amount by time | 1 in the morning, ½ at night | Yes | Amount per time | Covered | |
| Every N hours, fits a day | Every 8 hours | Yes | 08:00, 16:00, 00:00 | Covered | |
| Every N hours, other | Every 36 hours, or N hours after the last | No | None | Low | 9 |
| Different amount by weekday | 5 mg Monday to Friday, 2.5 mg at weekends | No | Medicine entered twice; stock splits | **High** | 6 |
| Two schedules at once | Daily, plus an extra on Sundays | No | Medicine entered twice; stock splits | **High** | 6 |
| Alternating doses | 1 one day, ½ the next | No | Medicine entered twice, every 2 days | Medium | 6 |
| Calendar months or years | Monthly capsule, injection every 6 months | No | Every 30 or 180 days; the date drifts | Medium | 9 |
| Interval counted from the last dose | 6 months after the last injection | No | Change the schedule by hand each time | Low | 9 |
| On/off cycle | 21 days on, 7 off | No | Add the medicine again each cycle | Low | 9 |
| Two strengths for one dose | One 5 mg and half a 10 mg | Partly | Two medicines | Medium | Note |
| More than 12 times a day | Hourly drops | No | Split across two entries | Low | Note |

### Courses and changes

| Pattern | Example | Today | How to enter it today | Matters | Step |
|---|---|---|---|---|---|
| Course by days | 7 days, then stop | Partly | End date, worked out by hand | **High** (case 1) | 1 |
| Course extended after review | 5 days, then 2 more | No | Enter the longest date and stop early, or add it again | **High** | 1 |
| Course by doses | 10 doses | No | Work out the end date; wrong if it ends mid-day | Medium | 5 |
| Bigger first dose | 2 on day one, then 1 a day | Partly | Set the end date, then plan a change for day two | Medium | 7 |
| Tapering or building up | 4, then 3, then 2 a day | Partly | One planned change per step; the steps cannot be seen as a list | Medium | 7 |
| Pause and resume | Stop for 5 days, when ill or before surgery | No | Stop it, then add it again; stock and history split | **High** | 7 |
| Ends on something other than a date | Until the pack ends, the next appointment, or it gets better | No | Leave it open and stop by hand | Medium | 1 |
| Start only if needed | Antibiotic to use if no better in 48 hours | No | Add it when it is started | Medium | 8 |
| Around a procedure | During it and for 3 days after | No | A course by dates, redone if the procedure moves | Low | Note |
| One-off dose | One tablet before an exam | Partly | New medicine, start and end on one day, added before the dose is due | Medium | 6 |
| Review or test date | Review in 2 weeks | No | A note | Medium | 1 |

### Doses decided at the time

| Pattern | Example | Today | How to enter it today | Matters | Step |
|---|---|---|---|---|---|
| As needed, with a gap and maximum | 1 if in pain, 4 h apart, max 4 in 24 hours | No | A note; doses cannot be recorded | **High** | 8 |
| Dose range | 1 or 2 tablets | No | Pick one amount | **High** | 8 |
| Repeated within an attack | Every 5 minutes, at most 3 | No | A note | Medium | 8 |
| After an event | 1 after each loose stool | No | A note | Medium | 8 |
| Regular and as needed together | Twice a day, plus extra if needed | No | A note for the extra | Medium | 8 |
| Limit shared by two medicines | Two products that both contain paracetamol | No | A note | Medium | Note |
| Set by a test result | Warfarin by INR | Partly | Change the schedule after each result | **High** | 5b |
| Set by a reading | Insulin by blood glucose | No | A note; only the planned amount is recorded | **High** | 5b |

### Timing, food and how it is given

| Pattern | Example | Today | How to enter it today | Matters | Step |
|---|---|---|---|---|---|
| With or without food | Fasting, after lunch | Partly | "Fasting" chip or a note; no link to the time | Medium | 9 |
| Meals, waking or bedtime | 30 minutes before breakfast | Partly | A clock time | Medium | 9 |
| Apart from another medicine | 2 hours from iron | No | Choose the times by hand | Medium | Note |
| Patch on, then off | 12 hours on, 12 off | Partly | Putting it on is a dose; taking it off is a note | Medium | Note |
| Where it goes | Left eye, new skin site, each nostril | Partly | A note | Medium | Note |
| Continuous | Oxygen, tube feeding | No | A note | Low | Note |
| Refused, then offered again | Try again in 30 minutes | Partly | Skipped as refused, then corrected | Medium | Note |
| Given at a clinic | Injection given by a nurse | Partly | Recording it lowers home stock; leave stock untracked | Medium | 4 |

### Linked to dialysis

| Pattern | Example | Today | How to enter it today | Matters | Step |
|---|---|---|---|---|---|
| After a session | After each dialysis session | No | Weekdays; a moved session is wrong | **High** (case 2) | 4 |
| Course by sessions | For 3 sessions | No | Weekdays, stopped by hand | **High** (case 3) | 5 |
| Different dose on session days | 1 on session days, 2 on others | No | Medicine entered twice, by weekday | Medium | 6 |

## Recommended model

Keep versioned regimens, computed doses and the append-only log. Split a schedule into four independent questions, so patterns combine instead of each needing its own type.

| Question | Answers |
|---|---|
| **Which days?** | Daily, weekdays, every N days, *session days*, *non-session days*, *cycle*, *as needed* |
| **When that day?** | Clock times, or *before / during / after the session* plus minutes |
| **Until when?** | No end, a date, *N doses*, *N sessions* |
| **Which plan?** | *A medicine can have several plans, each with its own versions* |

*Italics are new.*

### Session calendar

- It lives in the shared core, because the medicines module may not depend on the appointments module (D5). The Agenda shows sessions next to appointments, and medicines read them to know when a dose is due.
- A **series** per patient: weekdays, start time, usual length, start date. It is versioned like a regimen, so a new timetable does not rewrite the past.
- A **change** for one session: moved (new date and time), missed, or extra. It is one row per session, with an id derived from the series and the original date, so two offline phones update the same row. The last write wins.
- Moving or missing a session never touches the dose log.

### Session doses

- The dose is due at the session's start, plus its usual length, plus any minutes prescribed.
- **A dose is identified by the session's original start, not its current time.** If the session moves from Wednesday to Thursday, a dose already recorded stays attached and is not asked for twice. `dose_log` needs no new column for this.
- Screens and reminders therefore need a separate "due" time. Today `scheduledLocal` is the identity, the display time and the grouping key.
- Queries that load log entries by date must allow for sessions moved further than their window (2 days either side).
- "Before" and "after" doses of one medicine are two plans.

### Counting sessions

- Progress is **computed** from the sessions and the log, never stored as a counter. Two phones cannot disagree about a number neither of them wrote.
- A missed session creates a question: *what did the clinic say?* Take the dose anyway, skip it and the session still counts, or skip it and the course continues for one more session.
- A dose forgotten or refused after a session that did happen creates a similar question: the course ends as planned, or continues for one more session.
- Until someone answers, the course does not end and nothing is assumed. The next dose is shown with the question attached.
- The answer is a log entry, so it syncs, is audited and can be corrected. "Course continues" needs one new skip reason.

## Effects on the rest of the app

**Reminders.** Session doses fit the existing 48-hour alarm plan. A session change must trigger a new plan at once. A phone that is offline still rings at the old time until it syncs, as with any schedule change today (D37).

"Not finished yet" is not today's snooze, which stays on one phone and does not delay the other caregivers' alerts (D26). It records a later end for that session, so it syncs and restarts the missed-dose clock for everyone. A phone that is offline may still alert at the first time.

**Missed doses.** A dose becomes due after the session, so escalation and the missed window count from the *moved* time. A missed session's dose is "waiting for an answer", not "missed". As-needed medicines have no due time and can never be missed.

**Stock.** Replace the average with a walk through the actual upcoming doses. An ending course is low only when the stock does not cover what is left, which fixes the false warning. Session doses follow the calendar. As-needed medicines have no forecast, so they warn at a number of units. Clinic doses must not reduce home stock. Session pills are often taken at the clinic, so this is part of step 4.

**Pill organizer.** Session doses go in the compartment of their due time. If a session moves or is missed after the box was filled, the app says which pill is in which compartment; it does not record filling (D39), so it can only say "if you already filled it". Counted courses only fill the doses that remain.

**History and export.** Add "course finished", "session moved" and "session missed". A session dose reads "after dialysis, moved from Wednesday". The PDF and JSON export must describe every new schedule, because a doctor may rely on it.

**Sync and server.** New tables need access rules, a sync stream with its test, audit, read-only archiving and erasure, like every patient table. Deploy migrations before the app version that writes to them; the server refuses unknown values, and a refused change is dropped with a notice instead of being retried.

### Older app versions

| Change | What an older version does |
|---|---|
| New schedule type | Drops the schedule. **No reminder and no alert.** It may show an older version as current |
| Stopping that medicine from it | Can stop the medicine for everyone |
| New nullable column | Ignores it: a session dose stored as "weekdays" would ring on the wrong day |
| `times` left empty | It is read as a required value, so the medicines query may fail. **Always fill it** |
| Two plans using known types | Reminders work. The current schedule and the stock forecast show only one plan |
| New skip reason | Drops the entry and shows the dose as missed (as in D40) |

Agreed protection, in this order:

1. A release that **recognises what it cannot read**: "This medicine needs a newer version of the app", shown on Today, instead of nothing.
2. Each phone reports its app version, so the app can name a phone that is out of date.
3. Only then, a release that can create the new schedules. It refuses while a caregiver's phone is out of date or unknown.

## Build order

Every step with a screen needs an approved mockup first (`AGENTS.md`). Each step is useful by itself.

| Step | What | Delivers |
|---|---|---|
| 1 (built, D41) | Courses by days: "for N days", extend, finished state, correct stock, end date on the change screen. Needed two new columns: the last dose, below, and the review date. Also a review date that reminds a caregiver to keep going, stop, or be reminded later | **Case 1** |
| 2 (built, D42) | Safe versions: recognise unknown schedules, report app versions | Protects every later step |
| 3 (built, D43) | Session calendar: weekly pattern, move, missed, extra, shown in the Agenda | Sessions visible to everyone |
| 4 | Doses linked to sessions, including non-session days, and doses taken at the clinic, which leave home stock alone | **Case 2** |
| 5 | Courses counted in sessions or doses, and the missed-session question | **Case 3** |
| 5b | Record the amount really given: "Given" stays one tap, with "Different amount" beside it. Both amounts are shown before saving, stock uses the real one, and the app never suggests an amount | Amounts that change from dose to dose |
| 6 | Several plans per medicine: extra doses, one-off, alternating, different dose on session days | Table rows above |
| 7 | Pause and resume; taper entered as a list of steps. The database already allows a gap between versions, but no screen can create one, planned steps are shown as current (problem 5), and stopping a medicine is permanent | |
| 8 | As needed: log a dose that has no scheduled time, dose ranges, show the last one, warn at the prescribed gap or maximum (over any 24 hours, not a calendar day) | |
| 9 | Food and meal times, calendar months, cycles, every N hours after the last dose | Only if needed |

**Ending partway through a day.** An end date includes the whole last day, so a course that ends at 08:00 needs a "no dose after" moment, the mirror of today's `first_dose_at`. The end date is still filled in, so an older app version also stops that day, but it would show the last day's remaining doses.

**As needed** shows the prescribed limits next to what was logged. It warns, but still lets a person record what really happened. It never says a dose is safe to take.

**Tests first.** Add hand-written cases to `shared/test-vectors` before steps 1, 4, 5, 5b, 6 and 8: a moved session, one moved across a clock change, a missed session in a counted course, an extra session, a dose logged before its session was moved, an amount different from the planned one, two plans sharing one stock, and an as-needed maximum across midnight.

## Decisions

| Question | Answer |
|---|---|
| What does "3 days of dialysis" mean? | 3 sessions |
| When are the session pills taken? | After the session |
| A session is moved | Its doses move with it |
| A session is missed | Ask a caregiver; the app decides nothing |
| "7 days", with the first dose partway through the day | Offer the full number of doses (three a day for 7 days is 21), show when the last one falls, and let the user change it before saving |
| The session happened but its dose was forgotten or refused | Ask a caregiver: the course ends as planned, or continues for one more session. It stays open until someone answers |
| When an "after the session" reminder rings | At the planned end of the session plus any delay set for that medicine, with "Not finished yet" to ask again later |
| A caregiver's phone has an old app version | Update every caregiver's phone first. The app refuses to create the new schedules while a phone is out of date or unknown, and names it |
| Where the session calendar lives | In the shared core, shown in the Agenda next to appointments. Moving a session there moves its doses |
| Can one medicine have several plans? | Yes, sharing one stock. Built after the three cases (step 6). Two plans due at the same time show both doses |
| What comes after the three cases | Step 5b (below), then steps 6 to 9 in the order listed |
| Can a caregiver record an amount different from the planned one? | Yes, straight after the three cases (step 5b). Amounts often do change, as with insulin |
| Should a medicine have a "review or stop by" date that creates a reminder? | Yes, with step 1. The date never stops the medicine: doses keep ringing until a caregiver chooses to keep going or stop |
| Should the app add up a daily maximum across two medicines? | No, that is too much. Step 8 warns only about each medicine's own limit, and the screen says it does not check other medicines |

## Session pills

- Session pills are treated as taken **at the clinic**, not once home. The dose is due when the session ends, with no travel time added, and must be recordable without lowering home stock. That part moves from step 9 to step 4.

## Not verified

- Most everyday examples come from UK sources. Portuguese leaflets and prescribing rules in PDF were not all checked, so only checked ones are cited.
- The official Portuguese frequency catalogue is not public; the list used is a union's copy [4].
- The BNF could not be opened from here, so it is not cited.
- The consolidated text of Portaria 224/2015 could not be rechecked for this document. The 2023 amendment was [5]; later amendments may matter for validity dates.
- Other apps' features are as documented by their makers. "None found" does not mean none exist.
- No code was run. The problems above come from reading it; confirm each with a failing test before fixing it.

## Sources

Opened and checked on 2026-12-28.

1. WHO, [Guide to Good Prescribing](https://iris.who.int/server/api/core/bitstreams/4e79820f-9519-4687-91f6-38b89f96d334/content)
2. SPMS, [Especificações técnicas relativas aos softwares de prescrição, V4.10](https://pem.spms.min-saude.pt/wp-content/uploads/2024/05/Especificacoes_tecnicas-relativas-aos-softwares-de-prescricao-de-medicamentos-e-produtos-de-saude.V.4.10.pdf), section 7.10
3. SPMS, [Alterações introduzidas pela Portaria 263/2023](https://www.spms.min-saude.pt/2023/11/prescricao-eletronica-medica-alteracoes-introduzidas-pela-portaria-n-o-263-2023/)
4. Sindicato Independente dos Médicos, [Nova PEM](https://simedicos.pt/pt/noticias/5340/nova-pem-spms-inferniza-trabalho-dos-medicos) (secondary source)
5. Diário da República, [Portaria 263/2023](https://files.diariodarepublica.pt/1s/2023/08/15900/0001600019.pdf), article 13
6. HL7, [FHIR R4 data type definitions](https://hl7.org/fhir/R4/datatypes-definitions.html)
7. HL7, [FHIR R4 event timing codes](https://hl7.org/fhir/R4/valueset-event-timing.html)
8. HL7, [FHIR R4 Dosage definitions](https://hl7.org/fhir/R4/dosage-definitions.html); [R5 Dosage](https://hl7.org/fhir/R5/dosage.html) splits "as needed" from its reason
9. DailyMed, [Descovy label](https://dailymed.nlm.nih.gov/dailymed/fda/fdaDrugXsl.cfm?setid=06f66e98-e6ee-4538-9506-6c1282cc14c1&type=display)
10. eMC, [Lokelma SmPC](https://www.medicines.org.uk/emc/product/10074/smpc)
11. DailyMed, [Fluconazole injection label](https://dailymed.nlm.nih.gov/dailymed/drugInfo.cfm?setid=22ebc3fb-ee81-44bd-a6e3-5e759ee724a8)
12. DailyMed, [Tamiflu label](https://dailymed.nlm.nih.gov/dailymed/fda/fdaDrugXsl.cfm?setid=ee3c9555-60f2-4f82-a760-11983c86e97b&type=display)
13. NICE, [NG203 recommendations](https://www.nice.org.uk/guidance/ng203/chapter/Recommendations)
14. eMC, [Kapruvia SmPC](https://www.medicines.org.uk/emc/product/13735/smpc)
15. eMC, [Parsabiv SmPC](https://www.medicines.org.uk/emc/product/4417/smpc)
16. Dudley Group NHS, [Why is it important not to miss a dialysis session?](https://www.dgft.nhs.uk/pil/why-is-it-important-not-to-miss-a-dialysis-session)
17. Chan et al., 2015, [Medication reconciliation in a haemodialysis unit](https://pubmed.ncbi.nlm.nih.gov/25703922/) (abstract)
18. [Dialysis Live, App Store](https://apps.apple.com/us/app/dialysis-live-kidney-care/id6777509941)
19. [As Needed, App Store](https://apps.apple.com/us/app/as-needed/id6714469235)
20. [Dosecast user guide](https://dosecast.com/users-guide)
21. [MedTimer, scheduling reminders](https://github.com/Futsch1/medTimer/blob/main/docs/help/scheduling-reminders.md)
22. [Medisafe, custom cycle](https://help-center.medisafe.com/en/articles/8537443-how-to-add-a-medication-with-a-custom-cycle)
23. [Medisafe, make a medication inactive](https://help-center.medisafe.com/en/articles/8103209-how-do-i-make-a-medication-inactive)
24. [Dosecast FAQ](https://dosecast.com/faq)
25. Park et al., 2019, [Apps targeting medication adherence: user reviews](https://pmc.ncbi.nlm.nih.gov/articles/PMC6374723/)
26. NICE, [NG141 recommendations](https://www.nice.org.uk/guidance/ng141/chapter/Recommendations)
27. NICE, [NG153 recommendations](https://www.nice.org.uk/guidance/ng153/chapter/Recommendations)
28. NICE, [NG109 recommendations](https://www.nice.org.uk/guidance/ng109/chapter/Recommendations)
29. NICE, [NG222 recommendations](https://www.nice.org.uk/guidance/ng222/chapter/recommendations)
30. eMC, [product 4459 SmPC](https://www.medicines.org.uk/emc/product/4459/smpc)
31. eMC, [product 674 patient leaflet](https://www.medicines.org.uk/emc/product/674/pil)
32. eMC, [product 12451 SmPC](https://www.medicines.org.uk/emc/product/12451/smpc)
33. eMC, [product 5766 SmPC](https://www.medicines.org.uk/emc/product/5766/smpc) (warfarin)
34. Leeds Community Healthcare NHS, [How do I adjust insulin doses?](https://leedscommunityhealthcare.nhs.uk/our-services-a-z/diabetes/how-do-i-adjust-insulin-doses/)
35. NHS, [Levothyroxine](https://www.nhs.uk/medicines/levothyroxine/)
36. eMC, [product 12153 SmPC](https://www.medicines.org.uk/emc/product/12153/smpc) (levofloxacin)
37. NHS, [Fentanyl](https://www.nhs.uk/medicines/fentanyl/)
38. Moorfields Eye Hospital, [How to use your eye drops](https://www.moorfields.nhs.uk/for-patients/information-hub/how-to-use-your-eye-drops)
39. eMC, [product 568 SmPC](https://www.medicines.org.uk/emc/product/568/smpc) (denosumab)
40. eMC, [product 14393 SmPC](https://www.medicines.org.uk/emc/product/14393/smpc)
41. NHS Specialist Pharmacy Service, [Folic acid with methotrexate](https://sps.nhs.uk/articles/using-folic-acid-with-methotrexate-in-rheumatoid-arthritis/)
42. NHS Scotland, [Medication sick day guidance](https://www.rightdecisions.scot.nhs.uk/polypharmacy-guidance-appropriate-prescribing-making-medicines-safe-effective-and-sustainable-2026-2029/hot-topics/other/medication-sick-day-guidance/)
43. eMC, [product 13806 SmPC](https://www.medicines.org.uk/emc/product/13806/smpc) (apixaban)
44. NICE, [NG67 recommendations](https://www.nice.org.uk/guidance/ng67/chapter/Recommendations)
45. SNS 24, [Febre](https://www.sns24.gov.pt/pt/tema/sintomas/febre/)
