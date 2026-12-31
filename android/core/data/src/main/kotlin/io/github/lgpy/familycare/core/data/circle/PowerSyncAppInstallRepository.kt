package io.github.lgpy.familycare.core.data.circle

import com.powersync.PowerSyncDatabase
import com.powersync.db.SqlCursor
import com.powersync.db.getLong
import com.powersync.db.getString
import io.github.lgpy.familycare.core.domain.auth.AuthState
import io.github.lgpy.familycare.core.domain.circle.AppInstall
import io.github.lgpy.familycare.core.domain.circle.AppInstallRepository
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** The version this phone runs, and what tells it from the user's other phones. */
internal class ThisPhone(
    val phoneId: String,
    val versionCode: Int,
    val versionName: String,
)

/**
 * [AppInstallRepository] over the local, encrypted PowerSync database.
 *
 * The row id is derived from the phone and the user, so the raw phone id never
 * leaves the phone, and a reinstall or a new sign-in finds the same row.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PowerSyncAppInstallRepository(
    private val database: PowerSyncDatabase,
    private val authState: StateFlow<AuthState>,
    private val phone: ThisPhone,
    private val today: () -> LocalDate = { LocalDate.now() },
) : AppInstallRepository {

    override val installs: Flow<List<AppInstall>> = authState
        .map { (it as? AuthState.SignedIn)?.userId }
        .distinctUntilChanged()
        .flatMapLatest { userId ->
            if (userId == null) {
                flowOf(emptyList())
            } else {
                database.watch(SELECT_APP_INSTALLS) { cursor -> cursor.toAppInstallRow() }
                    .map { rows ->
                        // This phone speaks for itself: its row may be missing or
                        // still say the version from before an update.
                        val mine = thisInstall(userId)
                        rows.mapNotNull { it.toAppInstall() }.filterNot { it.id == mine.id } + mine
                    }
            }
        }

    override suspend fun recordOpened() {
        val userId = (authState.value as? AuthState.SignedIn)?.userId ?: return
        val mine = thisInstall(userId)
        val day = mine.lastOpenedOn.toString()
        try {
            val stored = database.getOptional(SELECT_APP_INSTALL, listOf(mine.id)) { it.toAppInstallRow() }
            when {
                stored == null -> database.execute(
                    INSERT_APP_INSTALL,
                    listOf(mine.id, userId, mine.versionCode, mine.versionName, day),
                )

                stored.toAppInstall() != mine -> database.execute(
                    UPDATE_APP_INSTALL,
                    listOf(mine.versionCode, mine.versionName, day, mine.id),
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Best effort: the next time the app is opened tries again.
        }
    }

    private fun thisInstall(userId: String) = AppInstall(
        id = UUID.nameUUIDFromBytes("${phone.phoneId}:$userId".toByteArray()).toString(),
        userId = userId,
        versionCode = phone.versionCode,
        versionName = phone.versionName,
        lastOpenedOn = today(),
    )
}

/** One `app_installs` row; an unreadable day drops the row rather than crash. */
private class AppInstallRow(
    val id: String,
    val userId: String,
    val versionCode: Long,
    val versionName: String,
    val lastOpenedOn: String,
) {
    fun toAppInstall(): AppInstall? {
        val day = runCatching { LocalDate.parse(lastOpenedOn) }.getOrNull() ?: return null
        return AppInstall(id, userId, versionCode.toInt(), versionName, day)
    }
}

private fun SqlCursor.toAppInstallRow() = AppInstallRow(
    id = getString("id"),
    userId = getString("user_id"),
    versionCode = getLong("version_code"),
    versionName = getString("version_name"),
    lastOpenedOn = getString("last_opened_on"),
)