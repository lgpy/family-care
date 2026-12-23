package io.github.lgpy.familycare.feature.medications.data

import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * The patient's pill organizer: one setup row per patient, filled in place,
 * last write wins (D35).
 *
 * Reads come from the encrypted local database and writes are local too, so
 * the organizer appears immediately and works offline; PowerSync uploads it
 * when the network returns. Domain validation ([PillOrganizer.validate]) runs
 * before the write, so a mistake is [MedsError.Invalid] rather than a
 * constraint error the upload queue could only report as permanent. The
 * signed-in role is checked first: a viewer gets [MedsError.NotAllowed] and
 * nothing is written.
 *
 * The row's id is the patient id (`id = patient_id`), so two phones creating
 * it offline converge on one row; the server stamps `created_at`,
 * `updated_at` and `updated_by`.
 */
interface PillOrganizerRepository {

    /**
     * The patient's organizer, or null when none has been saved yet (or the
     * patient is not in a circle the signed-in user belongs to). Emits again on
     * every local or synced change; null while the rows are still downloading.
     */
    fun observe(patientId: PatientId): Flow<PillOrganizer?>

    /**
     * Stores [organizer]: an insert when the patient has no row yet, an update
     * otherwise, in one queued transaction.
     *
     * Both the setup columns and the fill columns are written, so a setup save
     * that keeps the current [PillOrganizer.filledFrom]/[filledThrough] does not
     * lose the last fill. The filling groups are not: they are only written by
     * [saveFillGroups]. Refused (and nothing queued) for a viewer, for a
     * patient outside the current circle, and for input the domain rules reject
     * ([MedsResult.Failure] with [MedsError.Invalid] fields: organizer fields).
     */
    suspend fun save(organizer: PillOrganizer): MedsResult<Unit>

    /**
     * Marks the organizer filled for [from]..[through] inclusive: sets
     * `filled_from`, `filled_through`, `filled_at` (now) and `filled_by` (the
     * signed-in user id) on the patient's existing organizer row.
     *
     * @return [MedsResult.Failure] with [MedsError.Invalid] when through is
     *   before from ([io.github.lgpy.familycare.feature.medications.domain.MedicationField.ORGANIZER_FILL_RANGE]),
     *   [MedsError.NotFound] when the patient has no organizer yet, or the
     *   permission errors of [save].
     */
    suspend fun markFilled(patientId: PatientId, from: LocalDate, through: LocalDate): MedsResult<Unit>

    /**
     * Stores the patient's filling groups (D38) on their existing organizer.
     *
     * @return [MedsResult.Failure] with [MedsError.Invalid] when the groups break
     *   the domain rules, [MedsError.NotFound] when the patient has no organizer
     *   yet, or the permission errors of [save].
     */
    suspend fun saveFillGroups(
        patientId: PatientId,
        groups: List<OrganizerFillGroup>,
    ): MedsResult<Unit>
}
