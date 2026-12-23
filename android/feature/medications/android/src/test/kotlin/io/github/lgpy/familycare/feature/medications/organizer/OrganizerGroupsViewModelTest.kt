package io.github.lgpy.familycare.feature.medications.organizer

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.feature.medications.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.medications.FakeMedicationRepository
import io.github.lgpy.familycare.feature.medications.FakePatientRepository
import io.github.lgpy.familycare.feature.medications.awaitWhere
import io.github.lgpy.familycare.feature.medications.data.MedsError
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.domain.DoseTime
import io.github.lgpy.familycare.feature.medications.domain.MedicationForm
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGroupSpace
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.patient
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.testPatientId
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
import io.github.lgpy.familycare.feature.medications.withRegimens
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The filling groups editor: moving, naming, adding, deleting and saving groups. */
@OptIn(ExperimentalCoroutinesApi::class)
class OrganizerGroupsViewModelTest {

    private val organizers = FakePillOrganizerRepository()
    private val meds = FakeMedicationRepository()
    private val patients = FakePatientRepository()
    private val circles = FakeCareCircleRepository()
    private val names = listOf("Morning", "Midday", "Evening")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        patients.setPatient(patient(displayName = "Maria"))
        organizers.setOrganizer(
            testPatientId,
            OrganizerPreset.WEEK_3_A_DAY.organizer(testPatientId),
        )
        meds.setPatientMedications(
            testPatientId,
            listOf(
                med("met", "Metformina", 8, 20),
                med("ome", "Omeprazol", 8),
                med("drops", "Gotas", 8, form = MedicationForm.DROPS),
            ),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun med(
        id: String,
        name: String,
        vararg hours: Int,
        form: MedicationForm = MedicationForm.TABLET,
    ) = withRegimens(
        medication(id = id, name = name).copy(form = form),
        listOf(
            regimen(
                id = "reg-$id",
                medicationId = id,
                startDate = LocalDate.of(2026, 12, 1),
                times = hours.map { DoseTime(LocalTime.of(it, 0), BigDecimal.ONE) },
            ),
        ),
    )

    private fun viewModel() = OrganizerGroupsViewModel(
        patientId = testPatientId.value,
        pillOrganizerRepository = organizers,
        medicationRepository = meds,
        patientRepository = patients,
        careCircleRepository = circles,
        now = { Instant.parse("2026-12-20T12:00:00Z") },
    )

    private fun item(id: String, compartment: Int) = OrganizerFillItem(MedicationId(id), compartment)

    private fun List<DraftFillGroup>.ids() = map { group -> group.items.map { it.item } }

    @Test
    fun `starts with one group per compartment and leaves drops out`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded }
            assertEquals(listOf(0, 1, 2), state.groups.map { it.compartmentIndex })
            assertEquals(
                listOf(listOf(item("met", 0), item("ome", 0)), emptyList(), listOf(item("met", 2))),
                state.groups.ids(),
            )
            assertFalse(state.changed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a new named group, moved first and given a medicine, is saved with every name`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.addGroup("  Jejum ", space = null)
            var groups = awaitWhere { it.groups.size == 4 }.groups
            val id = groups.last().id
            repeat(3) { groups = groups.moveGroup(id, down = false) }
            repeat(2) { groups = groups.moveItem(item("ome", 0), down = false) }
            viewModel.setGroups(groups)
            viewModel.editGroup(0, "Resto da manhã", space = 0)
            awaitWhere { it.groups[1].name == "Resto da manhã" }

            viewModel.save(names)
            awaitWhere { it.saved }
            assertEquals(
                listOf(
                    OrganizerFillGroup("Jejum", listOf(item("ome", 0)), OrganizerGroupSpace.ByTime),
                    OrganizerFillGroup("Resto da manhã", listOf(item("met", 0)), OrganizerGroupSpace.Compartment(0)),
                    OrganizerFillGroup("Midday", emptyList(), OrganizerGroupSpace.Compartment(1)),
                    OrganizerFillGroup("Evening", listOf(item("met", 2)), OrganizerGroupSpace.Compartment(2)),
                ),
                organizers.groupSaves.single(),
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `items cross into the neighbouring group and stop at both ends`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            val groups = awaitWhere { it.loaded }.groups
            assertEquals(
                listOf(listOf(item("met", 0)), listOf(item("ome", 0)), listOf(item("met", 2))),
                groups.moveItem(item("ome", 0), down = true).ids(),
            )
            assertSame(groups, groups.moveItem(item("met", 0), down = false))
            assertSame(groups, groups.moveItem(item("met", 2), down = true))
            assertSame(groups, groups.moveGroup(0, down = false))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `deleting a group keeps its medicines, and the last group stays`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.removeGroup(0)
            val first = awaitWhere { it.groups.size == 2 }
            assertEquals(listOf(item("met", 0), item("ome", 0)), first.groups.ids()[0])
            viewModel.removeGroup(2)
            val second = awaitWhere { it.groups.size == 1 }
            assertEquals(listOf(item("met", 0), item("ome", 0), item("met", 2)), second.groups.ids()[0])
            viewModel.removeGroup(1)
            assertEquals(1, viewModel.uiState.value.groups.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a refused save keeps the draft and shows the error`() = runTest {
        organizers.saveFillGroupsResult = MedsResult.Failure(MedsError.NotAllowed)
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.editGroup(0, "Jejum", space = 0)
            awaitWhere { it.changed }
            viewModel.save(names)
            val state = awaitWhere { it.error == MedsUiError.NotAllowed }
            assertEquals("Jejum", state.groups[0].name)
            assertFalse(state.saved)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer cannot change or save groups`() = runTest {
        circles.roleFlow.value = MemberRole.VIEWER
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.editGroup(0, "Jejum", space = 0)
            viewModel.save(names)
            assertFalse(viewModel.uiState.value.changed)
            assertTrue(organizers.groupSaves.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
