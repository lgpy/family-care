package io.github.lgpy.familycare.core.data.backend

/**
 * Local files that belong to a custom backend, named after its
 * [BackendConfig.storageKey]. A built-in backend keeps the original,
 * unsuffixed names so existing family installs keep their data and session.
 */
object BackendStorage {

    fun databaseFileName(storageScope: String?): String = "familycare" + suffix(storageScope) + ".db"

    fun keyAlias(storageScope: String?): String =
        "familycare-sync-database-key" + suffix(storageScope)

    fun keyBlobFileName(storageScope: String?): String =
        "sync-database-key" + suffix(storageScope)

    fun ownerFileName(storageScope: String?): String =
        "sync-local-owner" + suffix(storageScope)

    fun sessionPreferencesName(storageScope: String?): String? =
        storageScope?.let { "familycare-session-" + it }

    private fun suffix(storageScope: String?): String =
        if (storageScope == null) "" else "-" + storageScope
}
