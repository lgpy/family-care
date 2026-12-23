package io.github.lgpy.familycare.feature.medications.list

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.medications.FakeMedicationRepository
import io.github.lgpy.familycare.feature.medications.FakePatientRepository
import io.github.lgpy.familycare.feature.medications.FakeStockRepository
import io.github.lgpy.familycare.feature.medications.awaitWhere
import io.github.lgpy.familycare.feature.medications.data.MedicationWithRegimens
import io.github.lgpy.familycare.feature.medications.data.MedsResult
import io.github.lgpy.familycare.feature.medications.data.PillOrganizerRepository
import io.github.lgpy.familycare.feature.medications.domain.DoseTime
import io.github.lgpy.familycare.feature.medications.domain.MedicationForm
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import io.github.lgpy.familycare.feature.medications.domain.ScheduleType
import io.github.lgpy.familycare.feature.medications.domain.WeekdayMask
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.patient
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.stockOverview
import io.github.lgpy.familycare.feature.medications.stockSummary
import io.github.lgpy.familycare.feature.medications.testPatientId
import io.github.lgpy.familycare.feature.medications.withRegimens
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

/** A patient's medications: active first, stopped collapsed, and who may add. */
@OptIn(ExperimentalCoroutinesApi::class)
class PatientMedicationsViewModelTest {

    private lateinit var meds: FakeMedicationRepository
    private lateinit var patients: FakePatientRepository
    private lateinit var circles: FakeCareCircleRepository
    private lateinit var stock: FakeStockRepository
    private lateinit var organizers: FakePillOrganizerRepository

    /** The organizer repository stub: the patient's row as a state flow. */
    private class FakePillOrganizerRepository : PillOrganizerRepository {
        private val flows = mutableMapOf<String, MutableStateFlow<PillOrganizer?>>()

        fun set(patientId: PatientId, organizer: PillOrganizer?) {
            flows.getOrPut(patientId.value) { MutableStateFlow(null) }.value = organizer
        }

        override fun observe(patientId: PatientId): Flow<PillOrganizer?> =
            flows.getOrPut(patientId.value) { MutableStateFlow(null) }

        override suspend fun save(organizer: PillOrganizer): MedsResult<Unit> =
            MedsResult.Success(Unit)

        override suspend fun markFilled(
            patientId: PatientId,
            from: LocalDate,
            through: LocalDate,
        ): MedsResult<Unit> = MedsResult.Success(Unit)

        override suspend fun saveFillGroups(
            patientId: PatientId,
            groups: List<OrganizerFillGroup>,
        ): MedsResult<Unit> = MedsResult.Success(Unit)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        meds = FakeMedicationRepository()
        patients = FakePatientRepository()
        circles = FakeCareCircleRepository()
        stock = FakeStockRepository()
        organizers = FakePillOrganizerRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = PatientMedicationsViewModel(
        patientId = testPatientId.value,
        medicationRepository = meds,
        patientRepository = patients,
        stockRepository = stock,
        careCircleRepository = circles,
        pillOrganizerRepository = organizers,
        now = { now },
    )

    private val now = Instant.parse("2026-11-20T12:00:00Z")

    private fun dose(time: String, quantity: String = "1"): DoseTime =
        DoseTime(LocalTime.parse(time), BigDecimal(quantity))

    private fun med(
        id: String,
        name: String,
        times: List<DoseTime>,
        scheduleType: ScheduleType = ScheduleType.DAILY,
        weekdays: Int? = null,
        intervalDays: Int? = null,
    ): MedicationWithRegimens = withRegimens(
        medication(id = id, name = name),
        listOf(
            regimen(
                id = "reg-$id",
                medicationId = id,
                times = times,
                scheduleType = scheduleType,
            ).copy(weekdays = weekdays, intervalDays = intervalDays),
        ),
    )

    @Test
    fun `a stop that has not taken effect yet stays active, one in the past is stopped`() = runTest {
        patients.setPatient(patient())
        meds.setPatientMedications(
            testPatientId,
            listOf(
                withRegimens(medication(id = "med-1", name = "StopsTonight", stoppedAt = Instant.parse("2026-11-20T23:59:59Z"))),
                withRegimens(medication(id = "med-2", name = "StoppedBefore", stoppedAt = Instant.parse("2026-11-19T10:00:00Z"))),
                withRegimens(medication(id = "med-3", name = "StoppedEarlier", stoppedAt = Instant.parse("2026-11-10T10:00:00Z"))),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.active.isNotEmpty() }
            assertEquals(listOf("StopsTonight"), state.active.map { it.medication.name })
            assertEquals(listOf("StoppedBefore", "StoppedEarlier"), state.stopped.map { it.medication.name })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a medicine whose only regimen ended last week without stoppedAt is active`() = runTest {
        patients.setPatient(patient())
        meds.setPatientMedications(
            testPatientId,
            listOf(
                withRegimens(
                    medication(id = "med-1", name = "FinishedCourse"),
                    listOf(regimen(id = "r1", medicationId = "med-1", endDate = LocalDate.of(2026, 11, 13))),
                ),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.active.isNotEmpty() }
            assertEquals(listOf("FinishedCourse"), state.active.map { it.medication.name })
            assertTrue(state.stopped.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `splits active from stopped and resolves the patient name`() = runTest {
        patients.setPatient(patient())
        meds.setPatientMedications(
            testPatientId,
            listOf(
                withRegimens(medication(id = "med-1", name = "Metformin")),
                withRegimens(
                    medication(
                        id = "med-2",
                        name = "Amlodipine",
                        stoppedAt = Instant.parse("2026-03-03T10:00:00Z"),
                    ),
                ),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.active.isNotEmpty() }
            assertEquals("Grandpa", state.patientName)
            assertEquals(listOf("Metformin"), state.active.map { it.medication.name })
            assertEquals(listOf("Amlodipine"), state.stopped.map { it.medication.name })
            assertFalse(state.stoppedExpanded)
            assertTrue(state.canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the stopped section opens and closes`() = runTest {
        val viewModel = viewModel()
        viewModel.uiState.test {
            awaitWhere { it.loaded }
            viewModel.toggleStopped()
            assertTrue(viewModel.uiState.value.stoppedExpanded)
            viewModel.toggleStopped()
            assertFalse(viewModel.uiState.value.stoppedExpanded)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer may not add`() = runTest {
        circles.roleFlow.value = MemberRole.VIEWER

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertFalse(state.canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a patient that is not local is reported`() = runTest {
        patients.patientsFlow.value = emptyList()

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertNull(state.patientName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an untracked ledger shows no days left, a counted one does`() = runTest {
        patients.setPatient(patient())
        val untracked = withRegimens(medication(id = "med-1", name = "Untracked"))
        val counted = withRegimens(medication(id = "med-2", name = "Counted"))
        meds.setPatientMedications(testPatientId, listOf(untracked, counted))
        stock.overviewsFlow.value = listOf(
            // The domain starts an uncounted ledger at 0, which must not reach
            // the row as "0 days left" (StockOverview.tracked).
            stockOverview(
                item = untracked,
                summary = stockSummary(daysRemaining = 0),
                movements = emptyList(),
            ),
            stockOverview(item = counted, summary = stockSummary(daysRemaining = 12)),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.active.size == 2 }
            val byName = state.active.associateBy { it.medication.name }
            assertNull(byName.getValue("Untracked").daysRemaining)
            assertEquals(12, byName.getValue("Counted").daysRemaining)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Medicines tab: by time of day (pill organizer) ---

    @Test
    fun `by time groups by the default compartments and wraps times before the first start`() = runTest {
        patients.setPatient(patient())
        meds.setPatientMedications(
            testPatientId,
            listOf(
                med("med-1", "Early", listOf(dose("04:00"))),
                med("med-2", "Morning", listOf(dose("07:30"))),
                med("med-3", "Noon", listOf(dose("13:00"))),
                med("med-4", "Evening", listOf(dose("20:00"))),
                med("med-5", "Night", listOf(dose("22:00"))),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(
                listOf(
                    PatientMedicationGroupTitle.Default(DefaultCompartmentName.BREAKFAST),
                    PatientMedicationGroupTitle.Default(DefaultCompartmentName.LUNCH),
                    PatientMedicationGroupTitle.Default(DefaultCompartmentName.DINNER),
                    PatientMedicationGroupTitle.Default(DefaultCompartmentName.BEDTIME),
                ),
                state.groups.map { it.title },
            )
            assertEquals(listOf(LocalTime.of(7, 30)), state.groups[0].times)
            assertEquals(listOf(LocalTime.of(13, 0)), state.groups[1].times)
            assertEquals(listOf(LocalTime.of(20, 0)), state.groups[2].times)
            // 04:00 is before the first start (05:00), so it wraps into Bedtime.
            assertEquals(listOf(LocalTime.of(4, 0), LocalTime.of(22, 0)), state.groups[3].times)
            assertEquals(
                listOf("Early", "Night"),
                state.groups[3].entries.map { it.medication.name },
            )
            assertFalse(state.hasOrganizer)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a medicine with several times appears in each group and says also at the others`() = runTest {
        patients.setPatient(patient())
        meds.setPatientMedications(
            testPatientId,
            listOf(med("med-1", "Metformin", listOf(dose("08:00"), dose("20:00")))),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.size == 2 }
            val breakfast = state.groups[0]
            val dinner = state.groups[1]
            assertEquals(PatientMedicationGroupTitle.Default(DefaultCompartmentName.BREAKFAST), breakfast.title)
            assertEquals(PatientMedicationGroupTitle.Default(DefaultCompartmentName.DINNER), dinner.title)
            assertEquals(
                listOf(PatientMedicationGroupTitle.Default(DefaultCompartmentName.DINNER)),
                breakfast.entries.single().alsoAt,
            )
            assertEquals(
                listOf(PatientMedicationGroupTitle.Default(DefaultCompartmentName.BREAKFAST)),
                dinner.entries.single().alsoAt,
            )
            assertEquals(listOf(LocalTime.of(8, 0)), breakfast.times)
            assertEquals(listOf(LocalTime.of(20, 0)), dinner.times)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `two times in the same compartment are one row with both doses`() = runTest {
        patients.setPatient(patient())
        meds.setPatientMedications(
            testPatientId,
            listOf(med("med-1", "Split dose", listOf(dose("07:30", "1"), dose("09:00", "0.5")))),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            val entry = state.groups.single().entries.single()
            assertEquals(listOf(LocalTime.of(7, 30), LocalTime.of(9, 0)), entry.doses.map { it.time })
            assertEquals(listOf(BigDecimal("1"), BigDecimal("0.5")), entry.doses.map { it.quantity })
            assertTrue(entry.alsoAt.isEmpty())
            assertEquals(listOf(LocalTime.of(7, 30), LocalTime.of(9, 0)), state.groups.single().times)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `weekday schedules carry their days and a weekly flag for one day`() = runTest {
        patients.setPatient(patient())
        val monWedFri = WeekdayMask.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
        val sundays = WeekdayMask.of(DayOfWeek.SUNDAY)
        meds.setPatientMedications(
            testPatientId,
            listOf(
                med(
                    id = "med-1",
                    name = "Three days",
                    times = listOf(dose("08:00")),
                    scheduleType = ScheduleType.WEEKDAYS,
                    weekdays = monWedFri,
                ),
                med(
                    id = "med-2",
                    name = "Sundays",
                    times = listOf(dose("13:00")),
                    scheduleType = ScheduleType.WEEKDAYS,
                    weekdays = sundays,
                ),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.size == 2 }
            val threeDays = state.groups[0].entries.single()
            assertEquals(
                listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                threeDays.weekdays,
            )
            assertEquals(ScheduleType.WEEKDAYS, threeDays.scheduleType)
            assertFalse(threeDays.weekly)

            val weekly = state.groups[1].entries.single()
            assertEquals(listOf(DayOfWeek.SUNDAY), weekly.weekdays)
            assertTrue(weekly.weekly)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `medicines with no current regimen go in a final No schedule group`() = runTest {
        patients.setPatient(patient())
        val unscheduled = withRegimens(
            medication(id = "med-2", name = "Unscheduled"),
            regimens = emptyList(),
        )
        meds.setPatientMedications(
            testPatientId,
            listOf(unscheduled, med("med-1", "Scheduled", listOf(dose("08:00")))),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(2, state.groups.size)
            assertEquals(
                PatientMedicationGroupTitle.Default(DefaultCompartmentName.BREAKFAST),
                state.groups[0].title,
            )
            assertEquals(PatientMedicationGroupTitle.NoSchedule, state.groups.last().title)
            assertEquals(
                listOf("Unscheduled"),
                state.groups.last().entries.map { it.medication.name },
            )
            assertTrue(state.groups.last().times.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `saved organizer compartments replace the default titles and bounds`() = runTest {
        patients.setPatient(patient())
        organizers.set(
            testPatientId,
            PillOrganizer(
                patientId = testPatientId,
                days = 7,
                compartments = listOf(
                    OrganizerCompartment(starts = LocalTime.of(6, 0), label = "Dawn"),
                    OrganizerCompartment(starts = LocalTime.of(14, 0), label = null),
                ),
            ),
        )
        meds.setPatientMedications(
            testPatientId,
            listOf(
                med("med-1", "A", listOf(dose("06:30"))),
                med("med-2", "B", listOf(dose("15:00"))),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.size == 2 }
            assertEquals(
                listOf(
                    PatientMedicationGroupTitle.Custom("Dawn"),
                    PatientMedicationGroupTitle.Default(DefaultCompartmentName.EVENING),
                ),
                state.groups.map { it.title },
            )
            assertEquals(listOf("A"), state.groups[0].entries.map { it.medication.name })
            assertEquals(listOf("B"), state.groups[1].entries.map { it.medication.name })
            assertTrue(state.hasOrganizer)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `order defaults to by time and A to Z keeps the flat list unchanged`() = runTest {
        patients.setPatient(patient())
        meds.setPatientMedications(
            testPatientId,
            listOf(
                med("med-1", "Zeta", listOf(dose("08:00"))),
                med("med-2", "Alfa", listOf(dose("20:00"))),
            ),
        )
        val viewModel = viewModel()

        viewModel.uiState.test {
            val byTime = awaitWhere { it.loaded && it.groups.size == 2 }
            assertEquals(PatientMedicationsOrder.BY_TIME, byTime.order)
            val activeIds = byTime.active.map { it.medication.id.value }
            assertEquals(listOf("Alfa", "Zeta"), byTime.active.map { it.medication.name })

            viewModel.setOrder(PatientMedicationsOrder.A_TO_Z)
            val aToZ = awaitWhere { it.order == PatientMedicationsOrder.A_TO_Z }
            assertTrue(aToZ.groups.isEmpty())
            assertEquals(activeIds, aToZ.active.map { it.medication.id.value })
            assertEquals(listOf("Alfa", "Zeta"), aToZ.active.map { it.medication.name })

            viewModel.setOrder(PatientMedicationsOrder.BY_TIME)
            val back = awaitWhere { it.order == PatientMedicationsOrder.BY_TIME && it.groups.size == 2 }
            assertEquals(activeIds, back.active.map { it.medication.id.value })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a writer without an organizer sees the card with Set up`() = runTest {
        patients.setPatient(patient())

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            val card = state.organizerCard
            assertTrue(card.visible)
            assertFalse(card.setUp)
            assertTrue(card.canWrite)
            assertTrue(card.showSetUpButton)
            assertFalse(card.showFillButton)
            assertNull(card.filledThrough)
            assertFalse(state.hasOrganizer)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer with an organizer sees the card but no buttons`() = runTest {
        patients.setPatient(patient())
        circles.roleFlow.value = MemberRole.VIEWER
        organizerAt(
            OrganizerPreset.WEEK_4_A_DAY.organizer(testPatientId).copy(
                filledFrom = LocalDate.of(2026, 11, 16),
                filledThrough = LocalDate.of(2026, 11, 22),
            ),
        )
        val viewModel = viewModel()
        viewModel.uiState.test {
            val withOrganizer = awaitWhere { it.loaded && it.hasOrganizer }
            val card = withOrganizer.organizerCard
            assertTrue(card.visible)
            assertTrue(card.setUp)
            assertFalse(card.canWrite)
            assertFalse(card.showSetUpButton)
            assertFalse(card.showFillButton)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer without an organizer sees no card`() = runTest {
        patients.setPatient(patient())
        circles.roleFlow.value = MemberRole.VIEWER

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertFalse(state.organizerCard.visible)
            assertFalse(state.organizerCard.canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a filled week organizer shows its end date and Fill week`() = runTest {
        patients.setPatient(patient())
        organizerAt(
            OrganizerPreset.WEEK_4_A_DAY.organizer(testPatientId).copy(
                filledFrom = LocalDate.of(2026, 11, 16),
                filledThrough = LocalDate.of(2026, 11, 22),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.hasOrganizer }
            val card = state.organizerCard
            assertTrue(card.visible)
            assertTrue(card.setUp)
            assertTrue(card.canWrite)
            assertTrue(card.showFillButton)
            assertFalse(card.showSetUpButton)
            assertTrue(card.fillIsWeek)
            assertEquals(LocalDate.of(2026, 11, 22), card.filledThrough)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an unfilled month organizer shows no fill date and Fill`() = runTest {
        patients.setPatient(patient())
        organizerAt(OrganizerPreset.MONTH_31_DAYS.organizer(testPatientId))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.hasOrganizer }
            val card = state.organizerCard
            assertTrue(card.visible)
            assertTrue(card.setUp)
            assertTrue(card.showFillButton)
            assertNull(card.filledThrough)
            assertFalse(card.fillIsWeek)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `forms kept out of the organizer are flagged in the By time groups`() = runTest {
        patients.setPatient(patient())
        val pen = withRegimens(
            medication(id = "med-1", name = "Insulina").copy(
                form = MedicationForm.INJECTION,
                stockUnit = "unit",
            ),
            listOf(regimen(id = "reg-med-1", medicationId = "med-1", times = listOf(dose("22:00")))),
        )
        meds.setPatientMedications(testPatientId, listOf(pen))
        organizers.set(testPatientId, OrganizerPreset.WEEK_4_A_DAY.organizer(testPatientId))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            val group = state.groups.single()
            assertEquals(
                PatientMedicationGroupTitle.Default(DefaultCompartmentName.BEDTIME),
                group.title,
            )
            val entry = group.entries.single()
            assertFalse(entry.inOrganizer)
            assertTrue(state.hasOrganizer)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun organizerAt(organizer: PillOrganizer) {
        organizers.set(testPatientId, organizer)
    }
}