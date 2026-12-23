package io.github.lgpy.familycare.feature.medications.organizer

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.feature.medications.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.medications.FakeMedicationRepository
import io.github.lgpy.familycare.feature.medications.FakePatientRepository
import io.github.lgpy.familycare.feature.medications.awaitWhere
import io.github.lgpy.familycare.feature.medications.domain.DoseTime
import io.github.lgpy.familycare.feature.medications.domain.MedicationForm
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.patient
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.testPatientId
import io.github.lgpy.familycare.feature.medications.withRegimens
import java.math.BigDecimal
import java.time.DayOfWeek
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The setup screen: presets, compartment editing, validation, saving and viewers. */
@OptIn(ExperimentalCoroutinesApi::class)
class OrganizerSetupViewModelTest {

    private lateinit var organizers: FakePillOrganizerRepository
    private lateinit var meds: FakeMedicationRepository
    private lateinit var patients: FakePatientRepository
    private lateinit var circles: FakeCareCircleRepository

    private val now = Instant.parse("2026-12-20T12:00:00Z")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        organizers = FakePillOrganizerRepository()
        meds = FakeMedicationRepository()
        patients = FakePatientRepository()
        circles = FakeCareCircleRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = OrganizerSetupViewModel(
        patientId = testPatientId.value,
        pillOrganizerRepository = organizers,
        medicationRepository = meds,
        patientRepository = patients,
        careCircleRepository = circles,
        now = { now },
    )

    @Test
    fun `a new organizer seeds the week 4 a day shape and saves it`() = runTest {
        patients.setPatient(patient(displayName = "Maria"))
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.canWrite }
            assertEquals("Maria", state.patientName)
            assertEquals("7", state.daysInput)
            assertEquals(7, state.days)
            assertFalse(state.daysInvalid)
            assertEquals(4, state.compartments.size)
            assertEquals(DayOfWeek.MONDAY, state.weekStart)
            assertFalse(state.hasExistingOrganizer)

            viewModel.save()
            awaitWhere { it.saved }

            val saved = organizers.saves.single()
            assertEquals(testPatientId, saved.patientId)
            assertEquals(7, saved.days)
            assertEquals(OrganizerPreset.WEEK_4_A_DAY.defaultStarts, saved.compartments.map { it.starts })
            assertTrue(saved.compartments.all { it.label == null })
            assertEquals(DayOfWeek.MONDAY, saved.weekStart)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `any number of days from 1 to 31 can be typed and saved without touching the compartments`() =
        runTest {
            patients.setPatient(patient())
            val viewModel = viewModel()
            viewModel.uiState.test {
                val initial = awaitWhere { it.loaded && it.canWrite }
                val starts = initial.compartments.map { it.starts }
                viewModel.setDaysInput("4")
                val fourDays = awaitWhere { it.days == 4 }
                assertFalse(fourDays.daysInvalid)
                assertEquals("4", fourDays.daysInput)
                assertEquals(starts, fourDays.compartments.map { it.starts })

                viewModel.save()
                awaitWhere { it.saved }
                val saved = organizers.saves.single()
                assertEquals(4, saved.days)
                assertEquals(4, saved.compartments.size)
                assertEquals(starts, saved.compartments.map { it.starts })
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `the days field keeps digits only and rejects values outside 1 to 31`() = runTest {
        patients.setPatient(patient())
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded && it.canWrite }
            viewModel.setDaysInput("a1 b4")
            assertEquals("14", awaitWhere { it.daysInput == "14" }.daysInput)
            viewModel.setDaysInput("12345")
            assertEquals("123", awaitWhere { it.daysInput == "123" }.daysInput)
            assertTrue(viewModel.uiState.value.daysInvalid)

            for (bad in listOf("", "0", "32", "40")) {
                viewModel.setDaysInput(bad)
                val state = awaitWhere { it.daysInput == bad }
                assertTrue("'$bad' should be invalid", state.daysInvalid)
                viewModel.save()
                testScheduler.advanceUntilIdle()
                assertTrue(organizers.saves.isEmpty())
            }

            viewModel.setDaysInput("31")
            val last = awaitWhere { it.daysInput == "31" }
            assertFalse(last.daysInvalid)
            assertEquals(31, last.days)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `choosing compartments a day replaces the compartments and keeps the days`() = runTest {
        patients.setPatient(patient())
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded && it.canWrite }
            viewModel.setDaysInput("4")
            viewModel.setWeekStart(DayOfWeek.SUNDAY)
            awaitWhere { it.days == 4 }
            viewModel.setCompartmentsPerDay(2)
            val two = awaitWhere { it.compartments.size == 2 }
            assertEquals(4, two.days)
            assertEquals(
                listOf(LocalTime.of(5, 0), LocalTime.of(16, 0)),
                two.compartments.map { it.starts },
            )
            assertEquals(DayOfWeek.SUNDAY, two.weekStart)

            viewModel.setCompartmentsPerDay(1)
            val one = awaitWhere { it.compartments.size == 1 }
            assertEquals(listOf(LocalTime.of(5, 0)), one.compartments.map { it.starts })
            assertNull(one.compartments[0].label)

            viewModel.setCompartmentsPerDay(4)
            val four = awaitWhere { it.compartments.size == 4 }
            assertEquals(4, four.days)
            assertEquals(
                listOf(
                    LocalTime.of(5, 0),
                    LocalTime.of(11, 0),
                    LocalTime.of(16, 0),
                    LocalTime.of(21, 0),
                ),
                four.compartments.map { it.starts },
            )

            // The same count again leaves custom times alone.
            viewModel.setCompartmentStart(0, LocalTime.of(6, 0))
            awaitWhere { it.compartments[0].starts == LocalTime.of(6, 0) }
            viewModel.setCompartmentsPerDay(4)
            testScheduler.advanceUntilIdle()
            assertEquals(LocalTime.of(6, 0), viewModel.uiState.value.compartments[0].starts)

            // Counts outside 1 to 4 are ignored.
            viewModel.setCompartmentsPerDay(0)
            viewModel.setCompartmentsPerDay(5)
            testScheduler.advanceUntilIdle()
            assertEquals(4, viewModel.uiState.value.compartments.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `editing a compartment trims the name and blank means the default`() = runTest {
        patients.setPatient(patient())
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded && it.canWrite }
            viewModel.updateCompartment(1, LocalTime.of(12, 30), "  Lunch time  ")
            val renamed = awaitWhere { it.compartments[1].label == "Lunch time" }
            assertEquals(LocalTime.of(12, 30), renamed.compartments[1].starts)

            viewModel.renameCompartment(1, "   ")
            val cleared = awaitWhere { it.compartments[1].label == null }
            assertEquals(LocalTime.of(12, 30), cleared.compartments[1].starts)

            viewModel.setCompartmentStart(0, LocalTime.of(6, 0))
            val shifted = awaitWhere { it.compartments[0].starts == LocalTime.of(6, 0) }
            assertNull(shifted.compartments[0].label)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `invalid start order is rejected locally and nothing is saved`() = runTest {
        patients.setPatient(patient())
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded && it.canWrite }
            viewModel.setCompartmentStart(0, LocalTime.of(15, 0))
            awaitWhere { it.compartments[0].starts == LocalTime.of(15, 0) }
            viewModel.save()
            val invalid = awaitWhere {
                MedicationField.ORGANIZER_COMPARTMENT_STARTS in it.validationErrors
            }
            assertFalse(invalid.saved)
            assertTrue(organizers.saves.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a compartment name longer than 40 characters is rejected locally`() = runTest {
        patients.setPatient(patient())
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded && it.canWrite }
            viewModel.renameCompartment(0, "x".repeat(41))
            awaitWhere { it.compartments[0].label == "x".repeat(41) }
            viewModel.save()
            awaitWhere { MedicationField.ORGANIZER_COMPARTMENT_LABEL in it.validationErrors }
            assertTrue(organizers.saves.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `saving keeps the last fill stamps of an existing organizer`() = runTest {
        patients.setPatient(patient())
        val existing = OrganizerPreset.WEEK_4_A_DAY.organizer(testPatientId)
            .copy(
                compartments = OrganizerPreset.WEEK_4_A_DAY.defaultCompartments().mapIndexed {
                        index, compartment ->
                    if (index == 0) compartment.copy(label = "My breakfast") else compartment
                },
                filledFrom = LocalDate.of(2026, 12, 14),
                filledThrough = LocalDate.of(2026, 12, 20),
                filledAt = Instant.parse("2026-12-20T08:00:00Z"),
                filledBy = "u1",
            )
        organizers.setOrganizer(testPatientId, existing)
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.hasExistingOrganizer }
            assertEquals("My breakfast", state.compartments[0].label)
            assertEquals(LocalDate.of(2026, 12, 14), state.filledFrom)
            viewModel.save()
            awaitWhere { it.saved }
            val saved = organizers.saves.single()
            assertEquals(LocalDate.of(2026, 12, 14), saved.filledFrom)
            assertEquals(LocalDate.of(2026, 12, 20), saved.filledThrough)
            assertEquals(existing.filledAt, saved.filledAt)
            assertEquals("u1", saved.filledBy)
            assertEquals("My breakfast", saved.compartments[0].label)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `shows the dose times landing in each compartment and lists kept-out active medicines`() =
        runTest {
            patients.setPatient(patient())
            val tablet = medication(id = "med-1", name = "Metformin")
            val tabletRegimen = regimen(
                id = "reg-1",
                medicationId = tablet.id.value,
                startDate = LocalDate.of(2026, 1, 1),
                times = listOf(
                    DoseTime(LocalTime.of(7, 30), BigDecimal.ONE),
                    DoseTime(LocalTime.of(13, 0), BigDecimal.ONE),
                    DoseTime(LocalTime.of(22, 0), BigDecimal.ONE),
                ),
            )
            val injection = medication(id = "med-2", name = "Insulina").copy(
                form = MedicationForm.INJECTION,
            )
            val drops = medication(id = "med-3", name = "Gotas").copy(form = MedicationForm.DROPS)
            val stoppedInjection = medication(id = "med-4", name = "Old pen").copy(
                form = MedicationForm.INJECTION,
                stoppedAt = Instant.parse("2026-12-19T10:00:00Z"),
            )
            meds.setPatientMedications(
                testPatientId,
                listOf(
                    withRegimens(tablet, listOf(tabletRegimen)),
                    withRegimens(injection, emptyList()),
                    withRegimens(drops, emptyList()),
                    withRegimens(stoppedInjection, emptyList()),
                ),
            )
            val viewModel = viewModel()
            viewModel.uiState.test {
                val state = awaitWhere { it.loaded && it.canWrite }
                assertEquals(
                    listOf(LocalTime.of(7, 30)),
                    state.doseTimesByCompartment[0],
                )
                assertEquals(
                    listOf(LocalTime.of(13, 0)),
                    state.doseTimesByCompartment[1],
                )
                assertEquals(
                    listOf(LocalTime.of(22, 0)),
                    state.doseTimesByCompartment[3],
                )
                assertEquals(
                    listOf("Gotas", "Insulina"),
                    state.keptOut.map { it.name },
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a viewer sees the setup read-only and cannot save`() = runTest {
        patients.setPatient(patient())
        circles.roleFlow.value = MemberRole.VIEWER
        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded }
            assertFalse(state.canWrite)
            viewModel.setDaysInput("1")
            viewModel.setCompartmentsPerDay(4)
            viewModel.setWeekStart(DayOfWeek.SUNDAY)
            viewModel.renameCompartment(0, "Viewer edit")
            viewModel.save()
            testScheduler.advanceUntilIdle()
            assertTrue(organizers.saves.isEmpty())
            val after = viewModel.uiState.value
            assertFalse(after.saved)
            assertEquals(7, after.days)
            assertEquals(4, after.compartments.size)
            assertEquals(DayOfWeek.MONDAY, after.weekStart)
            assertNull(after.compartments[0].label)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
