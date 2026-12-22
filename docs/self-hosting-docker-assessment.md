# True self-hosting assessment (follow-up, not a deployment runbook)

Research snapshot: 2026-12-22. This document records what a future operator-owned
deployment would require. It is **not** instructions to deploy health data, and no
Docker files or remote infrastructure are created by the cloud-first verifier.

## Short answer

A true self-hosted Family Care deployment is **technically feasible with caveats**:
the Postgres/RLS/migrations and `backend/powersync/sync-config.yaml` can be reused
with official self-hosted Supabase and PowerSync components. It is **not** an
unchanged, zero-cloud, production-ready deployment. The largest functional decision
is server push; the largest operational decision is who owns backups, monitoring,
upgrades, and recovery.

The current [self-hosting.md](self-hosting.md) path is bring-your-own **cloud**
(Supabase Cloud + PowerSync Cloud), not this deployment.

## Components an operator would have to run

- Supabase's official Docker stack: Postgres, GoTrue Auth, PostgREST, Kong, and
  optionally Edge Runtime. Realtime, Storage, imgproxy, and Analytics are not used
  by the current app and can be omitted after checking the exact image/configuration.
- PowerSync's self-hosted service, its source Postgres connection, a **separate**
  bucket-storage database (Postgres or MongoDB), client authentication, and the
  repository's Sync Streams file (`sync_config: path: sync-config.yaml`).
- HTTPS/DNS and a reverse proxy for both Supabase and PowerSync. The Android app
  accepts plain HTTP only for localhost/127.0.0.1/10.0.2.2; a public deployment
  needs a certificate trusted by the phones.
- The replication role and `powersync` publication. The migration-created
  publication and the repository's least-privilege role SQL are reusable, but the
  role password and default privileges remain operator secrets/procedures.
- Manual JWKS and JWT audience configuration for non-standard/self-hosted Supabase:
  `jwks_uri` plus `audience: [authenticated]`. Missing the audience is the known
  `PSYNC_S2105` failure mode.
- SMTP for password recovery/confirmation email, and a deliberate account-security
  policy. Email/password sign-in can work without Google, but recovery still needs
  a real mail path.

Official starting points (read the versioned documentation and the LICENSE of the
exact images you pin):

- https://supabase.com/docs/guides/self-hosting/docker
- https://supabase.com/docs/guides/self-hosting/self-hosted-proxy-https
- https://supabase.com/docs/guides/self-hosting/self-hosted-oauth
- https://docs.powersync.com/intro/self-hosting
- https://docs.powersync.com/configuration/powersync-service/self-hosted-instances
- https://docs.powersync.com/configuration/auth/supabase-auth
- https://docs.powersync.com/configuration/source-db/setup
- https://docs.powersync.com/maintenance-ops/self-hosting/deployment-architecture

## What works unchanged, and what does not

**Reusable in principle:** the 17 migration files currently in
`backend/supabase/migrations/`, RLS/RPCs, the Sync Streams queries, the public
APK's arbitrary HTTPS backend URLs, and local dose/appointment reminders.

**Not unchanged:**

1. **Server push / the safety net.** Escalations, low-stock alerts,
   appointment-change pushes, and cross-phone dose-clear messages use Edge
   Functions and FCM. The public APK has `push.enabled=false`; enabling push for
   an operator requires their Firebase project and a custom APK build with their
   own `google-services.json`. A push-less deployment keeps local reminders but
   loses that server-side safety net. This must be an explicit product/security
   decision, not a silent omission.
2. **Google sign-in.** Optional, but it remains a Google Cloud dependency with an
   operator-owned OAuth client and redirect configuration. Email/password is the
   independent fallback.
3. **Hosted conveniences.** Exposed schemas, edge-function environment variables,
   per-function gateway JWT behavior, Vault initialization, pg_net/pg_cron setup,
   security advisor, and provider backups become operator configuration. Several
   exact self-hosted environment/gateway details are not yet verified; do not
   invent them in a runbook.
4. **Operations.** There is no provider backup to rely on. Backups must include
   `auth`, be encrypted/off-site, and be restore-tested. Monitoring, alerting,
   certificate renewal, secret rotation, Postgres major upgrades, Supabase and
   PowerSync upgrades, and rollback runbooks all shift to the operator. The
   existing `ops/backup/` automation is built around the Supabase CLI/GitHub
   Actions and would need rework.

## Migration and configuration hazards to resolve first

- `20261118140000_core_m2_fixes.sql` creates `pg_cron` without the tolerant
  exception handling used for some other extensions. A target Postgres without
  pg_cron can fail the migration; verify `pg_available_extensions` and preload
  configuration on the exact image before promising support.
- `pg_net`/Vault-dependent push plumbing is designed to no-op when unavailable,
  which can make missing push configuration look like “no alerts.” A deployment
  must report these features as unconfigured rather than healthy.
- The repository's `backend/supabase/config.toml` is a **local development**
  config (open local network defaults, Studio enabled, signup/password/email
  settings for development, and push functions with `verify_jwt = false`).
  Do not reuse it unchanged as a public production overlay.
- Migrations are forward-only. Version migrations, Sync Streams, and the minimum
  compatible APK together; rollback requires a matching backup/repository release,
  not just an older APK.
- The current `dose_log` stream is unbounded. Bound its retention/window before
  encouraging long-lived family installations.

## Smallest possible spike versus a production deployment

A technical spike could use a trimmed self-hosted Supabase stack, unified-mode
PowerSync with Postgres bucket storage, Caddy TLS, email/password auth, and no
Edge Functions/push. That would test offline sync and RLS, but would explicitly
be a **push-less** system and would not be suitable for real health data until
the safety and operations gaps are accepted or closed.

A production health-data deployment additionally needs a push decision, SMTP,
HA/failover appropriate to the family, monitored backups including `auth`,
restore drills, upgrade/rollback runbooks, secret rotation, and verified
self-hosted Edge Runtime/Vault/gateway behavior. Those are separate design and
authorization tasks; this assessment does not stand up or modify infrastructure.

## Open verification questions

- Exact current Supabase Docker environment names for exposed schemas and Edge
  Function secrets, and how per-function `verify_jwt = false` is represented at
  the self-hosted gateway.
- The exact pinned Postgres image's pg_cron/pg_net/Vault availability and
  initialization, plus `wal_level`/replication settings.
- PowerSync Open Edition feature parity for Sync Streams edition 3 on the exact
  pinned service tag, and its license/telemetry settings.
- JWT signing-key rotation behavior with PowerSync's JWKS cache.
- Whether the stock Android trust store accepts the operator's certificate
  arrangement without installing a user CA (self-signed/internal-CA setups should
  not be assumed to work).
- The effort to adapt `ops/backup/backup.sh` and restore drills to an
  operator-owned target.
