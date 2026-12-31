package io.github.lgpy.familycare.core.data.integration

import com.powersync.db.crud.UpdateType
import io.github.lgpy.familycare.core.data.circle.PowerSyncAppInstallRepository
import io.github.lgpy.familycare.core.data.circle.ThisPhone
import io.github.lgpy.familycare.core.data.sync.APP_INSTALLS_TABLE
import io.github.lgpy.familycare.core.domain.auth.AuthState
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** [PowerSyncAppInstallRepository] against a real PowerSync database. */
class LocalAppInstallRepositoryTest {

    private lateinit var local: LocalDatabase
    private val authState = MutableStateFlow<AuthState>(AuthState.SignedOut)
    private var today = LocalDate.of(2026, 12, 28)

    @BeforeEach
    fun setUp() {
        local = LocalDatabase(LocalDatabase.testDirectory("installs"))
        authState.value = AuthState.SignedIn(local.userId, "ana@example.test")
    }

    @AfterEach
    fun tearDown() = local.close()

    private fun phone(phoneId: String = "phone-1", code: Int = 15, name: String = "0.13.0") =
        PowerSyncAppInstallRepository(local.database, authState, ThisPhone(phoneId, code, name)) { today }

    private suspend fun PowerSyncAppInstallRepository.now() = withTimeout(15.seconds) { installs.first() }

    @Test
    fun `opening the app queues one insert, and nothing more the same day`() = runBlocking {
        phone().recordOpened()

        val entry = local.database.nextTransaction().crud.single()
        assertEquals(UpdateType.PUT, entry.op)
        assertEquals(APP_INSTALLS_TABLE, entry.table)
        assertEquals("15", entry.opData!!.jsonValues.getValue("version_code").toString())
        assertEquals("\"2026-12-28\"", entry.opData!!.jsonValues.getValue("last_opened_on").toString())

        local.database.drainUploadQueue()
        phone().recordOpened()
        assertNull(local.database.getNextCrudTransaction())
    }

    @Test
    fun `a new version or a new day updates the same row`() = runBlocking {
        phone().recordOpened()
        local.database.drainUploadQueue()

        phone(code = 16, name = "0.14.0").recordOpened()
        assertEquals(
            setOf("version_code", "version_name"),
            local.database.nextTransaction().crud.single().also { assertEquals(UpdateType.PATCH, it.op) }
                .opData!!.jsonValues.keys,
        )
        local.database.drainUploadQueue()

        today = today.plusDays(1)
        phone(code = 16, name = "0.14.0").recordOpened()
        assertEquals(setOf("last_opened_on"), local.database.nextTransaction().crud.single().opData!!.jsonValues.keys)
        assertEquals(1, phone(code = 16, name = "0.14.0").now().size)
    }

    @Test
    fun `two phones of one person are two rows, and the phone id is not stored`() = runBlocking {
        phone("phone-1").recordOpened()
        phone("phone-2", code = 14, name = "0.12.5").recordOpened()

        val installs = phone("phone-1").now()
        assertEquals(setOf(15, 14), installs.map { it.versionCode }.toSet())
        assertEquals(setOf(local.userId), installs.map { it.userId }.toSet())
        installs.forEach { assertNotEquals("phone-1", it.id) }
    }

    @Test
    fun `this phone is listed with the version it runs before anything is recorded`() = runBlocking {
        assertEquals(listOf(15), phone().now().map { it.versionCode })

        phone().recordOpened()
        assertEquals(listOf(16), phone(code = 16, name = "0.14.0").now().map { it.versionCode })
    }

    @Test
    fun `signed out, nothing is recorded or listed`() = runBlocking {
        authState.value = AuthState.SignedOut
        phone().recordOpened()

        assertNull(local.database.getNextCrudTransaction())
        assertEquals(emptyList<Any>(), phone().now())
    }
}