-- Filling groups of the pill organizer (docs/decisions.md D38,
-- docs/domain/medications.md "Filling groups").
--
-- `meds.pill_organizers.fill_groups` holds the user's own named groups, in the
-- order they fill the organizer, and which medicines are in each. Null means
-- the groups were never edited: the app then shows one group per compartment.
--
-- The groups only order the filling. They never decide which compartment a
-- dose goes in, so an item that no longer matches a dose is harmless and the
-- app ignores it. For the same reason medication ids are not foreign keys.
--
-- The column lives on an existing table, so its RLS, grants, audit, archive
-- guard, erasure, publication and sync stream already cover it.

create or replace function meds.organizer_fill_groups_are_valid(p_groups jsonb)
returns boolean
language plpgsql
immutable
set search_path = ''
as $$
declare
  v_group jsonb;
  v_item jsonb;
begin
  if p_groups is null then
    return true;
  end if;

  if jsonb_typeof(p_groups) <> 'array' then
    return false;
  end if;

  if jsonb_array_length(p_groups) not between 1 and 20 then
    return false;
  end if;

  for v_group in select value from jsonb_array_elements(p_groups)
  loop
    if jsonb_typeof(v_group) <> 'object' then
      return false;
    end if;

    if jsonb_typeof(v_group -> 'name') is distinct from 'string'
       or char_length(btrim(v_group ->> 'name')) < 1
       or char_length(v_group ->> 'name') > 40 then
      return false;
    end if;

    if jsonb_typeof(v_group -> 'items') is distinct from 'array' then
      return false;
    end if;

    if jsonb_array_length(v_group -> 'items') > 400 then
      return false;
    end if;

    for v_item in select value from jsonb_array_elements(v_group -> 'items')
    loop
      if jsonb_typeof(v_item) <> 'object' then
        return false;
      end if;

      if jsonb_typeof(v_item -> 'medication_id') is distinct from 'string'
         or (v_item ->> 'medication_id')
            !~* '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$' then
        return false;
      end if;

      if jsonb_typeof(v_item -> 'compartment') is distinct from 'number'
         or (v_item ->> 'compartment') !~ '^[0-3]$' then
        return false;
      end if;
    end loop;
  end loop;

  return true;
end;
$$;

comment on function meds.organizer_fill_groups_are_valid(jsonb) is
  'True when fill_groups is null or an array of 1..20 {"name":1..40 chars,"items":[{"medication_id":uuid,"compartment":0..3}]}. Used by the pill_organizers CHECK constraint.';

revoke all on function meds.organizer_fill_groups_are_valid(jsonb) from public;
revoke all on function meds.organizer_fill_groups_are_valid(jsonb) from anon;
-- CHECK constraints execute the function as the writing role.
grant execute on function meds.organizer_fill_groups_are_valid(jsonb) to authenticated;

alter table meds.pill_organizers
  add column fill_groups jsonb
    constraint pill_organizers_fill_groups_valid
    check (meds.organizer_fill_groups_are_valid(fill_groups));

comment on column meds.pill_organizers.fill_groups is
  'The user''s named filling groups in filling order: jsonb array of 1..20 {"name":string 1..40,"items":[{"medication_id":uuid,"compartment":0-based index}]}. Null means one group per compartment. Only orders the filling; never decides which compartment a dose goes in.';
