package io.github.lgpy.familycare.feature.medications.organizer

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.feature.medications.domain.Medication
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillRow
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillSection
import io.github.lgpy.familycare.feature.medications.domain.OrganizerMedicationPlan
import io.github.lgpy.familycare.feature.medications.domain.OrganizerPreset
import io.github.lgpy.familycare.feature.medications.ui.formatQuantity
import io.github.lgpy.familycare.feature.medications.ui.formatTime
import io.github.lgpy.familycare.feature.medications.ui.labelRes
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Text helpers shared by the pill organizer screens (D35): localized default compartment names, dates and the
 * schedule summaries the checklist shows.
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

/** Week start field: capitalize the Portuguese lowercase weekday names. */
@Composable
fun weekStartLabel(day: DayOfWeek): String {
    val name = weekdayFullName(day)
    return name.replaceFirstChar { it.titlecase() }
}

/** The short localized weekday ("Mon" / "Seg"). */
@Composable
fun weekdayShortName(day: DayOfWeek): String = stringResource(day.labelRes())

/**
 * A date in the user's language, weekday first: "Mon 21 Dec" ([skeleton]
 * "EEEdMMM") or "Mon 21" ("EEEd").
 *
 * Fixed patterns, like the rest of the app ("EEE d MMM"), rather than the
 * locale's best pattern: in US English that reorders "EEEd" into "21 Mon" and
 * a range then reads "21 Mon to Sun, Dec 27".
 */
@Composable
fun formatOrganizerDate(date: LocalDate, skeleton: String = "EEEdMMM"): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(date, locale, skeleton) {
        val pattern = if (skeleton == "EEEd") "EEE d" else "EEE d MMM"
        date.format(DateTimeFormatter.ofPattern(pattern, locale))
    }
}

/** The range label over the grid: "Mon 21 Dec to Sun 27 Dec" (or one day). */
@Composable
fun formatOrganizerRange(from: LocalDate, through: LocalDate): String {
    if (from == through) return formatOrganizerDate(from)
    val sameMonth = from.year == through.year && from.month == through.month
    val start = formatOrganizerDate(from, if (sameMonth) "EEEd" else "EEEdMMM")
    val end = formatOrganizerDate(through)
    return stringResource(R.string.organizer_date_range, start, end)
}

/** "week, 4 a day" / "month, 1 a day" / "one day, 4 a day" for the header subtitle. */
@Composable
fun organizerTypeLabel(days: Int, compartmentsPerDay: Int): String {
    val preset = OrganizerPreset.matching(days, compartmentsPerDay)
    return when {
        days == 7 -> stringResource(R.string.organizer_type_week, compartmentsPerDay)
        preset == OrganizerPreset.MONTH_31_DAYS -> stringResource(
            R.string.organizer_type_month,
            compartmentsPerDay,
        )
        preset == OrganizerPreset.ONE_DAY_4_A_DAY || days == 1 -> stringResource(
            R.string.organizer_type_one_day,
            compartmentsPerDay,
        )
        else -> stringResource(R.string.organizer_type_days, days, compartmentsPerDay)
    }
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

/** Compartment names for [indices], first capitalised and the rest lowercase when joined. */
@Composable
private fun compartmentPhrase(
    plan: OrganizerFillPlan,
    indices: List<Int>,
): String {
    val names = mutableListOf<String>()
    for (index in indices.distinct().sorted()) {
        names += compartmentName(plan.organizer.compartments, index)
    }
    if (names.size <= 1) return names.firstOrNull().orEmpty()
    val comma = stringResource(R.string.meds_list_comma)
    val and = stringResource(R.string.organizer_and)
    val builder = StringBuilder(names[0])
    for (index in 1 until names.size) {
        val name = names[index].replaceFirstChar { ch -> ch.lowercase() }
        if (index == names.lastIndex) {
            builder.append(and)
        } else {
            builder.append(comma)
        }
        builder.append(name)
    }
    return builder.toString()
}

/** All dates of the fill range, ascending. */
private fun rangeDates(plan: OrganizerFillPlan): List<LocalDate> {
    val count = plan.organizer.days
    return List(count) { offset -> plan.from.plusDays(offset.toLong()) }
}

/** "every day", "Sunday only", "Mon, Wed, Fri" or the explicit dates. */
@Composable
private fun scheduleDescription(plan: OrganizerFillPlan, medPlan: OrganizerMedicationPlan): String {
    val doseDates = medPlan.doses.map { it.date }.distinct().sorted()
    if (doseDates.isEmpty()) return ""
    val allDates = rangeDates(plan)
    if (doseDates == allDates) return stringResource(R.string.organizer_meta_every_day)

    val weekdays = doseDates.map { it.dayOfWeek }.distinct()
    if (weekdays.size == 1) {
        val name = weekdayFullName(weekdays.first())
        return stringResource(R.string.organizer_meta_weekday_only, name)
    }
    val recurring = allDates.filter { it.dayOfWeek in weekdays } == doseDates
    val comma = stringResource(R.string.meds_list_comma)
    if (recurring) {
        val builder = StringBuilder()
        for (weekday in weekdays.sorted()) {
            if (builder.isNotEmpty()) builder.append(comma)
            builder.append(weekdayShortName(weekday))
        }
        return builder.toString()
    }
    val builder = StringBuilder()
    for (date in doseDates) {
        if (builder.isNotEmpty()) builder.append(comma)
        builder.append(formatOrganizerDate(date, "EEEdMMM"))
    }
    return builder.toString()
}

/**
 * The second line of a checklist row: which compartments and days, plus the
 * splitting note when a dose is fractional ("½ at Breakfast · cut 4, keep the
 * spare half", "Breakfast and dinner · every day").
 */
@Composable
fun checklistMeta(plan: OrganizerFillPlan, row: OrganizerFillRow): String {
    val medPlan = row.plan
    val compartments = compartmentPhrase(plan, medPlan.doses.map { it.compartmentIndex })
    if (medPlan.filledDoses.any { hasFractionalPart(it.quantity) }) {
        val qty = medPlan.filledDoses.first().quantity
        val cut = medPlan.tabletsToSplit
        val split = when {
            cut == 0 -> stringResource(R.string.organizer_meta_use_spare)
            row.leavesSpareHalf -> stringResource(R.string.organizer_meta_cut, cut)
            row.usesSpareHalf -> stringResource(R.string.organizer_meta_cut_use_spare, cut)
            else -> stringResource(R.string.organizer_meta_cut_only, cut)
        }
        return stringResource(
            R.string.organizer_meta_split,
            formatQuantity(qty),
            compartments,
            split,
        )
    }
    return stringResource(
        R.string.organizer_meta_regular,
        compartments,
        scheduleDescription(plan, medPlan),
    )
}

/** "Fri, Sat and Sun" from the short dates of a shortage. */
@Composable
fun shortDatesLabel(medPlan: OrganizerMedicationPlan): String {
    val comma = stringResource(R.string.meds_list_comma)
    val builder = StringBuilder()
    for (date in medPlan.shortDates) {
        if (builder.isNotEmpty()) builder.append(comma)
        builder.append(weekdayShortName(date.dayOfWeek))
    }
    return builder.toString()
}

/** The shortage banner body: "Needs 7, only 4 in stock. Fri, Sat and Sun bedtime stay without it…". */
@Composable
fun shortageBody(plan: OrganizerFillPlan, medPlan: OrganizerMedicationPlan): String {
    val dates = mutableListOf<String>()
    for (date in medPlan.shortDates) {
        dates += weekdayShortName(date.dayOfWeek)
    }
    val datesText = joinWithAnd(dates)
    val compartments = mutableListOf<String>()
    for (index in medPlan.shortDoses.map { it.compartmentIndex }.distinct().sorted()) {
        val name = compartmentName(plan.organizer.compartments, index)
        compartments += name.replaceFirstChar { it.lowercase() }
    }
    val compsText = joinWithAnd(compartments)
    val what = stringResource(
        R.string.organizer_short_dates_compartments,
        datesText,
        compsText,
    )
    return stringResource(
        R.string.organizer_short_body,
        formatQuantity(medPlan.neededQuantity),
        formatQuantity(medPlan.totalQuantity),
        what,
    )
}

/** Step instruction "Put ½ in each Breakfast compartment, Mon to Sun." */
@Composable
fun stepPutInstruction(plan: OrganizerFillPlan, medPlan: OrganizerMedicationPlan): String {
    val qty = medPlan.filledDoses.firstOrNull()?.quantity ?: BigDecimal.ONE
    val compartments = compartmentPhrase(plan, medPlan.doses.map { it.compartmentIndex })
    val dates = stepDaysText(plan, medPlan)
    return stringResource(
        R.string.organizer_step_put,
        formatQuantity(qty),
        compartments,
        dates,
    )
}

/** "Mon to Sun" for a full week range, or the weekdays/dates the medicine takes. */
@Composable
private fun stepDaysText(plan: OrganizerFillPlan, medPlan: OrganizerMedicationPlan): String {
    val doseDates = medPlan.doses.map { it.date }.distinct().sorted()
    if (doseDates.isEmpty()) return ""
    val allDates = rangeDates(plan)
    if (doseDates == allDates) {
        val from = weekdayShortName(plan.from.dayOfWeek)
        val through = weekdayShortName(plan.through.dayOfWeek)
        return stringResource(R.string.organizer_days_range, from, through)
    }
    val weekdays = doseDates.map { it.dayOfWeek }.distinct()
    val recurring = allDates.filter { it.dayOfWeek in weekdays } == doseDates
    val comma = stringResource(R.string.meds_list_comma)
    val builder = StringBuilder()
    if (recurring) {
        for (weekday in weekdays.sorted()) {
            if (builder.isNotEmpty()) builder.append(comma)
            builder.append(weekdayShortName(weekday))
        }
    } else {
        for (date in doseDates) {
            if (builder.isNotEmpty()) builder.append(comma)
            builder.append(formatOrganizerDate(date, "EEEd"))
        }
    }
    return builder.toString()
}

/** The time sheet meta ("1 · before breakfast, 07:30") for one medicine in a cell. */
@Composable
fun sheetMeta(quantity: BigDecimal, instructions: String?, times: List<java.time.LocalTime>): String {
    val qty = formatQuantity(quantity)
    val builder = StringBuilder()
    for (time in times.distinct().sorted()) {
        if (builder.isNotEmpty()) builder.append(", ")
        builder.append(formatTime(time))
    }
    val timesText = builder.toString()
    val note = instructions?.trim()?.takeIf { it.isNotEmpty() }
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
