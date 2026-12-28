-- Which app version each phone runs (docs/decisions.md D42,
-- docs/treatment-audit.md "Older app versions").
--
-- An older app version cannot read a schedule type it does not know, so it
-- would silently not remind. Each phone therefore records its version and the
-- day it was last opened, and everyone in the circle can see whose phone needs
-- an update.
--
-- One row per phone and person. The phone derives the id from both, so writing
-- it again after a reinstall or a sign-in updates the same row. The day is
-- stored, not the time: it is all the app shows.
--
-- Not audited on purpose: a row per phone per day would bury the family's own
-- changes in Activity, and it holds no health data.
--
-- Apply this before phones get an app version that writes it, then deploy
-- backend/powersync/sync-config.yaml.

create table core.app_installs (
  id uuid primary key,
  user_id uuid not null references auth.users (id) on delete cascade,
  version_code integer not null
    constraint app_installs_version_code_positive check (version_code > 0),
  version_name text not null
    constraint app_installs_version_name_length check (char_length(version_name) between 1 and 40),
  last_opened_on date not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

comment on table core.app_installs is
  'One row per phone and person: the app version it runs and the day it was last opened (D42). Written only by its own user, read by everyone who shares a circle with them. Not audited.';
comment on column core.app_installs.id is
  'Derived on the phone from the phone and the user, so the same phone always writes the same row.';
comment on column core.app_installs.last_opened_on is
  'The phone''s local calendar day when the app was last opened. A day, never a time.';

create index app_installs_user_id_idx on core.app_installs (user_id);

create or replace function core.check_app_install()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if new.id is distinct from old.id or new.user_id is distinct from old.user_id then
    raise exception 'an app install cannot move to another user'
      using errcode = '23514';
  end if;
  return new;
end;
$$;

comment on function core.check_app_install() is
  'BEFORE UPDATE on core.app_installs: id and user_id never change.';

revoke all on function core.check_app_install() from public;

create trigger app_installs_check
  before update on core.app_installs
  for each row execute function core.check_app_install();

create trigger app_installs_set_updated_at
  before update on core.app_installs
  for each row execute function core.set_updated_at();

-- --- RLS and privileges: deny by default -------------------------------------

alter table core.app_installs enable row level security;
alter table core.app_installs force row level security;

revoke all on core.app_installs from public;
revoke all on core.app_installs from anon;
revoke all on core.app_installs from authenticated;
grant select, insert, update on core.app_installs to authenticated;

create policy app_installs_select_circle
  on core.app_installs
  for select
  to authenticated
  using (user_id = (select auth.uid()) or core.shares_circle_with(user_id));

create policy app_installs_insert_own
  on core.app_installs
  for insert
  to authenticated
  with check (user_id = (select auth.uid()));

create policy app_installs_update_own
  on core.app_installs
  for update
  to authenticated
  using (user_id = (select auth.uid()))
  with check (user_id = (select auth.uid()));

-- --- Replication ------------------------------------------------------------
-- The read grant for an existing replication role goes in here with the
-- publication, so the stream cannot be deployed without it. A new server gets
-- it from its own role setup, where the role does not exist yet.

do $$
begin
  if exists (select 1 from pg_roles where rolname = 'powersync_role') then
    grant select on table core.app_installs to powersync_role;
  end if;
end;
$$;

do $$
begin
  if not exists (
    select 1 from pg_publication_tables
    where pubname = 'powersync' and schemaname = 'core' and tablename = 'app_installs'
  ) then
    alter publication powersync add table core.app_installs;
  end if;
end;
$$;