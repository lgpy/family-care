package io.github.lgpy.familycare.feature.patientinfo.profile

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.feature.patientinfo.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.patientinfo.FakePatientInfoRepository
import io.github.lgpy.familycare.feature.patientinfo.FakePatientRepository
import io.github.lgpy.familycare.feature.patientinfo.patient
import io.github.lgpy.familycare.feature.patientinfo.patientInfo
import io.github.lgpy.familycare.feature.patientinfo.testPatientId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The allergies banner and the Info tab's state (D29): what is shown, what is
 * not, and who may edit.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PatientInfoViewModelTest {

    private lateinit var info: FakePatientInfoRepository
    private lateinit var circles: FakeCareCircleRepository
    private lateinit var patients: FakePatientRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        info = FakePatientInfoRepository()
        circles = FakeCareCircleRepository()
        patients = FakePatientRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = PatientInfoViewModel(
        patientId = testPatientId.value,
        patientInfoRepository = info,
        patientRepository = patients,
        careCircleRepository = circles,
    )

    @Test
    fun `a patient with no record shows no banner and an empty tab`() = runTest {
        viewModel().uiState.test {
            val state = awaitItem()

            assertTrue(state.loaded)
            assertNull(state.info)
            assertFalse("Nobody answered", state.noKnownAllergies)
            assertFalse(state.isHeaderVisible)
            assertFalse(state.showsAllergies)
            assertFalse(state.showsConditions)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `allergies show the banner and nothing else`() = runTest {
        info.setInfo(info = patientInfo(allergies = listOf("Penicillin", "Nuts")))

        viewModel().uiState.test {
            val state = awaitItem()

            assertTrue(state.isHeaderVisible)
            assertTrue(state.showsAllergies)
            assertFalse("No conditions line without conditions", state.showsConditions)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `conditions show the line without a banner`() = runTest {
        info.setInfo(info = patientInfo(conditions = listOf("Type 2 diabetes")))

        viewModel().uiState.test {
            val state = awaitItem()

            assertTrue(state.isHeaderVisible)
            assertFalse("A missing allergy list is never shown as none", state.showsAllergies)
            assertTrue(state.showsConditions)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an empty record hides the header and has no tab details`() = runTest {
        info.setInfo(info = patientInfo())

        viewModel().uiState.test {
            val state = awaitItem()

            assertFalse(state.isHeaderVisible)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a record with only a phone number has tab details`() = runTest {
        info.setInfo(info = patientInfo(healthCentrePhone = "210000000"))

        viewModel().uiState.test {
            val state = awaitItem()

            assertFalse("The banner is about allergies and conditions only", state.isHeaderVisible)
            assertTrue(state.hasDetails)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `none known is told apart from not recorded, and a recorded allergy wins`() = runTest {
        info.setInfo(info = patientInfo(noKnownAllergies = true))

        viewModel().uiState.test {
            val state = awaitItem()
            assertTrue(state.noKnownAllergies)
            assertFalse("The answer is on the Info tab only", state.isHeaderVisible)

            info.setInfo(info = patientInfo(allergies = listOf("Latex"), noKnownAllergies = true))
            assertFalse(awaitItem().noKnownAllergies)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an owner may edit until the role becomes a viewer's`() = runTest {
        val viewModel = viewModel()

        viewModel.uiState.test {
            assertTrue(awaitItem().canWrite)

            circles.roleFlow.value = MemberRole.VIEWER
            assertFalse(awaitItem().canWrite)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an archived patient is read-only even for an owner`() = runTest {
        patients.observed.value = patient(
            archivedAt = kotlin.time.Instant.parse("2026-11-19T10:00:00Z"),
        )

        viewModel().uiState.test {
            assertFalse(awaitItem().canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a caregiver may edit`() = runTest {
        circles.roleFlow.value = MemberRole.CAREGIVER

        viewModel().uiState.test {
            assertTrue(awaitItem().canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `another source's write refreshes the banner`() = runTest {
        info.setInfo(info = patientInfo())

        viewModel().uiState.test {
            assertFalse(awaitItem().isHeaderVisible)

            info.setInfo(info = patientInfo(allergies = listOf("Penicillin")))
            val updated = awaitItem()

            assertTrue(updated.isHeaderVisible)
            assertTrue(updated.showsAllergies)

            cancelAndIgnoreRemainingEvents()
        }
    }
}
