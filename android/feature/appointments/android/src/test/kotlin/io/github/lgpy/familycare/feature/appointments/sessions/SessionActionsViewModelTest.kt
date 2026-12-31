package io.github.lgpy.familycare.feature.appointments.sessions

import io.github.lgpy.familycare.core.domain.session.SessionPlan
import io.github.lgpy.familycare.feature.appointments.FakeSessionRepository
import io.github.lgpy.familycare.feature.appointments.dialysis
import io.github.lgpy.familycare.feature.appointments.testNow
import io.github.lgpy.familycare.feature.appointments.testToday
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Moving, cancelling and adding a session. Today is Wednesday 18 November 2026. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionActionsViewModelTest {

    private lateinit var sessions: FakeSessionRepository
    private lateinit var viewModel: SessionActionsViewModel

    private val friday = testToday.plusDays(2)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        sessions = FakeSessionRepository(dialysis())
        viewModel = SessionActionsViewModel(sessions) { testNow }
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun onFriday() = sessions.single(friday)
    private val picker get() = viewModel.state.value.picker!!

    @Test
    fun `moving offers the day before to three days after`() {
        viewModel.startMove(onFriday())

        assertEquals((-1L..3L).map { friday.plusDays(it) }, picker.days)
        assertEquals(friday.atTime(13, 0), picker.target)
        assertFalse("nothing changed yet", picker.canConfirm)
    }

    @Test
    fun `days that are over are not offered`() {
        viewModel.startMove(sessions.single(testToday))

        assertEquals(testToday, picker.days.first())
    }

    @Test
    fun `a session is moved, and undo puts it back`() {
        viewModel.startMove(onFriday())
        viewModel.pickDay(friday.minusDays(1))
        viewModel.pickTime(LocalTime.of(8, 0))
        viewModel.confirm()

        assertNull(viewModel.state.value.picker)
        assertEquals(friday.minusDays(1).atTime(8, 0), onFriday().start)

        viewModel.undo(viewModel.state.value.notice!!)
        assertFalse(onFriday().isMoved)
    }

    @Test
    fun `undoing a second move goes back to the first`() {
        viewModel.startMove(onFriday())
        viewModel.pickDay(friday.plusDays(1))
        viewModel.confirm()
        viewModel.startMove(onFriday())
        viewModel.pickDay(friday.plusDays(2))
        viewModel.confirm()

        viewModel.undo(viewModel.state.value.notice!!)
        assertEquals(friday.plusDays(1), onFriday().date)
    }

    @Test
    fun `a day that already has a session is said to be double`() {
        viewModel.startMove(onFriday())
        assertFalse(picker.isDouble)

        viewModel.pickDay(friday.plusDays(3))
        assertTrue(picker.isDouble)
    }

    @Test
    fun `the times offered are the usual ones, common ones and the chosen one`() {
        viewModel.startMove(onFriday())
        viewModel.pickTime(LocalTime.of(10, 30))

        assertEquals(listOf("08:00", "10:30", "13:00", "18:00"), picker.times.map { it.toString() })
    }

    @Test
    fun `not happening can be undone from the message and from the menu`() {
        viewModel.openMenu(onFriday())
        viewModel.setCancelled(onFriday(), true)
        assertNull(viewModel.state.value.menu)
        assertTrue(onFriday().cancelled)

        viewModel.undo(viewModel.state.value.notice!!)
        assertFalse(onFriday().cancelled)

        viewModel.setCancelled(onFriday(), true)
        viewModel.setCancelled(onFriday(), false)
        assertFalse(onFriday().cancelled)
    }

    @Test
    fun `an extra session is added at the usual time, and undo removes it`() {
        viewModel.startExtra(dialysis().id)
        assertEquals(LocalDateTime.of(testToday.plusDays(1), LocalTime.of(13, 0)), picker.target)
        viewModel.confirm()

        val tomorrow = testToday.plusDays(1)
        assertTrue(sessions.on(tomorrow).single().extra)

        viewModel.undo(viewModel.state.value.notice!!)
        assertTrue(sessions.on(tomorrow).isEmpty())
    }

    @Test
    fun `stopping is offered from the day after the session, and never in the past`() {
        viewModel.startStop(onFriday())
        val stop = viewModel.state.value.stop!!
        assertNull(viewModel.state.value.menu)
        assertEquals(friday.plusDays(1), stop.from)
        assertEquals(friday, stop.last?.date)
        assertEquals(testToday, stop.today)

        viewModel.startStop(sessions.single(testToday.minusDays(5)))
        assertEquals(testToday, viewModel.state.value.stop!!.from)
    }

    @Test
    fun `sessions stop from the chosen day, and undo brings them back`() {
        viewModel.startStop(onFriday())
        viewModel.pickStopDay(friday)
        assertEquals(testToday, viewModel.state.value.stop!!.last?.date)
        viewModel.confirmStop()

        assertNull(viewModel.state.value.stop)
        assertEquals(1, sessions.on(testToday).size)
        assertTrue((0L..30L).all { sessions.on(friday.plusDays(it)).isEmpty() })

        val notice = viewModel.state.value.notice as SessionNotice.Stopped
        assertEquals(friday, notice.from)
        viewModel.undo(notice)
        assertEquals(dialysis(), sessions.plans.value.single().series)
    }

    @Test
    fun `a planned stop can be changed until its day, then stopping is no longer offered`() {
        assertTrue(viewModel.canStop(onFriday()))
        sessions.plans.value = listOf(SessionPlan(dialysis().stoppedFrom(friday.plusDays(3))))
        assertTrue(viewModel.canStop(onFriday()))
        viewModel.startStop(onFriday())
        assertEquals(friday.plusDays(3), viewModel.state.value.stop!!.from)

        sessions.plans.value = listOf(SessionPlan(dialysis().stoppedFrom(testToday)))
        assertFalse(viewModel.canStop(sessions.single(testToday.minusDays(2))))
    }

    @Test
    fun `an extra session after the stop is pointed out`() {
        viewModel.startExtra(dialysis().id)
        viewModel.pickDay(friday.plusDays(8))
        viewModel.confirm()

        viewModel.startStop(onFriday())
        assertTrue(viewModel.state.value.stop!!.someRemain)
        viewModel.pickStopDay(friday.plusDays(9))
        assertFalse(viewModel.state.value.stop!!.someRemain)
    }

    @Test
    fun `a refused stop says so and changes nothing`() {
        sessions.fail = true
        viewModel.startStop(onFriday())
        viewModel.confirmStop()

        assertEquals(SessionNotice.Failed, viewModel.state.value.notice)
        assertEquals(dialysis(), sessions.plans.value.single().series)
    }
    @Test
    fun `a refused write says so and changes nothing`() {
        sessions.fail = true
        viewModel.setCancelled(onFriday(), true)

        assertEquals(SessionNotice.Failed, viewModel.state.value.notice)
        assertFalse(onFriday().cancelled)
    }
}
