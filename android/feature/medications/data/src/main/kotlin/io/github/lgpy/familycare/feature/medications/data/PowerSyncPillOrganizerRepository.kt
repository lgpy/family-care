package io.github.lgpy.familycare.feature.medications.data

import com.powersync.PowerSyncDatabase
import com.powersync.db.getString
import io.github.lgpy.familycare.core.data.circle.CircleAccess
import io.github.lgpy.familycare.core.data.circle.circleAccess
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGrouping
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * [PillOrganizerRepository] over the local, encrypted PowerSync database.
 *
 * Reads are PowerSync watches over the module's own table joined to the core's
 * `patients`/`memberships`; a write is one SQLite statement inside one
 * `writeTransaction`, so a save is one upload transaction.
 *
 * Ids are the patient's (`id = patient_id`), which is what lets two phones
 * create the row offline and converge. Every write checks the signed-in role
 * first ([canWrite]) and that the patient belongs to the current circle; a
 * viewer gets [MedsError.NotAllowed] and nothing is queued.
 *
 * @param now The clock used for `filled_at` of [markFilled]; injectable for
 *   tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PowerSyncPillOrganizerRepository(
    private val database: PowerSyncDatabase,
    private val authState: StateFlow<AuthState>,
    private val now: () -> Instant = { Instant.now() },
) : PillOrganizerRepository {

    private val signedInUserId: Flow<String?> = authState
        .map { (it as? AuthState.SignedIn)?.userId }
        .distinctUntilChanged()

    override fun observe(patientId: PatientId): Flow<PillOrganizer?> =
        signedInUserId.flatMapLatest { userId ->
            if (userId == null) {
                flowOf(null)
            } else {
                database.watch(
                    SELECT_PILL_ORGANIZER,
                    listOf(patientId.value, userId),
                ) { cursor -> cursor.toPillOrganizerRow() }
                    .map { rows -> rows.toOrganizer() }
            }
        }

    override suspend fun save(organizer: PillOrganizer): MedsResult<Unit> {
        val validation = organizer.validate()
        if (!validation.isValid) {
            return MedsResult.Failure(MedsError.Invalid(validation.errors))
        }

        val userId = writableUserId() ?: return denied()
        val access = database.circleAccess(userId) ?: return denied()
        if (!database.patientInCircle(organizer.patientId, access)) {
            return MedsResult.Failure(MedsError.NotAllowed)
        }

        val exists = database.getOptional(
            SELECT_PILL_ORGANIZER_PRESENT,
            listOf(organizer.patientId.value),
        ) { it.getString("id") } != null

        return writeInOneTransaction(Unit) { tx ->
            if (exists) {
                tx.execute(UPDATE_PILL_ORGANIZER, pillOrganizerUpdateParameters(organizer))
            } else {
                tx.execute(INSERT_PILL_ORGANIZER, pillOrganizerInsertParameters(organizer))
            }
        }
    }

    override suspend fun markFilled(
        patientId: PatientId,
        from: LocalDate,
        through: LocalDate,
    ): MedsResult<Unit> {
        if (through.isBefore(from)) {
            return MedsResult.Failure(
                MedsError.Invalid(setOf(MedicationField.ORGANIZER_FILL_RANGE)),
            )
        }

        val userId = writableUserId() ?: return denied()
        existingRowFailure(patientId, userId)?.let { return it }

        val filledAt = now()
        return writeInOneTransaction(Unit) { tx ->
            tx.execute(
                UPDATE_PILL_ORGANIZER_FILLED,
                pillOrganizerFilledParameters(
                    patientId = patientId.value,
                    from = from,
                    through = through,
                    filledAt = filledAt,
                    filledBy = userId,
                ),
            )
        }
    }

    override suspend fun saveFillGroups(
        patientId: PatientId,
        groups: List<OrganizerFillGroup>,
    ): MedsResult<Unit> {
        if (!OrganizerGrouping.isValid(groups)) {
            return MedsResult.Failure(
                MedsError.Invalid(setOf(MedicationField.ORGANIZER_FILL_GROUPS)),
            )
        }

        val userId = writableUserId() ?: return denied()
        existingRowFailure(patientId, userId)?.let { return it }

        return writeInOneTransaction(Unit) { tx ->
            tx.execute(
                UPDATE_PILL_ORGANIZER_FILL_GROUPS,
                listOf(formatFillGroups(groups), patientId.value),
            )
        }
    }

    // --- Helpers -------------------------------------------------------------

    /** Why [userId] cannot edit the patient's existing organizer row, or null when they can. */
    private suspend fun existingRowFailure(
        patientId: PatientId,
        userId: String,
    ): MedsResult.Failure? {
        val access = database.circleAccess(userId) ?: return denied()
        if (!database.patientInCircle(patientId, access)) {
            return MedsResult.Failure(MedsError.NotAllowed)
        }
        val exists = database.getOptional(
            SELECT_PILL_ORGANIZER_PRESENT,
            listOf(patientId.value),
        ) { it.getString("id") } != null
        return if (exists) null else MedsResult.Failure(MedsError.NotFound)
    }

    /** The signed-in user id when they may write, else null. */
    private suspend fun writableUserId(): String? {
        val userId = signedInUserId.first() ?: return null
        val access = database.circleAccess(userId) ?: return null
        return userId.takeIf { access.role.canWrite }
    }

    /** Distinguishes "no circle" from "a role that may not write". */
    private suspend fun denied(): MedsResult.Failure {
        val userId = signedInUserId.first()
        if (userId == null) return MedsResult.Failure(MedsError.NotAllowed)
        return MedsResult.Failure(
            if (database.circleAccess(userId) == null) MedsError.NoCircle else MedsError.NotAllowed,
        )
    }

    private suspend fun PowerSyncDatabase.patientInCircle(
        patientId: PatientId,
        access: CircleAccess,
    ): Boolean = getOptional(
        SELECT_PATIENT_IN_CIRCLE,
        listOf(patientId.value, access.circleId.value),
    ) { it.getString("id") } != null

    /**
     * Runs [block] in one write transaction, or reports [MedsError.Unknown].
     *
     * One transaction means one upload transaction. A local database error
     * becomes [MedsError.Unknown]; cancellation is never swallowed.
     */
    private suspend fun <T> writeInOneTransaction(
        value: T,
        block: (com.powersync.db.internal.PowerSyncTransaction) -> Unit,
    ): MedsResult<T> = try {
        database.writeTransaction { transaction -> block(transaction) }
        MedsResult.Success(value)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        MedsResult.Failure(MedsError.Unknown)
    }
}
