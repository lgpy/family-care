-- Regular sessions (D43).
--
-- Run with: npx supabase@latest test db   (from backend/)

begin;

create extension if not exists pgtap with schema extensions;

select plan(47);

insert into auth.users
  (id, instance_id, aud, role, email, email_confirmed_at, raw_user_meta_data)
select ('10000000-0000-4000-8000-00000000000' || n)::uuid, '00000000-0000-0000-0000-000000000000',
  'authenticated', 'authenticated', 'user' || n || '@example.test', now(), '{}'::jsonb
from generate_series(1, 4) n;

insert into core.care_circles (id, name) values
  ('20000000-0000-4000-8000-00000000000a', 'Family A'),
  ('20000000-0000-4000-8000-00000000000b', 'Family B');

-- 1 owner, 2 caregiver, 3 viewer of circle A; 4 owner of circle B.
insert into core.memberships (circle_id, user_id, role) values
  ('20000000-0000-4000-8000-00000000000a', '10000000-0000-4000-8000-000000000001', 'owner'),
  ('20000000-0000-4000-8000-00000000000a', '10000000-0000-4000-8000-000000000002', 'caregiver'),
  ('20000000-0000-4000-8000-00000000000a', '10000000-0000-4000-8000-000000000003', 'viewer'),
  ('20000000-0000-4000-8000-00000000000b', '10000000-0000-4000-8000-000000000004', 'owner');

insert into core.patients (id, circle_id, display_name) values
  ('40000000-0000-4000-8000-000000000001', '20000000-0000-4000-8000-00000000000a', 'Grandma'),
  ('40000000-0000-4000-8000-000000000002', '20000000-0000-4000-8000-00000000000a', 'Grandpa');

-- --- Timetables ---------------------------------------------------------------

select ok(core.session_timetables_are_valid(
  '[{"from":"2026-12-30","days":{"1":"13:00","3":"13:00","5":"08:00"},"minutes":240}]'),
  'a weekly timetable is valid');
select ok(core.session_timetables_are_valid(
  '[{"from":"2026-12-30","days":{"1":"13:00"},"minutes":240},{"from":"2027-02-01","days":{},"minutes":240}]'),
  'a timetable without days stops the sessions');
select ok(not core.session_timetables_are_valid(v), 'refused: ' || coalesce(v::text, 'null'))
from (values
  (null::jsonb),
  ('[]'),
  ('{}'),
  ('[{"from":"2026-12-30","days":{"1":"13:00"}}]'),
  ('[{"from":"2027-02-30","days":{"1":"13:00"},"minutes":240}]'),
  ('[{"from":"2026-12-30","days":{"0":"13:00"},"minutes":240}]'),
  ('[{"from":"2026-12-30","days":{"8":"13:00"},"minutes":240}]'),
  ('[{"from":"2026-12-30","days":{"1":"25:00"},"minutes":240}]'),
  ('[{"from":"2026-12-30","days":{"1":13},"minutes":240}]'),
  ('[{"from":"2026-12-30","days":{"1":"13:00"},"minutes":0}]'),
  ('[{"from":"2026-12-30","days":{"1":"13:00"},"minutes":1441}]'),
  ('[{"from":"2026-12-30","days":{"1":"13:00"},"minutes":24.5}]'),
  ('[{"from":"2026-12-30","days":{},"minutes":240},{"from":"2026-12-30","days":{},"minutes":240}]'),
  ('[{"from":"2027-01-30","days":{},"minutes":240},{"from":"2026-12-30","days":{},"minutes":240}]')
) as bad(v);

-- --- Writing as a caregiver -----------------------------------------------------

set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000002","role":"authenticated"}';

select lives_ok(
  $$ insert into core.session_series (id, patient_id, name, place, time_zone, timetables)
     values ('60000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000001', 'Dialysis', 'Clinic',
       'Europe/Lisbon', '[{"from":"2026-12-30","days":{"1":"13:00","3":"13:00","5":"13:00"},"minutes":240}]') $$,
  'a caregiver adds regular sessions');
select throws_ok(
  $$ insert into core.session_series (patient_id, name, time_zone, timetables)
     values ('40000000-0000-4000-8000-000000000001', '  ', 'Europe/Lisbon',
       '[{"from":"2026-12-30","days":{"1":"13:00"},"minutes":240}]') $$,
  '23514', null, 'the name is not blank');
select throws_ok(
  $$ insert into core.session_series (patient_id, name, time_zone, timetables)
     values ('40000000-0000-4000-8000-000000000001', 'Dialysis', 'Europe/Nowhere',
       '[{"from":"2026-12-30","days":{"1":"13:00"},"minutes":240}]') $$,
  '23514', null, 'the time zone exists');
select throws_ok(
  $$ insert into core.session_series (patient_id, name, time_zone, timetables, created_by)
     values ('40000000-0000-4000-8000-000000000001', 'Dialysis', 'Europe/Lisbon',
       '[{"from":"2026-12-30","days":{"1":"13:00"},"minutes":240}]', '10000000-0000-4000-8000-000000000001') $$,
  '42501', null, 'nobody adds sessions as someone else');
select lives_ok(
  $$ insert into core.session_changes (id, series_id, patient_id, original_local, moved_to_local)
     values ('70000000-0000-4000-8000-000000000001', '60000000-0000-4000-8000-000000000001',
       '40000000-0000-4000-8000-000000000001', '2027-01-01 13:00', '2026-12-31 08:00') $$,
  'a caregiver moves one session');
select lives_ok(
  $$ update core.session_changes set moved_to_local = null, cancelled = true
     where id = '70000000-0000-4000-8000-000000000001' $$,
  'the same session can be marked as not happening');
select is((select updated_by from core.session_changes where id = '70000000-0000-4000-8000-000000000001'),
  '10000000-0000-4000-8000-000000000002'::uuid, 'the change records who made it');
select throws_ok(
  $$ update core.session_changes set original_local = '2027-01-04 13:00'
     where id = '70000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'the original time never changes');
select throws_ok(
  $$ update core.session_changes set extra = true where id = '70000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a planned session does not become an extra one');
select throws_ok(
  $$ update core.session_series set patient_id = '40000000-0000-4000-8000-000000000002'
     where id = '60000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'sessions do not move to another patient');
select throws_ok(
  $$ insert into core.session_changes (series_id, patient_id, original_local)
     values ('60000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000002', '2027-01-04 13:00') $$,
  '23503', null, 'a change belongs to the patient of its sessions');
select throws_ok(
  $$ insert into core.session_changes (series_id, patient_id, original_local)
     values ('60000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000001', '2027-01-04 13:00:30') $$,
  '23514', null, 'sessions start on a whole minute');
delete from core.session_series where id = '60000000-0000-4000-8000-000000000001';
select is((select count(*)::int from core.session_series), 1, 'a caregiver cannot delete the sessions');

-- --- Other roles ------------------------------------------------------------------

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is((select count(*)::int from core.session_series) + (select count(*)::int from core.session_changes), 2,
  'a viewer sees the sessions and their changes');
select throws_ok(
  $$ insert into core.session_changes (series_id, patient_id, original_local, cancelled)
     values ('60000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000001', '2027-01-04 13:00', true) $$,
  '42501', null, 'a viewer changes nothing');
update core.session_series set name = 'Changed';
select is((select name from core.session_series), 'Dialysis', 'a viewer edits nothing');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000004","role":"authenticated"}';
select is((select count(*)::int from core.session_series) + (select count(*)::int from core.session_changes), 0,
  'another circle sees nothing');

reset role;
set local role anon;
select throws_ok($$ select count(*) from core.session_series $$, '42501', null, 'anon cannot read sessions');
select throws_ok($$ select count(*) from core.session_changes $$, '42501', null, 'anon cannot read session changes');
reset role;

-- --- The deployed streams, run as the replication role does (RLS bypassed) ----------

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is((select count(*)::int from (
    SELECT * FROM "core"."session_series" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 1, 'stream session_series: a member downloads the circle''s sessions');
select is((select count(*)::int from (
    SELECT * FROM "core"."session_changes" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 1, 'stream session_changes: a member downloads the changes');
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000004","role":"authenticated"}';
select is((select count(*)::int from (
    SELECT * FROM "core"."session_series" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 0, 'stream session_series: another circle downloads nothing');
select is((select count(*)::int from (
    SELECT * FROM "core"."session_changes" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 0, 'stream session_changes: another circle downloads nothing');
select is((select count(*)::int from pg_publication_tables
  where pubname = 'powersync' and schemaname = 'core' and tablename in ('session_series', 'session_changes')), 2,
  'both tables are published');

-- --- Activity ------------------------------------------------------------------------

select is((select count(*)::int from core.audit_log
  where table_name in ('session_series', 'session_changes')
    and patient_id = '40000000-0000-4000-8000-000000000001'
    and circle_id = '20000000-0000-4000-8000-00000000000a'
    and actor_id = '10000000-0000-4000-8000-000000000002'), 3,
  'adding, moving and cancelling are audited with their patient and circle');
set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is((select array_agg(distinct label) from core.circle_activity('20000000-0000-4000-8000-00000000000a')
  where table_name in ('session_series', 'session_changes')), array['Dialysis'],
  'the feed names the sessions for both tables');

-- --- Archive, delete, erase -----------------------------------------------------------

update core.patients set archived_at = now() where id = '40000000-0000-4000-8000-000000000001';
select throws_ok($$ update core.session_series set name = 'Changed' $$, '42501', 'patient is archived',
  'an archived patient''s sessions are read-only');
select throws_ok($$ update core.session_changes set cancelled = false $$, '42501', 'patient is archived',
  'and so are their changes');
select lives_ok($$ select core.erase_patient('40000000-0000-4000-8000-000000000001') $$, 'the owner erases the patient');
reset role;
select is((select count(*)::int from core.session_series) + (select count(*)::int from core.session_changes), 0,
  'erasing the patient removes the sessions');
select is((select count(*)::int from core.audit_log where table_name in ('session_series', 'session_changes')), 0,
  'and leaves nothing about them in the audit log');

select * from finish();

rollback;