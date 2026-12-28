package io.github.lgpy.familycare.feature.medications.dashboard

import app.cash.turbine.test
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy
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
import java.time.LocalDate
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
 * The "Needs attention" card: only overdue/missed groups, the one-tap confirm
 * and the viewer's missing button.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NeedsAttentionViewModelTest {

    private lateinit var doses: FakeDoseLogRepository
    private lateinit var meds: FakeMedicationRepository
    private lateinit var circles: FakeCareCircleRepository
    private val patients = FakePatientRepository()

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
        meds.activeFlow.value = listOf(
            withRegimens(medication(id = "med-1", name = "Metformin"), listOf(firstRegimen)),
            withRegimens(medication(id = "med-2", name = "Amlodipine"), listOf(secondRegimen)),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = NeedsAttentionViewModel(doses, meds, circles, patients)

    private fun group(state: DoseState, slots: List<io.github.lgpy.familycare.feature.medications.domain.DoseSlot>) =
        todayGroup(
            slots = slots,
            statuses = slots.map { status(it, state) },
        )

    @Test
    fun `shows overdue and missed groups but not due ones`() = runTest {
        doses.todayFlow.value = listOf(
            group(DoseState.OVERDUE, listOf(firstSlot, secondSlot)),
            group(DoseState.MISSED, listOf(firstSlot)).copy(
                group = io.github.lgpy.familycare.feature.medications.domain.TimeSlotGroup(
                    patientId = testPatientId,
                    scheduledLocal = scheduled.plusHours(8),
                    slots = listOf(
                        io.github.lgpy.familycare.feature.medications.domain.DoseSlot(
                            regimenId = firstRegimen.id,
                            medicationId = firstRegimen.medicationId,
                            scheduledLocal = scheduled.plusHours(8),
                            instant = scheduled.plusHours(8)
                                .atZone(firstRegimen.timeZone)
                                .toInstant(),
                            quantity = java.math.BigDecimal.ONE,
                        ),
                    ),
                ),
            ),
            group(DoseState.DUE, listOf(secondSlot)),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(2, state.groups.size)
            assertTrue(state.groups.all { it.state == DoseGroupState.OVERDUE || it.state == DoseGroupState.MISSED })
            assertEquals(DoseGroupState.OVERDUE, state.groups.first().state)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `medicines only someone else looks after are not on the card`() = runTest {
        patients.patientsFlow.value = listOf(
            patient().copy(reminderPolicy = ReminderPolicy.PRIMARY_ONLY, primaryCaregiverId = "u2"),
        )
        val yesterday = slot(firstRegimen, scheduled.minusDays(1))
        doses.todayFlow.value = listOf(group(DoseState.OVERDUE, listOf(firstSlot, secondSlot)))
        doses.recentFlow.value = listOf(group(DoseState.MISSED, listOf(yesterday)))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertTrue(state.groups.isEmpty())
            assertTrue(state.missedEarlier.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `confirming an overdue group writes one entry per slot`() = runTest {
        doses.todayFlow.value = listOf(group(DoseState.OVERDUE, listOf(firstSlot, secondSlot)))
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
    fun `a confirmed slot is not shown as needing attention`() = runTest {
        val existing = entry(firstSlot, givenByUserId = "u2")
        doses.todayFlow.value = listOf(
            todayGroup(
                slots = listOf(firstSlot),
                statuses = listOf(status(firstSlot, DoseState.TAKEN, listOf(existing))),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertTrue(state.groups.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a viewer sees the rows without the button`() = runTest {
        circles.roleFlow.value = MemberRole.VIEWER
        doses.todayFlow.value = listOf(group(DoseState.OVERDUE, listOf(firstSlot)))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertFalse(state.canWrite)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a sync confirmation between tap and save is not double-logged`() = runTest {
        doses.todayFlow.value = listOf(group(DoseState.OVERDUE, listOf(firstSlot)))
        val viewModel = viewModel()

        viewModel.uiState.test {
            awaitWhere { it.loaded && it.groups.isNotEmpty() }
            // Simulate the row already carrying a confirmation.
            val existing = entry(firstSlot, givenByUserId = "u2")
            doses.todayFlow.value = listOf(
                todayGroup(
                    slots = listOf(firstSlot),
                    statuses = listOf(status(firstSlot, DoseState.TAKEN, listOf(existing))),
                ),
            )
            awaitWhere { it.groups.isEmpty() }

            viewModel.give(testPatientId, scheduled)
            assertEquals(0, doses.confirmations.size)
            assertNull(viewModel.uiState.value.warning?.givenBy)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `counts the missed groups of earlier days, not their confirmed ones`() = runTest {
        val yesterday = scheduled.minusDays(1)
        val missedSlot = slot(firstRegimen, yesterday)
        val takenSlot = slot(firstRegimen, yesterday.plusHours(5))
        doses.recentFlow.value = listOf(
            todayGroup(slots = listOf(missedSlot), statuses = listOf(status(missedSlot, DoseState.MISSED))),
            todayGroup(
                slots = listOf(takenSlot),
                statuses = listOf(status(takenSlot, DoseState.TAKEN, listOf(entry(takenSlot)))),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.missedEarlier.isNotEmpty() }
            assertEquals(1, state.missedEarlier.size)
            assertTrue(state.groups.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an overdue group of yesterday stays in the overdue rows until it turns missed`() = runTest {
        val late = LocalDateTime.of(2026, 11, 15, 23, 0)
        val lateSlot = slot(firstRegimen, late)
        // 00:15: late, not yet missed.
        doses.recentFlow.value = listOf(
            todayGroup(slots = listOf(lateSlot), statuses = listOf(status(lateSlot, DoseState.OVERDUE))),
        )

        val viewModel = viewModel()
        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(late, state.groups.single().scheduledLocal)
            assertTrue(state.missedEarlier.isEmpty())

            viewModel.give(testPatientId, late)
            assertEquals(1, doses.confirmations.single().group.slotCount)

            // 01:05: now missed, counted by the summary row instead.
            doses.recentFlow.value = listOf(
                todayGroup(slots = listOf(lateSlot), statuses = listOf(status(lateSlot, DoseState.MISSED))),
            )
            val later = awaitWhere { it.groups.isEmpty() }
            assertEquals(1, later.missedEarlier.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `give on a partly confirmed group confirms only the open slots without a warning`() = runTest {
        val thirdRegimen = regimen(id = "reg-3", medicationId = "med-3")
        val thirdSlot = slot(thirdRegimen, scheduled)
        val taken = entry(firstSlot)
        val slots = listOf(firstSlot, secondSlot, thirdSlot)
        doses.todayFlow.value = listOf(
            todayGroup(
                slots = slots,
                statuses = listOf(
                    status(firstSlot, DoseState.TAKEN, listOf(taken)),
                    status(secondSlot, DoseState.OVERDUE),
                    status(thirdSlot, DoseState.OVERDUE),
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

    private val yesterday: LocalDateTime = LocalDateTime.of(2026, 11, 15, 23, 0)

    @Test
    fun `an earlier-day group whose only slot is due is in the rows and give keeps its time`() = runTest {
        val lateSlot = slot(firstRegimen, yesterday)
        doses.recentFlow.value = listOf(
            todayGroup(slots = listOf(lateSlot), statuses = listOf(status(lateSlot, DoseState.DUE))),
        )
        val viewModel = viewModel()

        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(yesterday, state.groups.single().scheduledLocal)
            assertEquals(DoseGroupState.DUE, state.groups.single().state)

            viewModel.give(testPatientId, yesterday)
            val call = doses.confirmations.single()
            assertEquals(listOf(lateSlot), call.group.slots)
            assertEquals(yesterday, call.group.scheduledLocal)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an earlier-day group with one slot confirmed and one due confirms only the open slot`() = runTest {
        val lateFirst = slot(firstRegimen, yesterday)
        val lateSecond = slot(secondRegimen, yesterday)
        doses.recentFlow.value = listOf(
            todayGroup(
                slots = listOf(lateFirst, lateSecond),
                statuses = listOf(
                    status(lateFirst, DoseState.TAKEN, listOf(entry(lateFirst))),
                    status(lateSecond, DoseState.DUE),
                ),
            ),
        )
        val viewModel = viewModel()

        viewModel.uiState.test {
            val state = awaitWhere { it.loaded && it.groups.isNotEmpty() }
            assertEquals(1, state.groups.single().openCount)
            viewModel.give(testPatientId, yesterday)

            assertNull(viewModel.uiState.value.warning)
            assertEquals(listOf(lateSecond), doses.confirmations.single().group.slots)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an earlier-day group with a missed slot is not a row but is counted as missed earlier`() = runTest {
        val dueSlot = slot(firstRegimen, yesterday)
        val missedSlot = slot(secondRegimen, yesterday)
        doses.recentFlow.value = listOf(
            todayGroup(
                slots = listOf(dueSlot, missedSlot),
                statuses = listOf(status(dueSlot, DoseState.DUE), status(missedSlot, DoseState.MISSED)),
            ),
        )

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.missedEarlier.isNotEmpty() }
            assertEquals(1, state.missedEarlier.size)
            assertTrue(state.groups.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a group of today that is only due is still not a row`() = runTest {
        doses.todayFlow.value = listOf(group(DoseState.DUE, listOf(firstSlot)))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded }
            assertTrue(state.groups.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `only rows from the earlier-days source carry the earlier-day flag`() = runTest {
        val lateSlot = slot(firstRegimen, yesterday)
        doses.recentFlow.value = listOf(
            todayGroup(slots = listOf(lateSlot), statuses = listOf(status(lateSlot, DoseState.DUE))),
        )
        doses.todayFlow.value = listOf(group(DoseState.OVERDUE, listOf(secondSlot)))

        viewModel().uiState.test {
            val state = awaitWhere { it.loaded && it.groups.size == 2 }
            assertTrue(state.groups.single { it.scheduledLocal == yesterday }.fromEarlierDay)
            assertFalse(state.groups.single { it.scheduledLocal == scheduled }.fromEarlierDay)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a review stays on the card from its day until someone chooses`() = runTest {
        val today = LocalDate.of(2026, 11, 16)
        fun withReview(on: LocalDate?) = listOf(
            withRegimens(medication(id = "med-1", name = "Metformin").copy(reviewOn = on), listOf(firstRegimen)),
        )
        meds.activeFlow.value = withReview(today.minusDays(2))

        NeedsAttentionViewModel(doses, meds, circles, patients, today = { today }).uiState.test {
            val state = awaitWhere { it.reviews.isNotEmpty() }
            assertEquals("Metformin 500 mg", state.reviews.single().medicine)

            meds.activeFlow.value = withReview(today.plusDays(1))
            assertTrue(awaitWhere { it.reviews.isEmpty() }.reviews.isEmpty())

            meds.activeFlow.value = withReview(today)
            awaitWhere { it.reviews.isNotEmpty() }
            circles.roleFlow.value = MemberRole.VIEWER
            awaitWhere { it.reviews.isEmpty() }
            cancelAndIgnoreRemainingEvents()
        }
    }
}