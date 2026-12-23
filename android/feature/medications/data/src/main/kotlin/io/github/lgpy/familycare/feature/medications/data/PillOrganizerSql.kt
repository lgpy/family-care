package io.github.lgpy.familycare.feature.medications.data

/**
 * The local SQL the pill organizer repository runs against the encrypted
 * database.
 *
 * Everything here is the module's own table (`pill_organizers`) plus a
 * read-only join onto the core's `patients` and `memberships` — never a write
 * to a core table, and never a query another feature's tables (D5).
 *
 * Parameters are always bound (`?`), never interpolated: ids and values are
 * data. PowerSync tables are SQLite views, so a save is an existence check
 * plus a plain INSERT or UPDATE inside one write transaction, never
 * `INSERT ... ON CONFLICT DO UPDATE`.
 *
 * `created_at`/`updated_at`/`created_by`/`updated_by` are never written
 * locally: the server (and its trigger) stamps them and they arrive through
 * sync.
 */

/** One patient's organizer, provided the patient belongs to a circle the user is in. */
internal const val SELECT_PILL_ORGANIZER = """
    SELECT o.id AS id,
           o.patient_id AS patient_id,
           o.days AS days,
           o.compartments AS compartments,
           o.week_start AS week_start,
           o.filled_from AS filled_from,
           o.filled_through AS filled_through,
           o.filled_at AS filled_at,
           o.filled_by AS filled_by,
           o.fill_groups AS fill_groups
    FROM pill_organizers o
    JOIN patients p ON p.id = o.patient_id
    WHERE o.patient_id = ?
      AND p.circle_id IN (SELECT circle_id FROM memberships WHERE user_id = ?)
"""

/** Whether a row exists locally for the patient, whatever its circle. */
internal const val SELECT_PILL_ORGANIZER_PRESENT = """
    SELECT id FROM pill_organizers WHERE id = ?
"""

/**
 * Inserts the patient's organizer row. `id` equals `patient_id` (the server's
 * `id = patient_id` check); the timestamps and `created_by` are the server's.
 */
internal const val INSERT_PILL_ORGANIZER = """
    INSERT INTO pill_organizers (
        id, patient_id, days, compartments, week_start,
        filled_from, filled_through, filled_at, filled_by
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
"""

/**
 * Updates the setup and fill columns. `id`/`patient_id` are deliberately
 * absent: the row belongs to its patient and never moves. `fill_groups` is
 * absent too, so saving the setup never overwrites the filling groups.
 */
internal const val UPDATE_PILL_ORGANIZER = """
    UPDATE pill_organizers SET
        days = ?,
        compartments = ?,
        week_start = ?,
        filled_from = ?,
        filled_through = ?,
        filled_at = ?,
        filled_by = ?
    WHERE id = ?
"""

/** Stores the filling groups: only that column changes. */
internal const val UPDATE_PILL_ORGANIZER_FILL_GROUPS = """
    UPDATE pill_organizers SET fill_groups = ? WHERE id = ?
"""

/** Marks the organizer filled: only the four fill columns change. */
internal const val UPDATE_PILL_ORGANIZER_FILLED = """
    UPDATE pill_organizers SET
        filled_from = ?,
        filled_through = ?,
        filled_at = ?,
        filled_by = ?
    WHERE id = ?
"""
