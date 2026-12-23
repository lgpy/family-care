package io.github.lgpy.familycare.feature.medications.data

import com.powersync.db.SqlCursor
import com.powersync.db.getString
import com.powersync.db.getStringOptional
import com.powersync.db.getLong
import io.github.lgpy.familycare.core.data.circle.parseServerInstant
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.feature.medications.domain.MedicationId
import io.github.lgpy.familycare.feature.medications.domain.OrganizerCompartment
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillGroup
import io.github.lgpy.familycare.feature.medications.domain.OrganizerFillItem
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGroupSpace
import io.github.lgpy.familycare.feature.medications.domain.OrganizerGrouping
import io.github.lgpy.familycare.feature.medications.domain.OrganizerRules
import io.github.lgpy.familycare.feature.medications.domain.PillOrganizer
import java.time.DayOfWeek
import java.time.LocalTime
import kotlin.time.toJavaInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * One `pill_organizers` row, before it becomes the domain [PillOrganizer].
 *
 * Kept separate from the cursor reading so the text and JSON contract —
 * `compartments`, dates, timestamps and the integer day/week columns — is
 * unit-tested without a PowerSync database.
 */
internal data class PillOrganizerRow(
    val id: String,
    val patientId: String,
    val days: Long,
    val compartments: String,
    val weekStart: Long,
    val filledFrom: String?,
    val filledThrough: String?,
    val filledAt: String?,
    val filledBy: String?,
    val fillGroups: String? = null,
) {

    /**
     * The domain organizer, or null when a value this app cannot read is
     * present (malformed compartments, an unknown week day, a broken date).
     * Skipping the row beats crashing the fill screen or showing a broken grid.
     */
    fun toOrganizer(): PillOrganizer? {
        val parsedDays = days.toInt().takeIf { it in 1..31 } ?: return null
        val parsedCompartments = parseCompartments(compartments) ?: return null
        val parsedWeekStart = weekStart.toInt().takeIf { it in 1..7 }
            ?.let { runCatching { DayOfWeek.of(it) }.getOrNull() }
            ?: return null
        val from = when (val value = filledFrom) {
            null -> null
            else -> parseDate(value) ?: return null
        }
        val through = when (val value = filledThrough) {
            null -> null
            else -> parseDate(value) ?: return null
        }
        val at = when (val value = filledAt) {
            null -> null
            else -> parseServerInstant(value)?.toJavaInstant() ?: return null
        }

        val organizer = PillOrganizer(
            patientId = PatientId(patientId),
            days = parsedDays,
            compartments = parsedCompartments,
            weekStart = parsedWeekStart,
            filledFrom = from,
            filledThrough = through,
            filledAt = at,
            filledBy = filledBy,
            fillGroups = parseFillGroups(fillGroups),
        )
        return organizer.takeIf { it.validate().isValid }
    }
}

/** Reads one row of [SELECT_PILL_ORGANIZER]. */
internal fun SqlCursor.toPillOrganizerRow(): PillOrganizerRow = PillOrganizerRow(
    id = getString("id"),
    patientId = getString("patient_id"),
    days = getLong("days"),
    compartments = getString("compartments"),
    weekStart = getLong("week_start"),
    filledFrom = getStringOptional("filled_from"),
    filledThrough = getStringOptional("filled_through"),
    filledAt = getStringOptional("filled_at"),
    filledBy = getStringOptional("filled_by"),
    fillGroups = getStringOptional("fill_groups"),
)

/** The first row as the domain organizer, or null when the patient has none. */
internal fun List<PillOrganizerRow>.toOrganizer(): PillOrganizer? = firstOrNull()?.toOrganizer()

/*
 * The JSON text forms below are the contract with the server. Postgres
 * re-serialises `jsonb` on the way back (keys reordered, spaces added), so the
 * exact bytes are not stable: only the structure is.
 */

/**
 * Compartments as the JSON Postgres stores: a compact array of
 * `{"starts":"HH:MM","label":string|null}`, in the organizer's order.
 */
internal fun formatCompartments(compartments: List<OrganizerCompartment>): String =
    JsonArray(
        compartments.map { compartment ->
            buildJsonObject {
                put("starts", formatTime(compartment.starts))
                put("label", compartment.label?.let(::JsonPrimitive) ?: JsonNull)
            }
        },
    ).toString()

/**
 * Compartments from SQLite, or null when the value is not the expected array
 * of `{starts, label}` objects. A malformed array is refused whole: a partly
 * read organizer could put a dose in the wrong compartment.
 */
internal fun parseCompartments(json: String?): List<OrganizerCompartment>? {
    val text = json?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val array = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return null
    if (array.isEmpty()) return null

    val compartments = array.map { element ->
        val item = element as? JsonObject ?: return null
        val startsText = (item["starts"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return null
        val starts = runCatching { LocalTime.parse(startsText) }.getOrNull() ?: return null
        val label = when (val labelElement = item["label"]) {
            null -> null
            is JsonNull -> null
            is JsonPrimitive -> {
                if (!labelElement.isString) return null
                labelElement.content
            }

            else -> return null
        }
        OrganizerCompartment(starts = starts, label = label)
    }
    return compartments
}

/**
 * Filling groups as the JSON Postgres stores: an array of
 * `{"name":string,"space":int|"time","items":[{"medication_id":uuid,"compartment":int}]}`.
 * `space` is left out while it was never chosen.
 */
internal fun formatFillGroups(groups: List<OrganizerFillGroup>): String =
    JsonArray(
        groups.map { group ->
            buildJsonObject {
                put("name", group.name)
                when (val space = group.space) {
                    null -> Unit
                    OrganizerGroupSpace.ByTime -> put("space", SPACE_BY_TIME)
                    is OrganizerGroupSpace.Compartment -> put("space", space.index)
                }
                put(
                    "items",
                    JsonArray(
                        group.items.map { item ->
                            buildJsonObject {
                                put("medication_id", item.medicationId.value)
                                put("compartment", item.compartmentIndex)
                            }
                        },
                    ),
                )
            }
        },
    ).toString()

/**
 * Filling groups from SQLite, or null when there are none or they cannot be
 * read. Unlike a bad compartment, a bad group is never dangerous: null falls
 * back to one group per compartment, so the organizer still works.
 */
internal fun parseFillGroups(json: String?): List<OrganizerFillGroup>? {
    val text = json?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val array = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return null
    val groups = array.map { element ->
        val group = element as? JsonObject ?: return null
        val name = (group["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val items = group["items"] as? JsonArray ?: return null
        OrganizerFillGroup(
            name = name,
            items = items.map { itemElement ->
                val item = itemElement as? JsonObject ?: return null
                val medicationId = (item["medication_id"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content ?: return null
                val compartment = (item["compartment"] as? JsonPrimitive)
                    ?.takeIf { !it.isString }?.intOrNull ?: return null
                OrganizerFillItem(MedicationId(medicationId), compartment)
            },
            space = parseSpace(group["space"] as? JsonPrimitive),
        )
    }
    return groups.takeIf { OrganizerGrouping.isValid(it) }
}

private const val SPACE_BY_TIME = "time"

/** A group's space. One this app cannot read goes by time, the safe choice. */
private fun parseSpace(value: JsonPrimitive?): OrganizerGroupSpace? = when {
    value == null || value is JsonNull -> null
    value.isString -> OrganizerGroupSpace.ByTime
    else -> value.intOrNull?.takeIf { it in 0 until OrganizerRules.MAX_COMPARTMENTS }
        ?.let(OrganizerGroupSpace::Compartment)
        ?: OrganizerGroupSpace.ByTime
}
