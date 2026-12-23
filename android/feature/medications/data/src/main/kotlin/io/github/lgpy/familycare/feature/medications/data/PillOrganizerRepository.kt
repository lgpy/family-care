package io.github.lgpy.familycare.feature.medications.data

import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import kotlinx.coroutines.flow.Flow

/**
 * The patient's pill organizer: one setup row per patient, edited in
 * place, last write wins (D35).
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
     * The filling groups are not written: only [saveFillGroups] does that.
     * Refused (and nothing queued) for a viewer, for a
     * patient outside the current circle, and for input the domain rules reject
     * ([MedsResult.Failure] with [MedsError.Invalid] fields: organizer fields).
     */
    suspend fun save(organizer: PillOrganizer): MedsResult<Unit>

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
