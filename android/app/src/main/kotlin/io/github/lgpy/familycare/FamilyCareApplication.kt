package io.github.lgpy.familycare

import android.app.Application
import io.github.lgpy.familycare.core.data.backend.BackendConfig
import io.github.lgpy.familycare.core.data.backend.BackendSettings
import io.github.lgpy.familycare.core.data.sync.SyncService
import io.github.lgpy.familycare.core.notifications.PushHandlers
import io.github.lgpy.familycare.core.notifications.PushSession
import io.github.lgpy.familycare.core.ui.export.PatientExporter
import io.github.lgpy.familycare.di.appModule
import io.github.lgpy.familycare.feature.appointments.push.AppointmentPush
import io.github.lgpy.familycare.feature.appointments.reminders.AppointmentReminderCoordinator
import io.github.lgpy.familycare.feature.appointments.reminders.AppointmentReminderScheduler
import io.github.lgpy.familycare.feature.medications.push.PushNotifications
import io.github.lgpy.familycare.feature.medications.reminders.DoseReminderScheduler
import io.github.lgpy.familycare.feature.medications.reminders.ReminderSchedulerCoordinator
import io.github.lgpy.familycare.ui.backend.RestartApp
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.context.startKoin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Koin is started once for the process; feature modules will contribute their
 * own Koin modules as they are added.
 */
class FamilyCareApplication : Application() {

    private val backendScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val koin = startKoin {
            androidContext(this@FamilyCareApplication)
            modules(appModule)
        }.koin

        // Notification channels are plain system state: created on every start,
        // before any server exists.
        PushNotifications.ensureChannel(this)
        PushNotifications.ensureStockChannel(this)
        AppointmentPush.ensureChannel(this)

        // D36: the data-layer services (sync, reminders, export cleanup, push
        // registration) need a configured server. Observe the setting for the
        // life of the process: on a public build's first launch the setup
        // screen leaves composition as soon as the server is saved, so a
        // callback owned by that screen can be cancelled before it starts sync.
        backendScope.observeBackendSettings(
            settings = koin.get(),
            onServerChanged = { RestartApp.restart(this@FamilyCareApplication) },
            onConfigured = { BackendRuntime.startServices(koin) },
        )
    }
}

/**
 * Observes configuration for the process lifetime. The first configured value
 * starts services; a later value asks for a process restart before any old
 * data-layer singleton can be used with the new server.
 */
internal fun CoroutineScope.observeBackendSettings(
    settings: BackendSettings,
    onServerChanged: () -> Unit = {},
    onConfigured: () -> Unit,
): Job = launch {
    var previous: BackendConfig? = null
    settings.current.collect { config ->
        val old = previous
        previous = config
        if (config != null) {
            if (old != null && old != config) onServerChanged() else onConfigured()
        }
    }
}

/**
 * Starts the data-layer services once a server is configured: sync, the dose
 * and appointment reminder schedulers, the export cleanup and (on builds with
 * push) the push token registration. Idempotent: the setup screen and the
 * Application both call it, whichever comes first.
 */
object BackendRuntime : KoinComponent {

    private var started = false

    @Synchronized
    fun startServices(koin: Koin = getKoin()) {
        if (started) return

        // Sync follows the session for the life of the process: it connects
        // when the stored session is signed in, and uploads anything queued
        // while the phone had no network (M1's airplane-mode test).
        koin.get<SyncService>().start()

        // M4: schedule the dose reminders on every app start and keep them in
        // step with local/synced changes (D4/D19).
        koin.get<DoseReminderScheduler>().ensureChannel()
        koin.get<ReminderSchedulerCoordinator>().start()

        // M6: appointment reminders follow the same rules (D4/D19/D25).
        koin.get<AppointmentReminderScheduler>().ensureChannel()
        koin.get<AppointmentReminderCoordinator>().start()

        // M7/D30: an export file is a copy of health data, so leftovers from
        // the previous run are deleted at every app start.
        koin.get<PatientExporter>().clear()

        // M4 push (D4/D27, D29): the route table is built here too, so two
        // handlers claiming the same push type fail at start-up, not at
        // delivery. D36: the public build has no Firebase project of its own,
        // so it never registers a push token.
        koin.get<PushHandlers>()
        if (BuildConfig.PUSH_ENABLED) {
            koin.get<PushSession>().start()
        }

        // Publish success only after every collaborator initialized. If a get
        // or start fails, the exception stays loud and a later call can retry.
        started = true
    }
}
