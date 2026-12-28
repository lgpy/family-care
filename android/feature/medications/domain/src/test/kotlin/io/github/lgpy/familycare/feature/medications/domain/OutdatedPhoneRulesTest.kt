package io.github.lgpy.familycare.feature.medications.domain

import io.github.lgpy.familycare.core.domain.circle.AppInstall
import io.github.lgpy.familycare.core.domain.circle.CareCircleId
import io.github.lgpy.familycare.core.domain.circle.CircleMember
import io.github.lgpy.familycare.core.domain.circle.MemberRole
import io.github.lgpy.familycare.core.domain.circle.MembershipId
import io.github.lgpy.familycare.core.domain.circle.Patient
import io.github.lgpy.familycare.core.domain.circle.ReminderPolicy
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OutdatedPhoneRulesTest {

    private val today = LocalDate.of(2026, 12, 28)
    private val medication = Fixtures.medication()

    private fun member(id: String, role: MemberRole = MemberRole.CAREGIVER, isMe: Boolean = false) =
        CircleMember(MembershipId("m-$id"), id, id, role, isMe)

    private fun phone(userId: String, code: Int) = AppInstall("$userId-$code", userId, code, "0.$code.0", today)

    private fun outdated(
        need: Int = 20,
        installs: List<AppInstall> = emptyList(),
        policy: ReminderPolicy = ReminderPolicy.ALL_CAREGIVERS,
        members: List<CircleMember> = listOf(member("ana", isMe = true), member("rui")),
    ) = OutdatedPhoneRules.outdatedPhones(
        needs = listOf(VersionNeed(medication, need)),
        patients = listOf(
            Patient(
                id = medication.patientId,
                circleId = CareCircleId("circle-1"),
                displayName = "Grandma",
                reminderPolicy = policy,
                primaryCaregiverId = "ana",
            ),
        ),
        members = members,
        installs = installs,
        today = today,
    ).map { it.member.userId }

    @Test
    fun `a phone too old for a schedule is listed, a new enough one is not`() {
        assertEquals(listOf("rui"), outdated(installs = listOf(phone("rui", 19))))
        assertEquals(emptyList<String>(), outdated(installs = listOf(phone("rui", 20))))
    }

    @Test
    fun `a phone that never reported a version is too old`() {
        assertEquals(listOf("rui"), outdated())
    }

    @Test
    fun `schedules every version reads never list anyone`() {
        ScheduleType.entries.forEach { assertEquals(emptyList<String>(), outdated(need = it.minAppVersion)) }
    }

    @Test
    fun `someone who gets the missed-dose alert counts, someone never told does not`() {
        assertEquals(listOf("rui"), outdated(policy = ReminderPolicy.PRIMARY_WITH_ESCALATION))
        assertEquals(emptyList<String>(), outdated(policy = ReminderPolicy.PRIMARY_ONLY))
        assertEquals(emptyList<String>(), outdated(members = listOf(member("rui", MemberRole.VIEWER))))
    }

    @Test
    fun `an old phone still in use counts even beside a new one`() {
        assertEquals(listOf("rui"), outdated(installs = listOf(phone("rui", 20), phone("rui", 19))))
    }
}