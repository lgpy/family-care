package io.github.lgpy.familycare.feature.medications.organizer

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillEntry
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillRow
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillSection
import io.github.lgpy.familycare.feature.medications.domain.OrganizerMedicationPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPlacement
import io.github.lgpy.familycare.feature.medications.ui.amountWithUnit
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.labelRes
import java.math.BigDecimal
import java.time.DayOfWeek

/**
 * Text helpers shared by the pill organizer screens (D35): localized default compartment names
 * and what the fill screen says about amounts, days and splitting.
 */

/** Whether [quantity] has a non-zero fractional part (a pill split in half or quarters). */
fun hasFractionalPart(quantity: BigDecimal): Boolean =
    quantity.remainder(BigDecimal.ONE).compareTo(BigDecimal.ZERO) != 0

/** The localized default name of compartment [index] out of [count]. */
@Composable
fun defaultCompartmentName(count: Int, index: Int): String =
    stringResource(defaultCompartmentNameRes(count, index))

@StringRes
private fun defaultCompartmentNameRes(count: Int, index: Int): Int =
    when (count) {
        1 -> R.string.organizer_default_every_day
        2 -> if (index == 0) R.string.organizer_default_morning else R.string.organizer_default_evening
        3 -> when (index) {
            0 -> R.string.organizer_default_morning
            1 -> R.string.organizer_default_midday
            else -> R.string.organizer_default_evening
        }
        4 -> when (index) {
            0 -> R.string.organizer_default_breakfast
            1 -> R.string.organizer_default_lunch
            2 -> R.string.organizer_default_dinner
            else -> R.string.organizer_default_bedtime
        }
        else -> R.string.organizer_default_every_day
    }

/** The names on screen of all [compartments], outside of Compose. */
fun compartmentNames(context: Context, compartments: List<OrganizerCompartment>): List<String> =
    compartments.mapIndexed { index, compartment ->
        compartment.label ?: context.getString(defaultCompartmentNameRes(compartments.size, index))
    }

/** The name of compartment [index]: the user's label, or the localized default by position. */
@Composable
fun compartmentName(compartments: List<OrganizerCompartment>, index: Int): String {
    val label = compartments.getOrNull(index)?.label
    return label ?: defaultCompartmentName(compartments.size, index)
}

/** The name of a filling group: the user's, or its compartment's while the groups are the default. */
@Composable
fun sectionName(compartments: List<OrganizerCompartment>, section: OrganizerFillSection): String =
    section.name ?: section.compartmentIndex?.let { compartmentName(compartments, it) }.orEmpty()

/** The localized full name of [day], e.g. Monday / segunda-feira. */
@Composable
fun weekdayFullName(day: DayOfWeek): String = stringResource(
    when (day) {
        DayOfWeek.MONDAY -> R.string.organizer_weekday_monday
        DayOfWeek.TUESDAY -> R.string.organizer_weekday_tuesday
        DayOfWeek.WEDNESDAY -> R.string.organizer_weekday_wednesday
        DayOfWeek.THURSDAY -> R.string.organizer_weekday_thursday
        DayOfWeek.FRIDAY -> R.string.organizer_weekday_friday
        DayOfWeek.SATURDAY -> R.string.organizer_weekday_saturday
        DayOfWeek.SUNDAY -> R.string.organizer_weekday_sunday
    },
)

/** The short localized weekday ("Mon" / "Seg"). */
@Composable
fun weekdayShortName(day: DayOfWeek): String = stringResource(day.labelRes())

/** "7 days, 4 a day" / "one day, 4 a day" for the header subtitle. */
@Composable
fun organizerTypeLabel(days: Int, compartmentsPerDay: Int): String =
    if (days == 1) {
        stringResource(R.string.organizer_type_one_day, compartmentsPerDay)
    } else {
        stringResource(R.string.organizer_type_days, days, compartmentsPerDay)
    }
/** Joins words with ", " and the localized "and" before the last one. */
@Composable
fun joinWithAnd(words: List<String>): String {
    val comma = stringResource(R.string.meds_list_comma)
    val and = stringResource(R.string.organizer_and)
    if (words.isEmpty()) return ""
    if (words.size == 1) return words[0]
    if (words.size == 2) return words[0] + and + words[1]
    val builder = StringBuilder()
    for (index in 0 until words.lastIndex) {
        if (index > 0) builder.append(comma)
        builder.append(words[index])
    }
    builder.append(and)
    builder.append(words.last())
    return builder.toString()
}

/** "Insulina Lantus (pen)" for each kept-out medicine, comma separated. */
@Composable
fun keptOutLine(medications: List<Medication>): String {
    val comma = stringResource(R.string.meds_list_comma)
    val builder = StringBuilder()
    for (medication in medications) {
        if (builder.isNotEmpty()) builder.append(comma)
        val form = stringResource(medication.form.labelRes())
        builder.append(
            stringResource(R.string.organizer_kept_out_item, medication.name, form),
        )
    }
    return builder.toString()
}

/** Compartment names for [indices], joined as they are named. */
@Composable
private fun compartmentPhrase(
    plan: OrganizerFillPlan,
    indices: List<Int>,
): String {
    val names = mutableListOf<String>()
    for (index in indices.distinct().sorted()) {
        names += compartmentName(plan.organizer.compartments, index)
    }
    return joinWithAnd(names)
}

/**
 * When a medicine that is not in every column is taken: "once a week, on
 * Monday", "on Mon, Wed and Fri", "every 3 days" or "10 of 31 days". Null when
 * it goes in every column, which needs no words.
 */
@Composable
fun someDaysText(plan: OrganizerFillPlan, medPlan: OrganizerMedicationPlan): String? {
    if (plan.isEveryDay(medPlan)) return null
    val boxDays = plan.organizer.days
    val repeat = medPlan.repeatEveryDays
    val weekdays = medPlan.doses.map { it.date.dayOfWeek }.distinct().sorted()
    if (repeat == 7 && weekdays.size == 1) {
        return stringResource(R.string.organizer_days_weekly, weekdayFullName(weekdays.single()))
    }
    if (boxDays > 7 && repeat != null && repeat > 1) {
        return stringResource(R.string.meds_by_time_every_n_days, repeat)
    }
    // A longer box has each weekday more than once: name it only when all of them count.
    val sameWeekdays = List(boxDays) { plan.firstDay.plusDays(it.toLong()).dayOfWeek }
        .count { it in weekdays }
    if (weekdays.size == 7 || sameWeekdays != medPlan.days.size) {
        return stringResource(R.string.organizer_days_some, medPlan.days.size, boxDays)
    }
    val names = mutableListOf<String>()
    for (weekday in weekdays) names += weekdayShortName(weekday)
    return stringResource(R.string.organizer_days_on, joinWithAnd(names))
}

/** The one compartment all of [section] goes in when the group has another name, else null. */
@Composable
fun sectionSpace(plan: OrganizerFillPlan, section: OrganizerFillSection): Int? {
    val space = section.rows.flatMap { it.plan.compartments }.distinct().singleOrNull() ?: return null
    val same = compartmentName(plan.organizer.compartments, space)
        .equals(sectionName(plan.organizer.compartments, section).trim(), ignoreCase = true)
    return space.takeUnless { same }
}

/**
 * The second line of a row: the compartment when [showCompartment], the days
 * when it is not every day, and how to split tablets ("½ tablet each · cut 4,
 * keep the spare half"). Null when there is nothing to add.
 */
@Composable
fun checklistMeta(
    plan: OrganizerFillPlan,
    row: OrganizerFillRow,
    showCompartment: Boolean,
): String? {
    val medPlan = row.plan
    val parts = mutableListOf<String>()
    if (showCompartment) parts += compartmentPhrase(plan, medPlan.compartments)
    someDaysText(plan, medPlan)?.let { parts += it }
    if (medPlan.filledDoses.any { hasFractionalPart(it.quantity) }) {
        medPlan.filledDoses.map { it.quantity }.distinct().singleOrNull()?.let { quantity ->
            parts += stringResource(
                R.string.organizer_meta_each,
                amountWithUnit(quantity, medPlan.medication.stockUnit),
            )
        }
        val cut = medPlan.tabletsToSplit
        parts += when {
            cut == 0 -> stringResource(R.string.organizer_meta_use_spare)
            row.leavesSpareHalf -> stringResource(R.string.organizer_meta_cut, cut)
            row.usesSpareHalf -> stringResource(R.string.organizer_meta_cut_use_spare, cut)
            else -> stringResource(R.string.organizer_meta_cut_only, cut)
        }
    }
    return parts.joinToString(stringResource(R.string.meds_list_separator)).takeIf { it.isNotEmpty() }
}

/** "3 capsules short". */
@Composable
fun shortText(medPlan: OrganizerMedicationPlan): String = stringResource(
    R.string.organizer_short,
    amountWithUnit(medPlan.shortQuantity, medPlan.medication.stockUnit),
)

/** Step instruction "Put ½ tablet in each Breakfast compartment", or each marked one when not in all. */
@Composable
fun stepPutInstruction(
    plan: OrganizerFillPlan,
    medication: Medication,
    placement: OrganizerPlacement,
): String = stringResource(
    if (placement.days.size == plan.organizer.days) {
        R.string.organizer_step_put
    } else {
        R.string.organizer_step_put_marked
    },
    amountWithUnit(placement.quantity, medication.stockUnit),
    compartmentPhrase(plan, placement.compartments),
)

/** The compartment sheet's line ("1 tablet · before breakfast, 07:30") for one medicine in a cell. */
@Composable
fun sheetMeta(entry: OrganizerFillEntry, times: List<java.time.LocalTime>): String {
    val qty = amountWithUnit(entry.quantity, entry.medication.stockUnit)
    val builder = StringBuilder()
    for (time in times.distinct().sorted()) {
        if (builder.isNotEmpty()) builder.append(", ")
        builder.append(formatTime(time))
    }
    val timesText = builder.toString()
    val note = entry.medication.instructions?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        note != null && timesText.isNotEmpty() -> stringResource(
            R.string.organizer_sheet_meta_instructions,
            qty,
            note,
            timesText,
        )
        note != null -> stringResource(R.string.organizer_sheet_meta_time, qty, note)
        timesText.isNotEmpty() -> stringResource(R.string.organizer_sheet_meta_time, qty, timesText)
        else -> qty
    }
}
