# Family Care

An Android app for families who look after relatives together. It keeps
medicines, reminders, appointments, stock and allergies in one place, shared
between the caregivers.

[Website](https://family-care.lgpy.dev/) · [Download the APK](https://github.com/lgpy/family-care/releases/latest) · [Set up your server](docs/self-hosting.md)

## What it does

- **Doses:** confirm everything due at a given time in one tap, or mark single
  medicines as skipped. Doses nobody recorded in the last 7 days stay in a list.
- **Reminders:** alarms run on the phone and work without a connection.
- **Stock and shopping:** each dose given counts the box down, and medicines
  running low go on a shopping list.
- **Pill organizer:** shows what goes in each compartment.
- **Appointments:** one agenda for everyone, with reminders the evening before
  and an hour before.
- **Patient information:** allergies, conditions and emergency contacts.

The people you care for do not need an account. The app is in English and
Portuguese (Portugal).

## Getting started

You need Android 13 or newer and your own server. The public app has no server
built in, so your family's data stays on the one you choose:

- [Your own Supabase and PowerSync Cloud accounts](docs/self-hosting.md): the
  least maintenance.
- [Your own Docker host](docs/self-hosting-docker.md): the most control. Tested
  locally only so far.

Then install the APK from [Releases](https://github.com/lgpy/family-care/releases/latest),
enter your server details and sign in.

## Before you rely on it

- If one caregiver is reminded first and misses the dose, the other caregivers'
  phones check and alert them. **This is newer than v0.11.0**; until your version
  has it, choose to remind every caregiver. A phone that is offline can only say
  that it couldn't check.
- Data is encrypted on the phone and in transit, but **not end-to-end encrypted**:
  whoever runs the server can read it.
- You are responsible for backups of your server.

## Development

| Folder | Contents |
|---|---|
| `android/` | The app: Kotlin and Jetpack Compose |
| `backend/` | Supabase migrations, edge functions, tests and the PowerSync configuration |
| `ops/` | Backups, the Docker stack and the medication catalogue builder |
| `shared/test-vectors/` | Schedule and stock cases that app and server must both pass |
| `site/` | The website |
| `docs/` | [Design and setup documentation](docs/README.md) |

Building the app needs JDK 21 and the Android SDK (API 36). From `android/`:

```sh
./gradlew test
./gradlew :app:assembleDebug -Pfamilycare.env=public
```

See [backend/README.md](backend/README.md) to run the backend locally, and
[.githooks/README.md](.githooks/README.md) to turn on the secret scan before you commit.

## Licence

Family Care is free to use, change and share for noncommercial purposes under the
[PolyForm Noncommercial License 1.0.0](LICENSE.md). Commercial use needs separate
permission. Some included files and data have other terms, listed in
[NOTICE.md](NOTICE.md).
