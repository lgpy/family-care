-- Regular sessions, such as dialysis (docs/decisions.md D43,
-- docs/treatment-audit.md "Session calendar").
--
-- `core.session_series` is one set of sessions that repeat every week for one
-- patient. `timetables` holds its days and times, newest last, each from a date
-- on: a new timetable never rewrites the sessions before it.
-- `core.session_changes` is one row per session that is not as planned: moved,
-- not happening, or extra. The phone derives the id of a planned session's row
-- from the series and the original day, so two offline phones changing the same
-- session write the same row and the last write wins.
--
-- It lives in core because both the Agenda and, later, medicines read it, and
-- feature modules may not depend on each other (D5).
--
-- Apply this before phones get an app version that writes it, then deploy
-- backend/powersync/sync-config.yaml.

-- --- Timetables validation ----------------------------------------------------
-- 1..200 of {"from":"YYYY-MM-DD","days":{"1":"13:00",...},"minutes":240}, from
-- strictly ascending. Days are ISO weekdays, 1 Monday .. 7 Sunday, each with a
-- local wall-clock start. No days means the sessions stop from that date.

create or replace function core.session_timetables_are_valid(p_timetables jsonb)
returns boolean
language plpgsql
immutable
set search_path = ''
as $$
declare
  v_item jsonb;
  v_from text;
  v_previous text;
  v_day record;
begin
  if p_timetables is null or jsonb_typeof(p_timetables) <> 'array'
     or jsonb_array_length(p_timetables) not between 1 and 200 then
    return false;
  end if;

  for v_item in select value from jsonb_array_elements(p_timetables)
  loop
    if jsonb_typeof(v_item) <> 'object'
       or jsonb_typeof(v_item -> 'from') is distinct from 'string'
       or jsonb_typeof(v_item -> 'days') is distinct from 'object'
       or jsonb_typeof(v_item -> 'minutes') is distinct from 'number' then
      return false;
    end if;

    v_from := v_item ->> 'from';
    if v_from !~ '^[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$'
       or (v_previous is not null and v_from <= v_previous) then
      return false;
    end if;
    -- Rejects days that do not exist, such as 30 February.
    begin
      perform make_date(left(v_from, 4)::int, substr(v_from, 6, 2)::int, right(v_from, 2)::int);
    exception when others then
      return false;
    end;
    v_previous := v_from;

    if (v_item ->> 'minutes') !~ '^[0-9]{1,4}$'
       or (v_item ->> 'minutes')::int not between 1 and 1440 then
      return false;
    end if;

    for v_day in select key, value from jsonb_each(v_item -> 'days')
    loop
      if v_day.key !~ '^[1-7]$'
         or jsonb_typeof(v_day.value) <> 'string'
         or (v_day.value #>> '{}') !~ '^([01][0-9]|2[0-3]):[0-5][0-9]$' then
        return false;
      end if;
    end loop;
  end loop;

  return true;
end;
$$;

comment on function core.session_timetables_are_valid(jsonb) is
  'True when timetables is a 1..200 element array of {"from":date,"days":{"1".."7":"HH:MM"},"minutes":1..1440} with strictly ascending dates. Used by the session_series CHECK constraint.';

revoke all on function core.session_timetables_are_valid(jsonb) from public;
revoke all on function core.session_timetables_are_valid(jsonb) from anon;
-- CHECK constraints run as the inserting role.
grant execute on function core.session_timetables_are_valid(jsonb) to authenticated;

-- --- Tables -------------------------------------------------------------------

create table core.session_series (
  id uuid primary key default gen_random_uuid(),
  patient_id uuid not null references core.patients (id) on delete cascade,
  name text not null
    constraint session_series_name_length check (char_length(btrim(name)) between 1 and 80),
  place text
    constraint session_series_place_length check (char_length(place) <= 200),
  time_zone text not null,
  timetables jsonb not null
    constraint session_series_timetables_valid
    check (core.session_timetables_are_valid(timetables)),
  created_at timestamptz not null default now(),
  created_by uuid references auth.users (id) on delete set null default auth.uid(),
  updated_at timestamptz not null default now(),
  updated_by uuid references auth.users (id) on delete set null,
  -- Lets a change prove that it belongs to the same patient.
  constraint session_series_id_patient unique (id, patient_id)
);

comment on table core.session_series is
  'Sessions that repeat every week for one patient, such as dialysis (D43). Edited in place, last write wins; stopping them adds a timetable without days. Any member reads, owner/caregiver writes, only an owner deletes; audited, read-only while the patient is archived.';
comment on column core.session_series.timetables is
  'jsonb array of {"from":"YYYY-MM-DD","days":{"1".."7":"HH:MM"},"minutes":int}, from ascending. Each applies until the next one starts.';
comment on column core.session_series.time_zone is
  'IANA zone the timetables'' wall-clock times are in.';

create table core.session_changes (
  id uuid primary key default gen_random_uuid(),
  series_id uuid not null,
  patient_id uuid not null,
  original_local timestamp without time zone not null
    constraint session_changes_original_whole_minute
    check (original_local = date_trunc('minute', original_local)),
  moved_to_local timestamp without time zone
    constraint session_changes_moved_whole_minute
    check (moved_to_local = date_trunc('minute', moved_to_local)),
  cancelled boolean not null default false,
  extra boolean not null default false,
  created_at timestamptz not null default now(),
  created_by uuid references auth.users (id) on delete set null default auth.uid(),
  updated_at timestamptz not null default now(),
  updated_by uuid references auth.users (id) on delete set null,
  constraint session_changes_series_fk
    foreign key (series_id, patient_id)
    references core.session_series (id, patient_id) on delete cascade
);

comment on table core.session_changes is
  'One row per session that is not as planned: moved, not happening, or extra (D43). Undoing sets the columns back instead of deleting the row.';
comment on column core.session_changes.original_local is
  'When the session was planned to start, in the series'' zone. It never changes, so the session keeps its identity when it moves.';
comment on column core.session_changes.moved_to_local is
  'The new start, or null when the session is at its original time.';
comment on column core.session_changes.extra is
  'True for a session added outside the weekly timetable.';

create index session_series_patient_id_idx on core.session_series (patient_id);
create index session_series_created_by_idx on core.session_series (created_by);
create index session_changes_series_id_idx on core.session_changes (series_id, patient_id);
create index session_changes_patient_id_idx on core.session_changes (patient_id);
create index session_changes_created_by_idx on core.session_changes (created_by);

-- --- Integrity ----------------------------------------------------------------

create or replace function core.check_session_row()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_user uuid := (select auth.uid());
  v_new jsonb := to_jsonb(new);
  v_old jsonb;
begin
  if tg_op = 'INSERT' then
    if v_user is not null and new.created_by is distinct from v_user then
      raise exception 'created_by must be the signed-in user' using errcode = '42501';
    end if;
  else
    v_old := to_jsonb(old);
    if new.id is distinct from old.id
       or new.patient_id is distinct from old.patient_id
       or v_new -> 'series_id' is distinct from v_old -> 'series_id'
       or v_new -> 'original_local' is distinct from v_old -> 'original_local'
       or v_new -> 'extra' is distinct from v_old -> 'extra' then
      raise exception 'a session cannot change its patient, series or original time'
        using errcode = '23514';
    end if;
    new.updated_at := now();
    if v_user is not null then
      new.updated_by := v_user;
    end if;
  end if;

  if v_new ? 'time_zone'
     and not exists (select 1 from pg_timezone_names z where z.name = v_new ->> 'time_zone') then
    raise exception 'time_zone is not a known IANA time zone: %', v_new ->> 'time_zone'
      using errcode = '23514';
  end if;

  return new;
end;
$$;

comment on function core.check_session_row() is
  'BEFORE INSERT/UPDATE on core.session_series and core.session_changes: created_by is the caller; id, patient, series, original time and extra never change; the zone is a known IANA zone; updated_at/updated_by are set.';

revoke all on function core.check_session_row() from public;

create trigger session_series_check
  before insert or update on core.session_series
  for each row execute function core.check_session_row();
create trigger session_changes_check
  before insert or update on core.session_changes
  for each row execute function core.check_session_row();

-- Archived patients are read-only (D30).
create trigger session_series_archive_check
  before insert or update or delete on core.session_series
  for each row execute function core.assert_patient_writable_row();
create trigger session_changes_archive_check
  before insert or update or delete on core.session_changes
  for each row execute function core.assert_patient_writable_row();

-- --- Audit --------------------------------------------------------------------
-- The two tables carry patient_id, like patient_access_overrides.

create or replace function core.audit_row_change()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_old jsonb;
  v_new jsonb;
  v_record_id uuid;
  v_circle_id uuid;
  v_patient_id uuid;
  v_event_kind text;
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

  if tg_table_name = 'invitations' then
    v_old := v_old - 'token_hash';
    v_new := v_new - 'token_hash';
  end if;

  if tg_table_name = 'care_circles' then
    v_circle_id := v_record_id;
  elsif tg_table_name in ('patient_access_overrides', 'session_series', 'session_changes') then
    v_patient_id := coalesce((v_new ->> 'patient_id')::uuid, (v_old ->> 'patient_id')::uuid);
    select p.circle_id into v_circle_id from core.patients p where p.id = v_patient_id;
  else
    v_circle_id := coalesce((v_new ->> 'circle_id')::uuid, (v_old ->> 'circle_id')::uuid);
  end if;

  if tg_table_name = 'patients' then
    v_patient_id := v_record_id;
  end if;

  -- A patient cascade removes the parent before the child audit trigger runs.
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

  v_event_kind := case
    when tg_table_name in ('invitations', 'memberships') then 'security'
    else 'change'
  end;

  insert into core.audit_log (
    actor_id, circle_id, patient_id, table_name, record_id, action,
    old_data, new_data, event_kind
  )
  values (
    (select auth.uid()), v_circle_id, v_patient_id, tg_table_name, v_record_id,
    lower(tg_op), v_old, v_new, v_event_kind
  );

  return null;
end;
$$;

create trigger session_series_audit
  after insert or update or delete on core.session_series
  for each row execute function core.audit_row_change();
create trigger session_changes_audit
  after insert or update or delete on core.session_changes
  for each row execute function core.audit_row_change();

-- --- Activity labels ----------------------------------------------------------
-- The feed names the sessions ("Dialysis"), as it names medicines.

create or replace function core.circle_activity(
  p_circle_id uuid,
  p_before timestamptz default null,
  p_limit int default 50
)
returns table (
  id bigint,
  occurred_at timestamptz,
  event_kind text,
  action text,
  table_name text,
  record_id uuid,
  actor_id uuid,
  actor_name text,
  patient_id uuid,
  patient_name text,
  label text
)
language plpgsql
stable
security definer
set search_path = ''
as $$
begin
  if not core.can_circle(p_circle_id, 'manage') then
    raise exception 'only a circle owner can read its activity'
      using errcode = '42501';
  end if;

  return query
  with visible as (
    select
      a.id,
      a.occurred_at,
      a.event_kind,
      a.action,
      a.table_name,
      a.record_id,
      a.actor_id,
      a.patient_id,
      coalesce(a.new_data, a.old_data) as data
    from core.audit_log a
    where (
        a.circle_id = p_circle_id
        or (
          a.circle_id is null
          and a.table_name = 'auth.sessions'
          and a.actor_id in (
            select m.user_id
            from core.memberships m
            where m.circle_id = p_circle_id
          )
        )
      )
      and (p_before is null or a.occurred_at < p_before)
    order by a.occurred_at desc, a.id desc
    limit least(greatest(coalesce(p_limit, 50), 1), 200)
  )
  select
    v.id,
    v.occurred_at,
    v.event_kind,
    v.action,
    v.table_name,
    v.record_id,
    v.actor_id,
    (select pr.display_name from core.profiles pr where pr.id = v.actor_id),
    v.patient_id,
    (select p.display_name from core.patients p where p.id = v.patient_id),
    case v.table_name
      when 'medications' then v.data ->> 'name'
      when 'appointments' then coalesce(v.data ->> 'title', v.data ->> 'kind')
      when 'patients' then v.data ->> 'display_name'
      when 'memberships' then v.data ->> 'role'
      when 'invitations' then v.data ->> 'role'
      when 'regimens' then (
        select m.name from meds.medications m
        where m.id = nullif(v.data ->> 'medication_id', '')::uuid
      )
      when 'dose_log' then (
        select m.name from meds.medications m
        where m.id = nullif(v.data ->> 'medication_id', '')::uuid
      )
      when 'stock_movements' then (
        select m.name from meds.medications m
        where m.id = nullif(v.data ->> 'medication_id', '')::uuid
      )
      when 'session_series' then v.data ->> 'name'
      when 'session_changes' then (
        select s.name from core.session_series s
        where s.id = nullif(v.data ->> 'series_id', '')::uuid
      )
      when 'patient_info' then (
        select p.display_name from core.patients p where p.id = v.patient_id
      )
      else null
    end
  from visible v
  order by v.occurred_at desc, v.id desc;
end;
$$;

-- --- RLS and privileges: deny by default ----------------------------------------

alter table core.session_series enable row level security;
alter table core.session_series force row level security;
alter table core.session_changes enable row level security;
alter table core.session_changes force row level security;

revoke all on core.session_series, core.session_changes from public;
revoke all on core.session_series, core.session_changes from anon;
revoke all on core.session_series, core.session_changes from authenticated;
grant select, insert, update, delete on core.session_series, core.session_changes to authenticated;

create policy session_series_select_can_read on core.session_series
  for select to authenticated using (core.can(patient_id, 'read'));
create policy session_series_insert_can_write on core.session_series
  for insert to authenticated with check (core.can(patient_id, 'write'));
create policy session_series_update_can_write on core.session_series
  for update to authenticated
  using (core.can(patient_id, 'write')) with check (core.can(patient_id, 'write'));
create policy session_series_delete_can_manage on core.session_series
  for delete to authenticated using (core.can(patient_id, 'manage'));

create policy session_changes_select_can_read on core.session_changes
  for select to authenticated using (core.can(patient_id, 'read'));
create policy session_changes_insert_can_write on core.session_changes
  for insert to authenticated with check (core.can(patient_id, 'write'));
create policy session_changes_update_can_write on core.session_changes
  for update to authenticated
  using (core.can(patient_id, 'write')) with check (core.can(patient_id, 'write'));
create policy session_changes_delete_can_manage on core.session_changes
  for delete to authenticated using (core.can(patient_id, 'manage'));

-- --- Replication ----------------------------------------------------------------

do $$
declare
  v_table text;
begin
  foreach v_table in array array['session_series', 'session_changes']
  loop
    if exists (select 1 from pg_roles where rolname = 'powersync_role') then
      execute format('grant select on table core.%I to powersync_role', v_table);
    end if;
    if not exists (
      select 1 from pg_publication_tables
      where pubname = 'powersync' and schemaname = 'core' and tablename = v_table
    ) then
      execute format('alter publication powersync add table core.%I', v_table);
    end if;
  end loop;
end;
$$;