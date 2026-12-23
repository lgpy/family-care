-- Server push removal (20261223120000_remove_push.sql, D37).
--
-- What is asserted here:
--
-- 1. The push-only tables, view, functions and triggers are gone.
-- 2. The two push cron jobs are gone and only core_purge_audit_log remains.
-- 3. service_role no longer has the push-only schema and table grants.
--
-- Everything happens in one transaction and is rolled back.

begin;

create extension if not exists pgtap with schema extensions;

select plan(7);

select is(
  (select coalesce(array_agg(t), array[]::text[])
     from unnest(array['core.push_devices', 'meds.escalations',
                      'meds.stock_alerts']) t
    where to_regclass(t) is not null),
  array[]::text[],
  'the push tables are gone');

select ok(to_regclass('meds.effective_reminder') is null,
          'the effective_reminder view is gone');

select is((
  select count(*)::int
    from pg_proc p
    join pg_namespace n on n.oid = p.pronamespace
   where n.nspname in ('core', 'meds', 'appointments')
     and p.proname in (
       'audit_push_device', 'enqueue_escalation_push', 'enqueue_stock_low_push',
       'post_to_function', 'push_setting', 'register_push_device',
       'unregister_push_device', 'check_escalation', 'notify_dose_confirmed',
       'notify_appointment_changed')), 0,
  'all push functions are gone');

select is((
  select count(*)::int from pg_trigger t
   where not t.tgisinternal
     and t.tgname in ('dose_log_notify_confirmed', 'appointments_notify_changed',
                      'push_devices_audit', 'escalations_check')), 0,
  'all push triggers are gone');

select is(
  (select array_agg(jobname order by jobname) from cron.job),
  array['core_purge_audit_log'],
  'only core_purge_audit_log remains scheduled');

select is(
  (select schedule || ' ' || command from cron.job
    where jobname = 'core_purge_audit_log'),
  '23 3 * * * select core.purge_audit_log()',
  'the retention job still runs daily at 03:23 UTC');

select ok(
  not has_schema_privilege('service_role', 'core', 'usage')
  and not has_schema_privilege('service_role', 'meds', 'usage')
  and not has_schema_privilege('service_role', 'appointments', 'usage')
  and not has_table_privilege('service_role', 'core.memberships', 'select')
  and not has_table_privilege('service_role', 'core.profiles', 'select')
  and not has_table_privilege('service_role', 'core.patients', 'select')
  and not has_table_privilege('service_role', 'meds.medications', 'select')
  and not has_table_privilege('service_role', 'meds.regimens', 'select')
  and not has_table_privilege('service_role', 'meds.dose_log', 'select')
  and not has_table_privilege('service_role', 'meds.stock_movements', 'select')
  and not has_table_privilege('service_role', 'appointments.appointments', 'select'),
  'service_role no longer has the push-only schema and table grants');

select * from finish();

rollback;
