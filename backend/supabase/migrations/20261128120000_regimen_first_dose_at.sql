-- A medicine added partway through its start day begins at its next dose:
-- earlier times that day were never due. The phone records that moment when it
-- creates the medicine, because `created_at` is the upload time and would be
-- wrong for a medicine added offline. Null means every time on the start date
-- counts, which is right for existing rows and for a chosen past or future
-- start date. Like the other regimen columns it is immutable (D9).

alter table meds.regimens add column first_dose_at timestamptz;

comment on column meds.regimens.first_dose_at is
  'No dose slot exists before this instant. Set when a medicine is created with today as its start date; null means every slot from start_date counts.';
