-- Patches and cleared doses (docs/decisions.md D33 and D40).
--
-- 1. Two patch outlines for pill_shape. An app that predates them reads an
--    unknown shape and draws the neutral pill glyph.
-- 2. The skip reason 'not_recorded': a missed dose someone cleared from the
--    list without saying whether it was given. It is a skipped entry, so it
--    never deducts stock. An app that predates it ignores the entry and keeps
--    showing the dose as missed.
--
-- Apply this before phones get an app version that writes either value; the
-- server refuses both until then.

alter table meds.medications
  drop constraint medications_pill_shape_allowed,
  add constraint medications_pill_shape_allowed
    check (
      pill_shape is null
      or pill_shape in (
        'round', 'oval', 'oblong', 'capsule', 'diamond', 'triangle', 'pentagon', 'drops',
        'patch_square', 'patch_round'
      )
    );

comment on column meds.medications.pill_shape is
  'Drawn outline (D33): round, oval, oblong, capsule, diamond, triangle, pentagon, drops, patch_square or patch_round. Null means not described, and the app shows its neutral pill glyph.';

alter type meds.skip_reason add value 'not_recorded';

comment on type meds.skip_reason is
  'Why a dose has no taken entry. not_recorded means a missed dose was cleared without saying whether it was given (D40); the app shows it as "not recorded", never as skipped.';
