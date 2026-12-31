# Design review of every screen

Reviewed 2026-12-31 on version 0.14.0 (debug build, `pixel` emulator, dev server), with invented people: 3 people with 14, 10 and 7 medicines, plus an older test person with 3. Appointments, regular sessions and a pill organizer were added too. The clock was set to about 14:00.

**How each part was checked**

- Seen running in light mode, English: every screen listed below except those marked "code only".
- Seen in dark mode, European Portuguese and 200% text: the main screens (Today, missed doses, doses to confirm, patients, profile, medicine detail, refill, recount, organizer fill, Agenda, appointment detail and form, Shopping, More, reminders, family circle, edit patient).
- Not checked: 150% text, tablets, TalkBack by ear (labels were read from the accessibility tree), a circle with several members.
- Code only: sign-in, server setup, create or join a circle. Reaching them means signing out of the dev account.

**Status:** ranking written, all six mockup groups decided 2026-12-31. Build step 1 (giving doses and Today) is built, tested and checked on the emulator in light, dark, Portuguese and 200% text. Build step 2 (Appointments and Patients dates) is built, tested and checked the same way, with small fixes 12 (Add button names), 21 (empty band) and the appointments part of 15 (Portuguese). Build step 3 (allergies "None known") is built, tested and checked the same way, and a person's Appointments tab got the Agenda's "Past" button. Its migration `20261231120000_no_known_allergies.sql` is on dev, where a real save was checked, but not on production. It must go there before phones get the app: without it the server refuses the save and the app undoes it. Build step 4 (organizer without days) is built, tested and checked the same way; "The week starts on" was removed from the setup and "Edit groups" moved to the menu. Afterwards the phone's Back button was made to go to the previous medicine while filling one at a time. Build step 5 (medicine page and stock) is built, tested and checked the same way, with the Patch icon from 19. Left from 22 and 23: the time on every row under its own heading in a person's medicines (no mockup), and "Morning" in the medicine form against "Breakfast" in the list (waits with the form). Build step 6 (Settings) is built, tested and checked the same way. It also fixed an older fault: a late dose made the phone report that its reminders were not all set, so Home and More asked for a fix that could not help. How long before the others are alerted, and before a dose is missed, is now picked from a list; a time set earlier that is not on the list is kept.

## Ranking: real problems, worst first

### A. Can mislead someone about care

1. **"None known" for allergies is thrown away.** Add patient offers it, but nothing is stored (`PatientFormViewModel.kt`, "the record has no 'none' value"). Info then says "No allergies or conditions recorded yet", so "we checked, there are none" looks the same as "nobody asked". *Change:* store the answer and show "No known allergies". Needs a data change as well as a design.
2. **The time shown when giving a dose is not the time saved.** The sheet says "At 08:00", but today's doses are saved as given at the moment of pressing. The chip cannot be tapped, so the real time of a late dose cannot be entered. Only doses from earlier days allow it. *Change:* show the time that will be saved, and let it be changed.
3. **Patients shows the next appointment as a weekday only.** "Tue · Exam" was 12 January, not the coming Tuesday. "Wed · Consultation" was a week away and looked like today. *Change:* Today, Tomorrow, a weekday within 6 days, otherwise a date.
4. **An appointment can be saved in the past, and then seems to vanish.** The form opens on today at 09:00 even in the afternoon, and saves without a word. The Agenda then said "No appointments yet". "Show past" adds past items *below* everything upcoming, so on a long list the button seems to do nothing. *Change:* start from the next sensible time, warn about a past one, and make past appointments easy to reach.
5. **Filling the organizer mid-week plans doses that are over.** On Wednesday afternoon it still planned Tuesday and Wednesday morning, so amounts to take out and "3 short" warnings were too high. *Change:* no dates at all (user, 2026-12-31): the screen only helps fill a box, so nothing can be "over". Counting from the next dose was rejected.
6. **Today: warnings push the doses off the screen.** With four people the amber card has seven rows, and one upcoming dose is partly visible. At 200% text no dose is visible without scrolling. People in the card are in no set order. *Change:* keep one line per person (picked 2026-12-27) but shorten or merge the rest, and sort by most urgent.
7. **Doses can be given hours early with one press.** "Give all 4" for 20:00 is a full-size button at 13:41, with nothing to mark it as early. *Change:* a quieter control until the dose is near, or a check before saving. (The button was not pressed in the review.)
8. **Missed doses and Today do not name the medicines.** A row shows pill drawings and "8 medicines", then asks "It was given / Not given" for all 8. Most pills are white and round, so the drawings do not tell them apart. *Change:* names one tap away, or listed on the row.

### B. Wrong, missing or unreadable

9. **Amounts without a unit.** Medicine page "1 at 08:00, daily" and "08:00 · 1" (should be "1 tablet"); refill "Now 5"; organizer "Take out 6", "Put 1", "6"; "Needs 6, only 3 in stock".
10. **Recount has the wrong word.** "How many **tablet** are there now?" In Portuguese it shows the English word: "Quantidade atual (tablet)". It also does not show the current count.
11. **Patients names only one low medicine.** Today counted five across two people; each card named one, with no "+2".
12. **The Add buttons have no name for TalkBack.** Seen on Patients and the medicines list; Agenda uses the same code.
13. **The "couldn't be saved" banner does not say what was lost.** "A change to your family's data … was undone (another reason)", while the item was still listed. *Change:* name the item and say what to do.
14. **Pills almost disappear in the organizer grid in light mode.** White on white, with a pale outline. Dark mode is fine.
15. **Portuguese gaps.** Appointment detail shows "Fasting, SNS card" in English because the text is stored in the language it was added in. The person is "Pessoa" in some places and "Doente" in others. "Preencher semana" opens "Encher o organizador".
16. **Reminders: the counts disagree.** More says "2 things to fix"; the page lists 3 with a Fix button. "Reminder channel" and "Exact alarms" are technical, and "Battery optimisation: on" reads as good but is a problem.
17. **Family circle shows an error and "No pending invitations" together.** Only one can be true.
18. **Activity shows internal codes.** "added appointment blood_test", "checkup". It uses 12-hour time while the rest uses 24-hour. Adding one medicine makes several entries.
19. **Wrong drawings for medicines that are not pills.** Liquid, inhaler, injection and cream show a capsule. The Patch button in the medicine form still has the old plaster icon.
20. **200% text on the profile.** The header, allergies, tabs and organizer card fill the screen before the first medicine. The Info and History tabs are cut off. The clock icon touches the edge of the "By time of day" button.

### C. Repetition and consistency

21. **Large empty band above five screens.** Medicine form, appointment detail, appointment form, regular sessions form and medicines list add the status bar space twice (nested `Scaffold` without `contentWindowInsets`). Small fix, no mockup needed.
22. **Repeated information.** 08:00 in the heading and on every row; time and amount twice on the medicine page; the appointment's title again on its next line; "Breakfast" under every medicine in Filling groups; "No prescription needed" on every row of "Ready to buy"; "Mon, Tue, Wed, Thu, Fri, Sat, Sun" plus "7 days" for a daily medicine.
23. **One thing, several names.** "Bought" opens "Record refill"; "Prescription needed" and "Prescription missing"; "Circle members" opens "Family circle"; "Morning" in the form and "Breakfast" in the list.
24. **"Discard" in the medicine menu does not say what.** It discards stock, and sits next to the red "Stop".
25. **Titles look different from screen to screen.** Some bold, some not, with different side spacing (Activity, About, Your name, Family circle, appointment detail, Change dose).
26. **Red is used for more than allergies and danger.** Prescription needed, stopped medicine, cancelled appointment, no main caregiver. The design system keeps it for allergies and errors.
27. **Appointment detail is mostly buttons.** Three large buttons outweigh the appointment.
28. **Edit patient mixes too much.** "Reminder policy" and "Primary caregiver" are jargon, and "Who gets reminded" opens this whole form.
29. **Small grammar.** "Sun breakfast stay without it".

## Matters of taste

- Empty Agenda has two "New" buttons.
- Age is a bare number in Patients.
- The Allergies tag in Patients does not name the allergy (the profile does).
- "Give all" is sometimes beside the person and sometimes below.
- "Clear all 50" is the first thing on Missed doses. It does ask first and explains well.
- The next appointment tag on Today stretches across the whole card.

## Screen by screen

| Screen | For | What is wrong | Change |
|---|---|---|---|
| Today | What to do now | 6, 7, 8 | Shorter warnings, doses first |
| Doses to confirm | Record today's late doses | 2, 8 | Names, real time |
| Dose slot | Give or skip each medicine | 2 | Time that is really saved |
| Missed doses | Record earlier days | 8 | Names on the row |
| Patients | Find a person, spot trouble | 3, 11, 12 | Clear date, "+2", label |
| Profile: Medicines | See all medicines | 19, 20, 22 | Less repetition, right drawings |
| Profile: Appointments | One person's visits | 4 | Same past rule as Agenda |
| Profile: Info | Facts for the doctor | 1 | "No known allergies" |
| Profile: History | What changed | Nothing major found | None |
| Patient form | Add or edit a person | 1, 28 | Plain words, split reminders |
| Edit info | Allergies, conditions, contacts | 1 (no "none" choice) | Add it here too |
| Medicine detail | One medicine's facts | 9, 22, 23, 24 | "1 tablet at 08:00, every day" once |
| Refill, recount | Keep stock right | 9, 10, 23 | Units, current count, one name |
| Pill look | Match the real pill | Nothing major found | None |
| Medicine form | Add a medicine | 19, 21, typed dates | **Wait** |
| Change dose or schedule | Change treatment | 9, 25, typed dates | **Wait** |
| Shopping | What to buy | 22, 23 | Drop "No prescription needed" |
| Organizer setup | Shape of the box | First field touches the header | Add space |
| Filling groups | Order of filling | 22 | Show the box only when it differs |
| Organizer fill | What goes where | 5, 9, 14, 29 | From now on, units, darker pills |
| Agenda | What is coming | 4, 12 | Past easy to reach |
| Appointment detail | One visit | 15, 21, 22, 27 | Facts first, quieter buttons |
| Appointment form | Add a visit | 4, 21 | Sensible start time |
| Regular sessions | Same days every week | 21 | Fix the band |
| Reminders | Make alarms work | 16 | Plain words, one count |
| Who gets reminded | Who is alerted | 28 | Only reminder choices |
| Family circle | Members and invites | 17, 23, 25 | One message, one name |
| Activity | Who changed what | 18, 25 | Plain words, 24-hour time |
| More | Everything else | 16, 23 | Same count and names |
| About, Your name | App details, your name | 25 | Same title style |
| Sign-in, server setup, create or join a circle | Get started | Code only, not judged visually | Review later |

**Why "wait":** steps 1 to 3 of `docs/treatment-audit.md` are built and steps 4 to 9 are not. Those steps change the medicine form and the schedule screens, so redesigning them now would be done twice. The Patch icon (19) and the empty band (21) can be fixed without waiting.

## Works well

- Dark mode: readable everywhere it was checked.
- The session menu and "Move this session": clear choices, and it says what will change.
- Filling one medicine at a time.
- The clear-all question on Missed doses explains exactly what happens.

## Mockup groups

| Group | Covers | Decision |
|---|---|---|
| 1. Today and giving a dose | 2, 6, 7, 8 | Requested picked on all four, 2026-12-31. No medicine names on overviews: pictures only, names after a tap. Needs a go-ahead before building. |
| 2. Patients and allergies | 1, 3, 11 | Requested picked on both, 2026-12-31. Allergies needs a data change. Needs a go-ahead before building. |
| 3. Appointments | 4, 15, 27 | Requested picked on all three, 2026-12-31. The Portuguese gaps (15) are text fixes and were not mocked up. Needs a go-ahead before building. |
| 4. Organizer | 5, 14, 22 | The drawn box with no dates, its list without days, and simpler filling groups picked, 2026-12-31. Greying past days was rejected: "the pill organizer shouldnt have days, its just a help utility to fill my pill organizers". Changes D39. |
| 5. Medicine page and stock | 9, 10, 22, 23, 24 | Requested picked on all four, 2026-12-31. |
| 6. Settings | 16, 17, 18, 25, 28 | Built 2026-12-31. Requested picked on all four. |

## Suggested build order

All six steps were approved 2026-12-31.

1. **Giving doses and Today** (2, 6, 7, 8): the time saved, "Give all" only near the dose, Today, Doses to confirm, Missed doses.
2. **Appointments and Patients dates** (3, 4, 11, 27): no filled-in time, note for a passed time, Past, real dates in Patients.
3. **Allergies "None known"** (1): needs a database change first, and must work with phones still on an older version.
4. **Organizer without days** (5, 14, 22): replaces the dated range in D39; update `docs/domain/medications.md`.
5. **Medicine page and stock** (9, 10, 22, 23, 24).
6. **Settings** (16, 17, 18, 25, 28).

Small fixes with no mockup, to do along the way: 12 (Add button names), 15 (Portuguese), 19 (Patch icon), 21 (empty band), 29 (grammar).

Still without a mockup: 13 (the "couldn't be saved" banner), the other drawings in 19, 20 (200% text on the profile), and the rest of 26 (red for stopped medicines, cancelled appointments and no main caregiver).