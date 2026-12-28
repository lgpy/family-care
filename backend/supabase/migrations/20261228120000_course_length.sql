-- Courses (docs/decisions.md D41): a treatment can last a number of days or
-- doses, be extended or shortened before it ends, or carry a date to ask
-- whether to keep going.

-- An end date includes its whole day, so a course that ends partway through one
-- also says which dose is the last. App versions from before this ignore the
-- column: they stop on the same day, but still show that day's later doses.
alter table meds.regimens
  add column last_dose_at timestamptz,
  add constraint regimens_last_dose_needs_end
    check (last_dose_at is null or end_date is not null);

comment on column meds.regimens.last_dose_at is
  'No dose slot exists after this instant. Set when the treatment lasts a number of days or doses; null means every slot on end_date counts. Only with an end_date.';

alter table meds.medications add column review_on date;

comment on column meds.medications.review_on is
  'The day to ask whether to keep taking the medicine, when its end is not known yet. It never stops doses.';

-- The end may now move later or be cleared, because extending a treatment
-- before it ends changes nothing that was already due. The overlap check still
-- refuses an extension that would run into a newer version, and a stop still
-- wins over a late extension through medications.stopped_at.
create or replace function meds.check_regimen()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if not exists (select 1 from pg_timezone_names z where z.name = new.time_zone) then
    raise exception 'time_zone is not a known IANA time zone: %', new.time_zone
      using errcode = '23514';
  end if;

  if tg_op = 'UPDATE' then
    -- D9: a regimen is versioned. Only its end may ever change.
    if (to_jsonb(new) - 'end_date' - 'last_dose_at')
       is distinct from (to_jsonb(old) - 'end_date' - 'last_dose_at') then
      raise exception 'a regimen is versioned: only its end may change'
        using errcode = '23514';
    end if;
  end if;

  if new.end_date is not null and new.end_date < new.start_date then
    raise exception 'end_date cannot be before start_date' using errcode = '23514';
  end if;

  -- Inclusive ranges; null end_date is unbounded. Serialisation is left to the
  -- single-writer app flow for now: a concurrent pair of inserts is not
  -- prevented by this check (an exclusion constraint would need btree_gist and
  -- is unnecessary at this scale).
  if exists (
    select 1
    from meds.regimens r
    where r.medication_id = new.medication_id
      and r.id <> new.id
      and daterange(r.start_date, r.end_date, '[]')
          && daterange(new.start_date, new.end_date, '[]')
  ) then
    raise exception 'regimens for one medication must not overlap'
      using errcode = '23514';
  end if;

  return new;
end;
$$;

comment on function meds.check_regimen() is
  'BEFORE INSERT/UPDATE on meds.regimens: valid IANA time_zone; only end_date and last_dose_at may change; end_date never before start_date; no overlapping date range for the medication.';
comment on table meds.regimens is
  'Versioned schedule (D9): never edited in place. A dose change ends the old regimen and inserts a new one. Only its end (end_date, last_dose_at) may ever change (D41). One medication must not have overlapping date ranges.';
comment on column meds.regimens.end_date is
  'Inclusive last day. Null means ongoing. The app never changes an end that is already past.';