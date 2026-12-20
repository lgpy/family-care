# Self-hosting Family Care (bring your own backend)

Family Care can run against a Supabase project and a PowerSync instance that
**you** own. The public APK on the GitHub Releases page ships with no server
compiled in: on first launch it asks for your project's details, then signs you
in against your own backend. Your family's data lives only there.

This is the "bring your own backend" mode (decision D36). The family's own
builds (`-Pfamilycare.env=dev` / `prod`) still compile their server in and do
not show the setup screen.

## What you need

- A [Supabase](https://supabase.com) project (the free tier is enough for one
  family; EU region recommended).
- A [PowerSync](https://www.powersync.com) Cloud instance (free tier) pointed
  at that Supabase project, with the sync configuration below deployed.
- Optionally a Google OAuth **web client id** if you want "Sign in with
  Google". Without it the app signs in with email and password.

## 1. Supabase project

1. Create the project and note its **Project URL** (`https://<ref>.supabase.co`)
   and **publishable key** (Project Settings → API keys; it starts with
   `sb_publishable_`). Never put the `service_role` / secret key in the app.
2. Apply the schema. With the Supabase CLI:

   ```bash
   git clone https://github.com/lgpy/family-care.git
   cd family-care/backend
   npx supabase@latest link --project-ref <your-project-ref>
   npx supabase@latest db push --remote
   ```

   The migrations create the `core`, `meds`, `appointments` and `info` schemas,
   row-level security, the RPCs the app calls and the `powersync` publication.
   All of them are idempotent and additive; re-run `db push` after pulling a
   newer version of the repository.
3. Authentication: Authentication → Providers.
   - **Email**: enable it. Either turn "Confirm email" off (sign-up signs in at
     once) or leave it on (the app tells the user to open the link we sent).
   - **Google** (optional): enable it and paste your Web client id and secret.
     Add `https://github.com/lgpy/family-care` or your own site as a redirect
     URL if the provider asks.

## 2. PowerSync instance

1. Create a PowerSync Cloud instance connected to your Supabase project's
   database (use the Postgres connection string Supabase shows under Connect;
   PowerSync needs the replication role as described in its onboarding).
2. Open **Sync Streams**, paste the content of
   `backend/powersync/sync-config.yaml` from the repository and deploy it.
   It is the same file the family's own instances use: every stream is scoped
   to the signed-in user's care circles through `auth.user_id()`.
3. Copy the instance URL (`https://<id>.powersync.journeyapps.com`).

## 3. In the app

1. Install the public APK (GitHub Releases).
2. On **Connect your server**, enter:
   - Supabase URL: `https://<ref>.supabase.co`
   - Supabase publishable key: `sb_publishable_…`
   - PowerSync URL: `https://<id>.powersync.journeyapps.com`
   - Google sign-in client ID: optional; if given it must end in
     `.apps.googleusercontent.com`.
   The app checks that the Supabase project answers with that key before
   saving. The self-hosting guide link on the screen opens this document.
3. Sign in with email and password (or Google, if configured). "New here?
   Create an account" registers on your project.
4. Create your family circle, add the people you care for, then invite the
   other caregivers from **More → Family circle**. They install the same APK
   and enter the same server details.

To point the app at a different server later: sign out, then **Change server**
on the sign-in screen. The phone's local copy of the old server's data is
deleted when the new server is saved.

## What does not work on a self-hosted server

- **Server push notifications** (dose escalations, low-stock alerts,
  appointment changes). They need a Firebase project of the app's own, which
  a self-hosted server does not have. **Local reminders and alarms on the
  phone work normally**, including "Given ✓" and "Snooze" from the
  notification.
- **Sign in with Google** unless you entered your own client id and enabled
  the provider. Email and password always work.

## Updating

Pull the repository and run `npx supabase@latest db push --remote` again for
your project, and redeploy `backend/powersync/sync-config.yaml` if it changed.
Install newer APKs over the old one; your data stays on your server.

## Notes

- Data is encrypted on the phone (SQLite with a Keystore-wrapped key) and in
  transit (https), and row-level security on your Supabase project is what
  keeps families apart. It is not end-to-end encrypted, same as the family's
  own deployment.
- You are responsible for backups of your project. Supabase free projects
  pause after a week without activity; the app works offline meanwhile.
