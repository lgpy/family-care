package io.github.lgpy.familycare.feature.medications.regimen

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.feature.medications.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.medications.FakeDoseLogRepository
import io.github.lgpy.familycare.feature.medications.FakeMedicationRepository
import io.github.lgpy.familycare.feature.medications.awaitWhere
import io.github.lgpy.familycare.feature.medications.domain.CourseRules
import io.github.lgpy.familycare.feature.medications.domain.DoseTime
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.TreatmentLength
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.ui.LengthMode
import io.github.lgpy.familycare.feature.medications.withRegimens
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * "Change dose or schedule": tomorrow by default, the domain's date rule mirrored
 * before the write, and the new times handed to `changeRegimen`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChangeRegimenViewModelTest {

    private lateinit var meds: FakeMedicationRepository
    private lateinit var circles: FakeCareCircleRepository

    private val today = LocalDate.of(2026, 11, 16)
    private val startDate = LocalDate.of(2026, 1, 1)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        meds = FakeMedicationRepository()
        circles = FakeCareCircleRepository()
        meds.observed["med-1"] = kotlinx.coroutines.flow.MutableStateFlow(
            withRegimens(
                medication(id = "med-1", name = "Metformin"),
                listOf(
                    regimen(
                        id = "reg-1",
                        medicationId = "med-1",
                        startDate = startDate,
                        times = listOf(DoseTime(LocalTime.of(8, 0), BigDecimal.ONE)),
                    ),
                ),
            ),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = ChangeRegimenViewModel(
        medicationId = "med-1",
        medicationRepository = meds,
        careCircleRepository = circles,
        doseLogRepository = FakeDoseLogRepository(),
        today = { today },
    )

    @Test
    fun `defaults to tomorrow and keeps the current times`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded }
            assertEquals(today.plusDays(1).toString(), state.effectiveFrom)
            assertEquals("08:00", state.schedule.times.single().time)

            viewModel.onAddTime()
            viewModel.onTimeChanged(1, "20:00")
            viewModel.save()
            val call = meds.changes.single()
            assertEquals(today.plusDays(1), call.effectiveFrom)
            assertEquals(2, call.times.size)
            assertTrue(viewModel.uiState.value.saved)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the day the version started is rejected before the write`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.onQuantityStep(0, 1)
            viewModel.onEffectiveFromChanged(startDate.toString())
            viewModel.save()

            assertTrue(MedicationField.REGIMEN_START_DATE in viewModel.uiState.value.errors)
            assertEquals(0, meds.changes.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a new quantity reaches changeRegimen`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.onQuantityStep(0, 1)
            viewModel.save()

            assertEquals(
                BigDecimal("1.5"),
                meds.changes.single().times.single().quantity,
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a medication without a version cannot be changed`() = runTest {
        meds.observed["med-1"] = kotlinx.coroutines.flow.MutableStateFlow(null)

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertTrue(state.notFound)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer cannot save`() = runTest {
        circles.roleFlow.value = MemberRole.VIEWER
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded }
            assertFalse(state.canWrite)
            viewModel.save()

            assertEquals(0, meds.changes.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `changing nothing writes nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.save()

            assertTrue(viewModel.uiState.value.saved)
            assertTrue(meds.changes.isEmpty() && meds.lengths.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Three times a day for seven days, first dose 16:00 on [today] minus three days. */
    private val course = regimen(
        id = "reg-1",
        medicationId = "med-1",
        startDate = today.minusDays(3),
        times = listOf(0, 8, 16).map { DoseTime(LocalTime.of(it, 0), BigDecimal.ONE) },
    ).copy(firstDoseAt = Instant.parse("2026-11-13T16:00:00Z")).let { checkNotNull(CourseRules.lastingDays(it, 7)) }

    @Test
    fun `a longer course moves its end in place, whatever the effective date says`() = runTest {
        meds.setMedication(withRegimens(medication(id = "med-1"), listOf(course)))
        val viewModel = viewModel()
        viewModel.uiState.test {
            val loaded = awaitWhere { it.loaded }
            assertEquals("7", loaded.length.days)
            assertEquals(LocalDateTime.of(2026, 11, 20, 8, 0), loaded.course?.lastDose?.scheduledLocal)
            // Nothing is recorded: from today on, 3 + 3 + 3 + 3 + 2 doses are left.
            assertEquals(14, loaded.course?.dosesLeft)

            viewModel.onEffectiveFromChanged("not a date")
            viewModel.onLengthChanged(loaded.length.withDays("9"))
            assertEquals(20, viewModel.uiState.value.course?.dosesLeft)
            viewModel.save()

            val (regimen, length) = meds.lengths.single()
            assertEquals(course, regimen)
            assertEquals(Instant.parse("2026-11-22T08:00:00Z"), length.lastDoseAt)
            assertTrue(meds.changes.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `new times keep the days of the course, counted from its first dose`() = runTest {
        meds.setMedication(withRegimens(medication(id = "med-1"), listOf(course)))
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.onTimeChanged(1, "10:00")
            viewModel.save()

            assertEquals(Instant.parse("2026-11-20T10:00:00Z"), meds.changes.single().length?.lastDoseAt)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a course counted in doses keeps its last dose through a dose change`() = runTest {
        val elevenDoses = checkNotNull(CourseRules.lastingDoses(course, 11))
        meds.setMedication(withRegimens(medication(id = "med-1"), listOf(elevenDoses)))
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.onQuantityStep(0, 1)
            viewModel.save()

            assertEquals(elevenDoses.lastDoseAt, meds.changes.single().length?.lastDoseAt)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a length that is already over is refused`() = runTest {
        meds.setMedication(withRegimens(medication(id = "med-1"), listOf(course)))
        val viewModel = viewModel()
        viewModel.uiState.test {
            val loaded = awaitWhere { it.loaded }
            viewModel.onQuantityStep(0, 1)
            viewModel.onLengthChanged(loaded.length.withDays("2"))
            viewModel.save()

            assertTrue(MedicationField.REGIMEN_END_DATE in viewModel.uiState.value.errors)
            assertTrue(meds.changes.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `not sure yet stores the review date and no end`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            val loaded = awaitWhere { it.loaded }
            viewModel.onLengthChanged(loaded.length.withMode(LengthMode.NOT_SURE, today))
            viewModel.save()

            assertEquals(TreatmentLength(reviewOn = today.plusDays(14)), meds.lengths.single().second)
            cancelAndIgnoreRemainingEvents()
        }
    }
}