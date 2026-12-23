-- Remove server push (D37). Phones will later check missed doses and low
-- stock themselves; the server no longer sends FCM for anything.
--
-- Drops the push-only schema objects and revokes the service_role grants that
-- existed only for the four edge functions. Existing core.audit_log rows stay.
-- Vault secrets used only by the removed webhooks (escalate_url,
-- dose_confirmed_url, stock_low_url, appointment_changed_url,
-- push_cron_secret) are left untouched; operators should delete them.
--
-- pg_net stays installed: it is part of the Supabase stack (its own init script
-- creates it) and is not push-only. pg_cron stays for core_purge_audit_log.

-- --- Cron jobs --------------------------------------------------------------
-- Not wrapped in an exception handler: a job left behind would call a dropped
-- function forever, so a failure here must stop the migration.

do $$
begin
  if to_regclass('cron.job') is not null then
    execute $unschedule$select cron.unschedule(jobname)
      from cron.job
     where jobname in ('push_escalation_tick', 'stock_low_daily')$unschedule$;
  end if;
end;
$$;

-- --- Triggers and trigger functions ----------------------------------------

drop trigger if exists dose_log_notify_confirmed on meds.dose_log;
drop function if exists meds.notify_dose_confirmed();

drop trigger if exists appointments_notify_changed on appointments.appointments;
drop function if exists appointments.notify_appointment_changed();

-- --- HTTP plumbing and cron entry points -----------------------------------

drop function if exists core.enqueue_escalation_push();
drop function if exists core.enqueue_stock_low_push();
drop function if exists core.post_to_function(text, jsonb);
drop function if exists core.push_setting(text);

-- --- View ------------------------------------------------------------------

drop view if exists meds.effective_reminder;

-- --- Tables and their helpers ----------------------------------------------

drop table if exists meds.escalations;
drop function if exists meds.check_escalation();

drop table if exists meds.stock_alerts;

drop table if exists core.push_devices;
drop function if exists core.register_push_device(text);
drop function if exists core.unregister_push_device(text);
drop function if exists core.audit_push_device();

-- --- service_role grants that existed only for the edge functions ----------

revoke select on table core.memberships, core.profiles, core.patients from service_role;
revoke select on table meds.medications, meds.regimens, meds.dose_log,
  meds.stock_movements from service_role;
revoke select on table appointments.appointments from service_role;
revoke usage on schema core, meds, appointments from service_role;
