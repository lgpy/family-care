-- "None known" for allergies (docs/domain/patient-info.md, design review step 3).
--
-- An empty allergy list means nobody recorded any. This column holds the other
-- answer: somebody checked, and there are none known.
--
-- App versions from before this neither send nor read the column. When one of
-- them adds an allergy, or two phones answer differently while offline, the
-- recorded allergy must win: the trigger clears the answer instead of refusing
-- the write, which would lose the allergy.

alter table info.patient_info
  add column no_known_allergies boolean not null default false;

comment on column info.patient_info.no_known_allergies is
  'Somebody answered that there are no known allergies. False with an empty list means not recorded. A trigger keeps it false while allergies has entries.';

create or replace function info.check_patient_info()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_user uuid := (select auth.uid());
begin
  if tg_op = 'UPDATE' then
    if new.patient_id is distinct from old.patient_id then
      raise exception 'patient_info cannot move to another patient'
        using errcode = '23514';
    end if;

    if new.id is distinct from old.id then
      raise exception 'patient_info.id cannot change'
        using errcode = '23514';
    end if;

    new.updated_at := now();
    if v_user is not null then
      new.updated_by := v_user;
    end if;
  end if;

  if new.allergies <> '[]'::jsonb then
    new.no_known_allergies := false;
  end if;

  return new;
end;
$$;

comment on function info.check_patient_info() is
  'BEFORE INSERT/UPDATE on info.patient_info: patient_id and id never change; updated_at/updated_by are set on update (updated_by = the caller when authenticated); no_known_allergies is false while allergies has entries.';
