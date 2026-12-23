-- =============================================================================
-- Family Care self-hosted Slice 1 — 02-bucket-storage.sql
-- STATUS: LIVE-VERIFIED 2026-12-22 on fresh and restored Postgres 17 stacks:
-- first-time role/database creation, idempotent re-run, least privilege and an
-- authenticated app sync checkpoint all passed. Evidence: ops/selfhosted/README.md.
-- =============================================================================
--
-- Creates the dedicated PowerSync bucket-storage login and database using the
-- official PowerSync recommendation: the login gets CONNECT + CREATE on the
-- bucket database and PowerSync creates/manages its own schema on startup.
-- Source: https://docs.powersync.com/configuration/powersync-service/self-hosted-instances
-- ("Database Setup" / "Let PowerSync create the schema (recommended)").
--
-- Bucket storage is reconstructible from the source database. It is not
-- independently backed up; losing it forces full re-downloads on every phone.
-- Postgres 14+ permits source and bucket storage on the same server; this
-- Slice uses separate DATABASES on one disposable/single-host Postgres server.
--
-- SECRETS — NONE in argv. The storage password is read from the ENVIRONMENT
-- via psql \getenv (psql 16+), never a --variable flag:
--   1. Put POWERSYNC_STORAGE_PASSWORD in chmod-600 secrets.env and load it
--      with the strict parser (never execute the secrets file as shell code):
--        . ops/selfhosted/lib.sh; load_secrets ops/selfhosted/secrets.env || exit 1
--   2. Ensure libpq connects as the database administrator via PGHOST/PGPORT/
--      PGUSER/PGPASSWORD (or PGPASSFILE) from that file.
--   3. Run with NO connection string and NO secret --variable flag. CREATE
--      DATABASE cannot run inside a transaction; do NOT use --single-transaction:
--        psql --variable ON_ERROR_STOP=1 --file ops/selfhosted/sql/02-bucket-storage.sql
--
-- The same generated value is PS_POWERSYNC_STORAGE_PASSWORD in .env for the
-- PowerSync container. utils/generate-env.sh keeps both files in sync.
-- =============================================================================

\set storage_password ''
\getenv storage_password POWERSYNC_STORAGE_PASSWORD

-- Validate length without echoing the value. psql :'var' quoting safely
-- escapes quotes/backslashes; no dollar-quoted PL/pgSQL body contains it.
select length(:'storage_password') between 16 and 256 as storage_password_ok \gset
\if :storage_password_ok
\else
  \echo 'ERROR: POWERSYNC_STORAGE_PASSWORD must be set and contain 16-256 characters.'
  \quit 1
\endif

-- Create the login only when absent. Re-running never changes an existing
-- password; rotate it deliberately in both secrets.env and .env if needed.
select exists(select 1 from pg_roles where rolname = 'powersync_storage') as storage_role_exists \gset
\if :storage_role_exists
  \echo 'powersync_storage already exists; keeping its existing password.'
\else
  create role powersync_storage with login password :'storage_password';
  \echo 'created powersync_storage.'
\endif

-- restore.sh sets this non-secret flag only on a fresh disaster-recovery
-- target. Normal setup and idempotent re-runs never change an existing
-- password; restore deliberately aligns it with the new secrets.env.
\set reset_storage_password ''
\getenv reset_storage_password POWERSYNC_STORAGE_RESET_PASSWORD
select coalesce(:'reset_storage_password', '') = '1' as reset_storage_password_ok \gset
\if :reset_storage_password_ok
  alter role powersync_storage with login password :'storage_password';
  \echo 'powersync_storage password aligned with the restore secrets.'
\endif

-- CREATE DATABASE is intentionally outside a transaction. On a fresh database
-- the administrator is the owner. On a restored/old setup, transfer ownership
-- away from powersync_storage to the administrator running this script;
-- CURRENT_USER works for both postgres and a renamed restore administrator.
select exists(select 1 from pg_database where datname = 'powersync_bucket') as bucket_db_exists \gset
\if :bucket_db_exists
  \echo 'powersync_bucket already exists; keeping its contents.'
\else
  create database powersync_bucket;
  \echo 'created powersync_bucket.'
\endif
alter database powersync_bucket owner to current_user;

-- Remove old/broad direct database grants, then grant exactly what the
-- official recommended auto-schema setup needs. Schema/object privileges inside
-- powersync_bucket are managed by PowerSync and are deliberately not revoked.
revoke all on database powersync_bucket from powersync_storage;
grant connect, create on database powersync_bucket to powersync_storage;

-- Fail if ownership or the two required effective privileges are wrong.
do $$
begin
  if exists (
    select 1 from pg_database d
    join pg_roles r on r.oid = d.datdba
    where d.datname = 'powersync_bucket' and r.rolname = 'powersync_storage'
  ) then
    raise exception 'powersync_bucket must be owned by the administrator, not powersync_storage';
  end if;
  if not has_database_privilege('powersync_storage', 'powersync_bucket', 'CONNECT') then
    raise exception 'powersync_storage lacks CONNECT on powersync_bucket';
  end if;
  if not has_database_privilege('powersync_storage', 'powersync_bucket', 'CREATE') then
    raise exception 'powersync_storage lacks CREATE on powersync_bucket';
  end if;
end;
$$;

-- Non-secret result for the operator/runbook. CONNECT/CREATE must be true and
-- owner must be the administrator, never powersync_storage.
select d.datname,
       pg_get_userbyid(d.datdba) as owner,
       has_database_privilege('powersync_storage', d.oid, 'CONNECT') as storage_connect,
       has_database_privilege('powersync_storage', d.oid, 'CREATE') as storage_create
from pg_database d
where d.datname = 'powersync_bucket';

-- Next start PowerSync with powersync/service.yaml (or service.local.yaml for
-- disposable loopback verification). It applies its own bucket-schema
-- migrations. No schema is pre-created here, matching the official recommendation.
--
-- Scope note: this removes direct database grants and storage ownership. It does
-- not attempt to alter PUBLIC/inherited privileges on the source database; the
-- storage login receives no grants on auth/core/meds/appointments/info here.
