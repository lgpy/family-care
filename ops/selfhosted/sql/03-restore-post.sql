-- =============================================================================
-- Family Care — true self-hosted Slice 1 — 03-restore-post.sql
-- =============================================================================
--
-- Mandatory post-restore verification. restore.sh runs 01-replication-role.sql
-- and 02-bucket-storage.sql first, then runs this file as postgres against the
-- restored application database. It takes NO password and NO secret
-- --variable flag; libpq target credentials come from the environment.
--
-- The pinned pg_cron extension registers cron.job/cron.job_run_details with
-- pg_extension_config_dump, so a normal pg_dump data dump includes job rows.
-- This file still verifies and, when necessary, recreates them: extension
-- versions, dump options and restore contexts must not be assumed to preserve
-- a working schedule. It also fail-closed checks that all three jobs run as
-- the existing postgres role, the replication role, the exact publication set,
-- and the separate bucket database/login. restore.sh deliberately sets SESSION
-- AUTHORIZATION postgres because cron.schedule's named-job upsert is per user.
--
-- Slice 1 has NO Vault secrets by design (push is NOT CONFIGURED). A future
-- push-enabled restore must handle Vault secrets separately; they are not in
-- pg_dump and must never be silently assumed restored.
-- =============================================================================

-- --- 1. pg_cron jobs -----------------------------------------------------------
do $$
begin
  if not exists (select 1 from pg_extension where extname = 'pg_cron') then
    raise exception 'pg_cron extension is missing; the migrations require it — restore failed';
  end if;
end;
$$;

-- Audit retention purge (security-and-privacy §7): daily 03:23 UTC.
-- cron.schedule's named-job upsert is per username. Guard by jobname across
-- all usernames so running this file as a different admin cannot duplicate a
-- job restored from data.sql or created by an earlier post-restore run.
do $$
begin
  if not exists (select 1 from cron.job where jobname = 'core_purge_audit_log') then
    perform cron.schedule('core_purge_audit_log', '23 3 * * *', 'select core.purge_audit_log()');
  end if;
end;
$$;

-- Push jobs: present only if the migrations created them AND pg_cron accepted
-- the schedule. In Slice 1 they no-op (no Vault secrets). Re-create only if
-- missing; they remain NOT CONFIGURED regardless.
do $$
begin
  if exists (select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
             where n.nspname = 'core' and p.proname = 'enqueue_escalation_push')
     and not exists (select 1 from cron.job where jobname = 'push_escalation_tick') then
    perform cron.schedule('push_escalation_tick', '*/5 * * * *', 'select core.enqueue_escalation_push()');
    raise notice 'push_escalation_tick re-created; it no-ops without Vault secrets (push NOT CONFIGURED, Slice 1)';
  end if;
  if exists (select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
             where n.nspname = 'core' and p.proname = 'enqueue_stock_low_push')
     and not exists (select 1 from cron.job where jobname = 'stock_low_daily') then
    perform cron.schedule('stock_low_daily', '0 9 * * *', 'select core.enqueue_stock_low_push()');
    raise notice 'stock_low_daily re-created; it no-ops without Vault secrets (push NOT CONFIGURED, Slice 1)';
  end if;
end;
$$;

-- Fail loudly on duplicate names or a missing/wrong definition. A row count
-- alone cannot reveal two copies of the same purge job.
do $$
begin
  if exists (
    select 1 from cron.job
    where jobname in ('core_purge_audit_log', 'push_escalation_tick', 'stock_low_daily')
    group by jobname having count(*) <> 1
  ) then
    raise exception 'duplicate pg_cron job names after restore; expected exactly one of each';
  end if;

  if exists (
    with expected(jobname, schedule, command) as (
      values
        ('core_purge_audit_log', '23 3 * * *', 'select core.purge_audit_log()'),
        ('push_escalation_tick', '*/5 * * * *', 'select core.enqueue_escalation_push()'),
        ('stock_low_daily', '0 9 * * *', 'select core.enqueue_stock_low_push()')
    )
    select 1
    from expected e
    left join cron.job j
      on j.jobname = e.jobname and j.schedule = e.schedule and j.command = e.command
    where j.jobid is null
  ) then
    raise exception 'pg_cron job definitions are missing or different after restore';
  end if;

  -- The restore procedure intentionally requires the platform's postgres role:
  -- restore.sh checks cron.database_name before running this file. A restored
  -- job owned by a filtered-out role would exist but never run successfully.
  if not exists (select 1 from pg_roles where rolname = 'postgres') then
    raise exception 'postgres role is missing; this restore procedure requires the Supabase platform role';
  end if;

  if exists (
    select 1
    from cron.job j
    left join pg_roles r on r.rolname = j.username
    where j.jobname in ('core_purge_audit_log', 'push_escalation_tick', 'stock_low_daily')
      and (j.username <> 'postgres' or r.rolname is null)
  ) then
    raise exception 'pg_cron jobs must run as the existing postgres role; inspect cron.job.username and rerun the migration that created them';
  end if;
end;
$$;

-- --- 2. Replication role: fail closed, never re-create here ---------------------
-- 01 owns password handling and exact grants. This file deliberately has no
-- password and no grant statements, so the two privilege lists cannot drift.
do $$
begin
  if not exists (select 1 from pg_roles where rolname = 'powersync_role') then
    raise exception 'powersync_role is missing after restore; run 01-replication-role.sql with the restore environment — restore failed';
  end if;
  if not exists (
    select 1 from pg_roles
    where rolname = 'powersync_role' and rolcanlogin and rolreplication and rolbypassrls
  ) then
    raise exception 'powersync_role lacks LOGIN/REPLICATION/BYPASSRLS after restore';
  end if;
end;
$$;

-- --- 3. Exact publication set ---------------------------------------------------
-- The app currently publishes exactly these 11 tables. An unexpected extra
-- table is a security-relevant drift, not a successful restore.
do $$
declare
  expected constant text[] := array[
    'appointments.appointments', 'core.care_circles', 'core.memberships',
    'core.patients', 'core.profiles', 'info.patient_info', 'meds.dose_log',
    'meds.medications', 'meds.pill_organizers', 'meds.regimens',
    'meds.stock_movements'
  ];
  actual text[];
begin
  if not exists (select 1 from pg_publication where pubname = 'powersync') then
    raise exception 'publication "powersync" is missing after restore — restore failed';
  end if;
  select coalesce(
    array_agg(schemaname || '.' || tablename order by schemaname, tablename),
    array[]::text[]
  ) into actual
  from pg_publication_tables where pubname = 'powersync';
  if actual <> expected then
    raise exception 'powersync publication drift after restore; expected %, got %', expected, actual;
  end if;
end;
$$;

-- --- 4. Bucket storage ----------------------------------------------------------
-- Bucket contents are reconstructible, but the database and login are required
-- for PowerSync to start and are therefore mandatory restore preconditions.
do $$
begin
  if not exists (select 1 from pg_roles where rolname = 'powersync_storage' and rolcanlogin) then
    raise exception 'powersync_storage login is missing after restore; run 02-bucket-storage.sql — restore failed';
  end if;
  if not exists (select 1 from pg_database where datname = 'powersync_bucket') then
    raise exception 'powersync_bucket database is missing after restore; run 02-bucket-storage.sql — restore failed';
  end if;
  if not has_database_privilege('powersync_storage', 'powersync_bucket', 'CONNECT')
     or not has_database_privilege('powersync_storage', 'powersync_bucket', 'CREATE') then
    raise exception 'powersync_storage lacks CONNECT/CREATE on powersync_bucket after restore';
  end if;
  if exists (
    select 1 from pg_database d join pg_roles r on r.oid = d.datdba
    where d.datname = 'powersync_bucket' and r.rolname = 'powersync_storage'
  ) then
    raise exception 'powersync_bucket must be owned by the administrator, not powersync_storage';
  end if;
end;
$$;

-- --- 5. Vault -------------------------------------------------------------------
do $$
begin
  if exists (select 1 from pg_namespace where nspname = 'vault') then
    raise notice 'vault schema exists; Slice 1 uses no Vault secrets. If push is ever enabled (Slice 2), its secrets are NOT in pg_dump and MUST be re-created deliberately — see ops/backup/RESTORE.md §2 step 4 for the hosted equivalent.';
  else
    raise notice 'no vault schema; consistent with Slice 1 (push NOT CONFIGURED)';
  end if;
end;
$$;

-- --- Final non-secret report -----------------------------------------------------
select 'restore-post check' as step, 'pg_cron jobs' as item, count(*)::text as detail
  from cron.job
union all
select 'restore-post check', 'powersync publication tables',
       count(*)::text from pg_publication_tables where pubname = 'powersync'
union all
select 'restore-post check', 'powersync_role', 'present with required attributes'
union all
select 'restore-post check', 'powersync_bucket', 'present with CONNECT/CREATE for powersync_storage';
