-- Pill organizer and medicines by time of day (docs/decisions.md D35,
-- docs/domain/medications.md "Pill organizer",
-- docs/ux/mockups/pill-organizer-spec.md).
--
-- `meds.pill_organizers` holds one organizer setup per patient with a
-- deterministic id (`id = patient_id`), like `info.patient_info`, so two
-- phones creating it offline converge on one row; edits are in place, last
-- write wins. Compartments are a small validated jsonb array; a mark-filled
-- stamp records who filled the organizer and for which day range without
-- touching stock (stock still goes down as each dose is taken in dose_log).
--
-- Conventions are the M2-M7 ones: RLS enabled *and* forced, nothing granted to
-- anon/PUBLIC, policies through `core.can()`, `security definer` +
-- `set search_path = ''`, audit rows in `core.audit_log`, the M7 archive guard
-- (`core.assert_patient_writable_row()`) and the idempotent `powersync`
-- publication block.

-- --- Compartments validation -------------------------------------------------
-- `compartments` is a jsonb array of 1..4 sections of the day, each
-- {"starts":"HH:MM","label":string 1..40 or null}. Starts are local wall-clock
-- strings (like meds.regimens.times, so DST never moves a compartment),
-- strictly ascending and unique. A null (or absent) label means the app shows
-- its own localized default name for that position. Implemented as an
-- immutable function so the rule is a CHECK constraint and cannot be bypassed
-- by a trigger-free write path.

create or replace function meds.organizer_compartments_are_valid(p_compartments jsonb)
returns boolean
language plpgsql
immutable
set search_path = ''
as $$
declare
  v_item jsonb;
  v_previous text;
  v_starts text;
  v_label jsonb;
  v_count integer := 0;
begin
  if p_compartments is null or jsonb_typeof(p_compartments) <> 'array' then
    return false;
  end if;

  if jsonb_array_length(p_compartments) not between 1 and 4 then
    return false;
  end if;

  for v_item in select value from jsonb_array_elements(p_compartments)
  loop
    v_count := v_count + 1;

    if jsonb_typeof(v_item) <> 'object' then
      return false;
    end if;

    if not (v_item ? 'starts') or jsonb_typeof(v_item -> 'starts') <> 'string' then
      return false;
    end if;

    v_starts := v_item ->> 'starts';
    if v_starts !~ '^([01][0-9]|2[0-3]):[0-5][0-9]$' then
      return false;
    end if;

    -- Strictly ascending also rejects duplicates: fixed-width HH:MM sorts
    -- lexicographically.
    if v_previous is not null and v_starts <= v_previous then
      return false;
    end if;
    v_previous := v_starts;

    v_label := v_item -> 'label';
    if v_label is not null and jsonb_typeof(v_label) <> 'null' then
      if jsonb_typeof(v_label) <> 'string' then
        return false;
      end if;

      if char_length(v_label #>> '{}') not between 1 and 40 then
        return false;
      end if;
    end if;
  end loop;

  -- jsonb_array_length ignores nothing, so this also catches unexpected holes.
  return v_count = jsonb_array_length(p_compartments);
end;
$$;

comment on function meds.organizer_compartments_are_valid(jsonb) is
  'True when compartments is a 1..4 element ascending, unique array of {"starts":"HH:MM","label":1..40 chars or null}. Used by the pill_organizers CHECK constraint.';

revoke all on function meds.organizer_compartments_are_valid(jsonb) from public;
revoke all on function meds.organizer_compartments_are_valid(jsonb) from anon;
-- CHECK constraints execute the function as the inserting role, so
-- authenticated needs EXECUTE even though it never calls it directly.
grant execute on function meds.organizer_compartments_are_valid(jsonb) to authenticated;

-- --- Table ------------------------------------------------------------------

create table meds.pill_organizers (
  -- Deterministic id: the row for a patient is the same row on every phone, so
  -- two offline creates converge instead of duplicating (D29/D35).
  id uuid primary key references core.patients (id) on delete cascade,
  patient_id uuid not null unique references core.patients (id) on delete cascade,
  days smallint not null
    constraint pill_organizers_days_range check (days between 1 and 31),
  compartments jsonb not null
    constraint pill_organizers_compartments_valid
    check (meds.organizer_compartments_are_valid(compartments)),
  week_start smallint not null default 1
    constraint pill_organizers_week_start_range check (week_start between 1 and 7),
  filled_from date,
  filled_through date,
  filled_at timestamptz,
  filled_by uuid references auth.users (id) on delete set null,
  created_at timestamptz not null default now(),
  created_by uuid references auth.users (id) on delete set null default auth.uid(),
  updated_at timestamptz not null default now(),
  updated_by uuid references auth.users (id) on delete set null,

  -- One row per patient, keyed by the patient itself.
  constraint pill_organizers_id_is_patient check (id = patient_id),

  -- A fill is a pair of days; filled_at/filled_by say who marked it filled.
  constraint pill_organizers_filled_range check (
    (filled_from is null and filled_through is null)
    or (filled_from is not null and filled_through is not null
        and filled_through >= filled_from)
  )
);

comment on table meds.pill_organizers is
  'One pill organizer per patient (id = patient_id), edited in place, last write wins (D35). Any member reads, owner/caregiver writes, only an owner deletes; every change is audited and archived patients are read-only. Marking it filled never changes stock.';
comment on column meds.pill_organizers.id is
  'Equals patient_id: the deterministic row key, so two phones creating the organizer offline converge on one row. Immutable (trigger).';
comment on column meds.pill_organizers.patient_id is
  'The patient the organizer belongs to. Immutable (trigger); cascades with the patient.';
comment on column meds.pill_organizers.days is
  'Number of days covered by one fill range, 1..31 (the app offers 1, 7 and 31).';
comment on column meds.pill_organizers.compartments is
  'jsonb array of 1..4 {"starts":"HH:MM","label":string 1..40 or null}, starts strictly ascending. A null label means the app shows its localized default name for that position.';
comment on column meds.pill_organizers.week_start is
  'ISO weekday the week starts on, 1 (Monday) .. 7 (Sunday). Defaults to 1; only meaningful when days = 7.';
comment on column meds.pill_organizers.filled_from is
  'First day of the last filled range. Null until the organizer has been marked filled; set and cleared together with filled_through.';
comment on column meds.pill_organizers.filled_through is
  'Inclusive last day of the last filled range, never before filled_from.';
comment on column meds.pill_organizers.filled_at is
  'When the organizer was most recently marked filled. A trigger requires filled_by to be auth.uid() when this changes for an authenticated caller; stock is not touched.';
comment on column meds.pill_organizers.filled_by is
  'Who marked the organizer filled (auth.uid() at the fill). Set null on account deletion.';
comment on column meds.pill_organizers.created_by is
  'The signed-in user who created the row; a trigger requires it to equal auth.uid() when the caller is authenticated.';
comment on column meds.pill_organizers.updated_by is
  'Set by a trigger to auth.uid() on every update; never supplied by the client.';

create index pill_organizers_created_by_idx on meds.pill_organizers (created_by);
create index pill_organizers_filled_by_idx on meds.pill_organizers (filled_by);

-- --- Integrity --------------------------------------------------------------

create or replace function meds.check_pill_organizer()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_user uuid := (select auth.uid());
begin
  if tg_op = 'INSERT' then
    -- Authenticated clients create rows as themselves; a server job (no JWT,
    -- hence null auth.uid()) may set another creator.
    if v_user is not null and new.created_by is distinct from v_user then
      raise exception 'created_by must be the signed-in user'
        using errcode = '42501';
    end if;

    -- A fill stamped on insert is still a fill: the filler is the caller.
    if v_user is not null
       and (new.filled_at is not null or new.filled_by is not null)
       and new.filled_by is distinct from v_user then
      raise exception 'filled_by must be the signed-in user'
        using errcode = '42501';
    end if;
  else
    if new.patient_id is distinct from old.patient_id then
      raise exception 'pill organizer cannot move to another patient'
        using errcode = '23514';
    end if;

    if new.id is distinct from old.id then
      raise exception 'pill organizer id cannot change'
        using errcode = '23514';
    end if;

    -- Marking filled (or changing the fill) records who did it.
    -- Any change to the fill stamp, including filled_by alone, is the caller
    -- stamping it as themselves; clearing both is the one other change allowed.
    if v_user is not null
       and (new.filled_at is distinct from old.filled_at
            or new.filled_by is distinct from old.filled_by)
       and not (new.filled_at is null and new.filled_by is null)
       and new.filled_by is distinct from v_user then
      raise exception 'filled_by must be the signed-in user'
        using errcode = '42501';
    end if;

    new.updated_at := now();
    if v_user is not null then
      new.updated_by := v_user;
    end if;
  end if;

  return new;
end;
$$;

comment on function meds.check_pill_organizer() is
  'BEFORE INSERT/UPDATE on meds.pill_organizers: created_by is the caller on insert; patient_id and id never change; filled_by is the caller when filled_at changes (insert or update) for an authenticated caller; updated_at/updated_by are set on update.';

create trigger pill_organizers_check
  before insert or update on meds.pill_organizers
  for each row execute function meds.check_pill_organizer();

revoke all on function meds.check_pill_organizer() from public;

-- --- Audit ------------------------------------------------------------------
-- meds.audit_row_change() already writes the meds audit rows; pill_organizers
-- carries patient_id directly like medications, so the function gains that one
-- branch (and keeps the M7 erase skip and cascade fallback).

create or replace function meds.audit_row_change()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_old jsonb;
  v_new jsonb;
  v_record_id uuid;
  v_patient_id uuid;
  v_circle_id uuid;
  v_medication_id uuid;
  v_key text;
begin
  if tg_op = 'INSERT' then
    v_new := to_jsonb(new);
    v_record_id := new.id;
  elsif tg_op = 'UPDATE' then
    v_old := to_jsonb(old);
    v_new := to_jsonb(new);
    v_record_id := new.id;
  else
    v_old := to_jsonb(old);
    v_record_id := old.id;
  end if;

  if tg_table_name in ('medications', 'pill_organizers') then
    v_patient_id := coalesce((v_new ->> 'patient_id')::uuid, (v_old ->> 'patient_id')::uuid);
  else
    v_medication_id := coalesce((v_new ->> 'medication_id')::uuid, (v_old ->> 'medication_id')::uuid);
    select m.patient_id into v_patient_id
    from meds.medications m
    where m.id = v_medication_id;

    -- Medication gone (cascade): the parent stashed the ids before deleting.
    if v_patient_id is null and v_medication_id is not null then
      v_key := replace(v_medication_id::text, '-', '_');
      v_patient_id := nullif(current_setting(
        'familycare.medication_patient_' || v_key, true), '')::uuid;
      v_circle_id := nullif(current_setting(
        'familycare.medication_circle_' || v_key, true), '')::uuid;
    end if;
  end if;

  if v_patient_id is not null and v_circle_id is null then
    select p.circle_id into v_circle_id from core.patients p where p.id = v_patient_id;
  end if;

  if v_patient_id is not null and v_circle_id is null then
    v_circle_id := nullif(current_setting(
      'familycare.deleted_patient_circle_' || replace(v_patient_id::text, '-', '_'),
      true
    ), '')::uuid;
  end if;

  if v_patient_id is not null
     and coalesce(current_setting('familycare.erasing_patient', true), '')
         = v_patient_id::text then
    return null;
  end if;

  insert into core.audit_log (
    actor_id, circle_id, patient_id, table_name, record_id, action, old_data, new_data
  )
  values (
    (select auth.uid()), v_circle_id, v_patient_id, tg_table_name, v_record_id,
    lower(tg_op), v_old, v_new
  );

  return null;
end;
$$;

comment on function meds.audit_row_change() is
  'AFTER INSERT/UPDATE/DELETE on the meds tables (medications, regimens, dose_log, stock_movements and pill_organizers): one core.audit_log row with actor, patient, circle and before/after JSON. Falls back to the medication/patient BEFORE DELETE stashes for cascaded rows, and skips the patient being erased.';

create trigger pill_organizers_audit
  after insert or update or delete on meds.pill_organizers
  for each row execute function meds.audit_row_change();

revoke all on function meds.audit_row_change() from public;

-- --- RLS and privileges: deny by default -------------------------------------

alter table meds.pill_organizers enable row level security;
alter table meds.pill_organizers force row level security;

revoke all on meds.pill_organizers from public;
revoke all on meds.pill_organizers from anon;
grant select, insert, update, delete on meds.pill_organizers to authenticated;

create policy pill_organizers_select_can_read
  on meds.pill_organizers
  for select
  to authenticated
  using (core.can(patient_id, 'read'));

create policy pill_organizers_insert_can_write
  on meds.pill_organizers
  for insert
  to authenticated
  with check (core.can(patient_id, 'write'));

create policy pill_organizers_update_can_write
  on meds.pill_organizers
  for update
  to authenticated
  using (core.can(patient_id, 'write'))
  with check (core.can(patient_id, 'write'));

create policy pill_organizers_delete_can_manage
  on meds.pill_organizers
  for delete
  to authenticated
  using (core.can(patient_id, 'manage'));

-- --- Archive enforcement (D30) ----------------------------------------------
-- One row per patient carries patient_id itself, so the M7 row helper covers
-- insert, update and delete; core.erase_patient() cascades through patient_id.

create trigger pill_organizers_archive_check
  before insert or update or delete on meds.pill_organizers
  for each row execute function core.assert_patient_writable_row();

-- --- Replication ------------------------------------------------------------
-- PowerSync replicates the table. Same idempotent form as M1-M7 so a re-run or
-- a partially migrated database is safe.

do $$
begin
  if not exists (select 1 from pg_publication where pubname = 'powersync') then
    create publication powersync;
  end if;
end;
$$;

do $$
begin
  if not exists (
    select 1
    from pg_publication_tables
    where pubname = 'powersync'
      and schemaname = 'meds'
      and tablename = 'pill_organizers'
  ) then
    alter publication powersync add table meds.pill_organizers;
  end if;
end;
$$;
