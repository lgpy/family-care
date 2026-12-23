# Bring your own cloud backend (Supabase + PowerSync)

Family Care's public APK ships with **no server compiled in**. On first launch it
asks for a Supabase project and a PowerSync instance that **you** own, then signs
you in against that backend. Your family's data lives there.

This is the D36 **bring-your-own-cloud** mode. For an operator-owned Docker
server instead, see [self-hosting-docker.md](self-hosting-docker.md): its local
stack is verified with disposable data, while public DNS/TLS and real-data
deployment remain gated. The earlier feasibility analysis is
[self-hosting-docker-assessment.md](self-hosting-docker-assessment.md). The
family's own `-Pfamilycare.env=dev` / `prod` builds still compile their server
in and do not show the setup screen.

## Fast path

1. Create a Supabase project and a PowerSync Cloud instance.
2. Apply the repository migrations, expose the four app schemas, and create the
   replication role using the SQL below.
3. Connect PowerSync to Postgres, configure Supabase Auth (including JWT audience
   `authenticated`), and deploy `backend/powersync/sync-config.yaml`.
4. Run the read-only verifier below, install the public APK, then either enter
   the connection values or open the verifier-generated connection link and
   sign in.
5. Do a real second-phone sync smoke test before putting health data in the
   project. An HTTP 200 is not proof that sync works.

The dashboard steps are intentionally explicit: account creation, provider
settings, secrets, and PowerSync instance wiring cannot be completed by a
repository script alone.

## What you need

- A [Supabase](https://supabase.com) project (the free tier is enough to try one
  family; choose an EU region appropriate for your family).
- A [PowerSync](https://www.powersync.com) Cloud instance pointed at that
  Supabase Postgres database.
- Node.js/npx for the Supabase CLI, and Python 3 for the optional read-only
  verifier. No Docker is needed for this cloud path.
- A password manager for the database and replication-role passwords.
- Optionally a Google OAuth **web client id** if you want Sign in with Google.
  Without it, use email and password.

Never put a Supabase `service_role` key, `sb_secret_…` key, database password,
or PowerSync admin token in the APK, a connection link, or this repository.

## 1. Supabase project

### 1.1 Create the project and apply the schema

1. Create the project and note its **Project URL**
   (`https://<ref>.supabase.co`) and **publishable key** (Project Settings →
   API keys; current keys start with `sb_publishable_`). The publishable key is
   intended for the app; the service-role/secret key is not.
2. From a clone of the repository, apply the migrations to the **explicitly
   named project**:

   ```bash
   git clone https://github.com/lgpy/family-care.git
   cd family-care/backend
   npx supabase@latest link <your-project-ref>
   npx supabase@latest db push --remote
   ```

   The CLI tracks applied migrations. Do not edit an already-applied migration
   or run individual migration files by hand. After pulling a newer repository,
   run `db push --remote` again for that same explicit project. When scripting
   this flow, pin a CLI version you have tested instead of always floating
   `@latest`, and keep the remote target and confirmation explicit so a stray
   command cannot mutate another project.

   The migrations create the `core`, `meds`, `appointments` and `info` schemas,
   RLS, the RPCs, and the `powersync` publication. They do **not** configure
   hosted Data API settings, Auth providers, the replication role, or PowerSync.

### 1.2 Expose the app schemas to PostgREST

In the Supabase Dashboard, open **Integrations → Data API → Settings → Exposed
schemas** and add all four:

```text
core
meds
appointments
info
```

`backend/supabase/config.toml` lists these schemas for the **local** stack; that
file does not by itself change a hosted project's dashboard setting. If this
step is missed, requests fail with `PGRST106 Invalid schema`, even though the
migrations and the app's Auth health check succeeded.

### 1.3 Configure authentication

Open **Authentication → Providers**:

- **Email**: enable it. Either turn **Confirm email** off for immediate sign-up,
  or leave it on and follow the app's instruction to open the confirmation link.
  For a real deployment, configure a production SMTP provider and test account
  recovery rather than relying on a local/default mail setup.
- **Google** (optional): enable it and enter your own web client id and secret.
  Configure the provider redirect URL it shows you. The app also needs the web
  client id in its connection form. Email/password remains the fallback.

### 1.4 Create the PowerSync replication role

The publication is created by the migrations, but the replication **role** is
not: it carries a password and must be created separately. Use the guided helper
below or the manual SQL alternative.

**Guided helper (dry-run first).** From `backend/`, replace the placeholder with
the exact 20-character lowercase project ref, then run:

```bash
python setup_cloud.py --project-ref YOUR_20_CHARACTER_PROJECT_REF
python setup_cloud.py --project-ref YOUR_20_CHARACTER_PROJECT_REF --emit-sql
python setup_cloud.py --project-ref YOUR_20_CHARACTER_PROJECT_REF --check-jwks
```

The first command is a plan only: no network, writes, or secret reads. `--emit-sql`
prints a password-placeholder preview. `--check-jwks` is a read-only endpoint check;
it does **not** prove PowerSync Client Auth or the JWT audience.

To generate the role SQL with a real password, use `--write-sql` with a path
**outside the repository**:

```bash
python setup_cloud.py --project-ref YOUR_20_CHARACTER_PROJECT_REF --write-sql /tmp/powersync-role.sql
```

The password comes from a hidden prompt, environment, or piped stdin, never argv.
The output file contains cleartext secrets: protect it, use it only in the named
project's SQL editor, and delete it afterward. The advanced `--execute` mode instead
sends SQL to psql's stdin after you type the project ref back; it derives
`db.<ref>.supabase.co`, requires `--sslrootcert` for `verify-full`, and keeps both
passwords out of argv. Review every warning and the manual-step report.

The helper is idempotent and attempts to remove direct excess privileges from an
existing role, but inherited/PUBLIC privileges, other grantors' default privileges,
and auth-owned objects can require manual review. Its generated SQL was
**live-executed twice on disposable PostgreSQL 17.6.1.136** (with a disposable role
name), including dynamic creation, exact grants, negative assertions and password
preservation. The remote `--execute` transport has **not** been tested against a
live Supabase project. Dashboard schemas/providers, PowerSync connection, Client
Auth/JWT audience, Sync Streams, backups, and the second-phone test remain manual.

**Manual SQL editor alternative.** For a **fresh** role, run the following once
as the database administrator in the Supabase SQL editor. Generate a long random
password, store it in your password manager, and replace the placeholder; do not
put the real password in a script, shell history, or a commit. For an existing
role, use the generated `setup_cloud.py` SQL instead: it revokes broad
direct/default privileges before applying these exact grants and assertions.

```sql
create role powersync_role with replication bypassrls login password '<password>';

grant usage on schema core to powersync_role;
grant usage on schema meds to powersync_role;
grant usage on schema appointments to powersync_role;
grant usage on schema info to powersync_role;
grant select on table core.care_circles to powersync_role;
grant select on table core.memberships to powersync_role;
grant select on table core.profiles to powersync_role;
grant select on table core.patients to powersync_role;
grant select on table meds.medications to powersync_role;
grant select on table meds.regimens to powersync_role;
grant select on table meds.dose_log to powersync_role;
grant select on table meds.stock_movements to powersync_role;
grant select on table meds.pill_organizers to powersync_role;
grant select on table appointments.appointments to powersync_role;
grant select on table info.patient_info to powersync_role;
```

There are no schema-wide or default SELECT grants. Future synced tables require
a reviewed publication + sync-config + exact-grant change. Sensitive
non-published tables including `core.invitations`, `core.audit_log`,
`core.push_devices` and `meds.escalations` must remain unreadable.

`bypassrls` is required because one PowerSync connection reads rows for many
users; per-user filtering is in `sync-config.yaml`, not in RLS. Do not grant
write access, access to `auth`, or reuse this role for the app. The complete
background and troubleshooting notes are in
[backend/powersync/README.md](../backend/powersync/README.md).

## 2. PowerSync Cloud instance

1. Create an instance and connect it to the Supabase Postgres database using
   the `powersync_role` credentials. Use the connection details Supabase shows
   under **Connect**, with SSL `verify-full` as described in the PowerSync
   onboarding. Keep the password in your password manager.
2. Open **Client Auth** and configure Supabase Auth:
   - If the dashboard's **Use Supabase Auth** flow recognises your project, it
     configures the project JWKS URI and JWT audience for you; verify the result.
   - Otherwise enter the JWKS URI
     `https://<ref>.supabase.co/auth/v1/.well-known/jwks.json` and add
     **`authenticated`** as an accepted **JWT Audience**. For a non-standard or
     self-hosted Supabase URL, use the manual JWKS/audience form rather than
     assuming auto-detection will work.
3. Open **Sync Streams**, paste the contents of
   [`backend/powersync/sync-config.yaml`](../backend/powersync/sync-config.yaml),
   and **Deploy**. Deploying validates the queries against the source database.
4. **Wait for each `Deploying` operation to finish before saving another
   dashboard page.** The project has previously seen a connection wiped when
   Client Auth was saved while the database connection was still deploying.
5. Check **Health** shows replication running, then copy the instance URL
   (`https://<id>.powersync.journeyapps.com`).

The official [PowerSync CLI](https://docs.powersync.com/tools/cli.md) is a beta
alternative for validating and deploying configuration; its deploy commands
support `--dry-run`. It is version-sensitive (the configuration layout changed
in 0.9.0), so pin and test the version you use, authenticate with your own
token, and preview with `powersync validate` and
`powersync deploy sync-config --dry-run` before a real deploy. Do not paste
admin tokens or database passwords into repository files.

### PowerSync failure modes to recognise

| Symptom | What to check |
|---|---|
| `PSYNC_S2105` / uploads work but downloads do not | JWT audience must include `authenticated`; verify the JWKS URI and Client Auth deployment. |
| Local rows disappear after a checkpoint | Check the same JWT/audience and Sync Streams configuration before changing app data. |
| Sync Streams deploy fails | Read the query error; confirm the migrations and publication are present and the replication role can read every synced table. |
| Dashboard connection disappears after saving another page | Wait for each deployment to finish before the next save; reconnect and redeploy deliberately. |

## 3. Verify the setup without changing it

From `backend/`, run the read-only verifier with the **explicit** values for the
project you just created:

```bash
python verify_setup.py \
  --supabase-url https://<ref>.supabase.co \
  --publishable-key sb_publishable_… \
  --powersync-url https://<id>.powersync.journeyapps.com
```

On Windows, `py verify_setup.py …` works as well. The values can instead be
supplied as `FAMILYCARE_SUPABASE_URL`,
`FAMILYCARE_SUPABASE_PUBLISHABLE_KEY`, and `FAMILYCARE_POWERSYNC_URL` environment
variables; the optional Google client ID can use `FAMILYCARE_GOOGLE_CLIENT_ID`.
The tool:

- sends only direct GET requests to the URLs you supply (redirects are not followed;
  use the final HTTPS URL explicitly);
- checks Supabase Auth health, probes each app schema through PostgREST using a
  deliberately absent table (`PGRST205` **with HTTP 404** means exposed;
  `PGRST106` **with HTTP 406** means not exposed; the same code at any other
  status, including 500, is a failure), and checks that JWKS returns non-empty
  public keys without `oct` or private JWK fields; it never
  uses the admin-only root OpenAPI route or reads table rows;
- optionally checks PowerSync `GET /probes/liveness` (liveness only; any
  non-2xx answer fails);
- never links a project, pushes migrations, deploys configuration, writes to the
  database, reads the family's built-in environment files, or stores the key;
- redacts the publishable key in its default report and rejects non-HTTPS remote
  URLs and obvious secret keys.

After every requested probe passes, an explicit opt-in can also print a
connection link for the public APK:

```bash
python verify_setup.py \
  --supabase-url https://<ref>.supabase.co \
  --publishable-key sb_publishable_… \
  --powersync-url https://<id>.powersync.journeyapps.com \
  --print-connection-link
# Optional, only when you configured Google sign-in:
# --google-client-id <id>.apps.googleusercontent.com
```

The output has this form (the values are URL-encoded):

```text
familycare://connect?supabase_url=…&supabase_key=…&powersync_url=…[&google_client_id=…]
```

No link is printed if a requested probe fails. The default report still redacts
the key; `--print-connection-link` deliberately displays the **public**
publishable key and server identifiers in that one payload. Never put a service
role key, database password, user token, or family invitation code in a link.

It intentionally expects the current `sb_publishable_…` key format. Its report
lists the checks it cannot prove: RLS, effective/inherited replication privileges,
PowerSync JWT audience/JWKS key alignment and Sync Streams, backups, and an
authenticated sync round-trip. Public-JWKS shape and PowerSync liveness are
checked, but those two reachability checks do not prove correct sync auth. A passing probe is therefore a starting point, not a certification.
Run its tests with `python -m unittest -v verify_setup_test.py` from `backend/`.

## 4. In the app

1. Install the public APK from GitHub Releases.
2. On **Connect your server**, either enter the values manually or open the
   verifier-generated `familycare://connect` link on the phone:
   - Supabase URL: `https://<ref>.supabase.co`
   - Supabase publishable key: `sb_publishable_…`
   - PowerSync URL: `https://<id>.powersync.journeyapps.com`
   - Google sign-in client ID: optional; it must end in
     `.apps.googleusercontent.com` when supplied.
3. A connection link **only prefills the form**. It does not probe, save, switch
   servers, or delete local data. Review the named target host and every value.
   If a server is already configured, the link opens the explicit **Change
   server** warning instead; cancelling changes nothing. Invalid or altered
   links are never saved automatically; any field errors stay visible for manual
   correction. Manual entry remains available at all times.
4. Review the values and press **Connect** (or **Save** when changing servers).
   The app checks Supabase Auth/key, all four PostgREST schemas, public JWKS
   shape (rejecting symmetric/private key material), and PowerSync liveness before saving. A failed check names the
   component and blocks both saving and old-server cleanup. These checks do
   **not** prove the replication role, JWT audience/key alignment, Sync
   Streams, RLS, or an authenticated sync round-trip; use the manual checks
   above as well.
5. Sign in with email/password (or Google if configured). **New here? Create an
   account** registers on your project.
6. Create your family circle, add the people you care for, then invite other
   caregivers from **More → Family circle**. They install the same APK and enter
   the same server details or open the same connection link, then review and
   press **Connect**.
7. Before real health data, sign in on a second phone, create a harmless test
   row, and confirm it arrives on the first phone. Test a correction and a
   removed-member sync as well.

To point the app at a different server later: sign out, then **Change server**
on the sign-in screen. Review the warning carefully: the phone's local copy of
the old server's data is deleted when the new server is saved. A connection
link or imported value must never bypass that explicit review.

## Updating

Pull the repository and run `npx supabase@latest db push --remote` again for
the explicit project, then redeploy `backend/powersync/sync-config.yaml` if it
changed. Install newer APKs over the old one; your server data stays on your
server. Migrations, sync configuration, and the APK must be upgraded in a
compatible order; there are no down-migrations, so rollback means restoring a
backup with the matching repository release rather than simply installing an
older APK.

## Honest limits

- **Server push notifications** (dose escalations, low-stock alerts, appointment
  changes) need a Firebase project and an app build configured for it. The
  public build has push disabled. **Local reminders and alarms on the phone
  work normally**, including Given ✓ and Snooze from the notification.
- **Sign in with Google** works only when you configured your own provider and
  entered its web client id. Email/password always remains available.
- Data is encrypted on the phone and in transit for the HTTPS URLs accepted by
  the app; plain HTTP is allowed only for local test hosts. It is **not**
  end-to-end encrypted.
- You are responsible for backups, including the `auth` schema, and for restore
  tests. Supabase free projects can pause after inactivity; the app works
  offline meanwhile, but that is not a backup strategy.
- Email/password accounts need the operator's own account-security controls
  (MFA where available, recovery email, and a production SMTP provider).

## True self-hosting on your own server

The [Docker operator guide](self-hosting-docker.md) now provides a locally
verified Slice-1 stack with official Supabase Docker and PowerSync components,
including backup/restore tooling and a disposable quick start. It still adds
HTTPS/DNS, SMTP, a separate PowerSync bucket store, JWT key management,
backups/monitoring/upgrades, and a push-versus-push-less decision. It is not a
drop-in reuse of the local `config.toml`, and public DNS/TLS plus real-data
deployment remain gated. See
[self-hosting-docker-assessment.md](self-hosting-docker-assessment.md) for the
original risk analysis.
