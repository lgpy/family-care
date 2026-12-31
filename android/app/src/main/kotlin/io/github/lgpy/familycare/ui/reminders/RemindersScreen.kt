package io.github.lgpy.familycare.ui.reminders

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.PushedScreenHeader
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.reminders.DoseReminderScheduler
import io.github.lgpy.familycare.feature.medications.reminders.ReminderContract
import io.github.lgpy.familycare.feature.medications.reminders.ReminderHealth
import io.github.lgpy.familycare.feature.medications.reminders.ReminderHealthChecker
import io.github.lgpy.familycare.feature.medications.reminders.ReminderProblem
import io.github.lgpy.familycare.feature.medications.reminders.rememberNotificationPermissionRequester
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** Which instructions to show (docs/build-plan.md §8). */
enum class PhoneBrand {
    HONOR,
    SAMSUNG,
    OTHER,
    ;

    companion object {
        fun detect(manufacturer: String): PhoneBrand {
            val name = manufacturer.lowercase()
            return when {
                name.contains("honor") || name.contains("huawei") -> HONOR
                name.contains("samsung") -> SAMSUNG
                else -> OTHER
            }
        }
    }
}

/**
 * More → Reminders: "Make reminders reliable" (docs/build-plan.md §8, D19).
 *
 * The app checks what Android lets it check. What is wrong comes first, one card
 * per problem with what it means for the family and a Fix button; what works is
 * a short ticked list. The steps only a person can do, which differ per phone
 * maker, are on [ReminderStepsScreen].
 *
 * Every settings intent is wrapped: when a vendor activity is missing or
 * disabled, the app falls back to the system app-details screen instead of
 * crashing.
 */
@Composable
fun RemindersScreen(
    onBack: () -> Unit,
    onOpenSteps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val checker = koinInject<ReminderHealthChecker>()
    val scheduler = koinInject<DoseReminderScheduler>()
    val scope = rememberCoroutineScope()

    var health by remember { mutableStateOf<ReminderHealth?>(null) }

    fun refresh(reschedule: Boolean = false) {
        scope.launch {
            if (reschedule) runCatching { scheduler.reschedule() }
            health = checker.check()
        }
    }

    LaunchedEffect(Unit) { refresh(reschedule = true) }
    // Fixes send the user to system settings; re-check when they come back.
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose {}
    }

    val requestNotifications = rememberNotificationPermissionRequester { refresh() }

    fun fix(problem: ReminderProblem) = when (problem) {
        ReminderProblem.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotifications()
        } else {
            openNotificationSettings(context)
        }

        ReminderProblem.CHANNEL -> openChannelSettings(context, ReminderContract.CHANNEL_ID)
        ReminderProblem.EXACT_ALARMS -> requestExactAlarms(context)
        ReminderProblem.BATTERY_OPTIMISATION -> requestIgnoreBatteryOptimisation(context)
        ReminderProblem.ALARMS -> refresh(reschedule = true)
        ReminderProblem.MISSED_DOSE_ALERTS ->
            openChannelSettings(context, ReminderContract.ALERT_CHANNEL_ID)
    }

    Column(modifier = modifier.fillMaxSize()) {
        PushedScreenHeader(title = stringResource(R.string.reminders_title), onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val current = health
            if (current == null) {
                Text(
                    text = stringResource(R.string.loading),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                if (current.problems.isNotEmpty()) {
                    SectionTitle(
                        pluralStringResource(
                            R.plurals.more_reminders_problems,
                            current.problems.size,
                            current.problems.size,
                        ),
                    )
                    current.problems.forEach { problem ->
                        ProblemCard(health = current, problem = problem, onFix = { fix(problem) })
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
                val working = workingLines(current)
                if (working.isNotEmpty()) {
                    SectionTitle(stringResource(R.string.reminders_working))
                    working.forEach { line -> WorkingRow(line) }
                }
            }

            StepsCard(onClick = onOpenSteps, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
}

/** Amber, not red: red means allergies only (design-system.md). */
@Composable
private fun ProblemCard(health: ReminderHealth, problem: ReminderProblem, onFix: () -> Unit) {
    val title = when (problem) {
        ReminderProblem.NOTIFICATIONS -> stringResource(R.string.reminders_problem_notifications)
        ReminderProblem.CHANNEL -> stringResource(R.string.reminders_problem_channel)
        ReminderProblem.EXACT_ALARMS -> stringResource(R.string.reminders_problem_exact)
        ReminderProblem.BATTERY_OPTIMISATION -> stringResource(R.string.reminders_problem_battery)
        ReminderProblem.ALARMS -> stringResource(
            R.string.reminders_problem_alarms,
            health.scheduledCount,
            health.plannedCount,
        )

        ReminderProblem.MISSED_DOSE_ALERTS -> stringResource(R.string.reminders_problem_missed)
    }
    val body = stringResource(
        when (problem) {
            ReminderProblem.NOTIFICATIONS -> R.string.reminders_problem_notifications_body
            ReminderProblem.CHANNEL -> R.string.reminders_problem_channel_body
            ReminderProblem.EXACT_ALARMS -> R.string.reminders_problem_exact_body
            ReminderProblem.BATTERY_OPTIMISATION -> R.string.reminders_problem_battery_body
            ReminderProblem.ALARMS -> R.string.reminders_problem_alarms_body
            ReminderProblem.MISSED_DOSE_ALERTS -> R.string.reminders_problem_missed_body
        },
    )
    val colors = FamilyCareTheme.colors
    val fixLabel = stringResource(R.string.reminders_fix)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.attentionContainer)
            .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = colors.onAttentionContainer,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onAttentionContainer,
            )
        }
        Button(
            onClick = onFix,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "$fixLabel: $title" },
        ) {
            Text(text = fixLabel)
        }
    }
}

/** What works, in the order the problems would be listed. */
@Composable
private fun workingLines(health: ReminderHealth): List<String> = buildList {
    // With notifications off nothing below them reaches anyone, so a tick beside
    // "missed-dose alerts are on" would mislead.
    if (health.notificationsAllowed) {
        if (health.channelEnabled) add(stringResource(R.string.reminders_ok_notifications))
        if (health.missedDoseAlertsOn) add(stringResource(R.string.reminders_ok_missed))
    }
    if (health.exactAlarmsAllowed) add(stringResource(R.string.reminders_ok_exact))
    if (health.batteryOptimisationIgnored) add(stringResource(R.string.reminders_ok_battery))
    if (health.alarmsInSync) {
        add(
            if (health.plannedCount == 0) {
                stringResource(R.string.reminders_none_planned)
            } else {
                pluralStringResource(
                    R.plurals.reminders_ok_alarms,
                    health.plannedCount,
                    health.plannedCount,
                )
            },
        )
        if (health.plannedCount > 0) health.nextAlarmAt?.let { add(nextReminderText(it)) }
    }
}

@Composable
private fun WorkingRow(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = FcIcons.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(text = text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun StepsCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainerLow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.reminders_steps_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.reminders_steps_body),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = FcIcons.ChevronRight,
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
        )
    }
}

/** "Next one: today at 20:00". */
@Composable
private fun nextReminderText(at: Instant): String {
    val locale = LocalConfiguration.current.locales[0]
    val local = at.atZone(ZoneId.systemDefault())
    val time = local.format(DateTimeFormatter.ofPattern("HH:mm"))
    val today = LocalDate.now()
    return when (val date = local.toLocalDate()) {
        today -> stringResource(R.string.reminders_next_today, time)
        today.plusDays(1) -> stringResource(R.string.reminders_next_tomorrow, time)
        else -> stringResource(
            R.string.reminders_next_day,
            date.format(
                DateTimeFormatter.ofPattern(
                    DateFormat.getBestDateTimePattern(locale, "EEEdMMM"),
                    locale,
                ),
            ),
            time,
        )
    }
}

/**
 * The steps Android gives no way to check, for this phone's maker: tick boxes
 * stored on this phone, and shortcuts to the settings they are about.
 */
@Composable
fun ReminderStepsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val brand = remember { PhoneBrand.detect(Build.MANUFACTURER.orEmpty()) }
    val checklist = remember { ReminderChecklist(context) }
    var done by remember { mutableStateOf(checklist.read()) }

    Column(modifier = modifier.fillMaxSize()) {
        PushedScreenHeader(title = stringResource(R.string.reminders_steps_title), onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.reminders_manual_hint),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            brand.steps().forEach { step ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = step.key in done,
                            role = Role.Checkbox,
                            onValueChange = { checked -> done = checklist.set(step, checked) },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = step.key in done, onCheckedChange = null)
                    Text(
                        text = stringResource(step.text),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            when (brand) {
                PhoneBrand.HONOR -> SettingsButton(R.string.reminders_open_startup_settings) {
                    openHonorStartup(context)
                }

                PhoneBrand.SAMSUNG -> SettingsButton(R.string.reminders_open_battery_settings) {
                    openSamsungBattery(context)
                }

                PhoneBrand.OTHER -> Unit
            }
            SettingsButton(R.string.reminders_open_app_details) { openAppDetails(context) }
        }
    }
}

@Composable
private fun SettingsButton(@StringRes label: Int, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text = stringResource(label))
    }
}

/** One step done by hand; [key] is what the phone stores, so it must not change. */
private enum class ManualStep(val key: String, @StringRes val text: Int) {
    LAUNCH("launch", R.string.reminders_manual_launch),
    BACKGROUND("background", R.string.reminders_manual_background),
    NEVER_SLEEPING("never_sleeping", R.string.reminders_manual_never_sleeping),
    UNUSED_APPS("unused_apps", R.string.reminders_manual_unused_apps),
    LOCK_SCREEN("lock_screen", R.string.reminders_manual_lockscreen),
}

private fun PhoneBrand.steps(): List<ManualStep> = when (this) {
    PhoneBrand.HONOR -> listOf(
        ManualStep.LAUNCH,
        ManualStep.BACKGROUND,
        ManualStep.LOCK_SCREEN,
    )

    PhoneBrand.SAMSUNG -> listOf(
        ManualStep.NEVER_SLEEPING,
        ManualStep.UNUSED_APPS,
        ManualStep.LOCK_SCREEN,
    )

    PhoneBrand.OTHER -> listOf(ManualStep.LOCK_SCREEN)
}

/** The manual checklist, stored on this phone only (no sync, no backup). */
private class ReminderChecklist(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** The keys of the ticked steps. */
    fun read(): Set<String> = preferences.all.filterValues { it == true }.keys.toSet()

    fun set(step: ManualStep, checked: Boolean): Set<String> {
        preferences.edit().putBoolean(step.key, checked).apply()
        return read()
    }

    private companion object {
        const val PREFERENCES_NAME = "reminder_setup_checklist"
    }
}

// --- Settings intents, every one with a safe fallback. -----------------------

private fun openChannelSettings(context: Context, channelId: String) = guarded(context) {
    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
}
private fun openNotificationSettings(context: Context) = guarded(context) {
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
}

private fun requestExactAlarms(context: Context) = guarded(context) {
    Intent(
        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
        Uri.parse("package:${context.packageName}"),
    )
}

private fun requestIgnoreBatteryOptimisation(context: Context) = guarded(context) {
    @Suppress("BatteryLife")
    Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
}

private fun openAppDetails(context: Context) = guarded(context) {
    Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"),
    )
}

/**
 * Honor/MagicOS startup manager. The component differs between MagicOS
 * versions; each candidate is tried, then the app-details screen. There is no
 * stable public API, which is why the manual checklist exists beside it.
 */
private fun openHonorStartup(context: Context) {
    val candidates = listOf(
        ComponentName(
            "com.hihonor.systemmanager",
            "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        ),
        ComponentName(
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        ),
    )
    for (component in candidates) {
        val started = runCatching {
            context.startActivity(Intent().setComponent(component))
        }.isSuccess
        if (started) return
    }
    openAppDetails(context)
}

/** Samsung One UI battery settings, with a system fallback. */
private fun openSamsungBattery(context: Context) {
    runCatching {
        context.startActivity(
            Intent().setComponent(
                ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.ui.battery.BatteryActivity",
                ),
            ),
        )
    }.onSuccess { return }
    runCatching {
        context.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
    }.onSuccess { return }
    openAppDetails(context)
}

private fun guarded(context: Context, build: () -> Intent) {
    runCatching { context.startActivity(build()) }
        .onFailure { openAppDetails(context) }
}
