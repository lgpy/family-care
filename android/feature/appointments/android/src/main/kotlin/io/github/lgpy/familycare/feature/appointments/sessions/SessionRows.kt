package io.github.lgpy.familycare.feature.appointments.sessions

import android.icu.text.ListFormatter
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.session.Session
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PatientAvatar
import io.github.lgpy.familycare.core.ui.components.inlineIconSize
import io.github.lgpy.familycare.feature.appointments.ui.PreparationChip
import io.github.lgpy.familycare.feature.appointments.ui.PreparationTagChip
import io.github.lgpy.familycare.feature.appointments.ui.RowIconTile
import io.github.lgpy.familycare.feature.appointments.ui.formatAppointmentTime
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One session in a list, laid out like an appointment. [onClick] null means it cannot be changed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionLine(
    entry: SessionEntry,
    showPatient: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val session = entry.session
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RowIconTile(FcIcons.Repeat)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = session.series.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                textDecoration = if (session.cancelled) TextDecoration.LineThrough else null,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MetaText(sessionHours(session), FcIcons.Schedule)
                if (showPatient) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PatientAvatar(patientId = session.series.patientId, name = entry.patientName, size = 18.dp)
                        MetaText(entry.patientName)
                    }
                }
            }
            session.series.place?.let { MetaText(it, FcIcons.LocationOn) }
            sessionStatus(session)?.let { SessionStatusChip(it) }
        }
    }
}

@Composable
private fun MetaText(text: String, icon: ImageVector? = null) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodySmall
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        icon?.let { Icon(it, contentDescription = null, tint = color, modifier = Modifier.size(inlineIconSize(style))) }
        Text(text = text, style = style, color = color)
    }
}

/** What is unusual about a session, in the amber used for things to notice. */
@Composable
fun SessionStatusChip(text: String) =
    PreparationTagChip(PreparationChip(text = text, icon = FcIcons.Repeat, attention = true))

/** "Moved from Friday, 13:00", "Not happening", "Extra session", or null when it is as planned. */
@Composable
fun sessionStatus(session: Session): String? = when {
    session.cancelled -> stringResource(R.string.sessions_not_happening)
    session.isMoved && session.original.toLocalDate() == session.date ->
        stringResource(R.string.sessions_moved_from_time, formatAppointmentTime(session.original.toLocalTime()))

    session.isMoved -> stringResource(
        R.string.sessions_moved_from_day,
        movedFromDay(session, currentLocale()),
        formatAppointmentTime(session.original.toLocalTime()),
    )

    session.extra -> stringResource(R.string.sessions_extra)
    else -> null
}

/** The weekday alone while it can only mean one day, the date otherwise. */
internal fun movedFromDay(session: Session, locale: Locale): String {
    val original = session.original.toLocalDate()
    return if (kotlin.math.abs(ChronoUnit.DAYS.between(original, session.date)) < DAYS_IN_WEEK) {
        original.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
    } else {
        original.format(DateTimeFormatter.ofPattern("EEE d MMM", locale))
    }
}

/** "13:00 to about 17:00". */
@Composable
fun sessionHours(session: Session): String = hours(session.start, session.endLocal())

@Composable
internal fun hours(start: LocalDateTime, end: LocalDateTime): String = stringResource(
    R.string.sessions_hours,
    formatAppointmentTime(start.toLocalTime()),
    formatAppointmentTime(end.toLocalTime()),
)

/** "Every Monday, Wednesday and Friday". */
@Composable
fun everyDays(days: Collection<DayOfWeek>): String =
    stringResource(R.string.sessions_every, joinedWeekdays(days, currentLocale()))

internal fun joinedWeekdays(days: Collection<DayOfWeek>, locale: Locale): String =
    ListFormatter.getInstance(locale).format(days.sorted().map { it.getDisplayName(TextStyle.FULL, locale) })

/** "Friday, 1 January", or "Friday, 1 January 2027" [withYear]. */
@Composable
internal fun fullDay(date: LocalDate, withYear: Boolean = false): String {
    val locale = currentLocale()
    return remember(date, locale, withYear) {
        date.formatted(if (withYear) FULL_DAY + "y" else FULL_DAY, locale)
    }
}

/** This date with the parts named in [skeleton], in the order [locale] writes them. */
internal fun LocalDate.formatted(skeleton: String, locale: Locale): String =
    format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))

/** "Friday, 1 January, 13:00". */
@Composable
internal fun fullDayTime(at: LocalDateTime): String =
    stringResource(R.string.appointments_card_when, fullDay(at.toLocalDate()), formatAppointmentTime(at.toLocalTime()))

@Composable
internal fun currentLocale(): Locale = LocalConfiguration.current.locales[0]

private const val FULL_DAY = "EEEEdMMMM"
private const val DAYS_IN_WEEK = 7
