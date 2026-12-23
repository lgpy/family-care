package io.github.lgpy.familycare.feature.medications.organizer

import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.data.PillOrganizerRepository
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** A mutable in-memory [PillOrganizerRepository] recording writes for the organizer screen tests. */
class FakePillOrganizerRepository : PillOrganizerRepository {

    val organizerFlows = mutableMapOf<String, MutableStateFlow<PillOrganizer?>>()
    val saves = mutableListOf<PillOrganizer>()
    var saveResult: MedsResult<Unit>? = null
    val fills = mutableListOf<FilledCall>()
    var markFilledResult: MedsResult<Unit>? = null
    val groupSaves = mutableListOf<List<OrganizerFillGroup>>()
    var saveFillGroupsResult: MedsResult<Unit>? = null

    override fun observe(patientId: PatientId): Flow<PillOrganizer?> =
        organizerFlows.getOrPut(patientId.value) { MutableStateFlow(null) }

    fun setOrganizer(patientId: PatientId, organizer: PillOrganizer?) {
        organizerFlows.getOrPut(patientId.value) { MutableStateFlow(null) }.value = organizer
    }

    override suspend fun save(organizer: PillOrganizer): MedsResult<Unit> {
        saves += organizer
        return saveResult ?: MedsResult.Success(Unit)
    }

    override suspend fun markFilled(
        patientId: PatientId,
        from: LocalDate,
        through: LocalDate,
    ): MedsResult<Unit> {
        fills += FilledCall(patientId, from, through)
        return markFilledResult ?: MedsResult.Success(Unit)
    }

    override suspend fun saveFillGroups(
        patientId: PatientId,
        groups: List<OrganizerFillGroup>,
    ): MedsResult<Unit> {
        groupSaves += groups
        return saveFillGroupsResult ?: MedsResult.Success(Unit)
    }
}

data class FilledCall(
    val patientId: PatientId,
    val from: LocalDate,
    val through: LocalDate,
)
