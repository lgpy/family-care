# Self-hosting Family Care with Docker

Runs Supabase (Postgres, Auth, REST) and PowerSync on your own Docker host, for
use with the public APK. No Supabase Cloud project or PowerSync Cloud instance
is involved.

> **Tested locally with disposable data only. Public DNS and HTTPS are
> UNVERIFIED.** Work through the [production gate](#production-gate) before you
> expose the stack or store real health data on it.
>
> **There is no server push** (D37). Reminders and alarms on the phone still
> work; see [Push](#push) for the current limits.

For the hosted alternative, see [docs/self-hosting.md](../../docs/self-hosting.md).

## What works

| Capability | Status |
|---|---|
| Offline-first sync, all 11 streams | Tested with the Android app, including reinstall and a restored backup |
| Access rules, RPCs, audit and invitations | Tested by the pgTAP suite |
| Email and password sign-in | Tested locally |
| Password-recovery email | Delivery tested to a local SMTP sink; the public redirect and app link are UNVERIFIED |
| Reminders and alarms on the phone | Work; they do not depend on the server |
| Server push | Removed (D37); phones check for missed doses themselves. No low-stock alerts, appointment pushes or instant cross-phone clears |
| Google sign-in, Realtime, Storage, Studio, analytics | Not included |
| Public DNS, Caddy/Let's Encrypt, TLS on a physical phone | UNVERIFIED |
| Monitoring, off-site backup, restore drills | Tooling and runbooks below; you set them up |

## Disposable local quick start

Use a Linux admin machine with Docker + Compose, Bash, Python 3, PostgreSQL
client tools 17, and Node.js 16+ (or Docker for the generator's isolated
fallback). Use only disposable accounts and data.

```sh
cd ops/selfhosted

# Creates chmod-600 .env and secrets.env; prints no generated secrets and
# refuses to overwrite existing files. NO real data: this selects local HTTP,
# autoconfirm=true, and powersync/service.local.yaml.
sh utils/generate-env.sh --profile local

# Runs the repo sync-stream drift check, then copies the single source of truth
# into the git-ignored PowerSync mount.
bash copy-sync-config.sh

# Start only Postgres and Auth first. Wait for both health checks: app
# migrations reference auth.users, so running them before GoTrue is ready races
# Auth's own initialization.
docker compose up -d db auth
for service in db auth; do
  id="$(docker compose ps -q "$service")"
  for attempt in {1..60}; do
    [[ "$(docker inspect -f '{{.State.Health.Status}}' "$id")" == healthy ]] && break
    sleep 2
  done
  [[ "$(docker inspect -f '{{.State.Health.Status}}' "$id")" == healthy ]] || {
    printf 'service did not become healthy: %s\n' "$service" >&2
    exit 1
  }
done

# Load host-script secrets through the strict literal parser; never execute
# secrets.env as shell code. .env is for Docker only — do NOT source either file.
. ./lib.sh
load_secrets ./secrets.env || exit 1

# Apply only pending migrations and record their filename + SHA-256 history.
# The default without --apply is a read-only plan.
bash migrate.sh --apply
psql --variable ON_ERROR_STOP=1 --file sql/01-replication-role.sql
psql --variable ON_ERROR_STOP=1 --file sql/02-bucket-storage.sql

# Start the gateway, REST and PowerSync only after the schema and roles exist.
# PowerSync applies its own bucket-schema migrations.
docker compose up -d api-gw rest powersync
docker compose ps
```

`02-bucket-storage.sql` must not be run with `--single-transaction` because it
can issue `CREATE DATABASE`. It is idempotent: an existing storage role keeps
its password and an existing bucket database keeps its contents.

Run the read-only preflight (the publishable key comes from the environment,
not a command-line flag):

```sh
FAMILYCARE_SUPABASE_PUBLISHABLE_KEY="$(sed -n 's/^SUPABASE_PUBLISHABLE_KEY=//p' .env)" \
  python ../../backend/verify_setup.py \
    --supabase-url http://127.0.0.1:18000 \
    --powersync-url http://127.0.0.1:18080
```

A successful preflight is not proof of replication, JWT audience alignment,
RLS or an app sync round-trip.

### Android emulator

Install the public APK and enter these values on the **Connect your server**
screen:

- Supabase URL: `http://10.0.2.2:18000`
- PowerSync URL: `http://10.0.2.2:18080`
- Publishable key: `SUPABASE_PUBLISHABLE_KEY` from `.env` — no other key

A connection link only prefills this form; nothing is saved until you press
Connect. Then sign up with a disposable email and password and create test data.
To test download, clear the app's data and sign in again.

`docker compose down` stops the stack and keeps its volumes.

## Production gate

Everything here is UNVERIFIED until you have done it on your own host.
`sh utils/generate-env.sh --profile production` generates credentials with email
autoconfirm off and `block_local_jwks=true`, but does not make the stack
production-ready.

1. **Configuration:** replace every `CHANGE_ME` URL, SMTP and Caddy value in `.env`.
2. **DNS and TLS:** pin a real Caddy image tag in `docker-compose.yml` (the
   placeholder `caddy:unverified-pin-this-tag` cannot be pulled on purpose).
   Test ports 80/443, certificate issuance and renewal, and both app URLs with
   the compose profile `tls`. Never use local HTTP or `service.local.yaml` publicly.
3. **Physical phone:** test certificate trust, sign-in and a full sync round-trip
   on a real Android phone, not only the emulator.
4. **Email:** configure a production SMTP provider and test confirmation,
   recovery and the redirect back to the app.
5. **Backups and monitoring:** set up off-site backups, failure alerts and
   certificate-expiry checks, then record a successful [restore](#restore) on
   the target host.
6. **Exposure:** keep Postgres private. Compose publishes its ports on loopback only.
7. **Keys and licence:** test JWT signing-key rotation, including PowerSync's
   JWKS cache, before you rotate keys. Check the licence of the pinned PowerSync
   version; the 1.31.1 image does not contain a LICENSE file.

## File map

```text
ops/selfhosted/
├─ docker-compose.yml          Official db/api-gw/auth/rest + verified PowerSync;
│                              loopback ports; Caddy behind unverified `tls` profile
├─ .env.example                Production-safe container-env placeholders
├─ secrets.env.example         Host-script libpq/role/backup/restore template
├─ .gitattributes              LF checkout contract for exact-byte checksums
├─ utils/
│  ├─ generate-env.sh          Profile selector, validation and safe file install
│  ├─ generate-keys.js         No-secret-argv/no-secret-output key generator
│  ├─ generate-keys.test.js    Durable crypto/JWKS/profile regression tests
│  └─ README.md                Provenance and why upstream shell wrappers are absent
├─ powersync/
│  ├─ service.yaml             Public-HTTPS default; block_local_jwks=true
│  ├─ service.local.yaml       Disposable loopback only; block_local_jwks=false
│  └─ sync-config.yaml         Generated, git-ignored copy — do not edit/commit
├─ volumes/                    11 official files + security-patched Envoy entrypoint + SHA256SUMS
├─ migrate.sh                  Read-only plan / pending-only migration history
├─ migrate-test.sh             Fake-psql plan/apply/adoption regression tests
├─ filter_roles.py             Preserve target platform roles during restore
├─ filter_roles_test.py        Quoting/secret-preservation regression tests
├─ sql/
│  ├─ 01-replication-role.sql  Idempotent exact-publication role repair + assertions
│  ├─ 02-bucket-storage.sql    Idempotent dedicated login/db; CONNECT+CREATE only
│  └─ 03-restore-post.sql      pg_cron owner + exact publication/role/bucket assertions
├─ copy-sync-config.sh         Mandatory drift check + safe sync-config install
├─ backup.sh                   Roles/schema/data incl. auth; age; optional S3
├─ restore.sh                  Checksum verification; fresh-target guard; bucket/login checks
├─ lib.sh                      chmod-600 enforcement and strict literal secret loading
├─ lib-test.sh                 Parser regression tests (fake values only)
├─ Caddyfile                   UNVERIFIED public-TLS template
└─ verify-local.sh             Static checks + failure-injection self-test
```

The full repo layout is required: restore shares `ops/backup/compare-counts.sql`.

## Secrets and connection-link rules

- `.env` (Docker) and `secrets.env` (host scripts) are git-ignored and chmod
  600. `.env.old` and compose backup files are also ignored. Never commit them.
- The generator never prints a secret or passes one as a process argument.
  [utils/README.md](utils/README.md) explains why the upstream scripts are not used.
- Only `SUPABASE_PUBLISHABLE_KEY` goes into the Android app or a prefill-only
  connection link. Never put `SUPABASE_SECRET_KEY`, service-role keys, JWT
  signing material, database passwords, SMTP credentials or backup keys in an
  app, link, QR code, issue or log.
- `backup.sh`/`restore.sh` accept paths and non-secret options only. Libpq
  credentials come from the permission-checked environment; SQL role passwords
  use psql `\getenv` (psql 16+), never secret `--variable` arguments.

## What was tested

Local run on 2026-12-22 with disposable data:

| Area | Result |
|---|---|
| Versions | Postgres 17.6.1.136, GoTrue 2.200.0, PostgREST 14.18, Envoy 1.39.6, PowerSync 1.31.1, psql/pg_dump 17.12, age 1.3.2 |
| Database | 17 migrations applied; 749 pgTAP assertions passed; the drift check covers all 11 streams |
| Preflight | 7/7 checks passed; the public JWKS contained one EC key and no private material |
| App sync | A circle, patient, medicine, schedule and dose uploaded, then downloaded again after clearing the app's data |
| Backup and restore | Row counts matched; `auth.users`, the publication and the cron job were restored; the app synced against the restored stack; a non-empty target was refused |
| Email | Recovery mail reached a local SMTP sink |

`bash verify-local.sh --static` runs the static checks and
`bash verify-local.sh --self-test` proves they catch injected faults. Run both on
Linux: where file modes or symlinks cannot be enforced (Windows), the script
prints `SKIP` and exits 77 for an incomplete result. They do not replace a live
sync test.

## Operate

### Backup

Fill `BACKUP_AGE_RECIPIENT` and, for upload, the S3 values in `secrets.env`.
Keep output outside the repository:

```sh
bash backup.sh --env prod --output-dir /secure/path/outside/repo --no-upload
# After testing the S3 target, omit --no-upload for off-site copies.
```

The script dumps roles, schema and data (including `auth.users`), writes a
manifest, encrypts with age, and optionally uploads with a Content-MD5 check.
It verifies the `auth.users` DDL and actual COPY/INSERT statements when rows
exist; an empty table is accepted only after an independent source count proves
it is empty. PowerSync bucket storage is reconstructible and intentionally not
backed up. The pinned
pg_cron extension registers its job tables for pg_dump; `03-restore-post.sql`
still verifies/recreates the jobs so a different extension version or dump
context cannot silently produce a schedule-less restore.

### Restore

Point `RESTORE_PG*` at a **new blank database in a fresh scratch/replacement
cluster**, never a database holding data you need. Do not use the initialized
`postgres` database on an official image: its Auth tables are expected to make
the guard refuse it. Create a separate blank DB (example
`familycare_restore`), stop target Auth/REST/PowerSync, and configure pg_cron
for that DB before restoring:

```sh
# Run against the fresh target's administrative postgres DB, then restart only
# the target db container. Use RESTORE_PGUSER=supabase_admin on the official
# image (a superuser); RESTORE_PGADMINDATABASE=postgres remains the admin DB.
psql --command 'create database familycare_restore;'
psql --command "alter system set cron.database_name = 'familycare_restore';"
docker compose restart db
```

Set `RESTORE_PGDATABASE=familycare_restore` and the target admin credentials in
`secrets.env`. The guard refuses app/Auth tables, an existing bucket, stale
PowerSync roles, and a `cron.database_name` different from the target DB. On a
bare Postgres target already using `postgres` with pg_cron configured for that
same DB, no rename is needed. After restore, configure the replacement app
stack to use the restored DB name before starting its services.

```sh
bash restore.sh /path/backup.tar.gz.age /path/age-identity.txt --secrets-file ./secrets.env
```

The script verifies checksums, refuses an initialized target, restores roles +
schema + data, repairs the exact replication grants, recreates the bucket
database/login, aligns both role passwords with the new `secrets.env`, tests
both logins, and runs the mandatory post-restore assertions. Those assertions
include the exact publication/grants, bucket login, and the cron job
definition **and owner**: it must run as the existing `postgres` role,
because `cron.schedule` upserts named jobs per username. Compare row counts
with `ops/backup/compare-counts.sql`, confirm `auth.users`, repoint PowerSync,
and confirm a real app sync. Record every drill.

### Monitoring and upgrades

- Alert loudly on backup failure; schedule `backend/verify_setup.py` against the
  public URLs after production TLS exists; monitor container health, PowerSync
  metrics/logs, disk space and certificate expiry.
- Back up first, then upgrade pinned images deliberately. Read the exact
  PowerSync release notes and Supabase pin changes. From `ops/selfhosted`, run
  `bash migrate.sh` for a read-only pending plan, then `bash migrate.sh --apply`
  to apply **only new files** and record their checksums. Run pgTAP, preflight
  and an app sync round-trip after every upgrade.
- Migrations are forward-only. The runner refuses a changed already-applied
  file; add a new migration instead of editing an applied one. Upgrade
  migrations, `sync-config.yaml` and the APK together. Rolling back means
  restoring a matching backup and using a matching APK.
- **Adopting a pre-history stack:** the old raw-psql quick start had no history
  table. First verify the existing schema really matches the release through a
  specific migration, then run (example for the current last migration):
  `bash migrate.sh --apply --adopt-through 20261220120000_pill_organizers.sql --yes`.
  Adoption refuses a nonempty history and applies only later files. It is an
  explicit operator attestation, not schema detection; never use it to guess.
  Backups made after adoption carry the history table, so later restores can
  use the normal pending-only path.

## Push

There is no server push (D37): no low-stock alerts, appointment
changes, or instant clearing of reminders on other phones. The old push
tables, functions, triggers and cron jobs are removed by
`20261223120000_remove_push.sql`.

Local reminders still fire on each phone. Under the default
`primary_with_escalation` policy the primary caregiver is reminded first. After
the escalation delay the other caregivers' phones sync with this server and
alert them if the dose is still unconfirmed. If the server is unreachable they
say they couldn't check.

If an older deployment left push secrets in Vault (`escalate_url`,
`dose_confirmed_url`, `stock_low_url`, `appointment_changed_url`,
`push_cron_secret`), delete them; nothing reads them any more.

## Primary sources

- Supabase self-hosting Docker: https://supabase.com/docs/guides/self-hosting/docker
- Official stack pin: https://github.com/supabase/supabase/tree/9a003b4ac08434d9b2cdce9d024ebf3785f653ca/docker
- PowerSync self-hosted config and bucket DB setup: https://docs.powersync.com/configuration/powersync-service/self-hosted-instances
- PowerSync Supabase Auth: https://docs.powersync.com/configuration/auth/supabase-auth
- PowerSync deployment architecture: https://docs.powersync.com/maintenance-ops/self-hosting/deployment-architecture
- Existing backup pattern: `ops/backup/README.md` and `ops/backup/RESTORE.md`
