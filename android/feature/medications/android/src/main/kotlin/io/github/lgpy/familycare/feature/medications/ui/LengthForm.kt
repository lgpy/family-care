package io.github.lgpy.familycare.feature.medications.ui

import io.github.lgpy.familycare.feature.medications.domain.CourseRules
import io.github.lgpy.familycare.feature.medications.domain.DoseSlot
import io.github.lgpy.familycare.feature.medications.domain.Regimen
import io.github.lgpy.familycare.feature.medications.domain.TreatmentLength
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** The answers to "For how long?". */
enum class LengthMode { NO_END, DAYS, UNTIL_DATE, NOT_SURE }

/**
 * The "For how long?" section of a form.
 *
 * @param days What is typed or stepped, so an empty field can be shown as one.
 * @param doses A number of doses chosen instead of the full [days]; null follows
 *   the days.
 */
data class LengthFormState(
    val mode: LengthMode = LengthMode.NO_END,
    val days: String = DEFAULT_DAYS.toString(),
    val doses: Int? = null,
    val lastDay: LocalDate? = null,
    val reviewOn: LocalDate? = null,
) {

    val dayCount: Int? get() = days.trim().toIntOrNull()?.takeIf { it in 1..CourseRules.MAX_DAYS }

    /** The same section with [mode] chosen, its date filled in the first time. */
    fun withMode(mode: LengthMode, today: LocalDate): LengthFormState = copy(
        mode = mode,
        lastDay = lastDay ?: today.plusDays(DEFAULT_DAYS.toLong()).takeIf { mode == LengthMode.UNTIL_DATE },
        reviewOn = reviewOn ?: today.plusDays(DEFAULT_REVIEW_DAYS).takeIf { mode == LengthMode.NOT_SURE },
    )

    fun withDays(value: String): LengthFormState = copy(days = value, doses = null)

    fun steppedDays(steps: Int): LengthFormState =
        withDays(((dayCount ?: 0) + steps).coerceIn(1, CourseRules.MAX_DAYS).toString())

    fun withDoses(value: Int): LengthFormState = copy(doses = value.coerceIn(1, CourseRules.MAX_DOSES))

    /**
     * [regimen] with this length, or null when it leaves no dose to take.
     *
     * @param from The first dose of the treatment, when [regimen] continues an
     *   earlier version: the days are counted from there.
     */
    fun applyTo(regimen: Regimen, from: LocalDateTime? = null): Regimen? = when (mode) {
        LengthMode.NO_END, LengthMode.NOT_SURE -> regimen.copy(endDate = null, lastDoseAt = null)
        LengthMode.UNTIL_DATE -> lastDay
            ?.let { regimen.copy(endDate = it, lastDoseAt = null) }
            ?.takeIf { CourseRules.lastDose(it) != null }

        LengthMode.DAYS -> doses?.let { CourseRules.lastingDoses(regimen, it) }
            ?: dayCount?.let { CourseRules.lastingDays(regimen, it, from) }
    }

    /** What is stored for [regimen], which [applyTo] has already ended. */
    fun lengthOf(regimen: Regimen): TreatmentLength = TreatmentLength(
        endDate = regimen.endDate,
        lastDoseAt = regimen.lastDoseAt,
        reviewOn = reviewOn.takeIf { mode == LengthMode.NOT_SURE },
    )

    companion object {
        const val DEFAULT_DAYS: Int = 7
        const val DEFAULT_REVIEW_DAYS: Long = 14

        /** The section as it stands for [regimen], whose first dose was [from]. */
        fun of(regimen: Regimen?, reviewOn: LocalDate?, from: LocalDateTime? = null): LengthFormState = when {
            regimen?.lastDoseAt != null -> LengthFormState(
                mode = LengthMode.DAYS,
                days = (CourseRules.daysOf(regimen, from) ?: DEFAULT_DAYS).toString(),
            )
            regimen?.endDate != null -> LengthFormState(mode = LengthMode.UNTIL_DATE, lastDay = regimen.endDate)
            reviewOn != null -> LengthFormState(mode = LengthMode.NOT_SURE, reviewOn = reviewOn)
            else -> LengthFormState()
        }
    }
}

/** The doses a length comes to, shown before it is saved. */
data class LengthPreview(
    val count: Int,
    val first: DoseSlot,
    val last: DoseSlot,
    val quantity: BigDecimal,
) {
    companion object {
        fun of(doses: List<DoseSlot>): LengthPreview? = doses.takeIf { it.isNotEmpty() }?.let {
            LengthPreview(it.size, it.first(), it.last(), CourseRules.quantityOf(it))
        }
    }
}