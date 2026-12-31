package io.github.lgpy.familycare.ui.activity

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.data.activity.ActivityEvent
import io.github.lgpy.familycare.core.domain.circle.CoreError
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.InitialAvatar
import io.github.lgpy.familycare.core.ui.components.PatientAvatar
import io.github.lgpy.familycare.core.ui.components.PushedScreenHeader
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.koin.compose.viewmodel.koinViewModel

/**
 * More → Activity (D30): what happened in the circle and the security events,
 * newest first, grouped by day. Owners only; the read needs a connection because
 * the audit log is not synced. Pulling down reads it again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ActivityViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val someone = stringResource(R.string.activity_someone)
    val zone = remember { ZoneId.systemDefault() }
    // Rows without a title are bookkeeping; a day with nothing visible left gets
    // no heading either.
    val days = remember(uiState.events, someone, zone) {
        activityDays(foldNewMedicines(uiState.events), zone).mapNotNull { day ->
            val rows = day.events.mapNotNull { event ->
                activityTitle(event, someone)?.let { title -> event to title }
            }
            if (rows.isEmpty()) null else day.date to rows
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        PushedScreenHeader(title = stringResource(R.string.activity_title), onBack = onBack)
        PullToRefreshBox(
            isRefreshing = uiState.refreshing || (uiState.loading && uiState.events.isEmpty()),
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            ) {
                uiState.error?.let { error ->
                    item(key = "error") {
                        Text(
                            text = stringResource(error.messageRes()),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
                if (uiState.events.isEmpty() && !uiState.loading && uiState.error == null) {
                    item(key = "empty") {
                        Text(
                            text = stringResource(R.string.activity_empty),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
                days.forEach { (date, rows) ->
                    item(key = date.toString()) {
                        Text(
                            text = dayTitle(date),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .padding(top = 16.dp, bottom = 4.dp)
                                .semantics { heading() },
                        )
                    }
                    items(rows, key = { it.first.id }) { (event, title) ->
                        ActivityRow(event = event, title = title, someone = someone, zone = zone)
                    }
                }
                if (uiState.events.isNotEmpty() && !uiState.endReached) {
                    item(key = "load-more") {
                        TextButton(
                            onClick = viewModel::loadMore,
                            enabled = !uiState.loading,
                        ) {
                            Text(text = stringResource(R.string.activity_load_more))
                        }
                    }
                }
            }
        }
    }
}

/** When, whose picture, what happened, and "Alice Moreira · by Rita". */
@Composable
private fun ActivityRow(
    event: ActivityEvent,
    title: ActivityTitle,
    someone: String,
    zone: ZoneId,
) {
    val actor = event.actorName.orPlaceholder(someone)
    val patientId = event.patientId
    val scheme = MaterialTheme.colorScheme
    val time = remember(event.occurredAt, zone) {
        Instant.ofEpochMilli(event.occurredAt.toEpochMilliseconds())
            .atZone(zone)
            .format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = time,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (patientId != null) {
            PatientAvatar(
                patientId = PatientId(patientId),
                name = event.patientName.orPlaceholder(someone),
                size = 32.dp,
            )
        } else {
            InitialAvatar(name = actor, color = scheme.secondary, size = 32.dp)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title.thing
                    ?.let { thing -> stringResource(title.template, stringResource(thing)) }
                    ?: stringResource(title.template, *title.args.toTypedArray()),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = if (patientId != null) {
                    stringResource(
                        R.string.activity_for_by,
                        event.patientName.orPlaceholder(someone),
                        actor,
                    )
                } else {
                    actor
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

/** "Today", "Yesterday", otherwise "Mon 28 Dec". */
@Composable
private fun dayTitle(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    val today = LocalDate.now()
    return when (date) {
        today -> stringResource(R.string.patient_history_today)
        today.minusDays(1) -> stringResource(R.string.patient_history_yesterday)
        else -> remember(date, locale) {
            date.format(
                DateTimeFormatter.ofPattern(
                    DateFormat.getBestDateTimePattern(locale, "EEEdMMM"),
                    locale,
                ),
            )
        }
    }
}

/** The message for an error the feed can report. */
private fun CoreError.messageRes(): Int = when (this) {
    CoreError.Offline -> R.string.activity_offline
    CoreError.NotAllowed -> R.string.activity_not_allowed
    CoreError.NoCircle -> R.string.activity_not_allowed
    else -> R.string.activity_error
}
