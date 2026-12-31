package io.github.lgpy.familycare.core.data

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import com.powersync.ExperimentalPowerSyncAPI
import com.powersync.PowerSyncDatabase
import com.powersync.encryption.AndroidEncryptedDatabaseFactory
import com.powersync.encryption.Key
import com.powersync.sync.configureSyncHttpClient
import com.russhwolf.settings.SharedPreferencesSettings
import io.github.jan.supabase.auth.SettingsSessionManager
import io.github.jan.supabase.postgrest.postgrest
import io.github.lgpy.familycare.core.data.backend.BackendStorage
import io.github.lgpy.familycare.core.data.activity.ActivityRepository
import io.github.lgpy.familycare.core.data.activity.SupabaseActivityRepository
import io.github.lgpy.familycare.core.data.auth.AuthRepository
import io.github.lgpy.familycare.core.data.auth.SupabaseAuthRepository
import io.github.lgpy.familycare.core.data.circle.PowerSyncAppInstallRepository
import io.github.lgpy.familycare.core.data.circle.PowerSyncCareCircleRepository
import io.github.lgpy.familycare.core.data.circle.PowerSyncPatientRepository
import io.github.lgpy.familycare.core.data.circle.PowerSyncProfileRepository
import io.github.lgpy.familycare.core.data.circle.SupabaseCareCircleRpc
import io.github.lgpy.familycare.core.data.circle.SupabasePatientRpc
import io.github.lgpy.familycare.core.data.circle.ThisPhone
import io.github.lgpy.familycare.core.data.session.PowerSyncSessionRepository
import io.github.lgpy.familycare.core.data.sync.AndroidKeystoreCipher
import io.github.lgpy.familycare.core.data.sync.CoreSyncedTables
import io.github.lgpy.familycare.core.data.sync.FileKeyBlobStore
import io.github.lgpy.familycare.core.data.sync.FileLocalOwnerStore
import io.github.lgpy.familycare.core.data.sync.PowerSyncSyncService
import io.github.lgpy.familycare.core.data.sync.SupabaseCrudUploader
import io.github.lgpy.familycare.core.data.sync.SupabaseSyncConnector
import io.github.lgpy.familycare.core.data.sync.SyncService
import io.github.lgpy.familycare.core.data.sync.SyncedTables
import io.github.lgpy.familycare.core.data.sync.TableCatalog
import io.github.lgpy.familycare.core.data.sync.UploadRejections
import io.github.lgpy.familycare.core.data.sync.WrappedDatabaseKey
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.domain.circle.AppInstallRepository
import io.github.lgpy.familycare.core.domain.circle.CareCircleRepository
import io.github.lgpy.familycare.core.domain.circle.PatientRepository
import io.github.lgpy.familycare.core.domain.circle.ProfileRepository
import io.github.lgpy.familycare.core.domain.session.SessionRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The data layer, built once for the process: one Supabase client, one
 * encrypted PowerSync database, one sync service and the core repositories.
 *
 * The app's Koin module creates this and exposes [authRepository], [sync] and
 * the three core repository interfaces. Feature modules own their own tables and
 * repositories: they contribute their synced tables to [create] through
 * [SyncedTables] and build their repositories from [database] and [authState]
 * (see the medications module). Nothing outside `core/data` and those feature
 * data modules needs a PowerSync, Ktor or Supabase type.
 */
class DataLayer internal constructor(
    val authRepository: AuthRepository,
    val sync: SyncService,
    val careCircleRepository: CareCircleRepository,
    val patientRepository: PatientRepository,
    val profileRepository: ProfileRepository,
    /** The app version of every phone in the circle (D42). */
    val appInstallRepository: AppInstallRepository,
    /** Regular sessions such as dialysis (D43). */
    val sessionRepository: SessionRepository,
    /**
     * The owner-only activity feed (D30). Online only: the audit log is not
     * synced, so this read goes straight to the server's RPC.
     */
    val activityRepository: ActivityRepository,
    /**
     * The local, encrypted database. Feature data modules run their own SQL on
     * it (D5: a module owns its tables); the app's DI passes it to their
     * repository factories.
     */
    val database: PowerSyncDatabase,
    /** Who is signed in, so a feature repository can scope its reads and writes. */
    val authState: StateFlow<AuthState>,
) {

    companion object {

        /**
         * Opens the encrypted database and wires sync to Supabase.
         *
         * @param context Application context: the database file, the wrapped key
         *   and the PowerSync SDK all hang off it.
         * @param powerSyncUrl The instance endpoint from the build environment.
         * @param appVersionCode The running app's version, which this phone
         *   records for the circle to see (D42).
         * @param storageScope null for a built-in environment (dev and prod keep
         *   the original file names, so existing installs keep their data and
         *   session); a custom server's [BackendConfig.storageKey] gives it its
         *   own database file, key, owner record and session storage.
         * @param featureTables The synced tables feature modules contribute (D5).
         *   They are merged with the core's own tables into the local schema and
         *   the upload rules; the core never names a feature.
         */
        @OptIn(ExperimentalPowerSyncAPI::class)
        fun create(
            context: Context,
            supabaseUrl: String,
            publishableKey: String,
            powerSyncUrl: String,
            appVersionCode: Int,
            appVersionName: String,
            storageScope: String? = null,
            featureTables: List<SyncedTables> = emptyList(),
        ): DataLayer {
            val sessionManager = BackendStorage.sessionPreferencesName(storageScope)?.let { name ->
                SettingsSessionManager(
                    settings = SharedPreferencesSettings(
                        context.getSharedPreferences(name, Context.MODE_PRIVATE),
                    ),
                )
            }
            val supabase = SupabaseClientFactory.create(supabaseUrl, publishableKey, sessionManager)
            val authRepository = SupabaseAuthRepository(supabase)

            // The core's tables first, then every feature's contribution. A
            // duplicate table name fails here, at start-up.
            val tables = TableCatalog(listOf(CoreSyncedTables) + featureTables)

            // The database lives as long as the process; PowerSync wants a scope
            // that outlives individual connections.
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

            // 32 random bytes, wrapped by a non-exportable Keystore key and
            // stored in noBackupFilesDir (security-and-privacy §4). Never logged.
            val passphrase = WrappedDatabaseKey(
                blobs = FileKeyBlobStore(
                    File(context.noBackupFilesDir, BackendStorage.keyBlobFileName(storageScope)),
                ),
                cipher = AndroidKeystoreCipher(BackendStorage.keyAlias(storageScope)),
            ).passphrase()

            val database = PowerSyncDatabase(
                factory = AndroidEncryptedDatabaseFactory(context, Key.Passphrase(passphrase)),
                schema = tables.schema,
                dbFilename = BackendStorage.databaseFileName(storageScope),
                scope = scope,
            )

            // One HTTP client for the sync stream. OkHttp's 10-second read
            // timeout is shorter than the stream's quiet periods.
            val httpClient = HttpClient(OkHttp) {
                configureSyncHttpClient()
                engine { config { readTimeout(100, TimeUnit.SECONDS) } }
            }

            val connectionFailed = MutableStateFlow(false)
            val rejections = UploadRejections()
            val connector = SupabaseSyncConnector(
                supabase = supabase,
                endpoint = powerSyncUrl,
                uploader = SupabaseCrudUploader(supabase.postgrest, tables),
                rejections = rejections,
                tables = tables,
            )
            val sync = PowerSyncSyncService(
                database = database,
                connector = connector,
                httpClient = httpClient,
                authState = authRepository.state,
                connectionFailed = connectionFailed,
                rejections = rejections,
                // Beside the wrapped key: never backed up (security-and-privacy §4).
                owners = FileLocalOwnerStore(
                    File(context.noBackupFilesDir, BackendStorage.ownerFileName(storageScope)),
                ),
                scope = scope,
            )

            // Reads come from the local database, so the repositories only need
            // the sync state (hasSynced) and, for membership changes, PostgREST.
            val careCircleRepository = PowerSyncCareCircleRepository(
                database = database,
                authState = authRepository.state,
                syncState = sync.state,
                rpc = SupabaseCareCircleRpc(supabase.postgrest),
            )

            return DataLayer(
                authRepository = authRepository,
                sync = sync,
                careCircleRepository = careCircleRepository,
                patientRepository = PowerSyncPatientRepository(
                    database = database,
                    authState = authRepository.state,
                    rpc = SupabasePatientRpc(supabase.postgrest),
                ),
                profileRepository = PowerSyncProfileRepository(
                    database = database,
                    authState = authRepository.state,
                ),
                appInstallRepository = PowerSyncAppInstallRepository(
                    database = database,
                    authState = authRepository.state,
                    phone = ThisPhone(phoneId(context), appVersionCode, appVersionName),
                ),
                sessionRepository = PowerSyncSessionRepository(
                    database = database,
                    authState = authRepository.state,
                ),
                activityRepository = SupabaseActivityRepository(supabase.postgrest),
                database = database,
                authState = authRepository.state,
            )
        }

        /**
         * Android's id for this app on this phone: it survives a reinstall and
         * is different for every app. Only a hash of it with the user id is
         * stored or sent.
         */
        @SuppressLint("HardwareIds")
        private fun phoneId(context: Context): String =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
    }
}
