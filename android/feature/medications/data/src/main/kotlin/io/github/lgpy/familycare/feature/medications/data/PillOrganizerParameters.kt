package io.github.lgpy.familycare.feature.medications.data

import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer

/*
 * Parameter lists for the pill organizer's INSERT/UPDATE statements. Kept next
 * to PillOrganizerSql so the column order of a statement and its parameters are
 * read together.
 *
 * All values are SQLite's own types: text for uuids, dates, timestamps and the
 * JSON `compartments` text (the uploader converts the JSON to a JSON value);
 * integers for `days` and `week_start`.
 */

/** Parameters of [INSERT_PILL_ORGANIZER], in column order; `id` is the patient. */
internal fun pillOrganizerInsertParameters(organizer: PillOrganizer): List<Any?> =
    listOf(organizer.patientId.value, organizer.patientId.value) + pillOrganizerValues(organizer)

/** Parameters of [UPDATE_PILL_ORGANIZER], in column order, plus the filter id. */
internal fun pillOrganizerUpdateParameters(organizer: PillOrganizer): List<Any?> =
    pillOrganizerValues(organizer) + organizer.patientId.value

/** The columns shared by INSERT and UPDATE, in table order. */
private fun pillOrganizerValues(organizer: PillOrganizer): List<Any?> = listOf(
    organizer.days,
    formatCompartments(organizer.compartments),
    organizer.weekStart.value,
    organizer.filledFrom?.let(::formatDate),
    organizer.filledThrough?.let(::formatDate),
    organizer.filledAt?.toString(),
    organizer.filledBy,
)

/** Parameters of [UPDATE_PILL_ORGANIZER_FILLED], in column order. */
internal fun pillOrganizerFilledParameters(
    patientId: String,
    from: java.time.LocalDate,
    through: java.time.LocalDate,
    filledAt: java.time.Instant,
    filledBy: String,
): List<Any?> = listOf(
    formatDate(from),
    formatDate(through),
    filledAt.toString(),
    filledBy,
    patientId,
)
