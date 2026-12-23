# True self-hosting on your own Docker host (Slice 1)

> **Status: local disposable verification passed on 2026-12-22. Public DNS/HTTPS,
> physical-device TLS and real-data deployment are not verified.**
>
> **Push is NOT CONFIGURED.** Product-owner sign-off for the push-less scope was
> recorded on 2026-12-22. Local reminders and alarms work; server escalation,
> low-stock, appointment-change and cross-phone-clear pushes do not.

This is the operator-owned Docker path: the existing public APK connects to
your Supabase and PowerSync services, with no Supabase Cloud project and no
PowerSync Cloud instance. For hosted Supabase + PowerSync Cloud instead, use
[self-hosting.md](self-hosting.md).

## Choose a path

| Path | Good for | Main operator burden |
|---|---|---|
| [Bring your own cloud](self-hosting.md) | Smallest operational burden | Supabase/PowerSync Cloud accounts, dashboard wiring, provider limits |
| **Own Docker host (this guide)** | Maximum control over infrastructure | DNS/TLS, SMTP, keys, backups, monitoring, upgrades and restore drills |

The implementation and quick start live in [`ops/selfhosted/README.md`](../ops/selfhosted/README.md).
The earlier feasibility/risk analysis is
[self-hosting-docker-assessment.md](self-hosting-docker-assessment.md).

## Slice 1 scope

Included and live-verified locally:

- Official Postgres/GoTrue/PostgREST/Envoy services and PowerSync 1.31.1.
- All 17 migrations, RLS/RPCs, audit/invitations and all 11 sync streams.
- Email/password auth and the existing public APK's manual/prefill-only connection flow.
- Encrypted backup/restore tooling, including `auth.users` and pg_cron restoration.
- Password-recovery email to a configured SMTP server (verified with a local sink).

Not included:

- Server push/Edge Functions, Google sign-in, Realtime, Storage, Studio and analytics.
- High availability, provider-backed backups, or a production monitoring stack.
- A validated public Caddy/Let's Encrypt deployment. The Caddy image is deliberately
  a lowercase placeholder and the `tls` compose profile is disabled by default.

## Evaluate locally with disposable data

Use a Linux admin machine with Docker + Compose, Bash, Python 3, PostgreSQL
client tools 17, and Node.js 16+ (or Docker for the isolated generator fallback).
The short version is:

```sh
cd ops/selfhosted
sh utils/generate-env.sh --profile local
bash copy-sync-config.sh
docker compose up -d db auth
```

Wait for both health checks, load `secrets.env` through `lib.sh` (never execute
it as shell code or source `.env`), then run `bash migrate.sh --apply` to apply
pending migrations with history, run `sql/01-replication-role.sql` and
`sql/02-bucket-storage.sql`, and start `api-gw`, `rest` and `powersync`. The
complete health-wait commands, emulator URLs and preflight invocation are in the
[operator README](../ops/selfhosted/README.md#disposable-local-quick-start).

`--profile local` deliberately enables email autoconfirm and the loopback JWKS
exception. Use only disposable accounts/data. It must never be used publicly.

## Production gate

Do not put health data on the stack or expose it until every item is closed:

1. **Generate for production:** `sh utils/generate-env.sh --profile production`.
   Replace every `CHANGE_ME` URL/SMTP/Caddy value. Production keeps
   autoconfirm=false and `block_local_jwks=true`.
2. **TLS/DNS:** pin a real Caddy tag, then test public DNS, ports 80/443,
   Let's Encrypt issuance/renewal and both app URLs with profile `tls`.
   `powersync/service.local.yaml` and plain HTTP are local-only.
3. **Physical phone:** verify certificate trust, sign-in and a complete sync
   round-trip on a physical Android phone, not only the emulator.
4. **Email:** configure production SMTP and test confirmation, recovery and the
   app's complete redirect/deep-link flow. Only delivery to a local sink has
   been proven so far.
5. **Backups/operations:** configure encrypted off-site backups, failure
   alerting, monitoring and certificate-expiry checks. Perform and record a
   restore drill on the target host, including `auth.users`, pg_cron jobs and
   an actual app sync.
6. **Exposure:** keep Postgres private. Compose publishes database/API/PowerSync
   ports on loopback for verification; do not expose Postgres to the internet.
7. **Key lifecycle:** test JWT signing-key rotation and PowerSync JWKS-cache
   propagation before rotating keys. Review the exact pinned PowerSync license;
   no LICENSE file is present inside the 1.31.1 image used for verification.
8. **Authorization:** real health data and remote deployment require separate
   approval. The push-less sign-off is not that approval.

## Security properties

- `.env` and `secrets.env` are git-ignored, chmod 600, and never printed by the
  generator. `.env.old` and compose backup files are also ignored.
- The generator uses a private temp directory and no secret process arguments.
  Durable tests cover both profiles, HS256/ES256 signatures, JWKS shape, key IDs,
  opaque-key checksums and matching host-script credentials.
- The official Envoy entrypoint was patched because upstream put keys in `sed`
  argv. The patched version reads `ENVIRON`; its generated config was proven
  byte-identical to the official output before startup.
- Only `SUPABASE_PUBLISHABLE_KEY` enters the app or a connection link. Service
  role/secret keys, JWT signing material, DB/SMTP/backup credentials never belong
  in an app, link, QR code, issue or log.
- Connection links are **prefill-only**. Explicit Connect/Save is the only probe,
  save or wipe path. Manual entry remains available. Warm and cold intents must
  never automatically apply a server.
- Backup/restore scripts take paths and non-secret options only. Libpq credentials
  come from permission-checked environment files; SQL passwords use psql
  `\getenv`, not secret `--variable` arguments.

## Verification evidence

All of this used disposable local infrastructure, the shared `pixel` emulator,
and no real health data or remote commands.

| Check | Evidence |
|---|---|
| Official inputs | Supabase pin `9a003b4ac08434d9b2cdce9d024ebf3785f653ca`; 11 files byte-identical, plus the documented Envoy security patch. Images: Postgres 17.6.1.136, GoTrue 2.200.0, PostgREST 14.18, Envoy 1.39.6, PowerSync 1.31.1 |
| Generator | Local Node and network-disabled Docker fallback passed both profiles: chmod 600, overwrite refusal, unchanged compose, no output/argv leaks. `node --test utils/generate-keys.test.js`: 2/2 pass |
| Fresh repo-file stack | A clean scratch copy generated new keys and passed 17/17 migrations, 7/7 preflight checks and 749/749 pgTAP assertions in 12 files. Supabase CLI used for pgTAP: **3.7.0** |
| Sync configuration | 11 publication tables, 11 streams covered by drift checks, one replication slot, clean sync-config load. A restrictive-umask EACCES bug was fixed by making the non-secret copied config mode 0644 |
| Public JWKS | Live gateway returned exactly 1 EC key and no `oct`, `k` or `d`; both final probes reject symmetric/private JWK material. Client tools tested: psql/pg_dump 17.12 and age 1.3.2 (including dash-prefixed input with `--`) |
| Fresh app round-trip | Explicit Connect and disposable sign-in completed checkpoint 0. Circle `46c57060-7cc2-47cc-abfe-155376931ccf` and one membership were verified in Postgres. After isolated app-data clear, a new client downloaded **4 operations**, including that exact circle ID |
| Earlier full app round-trip | Circle, patient, medicine/regimen and dose uploaded and were verified with psql; all downloaded after isolated app-data clear; Today showed “All given” |
| First-launch lifecycle | A composition-lifetime bug was found and fixed. Clean explicit Connect now reaches sign-in and starts sync without a manual restart; process-lifetime regression tests cover first save and stored-server startup |
| Warm VIEW links | Before the fix, a warm invalid intent stayed on Today. After the fix, invalid and valid warm intents open Change server. Valid input is prefill-only with the warning and explicit Save; cancel returns to Today; backend-preference hashes remain unchanged |
| Backup/restore | Source/target row counts matched, `auth.users` restored, 11 publication tables and exactly 3 correct cron jobs present; repeated post-restore SQL was idempotent and a non-empty target was refused. A final fresh-target run after the wrapper changes also verified all 3 cron owners as `postgres`, both PowerSync logins, and the bucket; its history was 18 because the disposable source retained an intentional probe migration |
| Restored sync | Restored PowerSync delivered 7 operations. The revised bucket SQL then ran twice with the role password hash unchanged, administrator ownership enforced, CONNECT+CREATE only, and another app checkpoint completed |
| SMTP | Recovery without a sink returned HTTP 500; with the local sink it returned HTTP 200 and delivered the expected recipient, subject and verification link |
| Push | Vault secret count 0; escalation and stock enqueue functions returned NULL; fresh integrated result `0|t|t`; static checks report NOT CONFIGURED |
| Envoy patch | Patched and official generated configs had identical SHA-256 `584547f3ecc54b968b9eeff0842e4fa3c657c6e230f4aa0d523a47d77f38e991`; patched startup then passed all 7 preflight checks |
| Static verification | Linux `bash ops/selfhosted/verify-local.sh --static`: **21/21 groups pass**. `--self-test`: **28/28** injected faults caught, no clean-set false positives. Source/target `docker compose config --quiet`: pass. Windows reports platform skips and exits **77** rather than claiming a pass |
| Full suites | Android **120 suites / 1,173 tests / 0 failures / 0 errors / 16 skipped**. Backend: **82 tests OK, 2 skipped**. Role filter **8/8**, generator **2/2**, and Linux lib/migrate regression suites pass |
| Final portability regressions | Linux caught two issues now covered by tests: generated files copied from templates are explicitly chmod 0600 (write mode alone does not change existing files), and the leak scanner no longer relies on unsupported BusyBox `grep --exclude` options or treats scanner errors as clean |
| Migration refusal atomicity | A symlinked migration is refused before any `--apply` write; the fake-psql regression proves no history table is created before validation |
| Checkout line endings | `ops/selfhosted/.gitattributes` forces `text=auto eol=lf`; a temporary-index fresh checkout with `core.autocrlf=true` passed every `volumes/SHA256SUMS` entry after normalization |

## Operate and upgrade

Use the backup, restore, monitoring and upgrade runbooks in
[`ops/selfhosted/README.md`](../ops/selfhosted/README.md#operate). Backups include
roles, schema and data (including `auth`), are encrypted with age, and optionally
upload to S3-compatible storage. Restore requires a new blank DB whose name
matches `cron.database_name`, preserves existing platform roles, refuses
app/Auth tables or stale PowerSync identities, recreates the bucket, aligns and
tests both PowerSync logins, and runs mandatory post-restore SQL, including
cron definition and `postgres`-owner assertions. See the
[operator restore runbook](../ops/selfhosted/README.md#restore) for the exact
blank-DB/pg_cron commands. A backup that has never been restored is not a backup.

Migrations are forward-only. Run `bash ops/selfhosted/migrate.sh` for a
read-only plan and `bash ops/selfhosted/migrate.sh --apply` to apply only pending
files with filename/SHA-256 history; changed applied files are refused. For a
stack created by the old raw-psql quick start, read the explicit
`--adopt-through <migration-file> --yes` adoption instructions in the
[operator README](../ops/selfhosted/README.md#monitoring-and-upgrades) before
recording history. Version migrations + `sync-config.yaml` + minimum compatible
APK together. Rollback means restoring a matching backup and using a matching
APK, not merely installing an older APK. Back up before every upgrade, then
rerun pgTAP, preflight and a real app sync round-trip.

## Primary sources

- Supabase self-hosting: https://supabase.com/docs/guides/self-hosting/docker
- Official stack pin: https://github.com/supabase/supabase/tree/9a003b4ac08434d9b2cdce9d024ebf3785f653ca/docker
- PowerSync self-hosted configuration: https://docs.powersync.com/configuration/powersync-service/self-hosted-instances
- PowerSync Supabase Auth: https://docs.powersync.com/configuration/auth/supabase-auth
- PowerSync deployment architecture: https://docs.powersync.com/maintenance-ops/self-hosting/deployment-architecture
