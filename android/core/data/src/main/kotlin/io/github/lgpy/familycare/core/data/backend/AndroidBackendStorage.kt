package io.github.lgpy.familycare.core.data.backend

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Deletes the local data of a custom backend when the user switches to a
 * different server: its encrypted database, its wrapped key, its owner record
 * and its stored session. The app restarts right after, so the open database
 * handle is released by the process ending. Never called for the family's
 * built-in servers.
 */
object AndroidBackendStorage {

    fun wipe(context: Context, storageScope: String) {
        val appContext = context.applicationContext
        SQLiteDatabase.deleteDatabase(appContext.getDatabasePath(BackendStorage.databaseFileName(storageScope)))
        val noBackup = appContext.noBackupFilesDir
        listOf(BackendStorage.keyBlobFileName(storageScope), BackendStorage.ownerFileName(storageScope))
            .forEach { name -> runCatching { File(noBackup, name).delete() } }
        BackendStorage.sessionPreferencesName(storageScope)?.let { prefs ->
            runCatching {
                appContext.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }
}
