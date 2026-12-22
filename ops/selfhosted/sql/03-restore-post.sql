-- =============================================================================
-- Family Care — true self-hosted Slice 1 — 03-restore-post.sql
-- =============================================================================
--
-- Post-restore steps that pg_dump does NOT carry. Run AFTER restoring
-- roles.sql + schema.sql + data.sql into a fresh stack (see restore.sh and
-- README.md "Restore"). Nothing in this file is optional: a restore that
-- skips it leaves the deployment silently degraded.
--
-- SECRETS — NONE. This file takes NO password and NO --variable flag. It
-- verifies the replication role exists; if it is missing, it tells the
-- operator to run sql/01-replication-role.sql separately (that script reads
-- the password from the environment via \getenv, never from argv). restore.sh
-- invokes this file as:
--   psql --variable ON_ERROR_STOP=1 --file ops/selfhosted/sql/03-restore-post.sql
-- with libpq target credentials in the environment (RESTORE_PG* mapped onto
-- PG* by restore.sh) — no connection string in argv.
--
-- What pg_dump does NOT include, and what this file therefore re-creates or
-- verifies:
--   1. pg_cron job definitions (cron.job lives outside the dump).
--   2. The powersync_role replication login — VERIFIED here; if missing, the
--      operator runs 01-replication-role.sql (which handles the password via
--      the environment, not argv).
--   3. The `powersync` publication (schema.sql should carry it; verified here).
--   4. Vault secrets — NOT in the dump. Slice 1 has NO Vault secrets by
--      design (push is NOT CONFIGURED), so there is nothing to re-create;
--      this file asserts that explicitly so a future Slice 2 restore does
--      not silently lose them.
-- =============================================================================

-- --- 1. pg_cron jobs -----------------------------------------------------------
-- [UNVERIFIED] Requires pg_cron on the target image (it is a hard dependency
-- of the migrations anyway — see 20261118140000_core_m2_fixes.sql:387). If
-- pg_cron is absent this block raises; that is a failed restore, not a warning.
--
-- Slice 1 expects exactly ONE active job: the audit-log retention purge.
-- The two push jobs (push_escalation_tick, stock_low_daily) are created by
-- the migrations but no-op at runtime because their Vault secrets are absent
-- (push is NOT CONFIGURED in Slice 1). They are listed here for completeness
-- and MUST be reported as unconfigured by verify-local.sh, never as healthy.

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

-- --- 2. Replication role: VERIFY only, never re-create here -------------------------
-- This file deliberately takes NO password. If the role is missing, the
-- operator runs sql/01-replication-role.sql, which reads the password from
-- the environment via \getenv (chmod-600 secrets file) — never from a
-- --variable argv flag. Re-creating a role with a password inside this file
-- would require the secret in argv or inline SQL text; both are refused.
do $$
begin
  if not exists (select 1 from pg_roles where rolname = 'powersync_role') then
    raise notice 'powersync_role is MISSING. Run sql/01-replication-role.sql separately (it reads POWERSYNC_ROLE_PASSWORD from the environment via \getenv — see its header). Do NOT pass the password as a --variable flag.';
  else
    raise notice 'powersync_role exists';
  end if;
end;
$$;

-- Re-assert the grants and default privileges IF the role exists (idempotent;
-- mirrors 01-replication-role.sql — keep the two in sync). Wrapped in a
-- conditional so a missing role does not abort the rest of the checks.
do $$
begin
  if exists (select 1 from pg_roles where rolname = 'powersync_role') then
    execute 'grant usage on schema core to powersync_role';
    execute 'grant select on all tables in schema core to powersync_role';
    execute 'grant usage on schema meds to powersync_role';
    execute 'grant select on all tables in schema meds to powersync_role';
    execute 'grant usage on schema appointments to powersync_role';
    execute 'grant select on all tables in schema appointments to powersync_role';
    execute 'grant usage on schema info to powersync_role';
    execute 'grant select on all tables in schema info to powersync_role';
    execute 'alter default privileges in schema core grant select on tables to powersync_role';
    execute 'alter default privileges in schema meds grant select on tables to powersync_role';
    execute 'alter default privileges in schema appointments grant select on tables to powersync_role';
    execute 'alter default privileges in schema info grant select on tables to powersync_role';
  end if;
end;
$$;

-- --- 3. Publication ---------------------------------------------------------------
do $$
begin
  if not exists (select 1 from pg_publication where pubname = 'powersync') then
    raise exception 'publication "powersync" is missing after restore; schema.sql did not carry it — restore failed';
  end if;
end;
$$;

-- --- 4. Vault -----------------------------------------------------------------------
-- Slice 1 has no Vault secrets (push is NOT CONFIGURED). Assert that no
-- push-critical secret is expected, so a future Slice 2 restore is forced to
-- confront this step instead of silently losing secrets.
do $$
begin
  if exists (select 1 from pg_namespace where nspname = 'vault') then
    raise notice 'vault schema exists; Slice 1 uses no Vault secrets. If push is ever enabled (Slice 2), its secrets (escalate_url, dose_confirmed_url, stock_low_url, appointment_changed_url, push_cron_secret) are NOT in pg_dump and MUST be re-created deliberately — see ops/backup/RESTORE.md §2 step 4 for the hosted equivalent.';
  else
    raise notice 'no vault schema; consistent with Slice 1 (push NOT CONFIGURED)';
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
end;
$$;

-- --- Final report ---------------------------------------------------------------------
select 'restore-post check' as step, 'pg_cron jobs' as item, count(*)::text as detail
  from cron.job
union all
select 'restore-post check', 'powersync publication tables',
       count(*)::text from pg_publication_tables where pubname = 'powersync'
union all
select 'restore-post check', 'powersync_role exists',
       case when exists (select 1 from pg_roles where rolname = 'powersync_role')
            then 'yes' else 'NO — run 01-replication-role.sql (password via environment, not argv)' end;
