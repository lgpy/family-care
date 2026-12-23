-- D35 pill organizer tests (docs/decisions.md D35, docs/domain/medications.md
-- "Pill organizer", security-and-privacy §3 and §5, D13/D14/D30).
--
-- Run with: npx supabase@latest test db   (from backend/)
--
-- What is asserted here:
--
-- 1. Schema and privileges: RLS enabled *and* forced, nothing granted to
--    anon/PUBLIC, the four DML grants for authenticated, the validator grants
--    and the `powersync` publication membership.
-- 2. The row key and defaults: id = patient_id, one row per patient, both
--    immutable; created_by/updated_by/filled_by rules; week_start defaults 1.
-- 3. The compartments validator: array/object shape, 1..4 entries, HH:MM
--    format, strictly ascending starts, label length/type/null.
-- 4. Constraints: days 1..31, week_start 1..7, filled_from/filled_through
--    paired and ordered, created_by/filled_by spoofing.
-- 5. RLS per role: owner and caregiver write, viewer reads but cannot write,
--    another circle and a user without a circle see and write nothing, only an
--    owner deletes.
-- 6. The exact Sync Streams query from backend/powersync/sync-config.yaml, run
--    as each test user with RLS bypassed (like the PowerSync replication role).
-- 7. Archive (D30): an archived patient's organizer refuses insert/update/
--    delete; erasure cascades and leaves no audit rows.
-- 8. The audit trigger writes actor, derived patient/circle and before/after.
--
-- Everything happens in one transaction and is rolled back.

begin;

create extension if not exists pgtap with schema extensions;

select plan(83);

-- --- Fixtures ---------------------------------------------------------------
-- Circle A: Alice owner, Bob caregiver, Carol viewer. Circle B: Dave owner.
-- Frank has no circle. Three patients in circle A; Great-aunt is the one a
-- caregiver creates and an owner deletes.

insert into auth.users
  (id, instance_id, aud, role, email, email_confirmed_at, raw_user_meta_data)
values
  ('10000000-0000-4000-8000-000000000001', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'alice@example.test', now(), '{}'::jsonb),
  ('10000000-0000-4000-8000-000000000002', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'bob@example.test', now(), '{}'::jsonb),
  ('10000000-0000-4000-8000-000000000003', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'carol@example.test', now(), '{}'::jsonb),
  ('10000000-0000-4000-8000-000000000005', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'dave@example.test', now(), '{}'::jsonb),
  ('10000000-0000-4000-8000-000000000006', '00000000-0000-0000-0000-000000000000',
   'authenticated', 'authenticated', 'frank@example.test', now(), '{}'::jsonb);

insert into core.care_circles (id, name) values
  ('20000000-0000-4000-8000-00000000000a', 'Family A'),
  ('20000000-0000-4000-8000-00000000000b', 'Family B');

insert into core.memberships (id, circle_id, user_id, role) values
  ('30000000-0000-4000-8000-000000000001', '20000000-0000-4000-8000-00000000000a',
   '10000000-0000-4000-8000-000000000001', 'owner'),
  ('30000000-0000-4000-8000-000000000002', '20000000-0000-4000-8000-00000000000a',
   '10000000-0000-4000-8000-000000000002', 'caregiver'),
  ('30000000-0000-4000-8000-000000000003', '20000000-0000-4000-8000-00000000000a',
   '10000000-0000-4000-8000-000000000003', 'viewer'),
  ('30000000-0000-4000-8000-000000000005', '20000000-0000-4000-8000-00000000000b',
   '10000000-0000-4000-8000-000000000005', 'owner');

insert into core.patients (id, circle_id, display_name) values
  ('40000000-0000-4000-8000-000000000001', '20000000-0000-4000-8000-00000000000a',
   'Grandma'),
  ('40000000-0000-4000-8000-000000000002', '20000000-0000-4000-8000-00000000000a',
   'Grandpa'),
  ('40000000-0000-4000-8000-000000000004', '20000000-0000-4000-8000-00000000000a',
   'Great-aunt'),
  ('40000000-0000-4000-8000-000000000003', '20000000-0000-4000-8000-00000000000b',
   'Other patient');

-- --- 1. Schema, replication and privileges ----------------------------------
-- (8 assertions)

select ok((
  select c.relrowsecurity and c.relforcerowsecurity
    from pg_class c
    join pg_namespace n on n.oid = c.relnamespace
   where n.nspname = 'meds' and c.relname = 'pill_organizers'),
  'meds.pill_organizers has RLS enabled and forced');

select is((
  select count(*)::int from pg_class c
    join pg_namespace n on n.oid = c.relnamespace
    cross join lateral aclexplode(coalesce(c.relacl, acldefault('r', c.relowner))) a
   where n.nspname = 'meds'
     and c.relname = 'pill_organizers'
     and c.relkind in ('r', 'p')
     and a.grantee = 0), 0,
  'meds.pill_organizers grants nothing to PUBLIC');

select ok(not has_schema_privilege('anon', 'meds', 'usage'),
          'anon has no usage on schema meds');

select ok(has_table_privilege('authenticated', 'meds.pill_organizers',
                              'select,insert,update,delete'),
          'authenticated may read, insert, update and delete the pill organizer');

select ok(not has_table_privilege('anon', 'meds.pill_organizers',
                                  'select,insert,update,delete'),
          'anon has no privilege on the pill organizer');

select ok(has_function_privilege('authenticated',
                                 'meds.organizer_compartments_are_valid(jsonb)',
                                 'execute'),
          'authenticated may execute the compartments validator');

select ok(not has_function_privilege('anon',
                                     'meds.organizer_compartments_are_valid(jsonb)',
                                     'execute'),
          'anon cannot execute the compartments validator');

select is((
  select count(*)::int from pg_publication_tables
   where pubname = 'powersync'
     and schemaname = 'meds'
     and tablename = 'pill_organizers'), 1,
  'the powersync publication includes the pill organizer');

-- --- 2. Writes as Alice (owner of circle A) ---------------------------------

set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';

select lives_ok(
  $$ insert into meds.pill_organizers
       (id, patient_id, days, compartments, week_start)
     values
       ('40000000-0000-4000-8000-000000000001',
        '40000000-0000-4000-8000-000000000001', 7,
        '[{"starts":"05:00","label":null},{"starts":"11:00","label":null},{"starts":"16:00","label":null},{"starts":"21:00","label":null}]'::jsonb,
        1) $$,
  'an owner can create a week organizer');

select lives_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000002',
             '40000000-0000-4000-8000-000000000002', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  'a one-day organizer can be created with defaults only');

select is(
  (select created_by from meds.pill_organizers
    where id = '40000000-0000-4000-8000-000000000002'),
  '10000000-0000-4000-8000-000000000001'::uuid,
  'created_by defaults to the signed-in user');

select is(
  (select week_start from meds.pill_organizers
    where id = '40000000-0000-4000-8000-000000000002'),
  1::smallint,
  'week_start defaults to Monday (1)');

select ok((
  select filled_from is null and filled_through is null
     and filled_at is null and filled_by is null
    from meds.pill_organizers
   where id = '40000000-0000-4000-8000-000000000002'),
  'a new organizer starts not filled');

-- --- 3. Sync Streams: the deployed query, run as each user -------------------
-- Migration role (RLS bypassed, like the PowerSync replication role), only the
-- JWT claims change. The query must appear here verbatim or
-- powersync/check-sync-tests.sh fails.

reset role;

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';

select is((
  select count(*)::int from (
    SELECT * FROM "meds"."pill_organizers" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 2, 'stream pill_organizers: owner downloads the circle''s organizers');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000003","role":"authenticated"}';

select is((
  select count(*)::int from (
    SELECT * FROM "meds"."pill_organizers" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 2, 'stream pill_organizers: viewer downloads the same rows');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000005","role":"authenticated"}';

select is((
  select count(*)::int from (
    SELECT * FROM "meds"."pill_organizers" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 0, 'stream pill_organizers: another circle downloads nothing');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000006","role":"authenticated"}';

select is((
  select count(*)::int from (
    SELECT * FROM "meds"."pill_organizers" WHERE patient_id IN (SELECT id FROM "core"."patients" WHERE circle_id IN (SELECT circle_id FROM "core"."memberships" WHERE user_id = (select auth.uid())))
  ) s), 0, 'stream pill_organizers: a user without a circle downloads nothing');

-- --- 4. anon is denied entirely ---------------------------------------------

set local role anon;
set local request.jwt.claims = '{"role":"anon"}';

select throws_ok($$ select count(*) from meds.pill_organizers $$,
                 '42501', null, 'anon cannot read the pill organizer');
select throws_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000004',
             '40000000-0000-4000-8000-000000000004', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  '42501', null, 'anon cannot write the pill organizer');

-- --- 5. RLS per role --------------------------------------------------------

set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';

select is((select count(*)::int from meds.pill_organizers), 2,
          'owner reads the circle''s organizers');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000002","role":"authenticated"}';

select is((select count(*)::int from meds.pill_organizers), 2,
          'caregiver reads the circle''s organizers');
select lives_ok(
  $$ update meds.pill_organizers set week_start = 2
      where id = '40000000-0000-4000-8000-000000000001' $$,
  'caregiver can edit an organizer');
select is(
  (select updated_by from meds.pill_organizers
    where id = '40000000-0000-4000-8000-000000000001'),
  '10000000-0000-4000-8000-000000000002'::uuid,
  'the update trigger sets updated_by to the caller');
select lives_ok(
  $$ insert into meds.pill_organizers
       (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000004',
             '40000000-0000-4000-8000-000000000004', 31,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  'caregiver can create an organizer for another patient in the circle');
select is_empty(
  $$ delete from meds.pill_organizers
      where id = '40000000-0000-4000-8000-000000000002'
      returning id $$,
  'caregiver cannot delete an organizer (manage)');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000003","role":"authenticated"}';

select is((select count(*)::int from meds.pill_organizers), 3,
          'viewer reads every organizer in the circle');

select throws_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000003',
             '40000000-0000-4000-8000-000000000003', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  '42501', null, 'viewer cannot insert an organizer');

select is_empty(
  $$ update meds.pill_organizers set days = 1
      where id = '40000000-0000-4000-8000-000000000002'
      returning id $$,
  'viewer updates zero organizers');

select is_empty(
  $$ delete from meds.pill_organizers
      where id = '40000000-0000-4000-8000-000000000002'
      returning id $$,
  'viewer deletes zero organizers');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000005","role":"authenticated"}';

select is((select count(*)::int from meds.pill_organizers), 0,
          'another circle user reads no organizers');

select throws_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000001',
             '40000000-0000-4000-8000-000000000001', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  '42501', null, 'another circle user cannot insert an organizer');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000006","role":"authenticated"}';

select is((select count(*)::int from meds.pill_organizers), 0,
          'a user without a circle reads no organizers');

select throws_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000001',
             '40000000-0000-4000-8000-000000000001', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  '42501', null, 'a user without a circle cannot insert an organizer');

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';

select lives_ok(
  $$ delete from meds.pill_organizers
      where id = '40000000-0000-4000-8000-000000000004' $$,
  'an owner can delete an organizer');

-- --- 6. Constraints and triggers (as the owner) -----------------------------

select throws_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000099',
             '40000000-0000-4000-8000-000000000002', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  '23514', null, 'id must equal patient_id');

select throws_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000001',
             '40000000-0000-4000-8000-000000000001', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  '23505', null, 'a second organizer for the same patient is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set patient_id = '40000000-0000-4000-8000-000000000002'
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', 'pill organizer cannot move to another patient',
  'an organizer cannot move to another patient');

select throws_ok(
  $$ update meds.pill_organizers
        set id = '40000000-0000-4000-8000-000000000002'
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', 'pill organizer id cannot change',
  'the organizer id cannot change');

select throws_ok(
  $$ update meds.pill_organizers set days = 0
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'days = 0 is refused');

select throws_ok(
  $$ update meds.pill_organizers set days = 32
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'days = 32 is refused');

select throws_ok(
  $$ update meds.pill_organizers set week_start = 0
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'week_start = 0 is refused');

select throws_ok(
  $$ update meds.pill_organizers set week_start = 8
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'week_start = 8 is refused');

select lives_ok(
  $$ update meds.pill_organizers set days = 31, week_start = 7
      where id = '40000000-0000-4000-8000-000000000002' $$,
  'the boundary days = 31 and week_start = 7 are accepted');

select throws_ok(
  $$ update meds.pill_organizers set compartments = '{}'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'compartments that are not an array are refused');

select throws_ok(
  $$ update meds.pill_organizers set compartments = '[]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'an empty compartments array is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = '[{"starts":"01:00","label":null},{"starts":"02:00","label":null},{"starts":"03:00","label":null},{"starts":"04:00","label":null},{"starts":"05:00","label":null}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'more than four compartments are refused');

select throws_ok(
  $$ update meds.pill_organizers set compartments = '["05:00"]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a compartment that is not an object is refused');

select throws_ok(
  $$ update meds.pill_organizers set compartments = '[{"label":"Morning"}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a compartment without starts is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = '[{"starts":"5:00","label":null}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a starts time without two digits is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = '[{"starts":"24:00","label":null}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'an out-of-range starts time is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = '[{"starts":"05:00","label":null},{"starts":"05:00","label":null}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'duplicate compartment starts are refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = '[{"starts":"11:00","label":null},{"starts":"05:00","label":null}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'compartments that are not in ascending order are refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = '[{"starts":"05:00","label":5}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a non-string compartment label is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = '[{"starts":"05:00","label":""}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'an empty compartment label is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set compartments = jsonb_build_array(jsonb_build_object(
                              'starts', '05:00', 'label', repeat('x', 41)))
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a compartment label longer than 40 characters is refused');

select lives_ok(
  $$ update meds.pill_organizers
        set compartments = jsonb_build_array(
              jsonb_build_object('starts', '05:00', 'label', repeat('x', 40)),
              jsonb_build_object('starts', '11:00', 'label', null),
              jsonb_build_object('starts', '16:00', 'label', 'Dinner'),
              jsonb_build_object('starts', '21:00', 'label', null))
      where id = '40000000-0000-4000-8000-000000000001' $$,
  'four compartments with a 40-character label and null labels are accepted');

-- Filling groups (D38).
select lives_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[{"name":"Jejum","items":[{"medication_id":"50000000-0000-4000-8000-000000000001","compartment":0}]},{"name":"Jantar","space":2,"items":[]},{"name":"Resto","space":"time","items":[]}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  'named fill groups, one of them empty, are accepted');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '{}'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'fill groups that are not an array are refused');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'an empty fill groups array is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[{"items":[]}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a fill group without a name is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[{"name":" ","items":[]}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a blank fill group name is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[{"name":"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx","items":[]}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a fill group name longer than 40 characters is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[{"name":"Jejum"}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a fill group without items is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[{"name":"Jejum","items":[{"medication_id":"x","compartment":0}]}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a fill group item without a medication uuid is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set fill_groups = '[{"name":"Jejum","items":[{"medication_id":"50000000-0000-4000-8000-000000000001","compartment":4}]}]'::jsonb
      where id = '40000000-0000-4000-8000-000000000001' $$,
  '23514', null, 'a fill group item outside the four compartments is refused');

select lives_ok(
  $$ update meds.pill_organizers set fill_groups = null
      where id = '40000000-0000-4000-8000-000000000001' $$,
  'fill groups can be cleared');

select throws_ok(
  $$ update meds.pill_organizers set filled_from = '2026-12-21'
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'filled_from without filled_through is refused');

select throws_ok(
  $$ update meds.pill_organizers set filled_through = '2026-12-27'
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'filled_through without filled_from is refused');

select throws_ok(
  $$ update meds.pill_organizers
        set filled_from = '2026-12-27', filled_through = '2026-12-21'
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '23514', null, 'filled_through before filled_from is refused');

select throws_ok(
  $$ insert into meds.pill_organizers
       (id, patient_id, days, compartments, created_by)
     values ('40000000-0000-4000-8000-000000000004',
             '40000000-0000-4000-8000-000000000004', 1,
             '[{"starts":"05:00","label":null}]'::jsonb,
             '10000000-0000-4000-8000-000000000002') $$,
  '42501', 'created_by must be the signed-in user',
  'a client cannot create an organizer as another user');

select throws_ok(
  $$ insert into meds.pill_organizers
       (id, patient_id, days, compartments, filled_from, filled_through,
        filled_at, filled_by)
     values ('40000000-0000-4000-8000-000000000004',
             '40000000-0000-4000-8000-000000000004', 1,
             '[{"starts":"05:00","label":null}]'::jsonb,
             '2026-12-21', '2026-12-27', now(),
             '10000000-0000-4000-8000-000000000002') $$,
  '42501', 'filled_by must be the signed-in user',
  'a client cannot create an already-filled organizer as another user');

select throws_ok(
  $$ update meds.pill_organizers
        set filled_from = '2026-12-21', filled_through = '2026-12-27',
            filled_at = now(), filled_by = '10000000-0000-4000-8000-000000000002'
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '42501', 'filled_by must be the signed-in user',
  'a client cannot mark the organizer filled as another user');

select throws_ok(
  $$ update meds.pill_organizers
        set filled_by = '10000000-0000-4000-8000-000000000002'
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '42501', 'filled_by must be the signed-in user',
  'a client cannot rewrite who filled the organizer without changing filled_at');

select results_eq(
  $$ update meds.pill_organizers
        set filled_from = '2026-12-21', filled_through = '2026-12-27',
            filled_at = now(), filled_by = '10000000-0000-4000-8000-000000000001'
      where id = '40000000-0000-4000-8000-000000000002'
      returning filled_by $$,
  $$ values ('10000000-0000-4000-8000-000000000001'::uuid) $$,
  'the caller can mark the organizer filled as themselves');

-- Archive (D30): both patients 002 (with an organizer) and 004 (without one)
-- are archived; every write to their organizers is refused.
update core.patients set archived_at = now()
 where id in ('40000000-0000-4000-8000-000000000002',
              '40000000-0000-4000-8000-000000000004');

select throws_ok(
  $$ insert into meds.pill_organizers (id, patient_id, days, compartments)
     values ('40000000-0000-4000-8000-000000000004',
             '40000000-0000-4000-8000-000000000004', 1,
             '[{"starts":"05:00","label":null}]'::jsonb) $$,
  '42501', null, 'adding an organizer to an archived patient is refused');

select throws_ok(
  $$ update meds.pill_organizers set days = 1
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '42501', null, 'editing an archived patient''s organizer is refused');

select throws_ok(
  $$ delete from meds.pill_organizers
      where id = '40000000-0000-4000-8000-000000000002' $$,
  '42501', null, 'deleting an archived patient''s organizer is refused');

-- --- 7. Audit ---------------------------------------------------------------
-- Trigger-written rows, read as the migration role so the owner-only SELECT
-- policy on core.audit_log does not limit the assertions.

reset role;

select is((
  select count(*)::int from core.audit_log
   where table_name = 'pill_organizers'
     and record_id = '40000000-0000-4000-8000-000000000001'
     and action = 'insert'
     and actor_id = '10000000-0000-4000-8000-000000000001'
     and circle_id = '20000000-0000-4000-8000-00000000000a'
     and patient_id = '40000000-0000-4000-8000-000000000001'
     and new_data ->> 'days' = '7'), 1,
  'an organizer insert writes one audit row with actor, patient, circle and data');

select is((
  select count(*)::int from core.audit_log
   where table_name = 'pill_organizers'
     and record_id = '40000000-0000-4000-8000-000000000001'
     and action = 'update'
     and actor_id = '10000000-0000-4000-8000-000000000002'
     and patient_id = '40000000-0000-4000-8000-000000000001'
     and old_data ->> 'week_start' = '1'
     and new_data ->> 'week_start' = '2'), 1,
  'an organizer update is audited with the actor and before/after values');

select is((
  select count(*)::int from core.audit_log
   where table_name = 'pill_organizers'
     and record_id = '40000000-0000-4000-8000-000000000004'
     and action = 'delete'
     and actor_id = '10000000-0000-4000-8000-000000000001'
     and old_data ->> 'days' = '31'), 1,
  'deleting an organizer writes an audit row with the old values');

-- --- 8. Erasure -------------------------------------------------------------

set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';

select lives_ok(
  $$ select core.erase_patient('40000000-0000-4000-8000-000000000002') $$,
  'an owner erases a patient through the RPC');

reset role;

select is((
  select count(*)::int from meds.pill_organizers
   where patient_id = '40000000-0000-4000-8000-000000000002'), 0,
  'erasure cascades to the pill organizer');

select is((
  select count(*)::int from core.audit_log
   where table_name = 'pill_organizers'
     and patient_id = '40000000-0000-4000-8000-000000000002'), 0,
  'erasure leaves no pill organizer audit rows');

select * from finish();

rollback;
