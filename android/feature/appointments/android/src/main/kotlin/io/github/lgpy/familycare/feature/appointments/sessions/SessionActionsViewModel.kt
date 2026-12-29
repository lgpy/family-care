package io.github.lgpy.familycare.feature.appointments.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CoreResult
import io.github.lgpy.familycare.core.domain.session.Session
import io.github.lgpy.familycare.core.domain.session.SessionPlan
import io.github.lgpy.familycare.core.domain.session.SessionRepository
import io.github.lgpy.familycare.core.domain.session.SessionSeries
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What a person can do with one session, wherever it is listed: move it, say it
 * is not happening, add an extra one, or stop them all (D43). Every action can be undone.
 */
class SessionActionsViewModel(
    private val sessionRepository: SessionRepository,
    private val clock: () -> Instant = { Instant.now() },
) : ViewModel() {

    private val _state = MutableStateFlow(SessionActionsState())
    val state: StateFlow<SessionActionsState> = _state.asStateFlow()

    fun openMenu(session: Session) = _state.update { it.copy(menu = session) }

    /** Closes the menu and the panels without saving. */
    fun close() = _state.update { it.copy(menu = null, picker = null, stop = null) }

    fun startMove(session: Session) = openPicker(session.series.id) { plan ->
        val today = today(plan)
        val nearby = (-1L..3L).map { session.date.plusDays(it) }
        SessionPicker(
            plan = plan,
            session = session,
            // A session that is over can still be corrected to the day it really was.
            days = if (session.date.isBefore(today)) nearby else nearby.filterNot { it.isBefore(today) },
            day = session.date,
            time = session.start.toLocalTime(),
        )
    }

    fun startExtra(seriesId: String) = openPicker(seriesId) { plan ->
        val today = today(plan)
        val usual = plan.series.lastRegular?.days?.values?.minOrNull() ?: DEFAULT_TIMES.first()
        SessionPicker(
            plan = plan,
            session = null,
            days = (0L..4L).map { today.plusDays(it) },
            day = today.plusDays(1),
            time = usual,
        )
    }

    private fun openPicker(seriesId: String, build: (SessionPlan) -> SessionPicker) {
        viewModelScope.launch {
            val plan = sessionRepository.plans.first().firstOrNull { it.series.id == seriesId }
            _state.update { it.copy(menu = null, picker = plan?.let(build), notice = null) }
        }
    }

    private fun today(plan: SessionPlan): LocalDate = clock().atZone(plan.series.zone).toLocalDate()

    fun pickDay(day: LocalDate) = updatePicker { it.copy(day = day) }
    fun pickTime(time: LocalTime) = updatePicker { it.copy(time = time) }
    fun showCalendar() = updatePicker { it.copy(calendar = true) }

    private fun updatePicker(change: (SessionPicker) -> SessionPicker) =
        _state.update { it.copy(picker = it.picker?.let(change)) }

    /** Moves the session, or adds the extra one. */
    fun confirm() {
        val picker = _state.value.picker ?: return
        if (picker.saving || !picker.canConfirm) return
        updatePicker { it.copy(saving = true) }
        viewModelScope.launch {
            val session = picker.session
            val notice = if (session == null) {
                when (val added = sessionRepository.addExtra(picker.plan.series, picker.target)) {
                    is CoreResult.Success -> SessionNotice.ExtraAdded(added.value)
                    is CoreResult.Failure -> SessionNotice.Failed
                }
            } else {
                sessionRepository.move(session, picker.target).notice(SessionNotice.Moved(session))
            }
            _state.update { it.copy(picker = null, notice = notice) }
        }
    }

    fun setCancelled(session: Session, cancelled: Boolean) {
        _state.update { it.copy(menu = null, notice = null) }
        viewModelScope.launch {
            val done = if (cancelled) SessionNotice.Cancelled(session) else SessionNotice.Restored(session)
            val notice = sessionRepository.setCancelled(session, cancelled).notice(done)
            _state.update { it.copy(notice = notice) }
        }
    }

    /** Whether [session] belongs to regular sessions that can still be stopped. */
    fun canStop(session: Session): Boolean =
        session.series.runsAfter(clock().atZone(session.series.zone).toLocalDate())

    /** Opens the panel that stops every session of [session]'s series from a date. */
    fun startStop(session: Session) {
        viewModelScope.launch {
            val plan = sessionRepository.plans.first().firstOrNull { it.series.id == session.series.id }
            val stop = plan?.let {
                val today = today(it)
                SessionStop(it, session, today, it.series.stopsFrom ?: maxOf(today, session.date.plusDays(1)))
            }
            _state.update { it.copy(menu = null, stop = stop, notice = null) }
        }
    }

    fun pickStopDay(day: LocalDate) = _state.update { it.copy(stop = it.stop?.copy(from = day)) }

    fun confirmStop() {
        val stop = _state.value.stop ?: return
        if (stop.saving) return
        _state.update { it.copy(stop = stop.copy(saving = true)) }
        viewModelScope.launch {
            val notice = sessionRepository.save(stop.stopped.series)
                .notice(SessionNotice.Stopped(stop.plan.series, stop.from))
            _state.update { it.copy(stop = null, notice = notice) }
        }
    }
    /** Takes back what [notice] reported. */
    fun undo(notice: SessionNotice) {
        viewModelScope.launch {
            val result = when (notice) {
                is SessionNotice.Moved -> sessionRepository.move(notice.before, notice.before.start)
                is SessionNotice.Cancelled -> sessionRepository.setCancelled(notice.before, false)
                is SessionNotice.Restored -> sessionRepository.setCancelled(notice.before, true)
                is SessionNotice.ExtraAdded -> sessionRepository.setCancelled(notice.session, true)
                is SessionNotice.Stopped -> sessionRepository.save(notice.before)
                SessionNotice.Failed -> return@launch
            }
            if (result is CoreResult.Failure) _state.update { it.copy(notice = SessionNotice.Failed) }
        }
    }

    /** The message was shown; a newer one stays. */
    fun noticeShown(notice: SessionNotice) =
        _state.update { if (it.notice == notice) it.copy(notice = null) else it }

    private fun CoreResult<Unit>.notice(done: SessionNotice): SessionNotice =
        if (this is CoreResult.Success) done else SessionNotice.Failed

    internal companion object {
        /** Offered beside the times these sessions already use. */
        val DEFAULT_TIMES: List<LocalTime> = listOf(LocalTime.of(8, 0), LocalTime.of(13, 0), LocalTime.of(18, 0))
    }
}

data class SessionActionsState(
    /** The session whose actions are open. */
    val menu: Session? = null,
    /** The panel that chooses a day and a time. */
    val picker: SessionPicker? = null,
    /** The panel that stops regular sessions. */
    val stop: SessionStop? = null,
    val notice: SessionNotice? = null,
)

/** Choosing the day and time of a moved session, or of an extra one when [session] is null. */
data class SessionPicker(
    val plan: SessionPlan,
    val session: Session?,
    /** The nearby days offered as buttons. */
    val days: List<LocalDate>,
    val day: LocalDate,
    val time: LocalTime,
    val calendar: Boolean = false,
    val saving: Boolean = false,
) {
    val target: LocalDateTime get() = day.atTime(time)

    val canConfirm: Boolean get() = target != session?.start

    /** The times offered as buttons: the ones already used, common ones and the chosen one. */
    val times: List<LocalTime>
        get() = (plan.series.lastRegular?.days?.values.orEmpty() + SessionActionsViewModel.DEFAULT_TIMES + time).distinct().sorted()

    /** The days from [from] to [to] with another session that is happening. */
    fun busyDays(from: LocalDate, to: LocalDate): Set<LocalDate> = plan.sessions(from, to)
        .filter { !it.cancelled && it.id != session?.id }
        .map { it.date }
        .toSet()

    /** Whether the chosen day already has another session. */
    val isDouble: Boolean get() = busyDays(day, day).isNotEmpty()
}

/** Stopping regular sessions: none are planned from [from] on. */
data class SessionStop(
    val plan: SessionPlan,
    /** The session it was opened from. */
    val session: Session,
    val today: LocalDate,
    val from: LocalDate,
    val saving: Boolean = false,
) {
    /** The plan as it would be saved. */
    val stopped: SessionPlan = plan.copy(series = plan.series.stoppedFrom(from))

    /** The last session that would still happen. */
    val last: Session? = stopped.lastSession()

    /** Whether an extra or moved session is still planned after the stop. */
    val someRemain: Boolean get() = last?.date?.isBefore(from) == false
}
/** What just happened, with what is needed to undo it. */
sealed interface SessionNotice {
    data class Moved(val before: Session) : SessionNotice
    data class Cancelled(val before: Session) : SessionNotice
    data class Restored(val before: Session) : SessionNotice
    data class ExtraAdded(val session: Session) : SessionNotice
    data class Stopped(val before: SessionSeries, val from: LocalDate) : SessionNotice
    data object Failed : SessionNotice
}
