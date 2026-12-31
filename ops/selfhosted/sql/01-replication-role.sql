-- =============================================================================
-- Family Care self-hosted Slice 1 — 01-replication-role.sql
-- =============================================================================
--
-- Creates or repairs the least-privilege PowerSync replication role on the
-- SOURCE Postgres. Run as the database superuser after the migrations. It is
-- safe to re-run: an existing role keeps its password, broad direct/default
-- privileges are removed, and exactly the current publication tables are
-- granted SELECT. A future synced table requires an explicit reviewed addition
-- to the grant and sanity lists below; it is never granted implicitly.
--
-- SECRETS — NONE in argv. The role password is read from the ENVIRONMENT via
-- psql \getenv (psql 16+), never from a --variable flag. Load the chmod-600
-- secrets file with ops/selfhosted/lib.sh (load_secrets), then ensure libpq
-- connects as the administrator through PGHOST/PGPORT/PGUSER/PGDATABASE and
-- PGPASSWORD or PGPASSFILE. Run with NO connection string and NO secret flag:
--   psql --variable ON_ERROR_STOP=1 --file ops/selfhosted/sql/01-replication-role.sql
--
-- `bypassrls` is required because one PowerSync connection reads rows for many
-- users; per-user filtering lives in sync-config.yaml, never in RLS. Do NOT
-- grant write access, auth access, or access to non-published tables, and do
-- not reuse this role for the app. The same value goes in .env as
-- PS_POWERSYNC_ROLE_PASSWORD for the PowerSync service connection.
-- =============================================================================

\set powersync_password ''
\getenv powersync_password POWERSYNC_ROLE_PASSWORD

select length(:'powersync_password') between 16 and 256 as powersync_password_ok \gset
\if :powersync_password_ok
\else
  \echo 'ERROR: POWERSYNC_ROLE_PASSWORD must be set and contain 16-256 characters.'
  \quit 1
\endif

-- Fail loudly if the publication the migrations were supposed to create is
-- missing — better to stop here than to debug silent non-replication later.
do $$
begin
  if not exists (select 1 from pg_publication where pubname = 'powersync') then
    raise exception 'publication "powersync" does not exist; apply backend/supabase/migrations/ first';
  end if;
end;
$$;

-- Create only when absent. Re-running never changes an existing password;
-- rotate it deliberately in both secrets.env and .env instead.
select exists(select 1 from pg_roles where rolname = 'powersync_role') as powersync_role_exists \gset
\if :powersync_role_exists
  \echo 'powersync_role already exists; keeping its existing password.'
\else
  create role powersync_role with replication bypassrls login password :'powersync_password';
  \echo 'created powersync_role.'
\endif

-- restore.sh sets this non-secret flag only on a fresh disaster-recovery
-- target, where the operator's new secrets.env is authoritative. Normal setup
-- and re-runs leave an existing password untouched.
\set reset_role_password ''
\getenv reset_role_password POWERSYNC_ROLE_RESET_PASSWORD
select coalesce(:'reset_role_password', '') = '1' as reset_role_password_ok \gset
\if :reset_role_password_ok
  alter role powersync_role with login password :'powersync_password';
  \echo 'powersync_role password aligned with the restore secrets.'
\endif

-- Remove broad direct privileges before granting the exact publication set.
-- This also repairs a role created by the older schema-wide grant procedure.
revoke all on schema core from powersync_role;
revoke all on schema meds from powersync_role;
revoke all on schema appointments from powersync_role;
revoke all on schema info from powersync_role;
revoke all on all tables in schema core from powersync_role;
revoke all on all tables in schema meds from powersync_role;
revoke all on all tables in schema appointments from powersync_role;
revoke all on all tables in schema info from powersync_role;
revoke all on all sequences in schema core from powersync_role;
revoke all on all sequences in schema meds from powersync_role;
revoke all on all sequences in schema appointments from powersync_role;
revoke all on all sequences in schema info from powersync_role;
revoke all on all functions in schema core from powersync_role;
revoke all on all functions in schema meds from powersync_role;
revoke all on all functions in schema appointments from powersync_role;
revoke all on all functions in schema info from powersync_role;
revoke all on schema auth from powersync_role;
revoke all on all tables in schema auth from powersync_role;
revoke all on all sequences in schema auth from powersync_role;
revoke all on all functions in schema auth from powersync_role;

-- Remove old default grants as well. These statements affect default
-- privileges granted by the administrator running this script; privileges
-- granted by other roles or inherited through PUBLIC still require review.
alter default privileges in schema core revoke select, insert, update, delete, truncate, references, trigger on tables from powersync_role;
alter default privileges in schema meds revoke select, insert, update, delete, truncate, references, trigger on tables from powersync_role;
alter default privileges in schema appointments revoke select, insert, update, delete, truncate, references, trigger on tables from powersync_role;
alter default privileges in schema info revoke select, insert, update, delete, truncate, references, trigger on tables from powersync_role;
alter default privileges in schema core revoke all on sequences from powersync_role;
alter default privileges in schema meds revoke all on sequences from powersync_role;
alter default privileges in schema appointments revoke all on sequences from powersync_role;
alter default privileges in schema info revoke all on sequences from powersync_role;
alter default privileges in schema core revoke all on functions from powersync_role;
alter default privileges in schema meds revoke all on functions from powersync_role;
alter default privileges in schema appointments revoke all on functions from powersync_role;
alter default privileges in schema info revoke all on functions from powersync_role;

-- Schema usage is required, but table SELECT is granted only on the exact 14
-- tables in backend/powersync/sync-config.yaml and the powersync publication.
grant usage on schema core to powersync_role;
grant usage on schema meds to powersync_role;
grant usage on schema appointments to powersync_role;
grant usage on schema info to powersync_role;
grant select on table core.care_circles to powersync_role;
grant select on table core.memberships to powersync_role;
grant select on table core.profiles to powersync_role;
grant select on table core.patients to powersync_role;
grant select on table core.app_installs to powersync_role;
grant select on table core.session_series to powersync_role;
grant select on table core.session_changes to powersync_role;
grant select on table meds.medications to powersync_role;
grant select on table meds.regimens to powersync_role;
grant select on table meds.dose_log to powersync_role;
grant select on table meds.stock_movements to powersync_role;
grant select on table meds.pill_organizers to powersync_role;
grant select on table appointments.appointments to powersync_role;
grant select on table info.patient_info to powersync_role;

-- Sanity checks: every published table is readable, no published table is
-- writable, and sensitive/non-published tables are not readable. A missing
-- published table fails closed (run the migrations first); absent non-published
-- tables are ignored for older migration states. The publication assertion in
-- 03-restore-post.sql checks the exact set after a restore.
do $$
declare
  t text;
  missing text[] := array[]::text[];
  writable text[] := array[]::text[];
  forbidden text[] := array[]::text[];
  synced text[] := array[
    'core.care_circles', 'core.memberships', 'core.profiles', 'core.patients',
    'core.app_installs', 'core.session_series', 'core.session_changes',
    'meds.medications', 'meds.regimens', 'meds.dose_log', 'meds.stock_movements',
    'meds.pill_organizers', 'appointments.appointments', 'info.patient_info'
  ];
  not_synced text[] := array[
    'core.invitations', 'core.audit_log', 'core.patient_access_overrides',
    'core.member_removal_unlinks'
  ];
begin
  foreach t in array synced loop
    if not exists (
      select 1 from pg_class c
      join pg_namespace n on n.oid = c.relnamespace
      where n.nspname || '.' || c.relname = t
        and has_table_privilege('powersync_role', c.oid, 'SELECT')
    ) then
      missing := array_append(missing, t);
    end if;
    if exists (
      select 1 from pg_class c
      join pg_namespace n on n.oid = c.relnamespace
      where n.nspname || '.' || c.relname = t
        and (
          has_table_privilege('powersync_role', c.oid, 'INSERT') or
          has_table_privilege('powersync_role', c.oid, 'UPDATE') or
          has_table_privilege('powersync_role', c.oid, 'DELETE') or
          has_table_privilege('powersync_role', c.oid, 'TRUNCATE') or
          has_table_privilege('powersync_role', c.oid, 'REFERENCES') or
          has_table_privilege('powersync_role', c.oid, 'TRIGGER')
        )
    ) then
      writable := array_append(writable, t);
    end if;
  end loop;
  foreach t in array not_synced loop
    if exists (
      select 1 from pg_class c
      join pg_namespace n on n.oid = c.relnamespace
      where n.nspname || '.' || c.relname = t
        and has_table_privilege('powersync_role', c.oid, 'SELECT')
    ) then
      forbidden := array_append(forbidden, t);
    end if;
  end loop;
  if array_length(missing, 1) is not null then
    raise exception 'powersync_role cannot SELECT published tables: %', array_to_string(missing, ', ');
  end if;
  if array_length(writable, 1) is not null then
    raise exception 'powersync_role has write privileges on published tables: %', array_to_string(writable, ', ');
  end if;
  if array_length(forbidden, 1) is not null then
    raise exception 'powersync_role can SELECT non-published tables: %', array_to_string(forbidden, ', ');
  end if;
end;
$$;
