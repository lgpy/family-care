-- App versions per phone (D42).
--
-- Run with: npx supabase@latest test db   (from backend/)

begin;

create extension if not exists pgtap with schema extensions;

select plan(24);

insert into auth.users
  (id, instance_id, aud, role, email, email_confirmed_at, raw_user_meta_data)
values
  ('10000000-0000-4000-8000-000000000001', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'alice@example.test', now(), '{}'::jsonb),
  ('10000000-0000-4000-8000-000000000002', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'bob@example.test', now(), '{}'::jsonb),
  ('10000000-0000-4000-8000-000000000003', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'dave@example.test', now(), '{}'::jsonb);

insert into core.care_circles (id, name) values
  ('20000000-0000-4000-8000-00000000000a', 'Family A'),
  ('20000000-0000-4000-8000-00000000000b', 'Family B');

insert into core.memberships (id, circle_id, user_id, role) values
  ('30000000-0000-4000-8000-000000000001', '20000000-0000-4000-8000-00000000000a',
   '10000000-0000-4000-8000-000000000001', 'owner'),
  ('30000000-0000-4000-8000-000000000002', '20000000-0000-4000-8000-00000000000a',
   '10000000-0000-4000-8000-000000000002', 'viewer'),
  ('30000000-0000-4000-8000-000000000003', '20000000-0000-4000-8000-00000000000b',
   '10000000-0000-4000-8000-000000000003', 'owner');

create temp table audit_before as select count(*) as n from core.audit_log;
grant select on audit_before to authenticated;

select ok(has_table_privilege('authenticated', 'core.app_installs', 'select')
  and has_table_privilege('authenticated', 'core.app_installs', 'insert')
  and has_table_privilege('authenticated', 'core.app_installs', 'update'),
  'authenticated may read, insert and update app installs');
select ok(not has_table_privilege('authenticated', 'core.app_installs', 'delete,truncate'),
  'authenticated may not delete app installs');
select is((select data_type::text from information_schema.columns
  where table_schema = 'core' and table_name = 'app_installs' and column_name = 'last_opened_on'),
  'date', 'only the day is stored, never the time');

-- Alice (owner) and Bob (viewer) write their own phones.
set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';

select lives_ok(
  $$ insert into core.app_installs (id, user_id, version_code, version_name, last_opened_on)
     values ('50000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', 15, '0.13.0', '2026-12-28') $$,
  'a member records their own phone');
select throws_ok(
  $$ insert into core.app_installs (id, user_id, version_code, version_name, last_opened_on)
     values ('50000000-0000-4000-8000-000000000009', '10000000-0000-4000-8000-000000000002', 15, '0.13.0', '2026-12-28') $$,
  '42501', null, 'nobody records a phone for someone else');
select throws_ok(
  $$ insert into core.app_installs (id, user_id, version_code, version_name, last_opened_on)
     values ('50000000-0000-4000-8000-000000000008', '10000000-0000-4000-8000-000000000001', 0, '0.13.0', '2026-12-28') $$,
  '23514', null, 'a version code is positive');
select throws_ok(
  $$ insert into core.app_installs (id, user_id, version_code, version_name, last_opened_on)
     values ('50000000-0000-4000-8000-000000000008', '10000000-0000-4000-8000-000000000001', 15, '', '2026-12-28') $$,
  '23514', null, 'a version name is not empty');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000002","role":"authenticated"}';
select lives_ok(
  $$ insert into core.app_installs (id, user_id, version_code, version_name, last_opened_on)
     values ('50000000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000002', 15, '0.13.0', '2026-12-26') $$,
  'a viewer records their own phone too');
select is((select count(*)::int from core.app_installs), 2, 'a member sees the phones of the whole circle');
select lives_ok(
  $$ update core.app_installs set version_code = 16, version_name = '0.14.0', last_opened_on = '2026-12-28'
     where id = '50000000-0000-4000-8000-000000000002' $$,
  'a member updates their own phone');
select is((select version_code from core.app_installs where id = '50000000-0000-4000-8000-000000000002'), 16,
  'the new version is stored');
update core.app_installs set version_code = 99 where id = '50000000-0000-4000-8000-000000000001';
select is((select version_code from core.app_installs where id = '50000000-0000-4000-8000-000000000001'), 15,
  'nobody updates someone else''s phone');
select throws_ok(
  $$ update core.app_installs set user_id = '10000000-0000-4000-8000-000000000001'
     where id = '50000000-0000-4000-8000-000000000002' $$,
  null, null, 'a phone cannot move to another user');
select throws_ok(
  $$ update core.app_installs set id = '50000000-0000-4000-8000-000000000007'
     where id = '50000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'the id never changes');
select throws_ok(
  $$ delete from core.app_installs where id = '50000000-0000-4000-8000-000000000002' $$,
  '42501', null, 'a phone row is not deleted by the app');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is((select count(*)::int from core.app_installs), 0, 'another circle sees nothing');

reset role;

-- The deployed stream, run as the replication role does (RLS bypassed).
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is((select count(*)::int from (
    SELECT * FROM "core"."app_installs" WHERE user_id IN (SELECT user_id FROM "core"."memberships" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 2, 'stream app_installs: a member downloads the circle''s phones');
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is((select count(*)::int from (
    SELECT * FROM "core"."app_installs" WHERE user_id IN (SELECT user_id FROM "core"."memberships" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 0, 'stream app_installs: another circle downloads nothing');
select is((select count(*)::int from pg_publication_tables
  where pubname = 'powersync' and schemaname = 'core' and tablename = 'app_installs'), 1,
  'app_installs is published');

select is((select count(*) from core.audit_log), (select n from audit_before),
  'recording a version adds nothing to the activity log');

-- Leaving a circle hides the phone at once.
delete from core.memberships where id = '30000000-0000-4000-8000-000000000002';
set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is((select count(*)::int from core.app_installs), 1, 'a removed member''s phone is no longer visible');
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is((select count(*)::int from core.app_installs), 1, 'a removed member still sees only their own phone');
reset role;

set local role anon;
select throws_ok($$ select count(*) from core.app_installs $$, '42501', null, 'anon cannot read app installs');
reset role;

delete from auth.users where id = '10000000-0000-4000-8000-000000000002';
select is((select count(*)::int from core.app_installs), 1, 'deleting an account deletes its phones');

select * from finish();

rollback;