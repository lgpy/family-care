package io.github.lgpy.familycare.feature.medications.dashboard

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy
import io.github.lgpy.familycare.core.domain.medication.PillColor
import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.core.domain.medication.PillShape
import io.github.lgpy.familycare.feature.medications.FakeCareCircleRepository
import io.github.lgpy.familycare.feature.medications.FakeDoseLogRepository
import io.github.lgpy.familycare.feature.medications.FakeMedicationRepository
import io.github.lgpy.familycare.feature.medications.FakePatientRepository
import io.github.lgpy.familycare.feature.medications.awaitWhere
import io.github.lgpy.familycare.feature.medications.data.GivenBy
import io.github.lgpy.familycare.feature.medications.domain.DoseState
import io.github.lgpy.familycare.feature.medications.entry
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.patient
import io.github.lgpy.familycare.feature.medications.regimen
import io.github.lgpy.familycare.feature.medications.slot
import io.github.lgpy.familycare.feature.medications.status
import io.github.lgpy.familycare.feature.medications.testPatientId
import io.github.lgpy.familycare.feature.medications.todayGroup
import io.github.lgpy.familycare.feature.medications.withRegimens
import java.time.LocalDateTime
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

/**
 * The "Doses today" card: the aggregate state, the one-tap confirm, the
 * double-confirmation warning, and the viewer's missing button.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DosesTodayViewModelTest {

    private lateinit var doses: FakeDoseLogRepository
    private lateinit var meds: FakeMedicationRepository
    private lateinit var circles: FakeCareCircleRepository
    private lateinit var patients: FakePatientRepository

    private val scheduled: LocalDateTime = LocalDateTime.of(2026, 11, 16, 8, 0)
    private val firstRegimen = regimen(id = "reg-1", medicationId = "med-1")
    private val secondRegimen = regimen(id = "reg-2", medicationId = "med-2")
    private val firstSlot = slot(firstRegimen, scheduled)
    private val secondSlot = slot(secondRegimen, scheduled)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        doses = FakeDoseLogRepository()
        meds = FakeMedicationRepository()
        circles = FakeCareCircleRepository()
        patients = FakePatientRepository()
        meds.activeFlow.value = listOf(
            withRegimens(medication(id = "med-1", name = "Metformin"), listOf(firstRegimen)),
            withRegimens(medication(id = "med-2", name = "Amlodipine"), listOf(secondRegimen)),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = DosesTodayViewModel(doses, meds, circles, patients)

    @Test
    fun `shows a patient's slot with its count and the derived state`() = runTest {
        doses.todayFlow.value = listOf(todayGroup(listOf(firstSlot, secondSlot)))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            val row = state.groups.single()
            assertEquals("Grandpa", row.patientName)
            assertEquals(2, row.doseCount)
            assertEquals(DoseGroupState.DUE, row.state)
            assertEquals(8, row.time.hour)
            assertTrue(state.canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `reports an empty circle so the card can offer Add patient`() = runTest {
        patients.patientsFlow.value = emptyList()

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && !it.hasPatients }
            assertTrue(state.groups.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `reports a patient even when no dose is due`() = runTest {
        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.hasPatients }
            assertTrue(state.groups.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `pill looks follow the dose order of the group`() = runTest {
        val metformin = PillLook(
            shape = PillShape.OBLONG,
            color = PillColor.WHITE,
            score = true,
        )
        val amlodipine = PillLook(
            shape = PillShape.ROUND,
            color = PillColor.YELLOW,
        )
        meds.activeFlow.value = listOf(
            withRegimens(
                medication(id = "med-1", name = "Metformin", pillLook = metformin),
                listOf(firstRegimen),
            ),
            withRegimens(
                medication(id = "med-2", name = "Amlodipine", pillLook = amlodipine),
                listOf(secondRegimen),
            ),
        )
        doses.todayFlow.value = listOf(todayGroup(listOf(firstSlot, secondSlot)))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(listOf(metformin, amlodipine), state.groups.single().pills)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `gives a whole group in one confirm call`() = runTest {
        doses.todayFlow.value = listOf(todayGroup(listOf(firstSlot, secondSlot)))
        val viewModel = viewModel()

        viewModel.uiState.test {
            awaitWhere { it.loaded && it.groups.isNotEmpty() }
            viewModel.give(testPatientId, scheduled)

            val call = doses.confirmations.single()
            assertEquals(2, call.group.slotCount)
            assertEquals(GivenBy.Me, call.givenBy)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `warns before confirming a group that already has an entry`() = runTest {
        val existing = entry(firstSlot, givenByUserId = "u2")
        doses.todayFlow.value = listOf(
            todayGroup(
                slots = listOf(firstSlot),
                statuses = listOf(status(firstSlot, DoseState.TAKEN, listOf(existing))),
            ),
        )
        val viewModel = viewModel()

        viewModel.uiState.test {
            awaitWhere { it.loaded && it.groups.isNotEmpty() }
            viewModel.give(testPatientId, scheduled)

            assertEquals("Mom", viewModel.uiState.value.warning?.givenBy?.name)
            assertTrue(viewModel.uiState.value.groups.single().hasConfirmation)
            assertEquals(0, doses.confirmations.size)

            viewModel.giveAnyway()
            assertEquals(1, doses.confirmations.size)
            assertNull(viewModel.uiState.value.warning)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer sees the rows without the button`() = runTest {
        circles.roleFlow.value = MemberRole.VIEWER
        doses.todayFlow.value = listOf(todayGroup(listOf(firstSlot)))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertFalse(state.canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `late groups the attention card lists are left out of the rail`() = runTest {
        val later = slot(firstRegimen, scheduled.plusHours(5))
        doses.todayFlow.value = listOf(
            todayGroup(listOf(firstSlot), listOf(status(firstSlot, DoseState.OVERDUE))),
            todayGroup(listOf(later), listOf(status(later, DoseState.UPCOMING))),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.size == 2 }
            assertEquals(listOf(scheduled.plusHours(5)), state.timelineGroups.map { it.scheduledLocal })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a time is all given only when nobody's dose at that time is still late`() = runTest {
        val given = status(firstSlot, DoseState.TAKEN, listOf(entry(firstSlot, givenByUserId = "u1")))
        val givenGroup = todayGroup(listOf(firstSlot), listOf(given))
        val lateGroup = todayGroup(listOf(firstSlot), listOf(status(firstSlot, DoseState.OVERDUE)))
        doses.todayFlow.value = listOf(givenGroup, lateGroup)

        viewModel().uiState.test {
            assertFalse(awaitWhere { it.loaded && it.groups.size == 2 }.allGivenAt(scheduled.toLocalTime()))
            doses.todayFlow.value = listOf(givenGroup)
            assertTrue(awaitWhere { it.groups.size == 1 }.allGivenAt(scheduled.toLocalTime()))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `medicines only someone else looks after are left out`() = runTest {
        patients.patientsFlow.value = listOf(
            patient().copy(reminderPolicy = ReminderPolicy.PRIMARY_ONLY, primaryCaregiverId = "u2"),
        )
        doses.todayFlow.value = listOf(
            todayGroup(listOf(firstSlot), listOf(status(firstSlot, DoseState.OVERDUE))),
            todayGroup(listOf(slot(firstRegimen, scheduled.plusHours(5)))),
        )

        viewModel().uiState.test {
            assertEquals(emptyList<DoseGroupUi>(), awaitWhere { it.loaded }.groups)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a shared time shows and gives only the medicines I look after`() = runTest {
        patients.patientsFlow.value = listOf(
            patient().copy(reminderPolicy = ReminderPolicy.PRIMARY_ONLY, primaryCaregiverId = "u2"),
        )
        meds.activeFlow.value = listOf(
            withRegimens(medication(id = "med-1", name = "Metformin"), listOf(firstRegimen)),
            withRegimens(
                medication(id = "med-2", name = "Amlodipine")
                    .copy(reminderPolicy = ReminderPolicy.ALL_CAREGIVERS),
                listOf(secondRegimen),
            ),
        )
        doses.todayFlow.value = listOf(todayGroup(listOf(firstSlot, secondSlot)))
        val viewModel = viewModel()

        viewModel.uiState.test {
            assertEquals(1, awaitWhere { it.groups.isNotEmpty() }.groups.single().doseCount)
            viewModel.give(testPatientId, scheduled)

            assertEquals(listOf(secondSlot), doses.confirmations.single().group.slots)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `no medications today means an empty card`() = runTest {
        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertTrue(state.groups.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a taken group reports the giver and the time`() = runTest {
        val existing = entry(
            firstSlot,
            actualAt = scheduled.atZone(firstRegimen.timeZone).toInstant().plusSeconds(4 * 60),
            givenByOther = true,
            givenByName = "Ana",
        )
        doses.todayFlow.value = listOf(
            todayGroup(
                slots = listOf(firstSlot),
                statuses = listOf(status(firstSlot, DoseState.TAKEN, listOf(existing))),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            val row = state.groups.single()
            assertEquals(DoseGroupState.TAKEN, row.state)
            assertEquals("Ana", row.givenBy?.name)
            assertEquals(8, row.at?.hour)
            assertEquals(4, row.at?.minute)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `give on a partly confirmed group confirms only the open slots without a warning`() = runTest {
        val thirdRegimen = regimen(id = "reg-3", medicationId = "med-3")
        val thirdSlot = slot(thirdRegimen, scheduled)
        doses.todayFlow.value = listOf(
            todayGroup(
                slots = listOf(firstSlot, secondSlot, thirdSlot),
                statuses = listOf(
                    status(firstSlot, DoseState.TAKEN, listOf(entry(firstSlot))),
                    status(secondSlot, DoseState.DUE),
                    status(thirdSlot, DoseState.DUE),
                ),
            ),
        )
        val viewModel = viewModel()

        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(2, state.groups.single().openCount)
            viewModel.give(testPatientId, scheduled)

            assertNull(viewModel.uiState.value.warning)
            assertEquals(listOf(secondSlot, thirdSlot), doses.confirmations.single().group.slots)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a skipped slot counts as confirmed, and a fully confirmed group warns then writes all`() = runTest {
        val skipped = entry(
            secondSlot,
            id = "e2",
            outcome = io.github.lgpy.familycare.feature.medications.domain.DoseOutcome.SKIPPED,
        )
        doses.todayFlow.value = listOf(
            todayGroup(
                slots = listOf(firstSlot, secondSlot),
                statuses = listOf(
                    status(firstSlot, DoseState.TAKEN, listOf(entry(firstSlot))),
                    status(secondSlot, DoseState.SKIPPED, listOf(skipped)),
                ),
            ),
        )
        val viewModel = viewModel()

        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(0, state.groups.single().openCount)
            viewModel.give(testPatientId, scheduled)
            assertTrue(viewModel.uiState.value.warning != null)
            assertEquals(0, doses.confirmations.size)

            viewModel.giveAnyway()
            assertEquals(2, doses.confirmations.single().group.slotCount)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
