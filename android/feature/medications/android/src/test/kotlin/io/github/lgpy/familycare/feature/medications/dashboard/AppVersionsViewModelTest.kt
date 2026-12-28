package io.github.lgpy.familycare.feature.medications.dashboard

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy
import io.github.lgpy.familycare.feature.medications.FakeAppInstallRepository
import io.github.lgpy.familycare.feature.medications.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.medications.FakeMedicationRepository
import io.github.lgpy.familycare.feature.medications.FakePatientRepository
import io.github.lgpy.familycare.feature.medications.awaitWhere
import io.github.lgpy.familycare.feature.medications.data.UnreadableMedicine
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.meMember
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.momMember
import io.github.lgpy.familycare.feature.medications.patient
import io.github.lgpy.familycare.feature.medications.withRegimens
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppVersionsViewModelTest {

    private val meds = FakeMedicationRepository()
    private val patients = FakePatientRepository()
    private val circles = FakeCareCircleRepository()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = AppVersionsViewModel(meds, patients, circles, FakeAppInstallRepository()) {
        LocalDate.of(2026, 12, 28)
    }

    private fun unreadable(medication: Medication? = medication()) = UnreadableMedicine(
        id = medication().id,
        patientId = medication().patientId,
        patientName = "Grandpa",
        name = "Metformin",
        strength = "500 mg",
        medication = medication,
    )

    private fun policy(policy: ReminderPolicy, primary: String?) {
        patients.patientsFlow.value =
            listOf(patient().copy(reminderPolicy = policy, primaryCaregiverId = primary))
    }

    @Test
    fun `a medicine this phone cannot read is listed and named in the warning`() = runTest {
        policy(ReminderPolicy.ALL_CAREGIVERS, null)
        meds.unreadableFlow.value = listOf(unreadable())

        viewModel().uiState.test {
            val state = awaitWhere { it.unreadable.isNotEmpty() }
            assertEquals(listOf(MedicineOf("Metformin 500 mg", "Grandpa")), state.notReminded)
            assertEquals(true, state.unreadable.single().canOpen)
        }
    }

    @Test
    fun `a medicine that cannot be read at all still warns, but has no page`() = runTest {
        policy(ReminderPolicy.PRIMARY_ONLY, momMember.userId)
        meds.unreadableFlow.value = listOf(unreadable(medication = null))

        viewModel().uiState.test {
            val state = awaitWhere { it.unreadable.isNotEmpty() }
            assertEquals(1, state.notReminded.size)
            assertFalse(state.unreadable.single().canOpen)
        }
    }

    @Test
    fun `a viewer sees the medicine but is never told about reminders`() = runTest {
        policy(ReminderPolicy.ALL_CAREGIVERS, null)
        circles.membersFlow.value = listOf(meMember.copy(role = MemberRole.VIEWER), momMember)
        meds.unreadableFlow.value = listOf(unreadable(), unreadable(medication = null))

        viewModel().uiState.test {
            assertEquals(emptyList<MedicineOf>(), awaitWhere { it.unreadable.size == 2 }.notReminded)
        }
    }

    @Test
    fun `someone else's medicine is not this phone's problem`() = runTest {
        policy(ReminderPolicy.PRIMARY_ONLY, momMember.userId)
        meds.unreadableFlow.value = listOf(unreadable(), unreadable(medication = null))

        viewModel().uiState.test {
            val state = awaitWhere { it.unreadable.isNotEmpty() }
            assertEquals(listOf(false), state.unreadable.map { it.canOpen })
        }
    }

    @Test
    fun `schedules every version reads warn about nobody, even with no version known`() = runTest {
        policy(ReminderPolicy.ALL_CAREGIVERS, null)
        meds.activeFlow.value = listOf(withRegimens())

        viewModel().uiState.test {
            assertEquals(AppVersionsUiState(), expectMostRecentItem())
        }
    }
}