-- A medication's stop can be pending: the app sets `stopped_at` to the last
-- second of its last day, so doses continue until then. Server jobs must treat
-- it as active until that moment.

-- Same columns and grants as the patient lifecycle migration; only the
-- stopped_at predicate changes.
create or replace view meds.effective_reminder
with (security_invoker = true)
as
select
  m.id as medication_id,
  m.patient_id,
  p.circle_id,
  coalesce(m.reminder_policy, p.reminder_policy) as reminder_policy,
  coalesce(m.primary_caregiver_id, p.primary_caregiver_id) as primary_caregiver_id,
  p.escalation_delay_minutes,
  p.missed_window_minutes
from meds.medications m
join core.patients p on p.id = m.patient_id
where (m.stopped_at is null or m.stopped_at > now())
  and p.archived_at is null;

comment on view meds.effective_reminder is
  'Active medications (not stopped, or stop still in the future) of non-archived patients with their effective reminder settings: medication override else patient policy, medication primary else patient primary, plus the patient''s escalation delay and missed window. security_invoker so RLS still decides who reads what; server jobs use the service role.';

comment on column meds.medications.stopped_at is
  'The moment the stop takes effect; may be in the future, and the medication is active until then. History (regimens, dose log) is kept.';

revoke all on meds.effective_reminder from public;
revoke all on meds.effective_reminder from anon;
revoke all on meds.effective_reminder from authenticated;
grant select on meds.effective_reminder to service_role;
