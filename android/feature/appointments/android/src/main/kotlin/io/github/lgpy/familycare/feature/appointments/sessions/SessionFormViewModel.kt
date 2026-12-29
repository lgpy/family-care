package io.github.lgpy.familycare.feature.appointments.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.CoreResult
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.canWrite
import io.github.lgpy.familycare.core.domain.session.SessionRepository
import io.github.lgpy.familycare.core.domain.session.SessionSeries
import io.github.lgpy.familycare.core.domain.session.SessionTimetable
import io.github.lgpy.familycare.feature.appointments.form.PatientOption
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Sets up regular sessions, or changes their days and times from a date on
 * (D43). A change adds a timetable, so earlier sessions stay as they were.
 *
 * @param seriesId The sessions to change, or null to set up new ones.
 */
class SessionFormViewModel(
    private val seriesId: String?,
    private val sessionRepository: SessionRepository,
    patientRepository: PatientRepository,
    careCircleRepository: CareCircleRepository,
    private val zone: ZoneId = ZoneId.systemDefault(),
    now: () -> Instant = { Instant.now() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {

    private var stored: SessionSeries? = null

    private val _state = MutableStateFlow(
        now().atZone(zone).toLocalDate().let { today ->
            SessionFormUiState(isChange = seriesId != null, loaded = seriesId == null, today = today, from = today)
        },
    )
    val uiState: StateFlow<SessionFormUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            patientRepository.patients.collect { patients ->
                val options = patients.map { PatientOption(it.id.value, it.displayName) }
                _state.update { state ->
                    state.copy(
                        patients = options,
                        patientId = state.patientId ?: options.singleOrNull()?.id,
                    )
                }
            }
        }
        viewModelScope.launch {
            careCircleRepository.myRole.collect { role -> _state.update { it.copy(canWrite = role.canWrite) } }
        }
        if (seriesId != null) {
            viewModelScope.launch {
                val series = sessionRepository.plans.first().firstOrNull { it.series.id == seriesId }?.series
                stored = series
                _state.update { if (series == null) it.copy(loaded = true, missing = true) else it.filledFrom(series) }
            }
        }
    }

    fun onPatient(id: String) = _state.update { it.copy(patientId = id) }
    fun onName(value: String) = _state.update { it.copy(name = value) }
    fun onPlace(value: String) = _state.update { it.copy(place = value) }
    fun onFrom(value: LocalDate) = _state.update { it.copy(from = value) }

    fun onDayToggled(day: DayOfWeek) =
        _state.update { it.copy(days = if (day in it.days) it.days - day else it.days + day) }

    /** The one start time, or [day]'s own when times differ. */
    fun onTime(time: LocalTime, day: DayOfWeek? = null) = _state.update {
        if (day == null) it.copy(time = time) else it.copy(dayTimes = it.dayTimes + (day to time))
    }

    fun onTimePerDay(perDay: Boolean) = _state.update { it.copy(timePerDay = perDay) }

    fun onLength(longer: Boolean) = _state.update {
        val next = it.minutes + if (longer) LENGTH_STEP else -LENGTH_STEP
        it.copy(minutes = next.coerceIn(LENGTH_STEP, SessionSeries.MAX_MINUTES))
    }

    fun save() {
        val state = _state.value
        if (state.saving || !state.canSave) return
        val series = (
            stored ?: SessionSeries(
                id = newId(),
                patientId = PatientId(state.patientId ?: return),
                name = "",
                place = null,
                zone = zone,
                timetables = emptyList(),
            )
            ).copy(name = state.name.trim(), place = state.place.trim().ifEmpty { null })
            .withTimetable(state.timetable)

        _state.update { it.copy(saving = true, failed = false) }
        viewModelScope.launch {
            val saved = sessionRepository.save(series) is CoreResult.Success
            _state.update { it.copy(saving = false, saved = saved, failed = !saved) }
        }
    }

    private companion object {
        const val LENGTH_STEP = 15
    }
}

data class SessionFormUiState(
    val isChange: Boolean = false,
    val loaded: Boolean = false,
    /** The sessions to change are not on this phone. */
    val missing: Boolean = false,
    val canWrite: Boolean = false,
    val today: LocalDate = LocalDate.MIN,
    val patients: List<PatientOption> = emptyList(),
    val patientId: String? = null,
    val name: String = "",
    val days: Set<DayOfWeek> = emptySet(),
    val time: LocalTime = LocalTime.of(13, 0),
    val timePerDay: Boolean = false,
    /** Times chosen for single days; the others start at [time]. */
    val dayTimes: Map<DayOfWeek, LocalTime> = emptyMap(),
    val minutes: Int = 240,
    val from: LocalDate = LocalDate.MIN,
    val place: String = "",
    val saving: Boolean = false,
    val saved: Boolean = false,
    val failed: Boolean = false,
) {
    val nameTooLong: Boolean get() = name.trim().length > SessionSeries.MAX_NAME
    val placeTooLong: Boolean get() = place.trim().length > SessionSeries.MAX_PLACE

    val canSave: Boolean
        get() = canWrite && patientId != null && name.isNotBlank() && !nameTooLong && !placeTooLong && days.isNotEmpty()

    fun timeOn(day: DayOfWeek): LocalTime = if (timePerDay) dayTimes[day] ?: time else time

    val timetable: SessionTimetable
        get() = SessionTimetable(from, days.sorted().associateWith(::timeOn), minutes)

    /** The first session the form would create, or null while no day is chosen. */
    val firstSession: LocalDateTime?
        get() = (0L..6L).map { from.plusDays(it) }
            .firstOrNull { it.dayOfWeek in days }
            ?.let { it.atTime(timeOn(it.dayOfWeek)) }
}

private fun SessionFormUiState.filledFrom(series: SessionSeries): SessionFormUiState {
    val latest = series.latest
    // Stopped sessions have no days: whoever starts them again chooses the days, at the usual time.
    val times = series.lastRegular?.days?.values.orEmpty()
    return copy(
        loaded = true,
        patientId = series.patientId.value,
        name = series.name,
        place = series.place.orEmpty(),
        days = latest.days.keys,
        time = times.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: time,
        timePerDay = times.distinct().size > 1,
        dayTimes = latest.days,
        minutes = latest.minutes,
        // A change already planned for later is edited, not put before it.
        from = maxOf(today, latest.from),
    )
}
