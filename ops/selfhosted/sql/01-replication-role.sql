-- =============================================================================
-- Family Care — true self-hosted Slice 1 — 01-replication-role.sql
-- =============================================================================
--
-- Creates the least-privilege PowerSync replication role on the SOURCE
-- Postgres. Run ONCE as the database superuser, after the migrations have
-- been applied (the migrations create the `powersync` publication; this
-- script creates the role that reads it).
--
-- SECRETS — NONE in argv. Process arguments are world-readable via ps and
-- /proc/<pid>/cmdline on Linux. The role password is read from the
-- ENVIRONMENT via psql \getenv (requires psql 16+; the repo targets PG 17),
-- NOT from a --variable command-line flag (which would expose the secret in
-- argv). Setup:
--
--   1. Put POWERSYNC_ROLE_PASSWORD in the chmod-600 secrets file
--      (see secrets.env.example), then load it:
--        set -a; . ops/selfhosted/secrets.env; set +a
--      (or use lib.sh: load_secrets)
--   2. Ensure libpq can connect as superuser via PGHOST/PGUSER/PGPASSWORD
--      (or PGPASSFILE) from the same secrets file.
--   3. Run with NO connection string and NO --variable flag:
--        psql --variable ON_ERROR_STOP=1 --file ops/selfhosted/sql/01-replication-role.sql
--
-- The password is a [SECRET]: generate with `openssl rand -base64 32`, store
-- it in the password manager and in the chmod-600 secrets file. The same
-- value goes in .env as POWERSYNC_ROLE_PASSWORD for the PowerSync service
-- connection. Never inline it in SQL text, shell history, or this repo.
--
-- This SQL mirrors backend/powersync/README.md "Manual setup: replication
-- role" — keep the two in sync. `bypassrls` is required because one PowerSync
-- connection reads rows for many users; per-user filtering lives in
-- sync-config.yaml, never in RLS. Do NOT grant write access, do NOT grant
-- access to the auth schema, do NOT reuse this role for the app.
-- =============================================================================

-- Read the role password from the environment (set via the chmod-600 secrets
-- file). \getenv requires psql 16+. If the variable is unset, \getenv sets
-- the psql variable to an empty string and the create role below fails
-- loudly rather than creating a role with an empty password.
\getenv powersync_password POWERSYNC_ROLE_PASSWORD

-- Fail loudly if the password is empty — never create a role with no password.
\if :{?powersync_password}
\else
  \echo 'ERROR: POWERSYNC_ROLE_PASSWORD is not set in the environment. Load the chmod-600 secrets file first (see header).'
  \quit 1
\endif

-- Fail loudly if the publication the migrations were supposed to create is
-- missing — better to stop here than to debug a silent non-replication later.
do $$
begin
  if not exists (select 1 from pg_publication where pubname = 'powersync') then
    raise exception 'publication "powersync" does not exist; apply backend/supabase/migrations/ first';
  end if;
end;
$$;

create role powersync_role with replication bypassrls login password :'powersync_password';

-- Read-only access to the module schemas PowerSync replicates.
grant usage on schema core to powersync_role;
grant select on all tables in schema core to powersync_role;
grant usage on schema meds to powersync_role;
grant select on all tables in schema meds to powersync_role;
grant usage on schema appointments to powersync_role;
grant select on all tables in schema appointments to powersync_role;
grant usage on schema info to powersync_role;
grant select on all tables in schema info to powersync_role;

-- Cover tables added by future migrations. Run these as the role that owns
-- the future tables (normally postgres), not as powersync_role.
alter default privileges in schema core grant select on tables to powersync_role;
alter default privileges in schema meds grant select on tables to powersync_role;
alter default privileges in schema appointments grant select on tables to powersync_role;
alter default privileges in schema info grant select on tables to powersync_role;

-- Sanity check: the role must be able to read every synced table. The synced
-- table list is defined by backend/powersync/sync-config.yaml (11 streams) and
-- asserted by backend/supabase/tests/core_security_test.sql. If replication
-- later fails with "permission denied for table ...", the table was added
-- after `alter default privileges` and needs an explicit `grant select`.
do $$
declare
  t text;
  missing text[] := array[]::text[];
begin
  foreach t in array array[
    'core.care_circles', 'core.memberships', 'core.profiles', 'core.patients',
    'meds.medications', 'meds.regimens', 'meds.dose_log', 'meds.stock_movements',
    'meds.pill_organizers',
    'appointments.appointments',
    'info.patient_info'
  ] loop
    if not exists (
      select 1 from pg_class c
      join pg_namespace n on n.oid = c.relnamespace
      where n.nspname || '.' || c.relname = t
        and has_table_privilege('powersync_role', c.oid, 'SELECT')
    ) then
      missing := array_append(missing, t);
    end if;
  end loop;
  if array_length(missing, 1) is not null then
    raise exception 'powersync_role cannot SELECT: %', array_to_string(missing, ', ');
  end if;
end;
$$;
