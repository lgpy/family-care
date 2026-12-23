# Family Care — true self-hosted Slice 1

> **Local disposable verification passed on 2026-12-22. Production public
> DNS/HTTPS is UNVERIFIED. Do not use real health data or deploy remotely yet.**
>
> The verified stack runs on the operator's own Docker host with the existing
> public APK: no Supabase Cloud project and no PowerSync Cloud instance.
> Loopback ports, local HTTP, and the local JWKS exception are for disposable
> verification only.
>
> **Push is NOT CONFIGURED.** Product-owner sign-off for this push-less Slice 1
> scope was **recorded on 2026-12-22**. This accepts the functional gap only;
> it is not real-data or remote-deployment authorization.

## Scope and evidence status

| Capability | Status |
|---|---|
| Offline-first sync, all 11 streams | **Live-verified** with the Android app, including reinstall/download and a restored backup |
| RLS, RPCs, audit and invitations | **Live-verified**: 749/749 pgTAP assertions in 12 files; 11 streams covered by drift checks |
| Email + password auth | **Live-verified** locally |
| Password-recovery email | **Live-verified to a local SMTP sink**; public redirect/deep-link flow remains UNVERIFIED |
| Local reminders / alarms | Device-local; unaffected by server topology |
| Server push (escalation / stock / appointment / cross-phone clear) | **NOT CONFIGURED** — no Edge Functions, FCM or Vault secrets |
| Google sign-in | Not in Slice 1 |
| Public DNS, Caddy/Let's Encrypt and physical-device TLS | **UNVERIFIED** — Caddy is profile-gated and its image tag is a placeholder |
| Production monitoring, off-site backup and restore drills | Runbooks provided; operator must implement and record them |

The risk assessment is `docs/self-hosting-docker-assessment.md`. The distinct
hosted-Supabase/PowerSync-Cloud guide is `docs/self-hosting.md`.

## Disposable local quick start

Use a Linux admin machine with Docker + Compose, Bash, Python 3, PostgreSQL
client tools 17, and Node.js 16+ (or Docker for the generator's isolated
fallback). Use only disposable accounts and data. The shared development
verification used Kiri/WSL and the shared `pixel` emulator.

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
RLS or an app sync round-trip. Those were tested separately as recorded below.

### Android emulator

On the shared `pixel` AVD, install the public APK and enter these values on the
existing **Connect your server** screen:

- Supabase URL: `http://10.0.2.2:18000`
- PowerSync URL: `http://10.0.2.2:18080`
- Publishable key: `SUPABASE_PUBLISHABLE_KEY` from `.env` — no other key

A connection link may only **prefill** this form. Explicit Connect/Save is the
only path that probes, saves or replaces a server. Manual entry remains
available. Then sign up with a disposable email/password and create disposable
test data. Clear/reinstall only the isolated test package when testing download;
never clear the base or `.debug` app data.

Stop the stack with `docker compose down` (volumes are retained). Deleting
volumes is a separate destructive action and is never part of the quick start.

## Production gate — UNVERIFIED until every item is closed

`sh utils/generate-env.sh --profile production` generates credentials while
keeping public-HTTPS placeholders, autoconfirm=false and
`block_local_jwks=true`. It does **not** make the stack production-ready.
Before any real deployment:

1. Replace every `CHANGE_ME` URL/SMTP/Caddy value in `.env`; configure the
   app's recovery redirect deliberately and test the complete email flow.
2. Pin a real Caddy image tag in `docker-compose.yml` (the current lowercase
   `caddy:unverified-pin-this-tag` intentionally cannot be pulled), then test
   public DNS, ports 80/443, Let's Encrypt issuance/renewal and both app URLs
   with compose profile `tls`. Local HTTP and `service.local.yaml` must not be
   used publicly.
3. Test certificate trust and the full sync round-trip on a physical Android
   phone, not only the emulator.
4. Configure a production SMTP provider and off-site S3-compatible backups;
   fill the restore/backup values in `secrets.env`, schedule failure alerting,
   and record a successful restore drill on the target host.
5. Review firewall exposure. The compose database/API/PowerSync ports are
   loopback-only for verification; do not expose Postgres publicly.
6. Resolve JWT signing-key rotation and PowerSync JWKS-cache propagation before
   rotating keys. Upgrade migrations, sync config and APK together.
7. Obtain separate authorization for real health data and remote deployment.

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
- The generator runs in a private temp directory. No generated secret is
  printed or passed in Node/Docker/OpenSSL/psql argv. Only the non-secret
  profile is passed to the generator. The upstream shell utilities were not
  shipped because they printed secrets and put key material in argv; see
  `utils/README.md`.
- Only `SUPABASE_PUBLISHABLE_KEY` goes into the Android app or a prefill-only
  connection link. Never put `SUPABASE_SECRET_KEY`, service-role keys, JWT
  signing material, database passwords, SMTP credentials or backup keys in an
  app, link, QR code, issue or log.
- `backup.sh`/`restore.sh` accept paths and non-secret options only. Libpq
  credentials come from the permission-checked environment; SQL role passwords
  use psql `\getenv` (psql 16+), never secret `--variable` arguments.

## Verification evidence — 2026-12-22

All evidence used disposable local infrastructure. No remote command, real
health data or push enablement was used.

| Check | Result |
|---|---|
| Official runtime files | 11/12 byte-identical to Supabase pin `9a003b4ac08434d9b2cdce9d024ebf3785f653ca`; the Envoy entrypoint has a documented security patch that removes keys from argv |
| Envoy security patch | Generated config is byte-identical to official `sed` output (SHA-256 `584547f3ecc54b968b9eeff0842e4fa3c657c6e230f4aa0d523a47d77f38e991`); patched startup passed all 7 preflight checks |
| Images | Postgres 17.6.1.136, GoTrue 2.200.0, PostgREST 14.18, Envoy 1.39.6, PowerSync 1.31.1 |
| Migrations | 17/17 applied; log recorded `migration_count=17 failed=0` |
| Database behavior | 749/749 pgTAP assertions, 12 files; sync drift check covers 11 streams |
| Read-only preflight | 7/7 live checks passed against gateway, all four schemas, JWKS and PowerSync |
| Public JWKS | The live gateway returned exactly 1 EC key and no `oct`, `k` or `d` fields. Final Python and Android probes reject `oct` and private JWK fields (`k`, `d`, RSA private parameters), with adversarial fixtures |
| Client tool versions | psql/pg_dump 17.12; age 1.3.2, including an encrypt/decrypt round-trip with a dash-prefixed input and the `--` terminator |
| First launch | Found and fixed a composition-lifetime bug; clean explicit Connect reached sign-in and checkpoint without manual restart |
| App round-trip | Circle, patient, medicine/regimen and dose uploaded and verified with psql; all downloaded after isolated app-data clear |
| Restored stack | Backup/restore row counts matched, `auth.users` restored, 11 publication tables and exactly 3 correct cron jobs; repeated post-restore run idempotent; non-empty target refused |
| Final wrapper restore | After the noninteractive-client and cron-owner changes, a fresh disposable target restored the latest encrypted backup: `auth.users=1`, 11 publication tables, 3 cron jobs all owned by `postgres`, bucket present, both PowerSync login proofs passed, and repeated `03-restore-post.sql` passed. History was 18 because this source intentionally retained its disposable probe migration; the clean integrated run below remains 17/17 |
| Restored sync | PowerSync delivered 7 operations; after the bucket-SQL revision the emulator completed another checkpoint |
| Bucket SQL revision | Ran twice on restored Postgres; password hash unchanged, administrator ownership enforced, CONNECT+CREATE present, no source CREATE/core/auth usage |
| SMTP | Without a sink recovery returned HTTP 500; with the sink HTTP 200 and the expected recipient/subject/verification link arrived |
| Push | Vault secret count 0; escalation and stock enqueue functions returned NULL; static checks report NOT CONFIGURED |
| Env generator | Local Node and isolated Docker fallback both passed for both profiles: matching credentials, chmod 600, overwrite refusal, unchanged compose, no output/argv secret leaks; HS256/ES256 signatures, JWKS shape, key IDs and opaque checksums independently verified |
| Fresh integrated stack | A clean scratch copy of the repo files generated new keys, applied 17/17 migrations, passed 7/7 preflight and 749/749 pgTAP checks, and replicated cleanly with 11 publication tables, 3 cron jobs and push `0|t|t` |
| Fresh integrated app round-trip | Explicit Connect + disposable sign-in completed checkpoint 0; circle `46c57060-7cc2-47cc-abfe-155376931ccf` and its membership were verified in Postgres; after isolated app-data clear, a new client downloaded 4 operations including that exact circle ID |
| Warm VIEW intents | Before the fix a warm invalid link stayed on Today. After it, invalid and valid warm links open Change server; valid input is prefill-only with the warning and explicit Save, cancel returns to Today, and backend-preference hashes stay unchanged |
| Generator unit tests | `node --test utils/generate-keys.test.js`: 2/2 pass for local and production profiles on Windows and Linux. The Linux run caught and now regresses the template-file mode bug: generation explicitly chmods both existing files to 0600 |
| Leak-scanner portability | The Linux/BusyBox run caught and now regresses GNU-`grep --exclude` fail-open behavior. The Python scanner checks markers via stdin, reports read errors, and returns incomplete (77) when no markers can be derived |
| Migration refusal atomicity | A symlinked migration is refused before any `--apply` write; the fake-psql regression proves no history table is created before validation |
| Checkout line endings | `ops/selfhosted/.gitattributes` forces `text=auto eol=lf`; all covered files were normalized and the manifest regenerated. A temporary-index fresh checkout with `core.autocrlf=true` passed `sha256sum -c volumes/SHA256SUMS` for every entry; failure injection also catches CRLF even when its hash is regenerated |
| Integrated static checks | Linux: **21/21 groups pass**; failure injection **28/28 caught**, no clean-set false positives; source and target `docker compose config --quiet` pass. Windows correctly reports platform skips and exits **77**, not a vacuous pass |
| Full suites after final app edits | Android: **120 suites, 1,173 tests, 0 failures, 0 errors, 16 skipped**. Backend: **82 tests OK, 2 skipped**. Role filter: **8/8**; generator: **2/2**; Linux lib/migrate regression suites: pass |

On a platform that cannot enforce the required file modes or create symlinks,
`verify-local.sh` prints `SKIP` and exits **77** for an incomplete result. Run
the complete static and failure-injection suites on Linux/CI; exit 0 is only
for checks that actually ran and passed.

The operator guide and detailed evidence index are in
`docs/self-hosting-docker.md`. Static checks are not a substitute for the live
round-trips above.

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
include the exact publication/grants, bucket login, and all three cron job
definitions **and owners**: each job must run as the existing `postgres` role,
because `cron.schedule` upserts named jobs per username. Compare row counts
with `ops/backup/compare-counts.sql`, confirm `auth.users`, repoint PowerSync,
and confirm a real app sync. Record every drill.

| Date | Backup | Result |
|---|---|---|
| 2026-12-22 | `family-care-selfhosted-dev-20261222T160225Z.tar.gz.age` | Disposable restore passed; counts/auth/cron/publication verified; restored app sync passed; non-empty target refused |
| 2026-12-22 | `family-care-selfhosted-dev-20261222T201904Z.tar.gz.age` | Final noninteractive-wrapper restore passed on a fresh disposable target; auth/history/publication/bucket verified, all 3 cron owners were `postgres`, both PowerSync logins passed, and repeated post-restore SQL passed. Source history was 18 due to the intentional disposable probe migration |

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
  file; add a new migration instead of editing an applied one. Version
  migrations + `sync-config.yaml` + minimum compatible APK together; rollback
  means restoring a matching backup and using a matching APK, not merely
  installing an older APK.
- **Adopting a pre-history stack:** the old raw-psql quick start had no history
  table. First verify the existing schema really matches the release through a
  specific migration, then run (example for the current last migration):
  `bash migrate.sh --apply --adopt-through 20261220120000_pill_organizers.sql --yes`.
  Adoption refuses a nonempty history and applies only later files. It is an
  explicit operator attestation, not schema detection; never use it to guess.
  Backups made after adoption carry the history table, so later restores can
  use the normal pending-only path.

## Push: explicitly NOT CONFIGURED

Slice 1 sends no dose-escalation, low-stock, appointment-change or
cross-phone-clear push. Local reminders and alarms keep working. The missing
server safety net is the largest functional gap for a medication-safety app;
the **product-owner sign-off recorded on 2026-12-22** accepts it for this slice
only. Push plumbing can no-op silently when unconfigured, so verification
checks Vault secrets, enqueue functions and static configuration rather than
assuming health means push works.

A future push-enabled slice requires separate authorization, the operator's
Firebase project and custom APK, Edge Runtime, Vault/pg_net, function secrets
and gateway JWT review. Nothing here enables or prepares that deployment.

## Primary sources

- Supabase self-hosting Docker: https://supabase.com/docs/guides/self-hosting/docker
- Official stack pin: https://github.com/supabase/supabase/tree/9a003b4ac08434d9b2cdce9d024ebf3785f653ca/docker
- PowerSync self-hosted config and bucket DB setup: https://docs.powersync.com/configuration/powersync-service/self-hosted-instances
- PowerSync Supabase Auth: https://docs.powersync.com/configuration/auth/supabase-auth
- PowerSync deployment architecture: https://docs.powersync.com/maintenance-ops/self-hosting/deployment-architecture
- Existing backup pattern: `ops/backup/README.md` and `ops/backup/RESTORE.md`
