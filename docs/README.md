# Family Care documentation

Family Care is an Android app for managing a family's medications, appointments
and medical information. It works offline and syncs through Supabase and PowerSync.

## Run your own server

| Document | Contents |
|---|---|
| [self-hosting.md](self-hosting.md) | Set up your own Supabase and PowerSync Cloud accounts |
| [self-hosting-docker.md](self-hosting-docker.md) | Run everything on your own Docker host |

## Design

| Document | Contents |
|---|---|
| [vision-and-mvp.md](vision-and-mvp.md) | Product vision, users, MVP scope |
| [architecture.md](architecture.md) | Components, stack, module structure |
| [security-and-privacy.md](security-and-privacy.md) | Threat model, access control, encryption, audit, backups, GDPR |
| [decisions.md](decisions.md) | Decision log and open questions |
| [build-plan.md](build-plan.md) | Milestones M0–M7, testing, environments, costs |
| [domain/care-circle.md](domain/care-circle.md) | Users, patients, roles, reminder routing |
| [domain/medications.md](domain/medications.md) | Medications, regimens, doses, stock, pill organizer |
| [domain/appointments.md](domain/appointments.md) | Appointments, reminders, change push |
| [domain/patient-info.md](domain/patient-info.md) | Allergies, conditions, contacts |
| [domain/patient-lifecycle.md](domain/patient-lifecycle.md) | Archive, erase, export, activity |
| [ux/screens.md](ux/screens.md) | Navigation and main screens |
| [ux/design-system.md](ux/design-system.md) | Colour, type, sizing, components |

## Develop and operate

| Document | Contents |
|---|---|
| [backend/README.md](../backend/README.md) | Database, edge functions, local development, tests |
| [backend/powersync/README.md](../backend/powersync/README.md) | Sync Streams and the replication role |
| [ops/backup/README.md](../ops/backup/README.md) | Nightly backups and restore |
| [ops/meds-catalog/README.md](../ops/meds-catalog/README.md) | Building the medication catalogue |
| [shared/test-vectors/README.md](../shared/test-vectors/README.md) | Schedule and stock rules shared by app and server |

Decisions are numbered `D<n>` and never renumbered. A changed decision gets a new
entry that supersedes the old one.
