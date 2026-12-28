package io.github.lgpy.familycare.core.domain.circle

import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * The app version one phone runs, as everyone in the circle sees it (D42).
 *
 * @param id Derived from the phone and the user, so a phone always has one row.
 * @param versionCode Grows with every release; versions are compared by it.
 * @param versionName What a person reads ("0.13.0").
 * @param lastOpenedOn The phone's local day the app was last opened.
 */
data class AppInstall(
    val id: String,
    val userId: String,
    val versionCode: Int,
    val versionName: String,
    val lastOpenedOn: LocalDate,
)

/** The phones of the circle and the versions they run. Reads are local (D3). */
interface AppInstallRepository {

    /**
     * Every phone of the circle, always including this one with the version it
     * is running now. A member on a version from before D42 has none.
     */
    val installs: Flow<List<AppInstall>>

    /** Records that the app was opened on this phone. Writes at most once a day per version. */
    suspend fun recordOpened()
}

/** Which of a person's phones speaks for them, and whether it is behind. */
object AppVersionRules {

    /** A phone not opened for longer than this no longer counts while another one does. */
    const val IN_USE_DAYS: Long = 30

    /**
     * The phone of [userId] that is furthest behind, among those opened in the
     * last [IN_USE_DAYS] days; when none was, the one opened last. Someone with
     * an old and a new phone is as out of date as the old one. Null when none
     * of their phones reported a version.
     */
    fun furthestBehind(installs: List<AppInstall>, userId: String, today: LocalDate): AppInstall? {
        val own = installs.filter { it.userId == userId }
        val inUse = own.filterNot { it.lastOpenedOn.isBefore(today.minusDays(IN_USE_DAYS)) }
        return inUse.minWithOrNull(
            compareBy<AppInstall> { it.versionCode }.thenByDescending { it.lastOpenedOn },
        ) ?: own.maxByOrNull { it.lastOpenedOn }
    }

    /** Whether [install] is older than the newest version anyone in the circle runs. */
    fun needsUpdate(install: AppInstall, installs: List<AppInstall>): Boolean =
        installs.any { it.versionCode > install.versionCode }
}