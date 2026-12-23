package io.github.lgpy.familycare.feature.medications.organizer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.feature.medications.data.MedicationRepository
import io.github.lgpy.familycare.feature.medications.data.MedicationWithRegimens
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.data.PillOrganizerRepository
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGroupSpace
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGrouping
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.ui.toUiError
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the filling groups editor shows. */
data class OrganizerGroupsUiState(
    val loaded: Boolean = false,
    val patientName: String? = null,
    val canWrite: Boolean = false,
    /** Empty when the patient has no organizer yet. */
    val compartments: List<OrganizerCompartment> = emptyList(),
    val groups: List<DraftFillGroup> = emptyList(),
    val changed: Boolean = false,
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: MedsUiError? = null,
) {
    val canAddGroup: Boolean get() = groups.size < OrganizerGrouping.MAX_GROUPS
}

/**
 * The filling groups editor (D38): the user names groups and orders them and
 * the medicines in them. Edits stay in a local draft until Save.
 */
class OrganizerGroupsViewModel(
    patientId: String,
    private val pillOrganizerRepository: PillOrganizerRepository,
    medicationRepository: MedicationRepository,
    patientRepository: PatientRepository,
    careCircleRepository: CareCircleRepository,
    private val compartmentNames: (List<OrganizerCompartment>) -> List<String> =
        { compartments -> compartments.map { it.label.orEmpty() } },
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {

    private data class Local(
        /** Null until the first edit: the screen then follows the saved groups. */
        val groups: List<DraftFillGroup>? = null,
        val saving: Boolean = false,
        val saved: Boolean = false,
        val error: MedsUiError? = null,
    )

    private val patientIdValue = PatientId(patientId)
    private val local = MutableStateFlow(Local())

    val uiState: StateFlow<OrganizerGroupsUiState> = combine(
        pillOrganizerRepository.observe(patientIdValue),
        medicationRepository.observe(patientIdValue),
        patientRepository.observe(patientIdValue),
        careCircleRepository.myRole,
        local,
    ) { organizer, medications, patient, role, state ->
        OrganizerGroupsUiState(
            loaded = true,
            patientName = patient?.displayName,
            canWrite = patient != null && role.canWrite(patient),
            compartments = organizer?.compartments.orEmpty(),
            groups = state.groups ?: organizer?.let { savedGroups(it, medications) }.orEmpty(),
            changed = state.groups != null,
            saving = state.saving,
            saved = state.saved,
            error = state.error,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = OrganizerGroupsUiState(),
    )

    private fun savedGroups(
        organizer: PillOrganizer,
        medications: List<MedicationWithRegimens>,
    ): List<DraftFillGroup> {
        val at = now()
        val today = at.atZone(ZoneId.systemDefault()).toLocalDate()
        val items = medications
            .filter { !it.medication.isStoppedAt(at) && it.medication.form.isOrganizerEligible }
            .sortedWith(compareBy({ it.medication.name.lowercase() }, { it.medication.id.value }))
            .flatMap { entry ->
                OrganizerGrouping.compartmentsOf(organizer, entry.regimens, today).map { index ->
                    DraftFillItem(
                        item = OrganizerFillItem(entry.medication.id, index),
                        name = entry.medication.name,
                        strength = entry.medication.strength,
                        look = entry.medication.pillLook,
                    )
                }
            }
            .associateBy { it.item }
        return OrganizerGrouping
            .arrange(items.keys.toList(), organizer.fillGroups, compartmentNames(organizer.compartments))
            .mapIndexed { index, group ->
                DraftFillGroup(
                    id = index,
                    name = group.name,
                    compartmentIndex = group.compartmentIndex,
                    space = group.space,
                    items = group.items.map(items::getValue),
                )
            }
    }

    /** Replaces the draft with [groups], a reordering of the groups on screen. */
    fun setGroups(groups: List<DraftFillGroup>) {
        val state = uiState.value
        if (!state.canWrite || state.saving || groups == state.groups) return
        local.update { it.copy(groups = groups, error = null) }
    }

    /** Names the group [id] and sets where its pills go, null for by time; a blank name is ignored. */
    fun editGroup(id: Int, name: String, space: Int?) {
        val trimmed = name.trim().take(OrganizerGrouping.MAX_NAME_LENGTH)
        if (trimmed.isEmpty()) return
        setGroups(uiState.value.groups.map { if (it.id == id) it.copy(name = trimmed, space = space) else it })
    }

    /** Adds an empty group at the end, see [editGroup]; a blank name is ignored. */
    fun addGroup(name: String, space: Int?) {
        val trimmed = name.trim().take(OrganizerGrouping.MAX_NAME_LENGTH)
        val state = uiState.value
        if (trimmed.isEmpty() || !state.canAddGroup) return
        val id = (state.groups.maxOfOrNull { it.id } ?: -1) + 1
        setGroups(
            state.groups + DraftFillGroup(
                id = id,
                name = trimmed,
                compartmentIndex = null,
                space = space,
                items = emptyList(),
            ),
        )
    }

    /** Deletes the group [id]; see [deleteGroup]. */
    fun removeGroup(id: Int) = setGroups(uiState.value.groups.deleteGroup(id))

    /**
     * Saves the draft. [names] are the names on screen, by index:
     * default groups are stored under them, so they keep that name.
     */
    fun save(names: List<String>) {
        val state = uiState.value
        if (!state.canWrite || state.saving) return
        if (!state.changed) {
            local.update { it.copy(saved = true) }
            return
        }
        val groups = state.groups.map { group ->
            OrganizerFillGroup(
                name = group.name ?: group.compartmentIndex?.let(names::getOrNull).orEmpty(),
                items = group.items.map { it.item },
                space = group.space?.let(OrganizerGroupSpace::Compartment) ?: OrganizerGroupSpace.ByTime,
            )
        }
        local.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val result = pillOrganizerRepository.saveFillGroups(patientIdValue, groups)
            local.update {
                when (result) {
                    is MedsResult.Success -> it.copy(saving = false, saved = true)
                    is MedsResult.Failure -> it.copy(saving = false, error = result.error.toUiError())
                }
            }
        }
    }

    /** Clears the saved flag once the screen has navigated back. */
    fun consumeSaved() {
        local.update { it.copy(saved = false) }
    }
}
