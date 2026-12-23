package io.github.lgpy.familycare.feature.medications.organizer

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.feature.medications.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.medications.FakeMedicationRepository
import io.github.lgpy.familycare.feature.medications.FakePatientRepository
import io.github.lgpy.familycare.feature.medications.FakeStockRepository
import io.github.lgpy.familycare.feature.medications.awaitWhere
import io.github.lgpy.familycare.feature.medications.data.MedsError
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.domain.DoseTime
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.MedicationForm
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.domain.Regimen
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.patient
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.stockOverview
import io.github.lgpy.familycare.feature.medications.stockSummary
import io.github.lgpy.familycare.feature.medications.testPatientId
import io.github.lgpy.familycare.feature.medications.withRegimens
import io.github.lgpy.familycare.feature.medications.ui.MedsUiError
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The fill screen: plan wiring, range arrows, checklist, step mode and read-only viewers. */
@OptIn(ExperimentalCoroutinesApi::class)
class OrganizerFillViewModelTest {

    private lateinit var organizers: FakePillOrganizerRepository
    private lateinit var meds: FakeMedicationRepository
    private lateinit var stock: FakeStockRepository
    private lateinit var patients: FakePatientRepository
    private lateinit var circles: FakeCareCircleRepository

    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val weekFrom = LocalDate.of(2026, 12, 21)
    private val weekThrough = LocalDate.of(2026, 12, 27)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        organizers = FakePillOrganizerRepository()
        meds = FakeMedicationRepository()
        stock = FakeStockRepository()
        patients = FakePatientRepository()
        circles = FakeCareCircleRepository()
        patients.setPatient(patient(displayName = "Maria"))
        organizers.setOrganizer(
            testPatientId,
            OrganizerPreset.WEEK_4_A_DAY.organizer(testPatientId),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = OrganizerFillViewModel(
        patientId = testPatientId.value,
        pillOrganizerRepository = organizers,
        medicationRepository = meds,
        stockRepository = stock,
        patientRepository = patients,
        careCircleRepository = circles,
        now = { now },
    )

    private fun med(
        id: String,
        name: String,
        time: LocalTime,
        quantity: BigDecimal = BigDecimal.ONE,
        form: MedicationForm = MedicationForm.TABLET,
        startDate: LocalDate = weekFrom,
    ): Pair<Medication, List<Regimen>> {
        val medication = medication(id = id, name = name).copy(form = form)
        val regimen = regimen(
            id = "reg-$id",
            medicationId = medication.id.value,
            startDate = startDate,
            times = listOf(DoseTime(time, quantity)),
        )
        return medication to listOf(regimen)
    }

    private fun setMeds(vararg entries: Pair<Medication, List<Regimen>>) {
        meds.setPatientMedications(
            testPatientId,
            entries.map { (medication, regimens) ->
                withRegimens(medication, regimens)
            },
        )
    }

    private fun setStock(
        medication: Medication,
        regimens: List<Regimen>,
        quantity: String,
        tracked: Boolean = true,
    ) {
        val item = withRegimens(medication, regimens)
        val overview = stockOverview(
            item = item,
            summary = stockSummary(stock = quantity),
            movements = if (tracked) {
                stockOverview(item = item).movements
            } else {
                emptyList()
            },
        )
        stock.overviewsFlow.value = stock.overviewsFlow.value + overview
    }

    @Test
    fun `builds the fill plan from the week organizer, medications and tracked stock`() = runTest {
        val (ator, atorRegimens) = med("med-ato", "Atorvastatin", LocalTime.of(22, 0))
        val (met, metRegimens) = med("med-met", "Metformin", LocalTime.of(8, 0))
        val (insulin, insulinRegimens) = med(
            "med-insulin",
            "Insulina",
            LocalTime.of(22, 0),
            form = MedicationForm.INJECTION,
        )
        setMeds(ator to atorRegimens, met to metRegimens, insulin to insulinRegimens)
        // Metformin is tracked with 4 in stock for 7 daily doses -> 3 short;
        // Atorvastatin is untracked (no movements), so absent stock never makes it short.
        setStock(met, metRegimens, quantity = "4", tracked = true)
        setStock(ator, atorRegimens, quantity = "0", tracked = false)

        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.plan != null }
            assertEquals("Maria", state.patientName)
            assertTrue(state.canWrite)
            val plan = state.plan!!
            assertEquals(weekFrom, plan.from)
            assertEquals(weekThrough, plan.through)
            assertEquals(listOf("Atorvastatin", "Metformin"), plan.medications.map { it.medication.name })
            assertEquals(listOf("Insulina"), plan.keptOut.map { it.name })
            val metPlan = plan.medications.first { it.medication.name == "Metformin" }
            assertTrue(metPlan.hasShortage)
            assertEquals(3, metPlan.shortCount)
            assertEquals(4, metPlan.totalQuantity.toInt())
            assertEquals(7, metPlan.neededQuantity.toInt())
            val atorPlan = plan.medications.first { it.medication.name == "Atorvastatin" }
            assertFalse(atorPlan.hasShortage)
            assertEquals(7, atorPlan.totalQuantity.toInt())
            assertNotNull(plan.cell(weekFrom, 0))
            assertNotNull(plan.cell(weekFrom, 3))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `range arrows move by the organizer span and clear the checklist`() = runTest {
        val (met, metRegimens) = med("med-met", "Metformin", LocalTime.of(8, 0))
        setMeds(met to metRegimens)
        val viewModel = viewModel()
        viewModel.uiState.test {
            val initial = awaitWhere { it.plan != null }
            assertEquals(weekFrom, initial.plan!!.from)
            viewModel.toggleChecked(OrganizerFillItem(met.id, 0))
            awaitWhere { it.checked.isNotEmpty() }

            viewModel.nextRange()
            val next = awaitWhere { it.plan?.from == LocalDate.of(2026, 12, 28) }
            assertEquals(LocalDate.of(2027, 1, 3), next.plan!!.through)
            assertTrue(next.checked.isEmpty())

            viewModel.previousRange()
            awaitWhere { it.plan?.from == weekFrom }
            viewModel.previousRange()
            val previous = awaitWhere { it.plan?.from == LocalDate.of(2026, 12, 14) }
            assertEquals(LocalDate.of(2026, 12, 20), previous.plan!!.through)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `checklist count tracks the medicines ticked`() = runTest {
        val (alpha, alphaRegimens) = med("med-a", "Alpha", LocalTime.of(8, 0))
        val (beta, betaRegimens) = med("med-b", "Beta", LocalTime.of(22, 0))
        setMeds(alpha to alphaRegimens, beta to betaRegimens)
        val viewModel = viewModel()
        viewModel.uiState.test {
            val initial = awaitWhere { it.plan != null }
            assertEquals(0, initial.doneCount)
            assertEquals(2, initial.totalCount)

            viewModel.toggleChecked(OrganizerFillItem(alpha.id, 0))
            val one = awaitWhere { it.doneCount == 1 }
            assertTrue(OrganizerFillItem(alpha.id, 0) in one.checked)

            viewModel.toggleChecked(OrganizerFillItem(beta.id, 3))
            val two = awaitWhere { it.doneCount == 2 }
            assertEquals(setOf(OrganizerFillItem(alpha.id, 0), OrganizerFillItem(beta.id, 3)), two.checked)

            viewModel.toggleChecked(OrganizerFillItem(alpha.id, 0))
            val back = awaitWhere { it.doneCount == 1 }
            assertEquals(setOf(OrganizerFillItem(beta.id, 3)), back.checked)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `one at a time walks the medicines and finishes with all rows ticked`() = runTest {
        val (alpha, alphaRegimens) = med("med-a", "Alpha", LocalTime.of(8, 0))
        val (beta, betaRegimens) = med("med-b", "Beta", LocalTime.of(22, 0))
        setMeds(alpha to alphaRegimens, beta to betaRegimens)
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.plan != null }
            viewModel.startStepMode()
            val started = awaitWhere { it.stepMode }
            assertEquals(2, started.stepTotal)
            assertEquals(0, started.stepIndex)
            assertEquals("Alpha", started.step?.plan?.medication?.name)

            viewModel.stepDone()
            val second = awaitWhere { it.stepIndex == 1 }
            assertEquals("Beta", second.step?.plan?.medication?.name)

            viewModel.stepBack()
            awaitWhere { it.stepIndex == 0 }
            viewModel.stepDone()
            awaitWhere { it.stepIndex == 1 }
            viewModel.stepDone()
            val finished = awaitWhere { !it.stepMode && it.doneCount == 2 }
            assertEquals(setOf(OrganizerFillItem(alpha.id, 0), OrganizerFillItem(beta.id, 3)), finished.checked)

            // Back from the first medicine also leaves the walk.
            viewModel.startStepMode()
            awaitWhere { it.stepMode }
            viewModel.stepBack()
            val exited = awaitWhere { !it.stepMode }
            assertEquals(0, exited.stepIndex)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the list and the walk follow the user's groups`() = runTest {
        val (alpha, alphaRegimens) = med("med-a", "Alpha", LocalTime.of(8, 0))
        val (zeta, zetaRegimens) = med("med-z", "Zeta", LocalTime.of(8, 0))
        setMeds(alpha to alphaRegimens, zeta to zetaRegimens)
        organizers.setOrganizer(
            testPatientId,
            OrganizerPreset.WEEK_4_A_DAY.organizer(testPatientId).copy(
                fillGroups = listOf(
                    OrganizerFillGroup("Jejum", listOf(OrganizerFillItem(zeta.id, 0))),
                    OrganizerFillGroup("Resto da manhã", listOf(OrganizerFillItem(alpha.id, 0))),
                ),
            ),
        )
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.plan != null }
            assertEquals(listOf("Jejum", "Resto da manhã"), state.sections.map { it.name })
            viewModel.startStepMode()
            val first = awaitWhere { it.stepMode }
            assertEquals("Zeta", first.step?.plan?.medication?.name)
            assertEquals("Jejum", first.stepSection?.name)
            viewModel.stepDone()
            val second = awaitWhere { it.stepIndex == 1 }
            assertEquals("Alpha", second.step?.plan?.medication?.name)
            assertEquals("Resto da manhã", second.stepSection?.name)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a medicine with only short doses is skipped by the one-at-a-time walk`() = runTest {
        val (met, metRegimens) = med("med-met", "Metformin", LocalTime.of(8, 0))
        val (zero, zeroRegimens) = med("med-zero", "Zero", LocalTime.of(22, 0))
        setMeds(met to metRegimens, zero to zeroRegimens)
        setStock(zero, zeroRegimens, quantity = "0", tracked = true)
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.plan != null }
            assertEquals(2, state.totalCount)
            assertEquals(1, state.stepTotal)
            assertEquals("Metformin", state.step?.plan?.medication?.name)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `organizer filled calls markFilled with the plan range and consumes the flag`() = runTest {
        val (met, metRegimens) = med("med-met", "Metformin", LocalTime.of(8, 0))
        setMeds(met to metRegimens)
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.plan != null }
            viewModel.markFilled()
            awaitWhere { it.filled }
            val call = organizers.fills.single()
            assertEquals(testPatientId, call.patientId)
            assertEquals(weekFrom, call.from)
            assertEquals(weekThrough, call.through)
            viewModel.consumeFilled()
            awaitWhere { !it.filled }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a refused markFilled shows the mapped error and stays on the screen`() = runTest {
        val (met, metRegimens) = med("med-met", "Metformin", LocalTime.of(8, 0))
        setMeds(met to metRegimens)
        organizers.markFilledResult = MedsResult.Failure(MedsError.NotAllowed)
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.plan != null }
            viewModel.markFilled()
            val state = awaitWhere { it.error == MedsUiError.NotAllowed }
            assertFalse(state.filled)
            assertFalse(state.markingFilled)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer gets a read-only fill state and no action mutates it`() = runTest {
        val (met, metRegimens) = med("med-met", "Metformin", LocalTime.of(8, 0))
        setMeds(met to metRegimens)
        circles.roleFlow.value = MemberRole.VIEWER
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.plan != null }
            assertFalse(state.canWrite)
            assertNotNull(state.plan)
            assertNull(state.error)
            viewModel.toggleChecked(OrganizerFillItem(met.id, 0))
            viewModel.startStepMode()
            viewModel.markFilled()
            testScheduler.advanceUntilIdle()
            val after = viewModel.uiState.value
            assertTrue(after.checked.isEmpty())
            assertFalse(after.stepMode)
            assertTrue(organizers.fills.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
