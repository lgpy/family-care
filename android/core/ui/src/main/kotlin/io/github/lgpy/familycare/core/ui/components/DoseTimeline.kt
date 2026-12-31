package io.github.lgpy.familycare.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.theme.FamilyCareDimens
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme

/**
 * One time of day and its slots.
 *
 * @param time The label, e.g. "08:00".
 * @param secondary Optional text after the time ("in 3 h 48 min").
 * @param late Whether [secondary] says the group is overdue ("40 min late"); it
 *   is then drawn in the attention colour.
 * @param allGiven Every dose of the time was given: it folds into one line.
 * @param slots The patients whose doses are due at [time].
 */
@Immutable
data class DoseTimeGroup(
    val time: String,
    val secondary: String? = null,
    val late: Boolean = false,
    val allGiven: Boolean = false,
    val slots: List<DoseSlotUi>,
)

/**
 * Doses by time: each time as a heading, with its [DoseSlot]s under it over the
 * full width. Compact slots that follow each other join into one list.
 *
 * A time whose every dose was given is one quiet line beside its time.
 *
 * Text wraps and is never truncated. Stateless: groups and their slots are
 * passed in whole.
 */
@Composable
fun DoseTimeline(
    groups: List<DoseTimeGroup>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        groups.forEach { group ->
            if (group.allGiven) {
                DoneGroup(group)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeHeading(group)
                    SlotColumn(group.slots)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeHeading(group: DoseTimeGroup) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(text = group.time, style = FamilyCareTheme.type.time)
        group.secondary?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (group.late) {
                    FamilyCareTheme.colors.attentionAccent
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
    }
}

/**
 * A time whose every dose was given folds into one quiet "All given" line with
 * the patients' avatars, so the morning's history does not push what is still
 * to do off the screen; tapping it shows the slots.
 */
@Composable
private fun DoneGroup(group: DoseTimeGroup) {
    var expanded by rememberSaveable(group.time) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = group.time,
                style = FamilyCareTheme.type.time,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            )
            DoneGroupSummary(
                slots = group.slots,
                expanded = expanded,
                onToggle = { expanded = !expanded },
                modifier = Modifier.weight(1f),
            )
        }
        if (expanded) SlotColumn(group.slots)
    }
}

@Composable
private fun DoneGroupSummary(
    slots: List<DoseSlotUi>,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val toggleLabel = stringResource(if (expanded) R.string.dose_group_hide else R.string.dose_group_show)
    CompositionLocalProvider(LocalContentColor provides scheme.onSurfaceVariant) {
        Row(
            modifier = modifier
                .heightIn(min = FamilyCareDimens.MinTouchTarget)
                .clip(RoundedCornerShape(FamilyCareDimens.CardRadius))
                .dashedOutline(scheme.outlineVariant, FamilyCareDimens.CardRadius)
                .clickable(onClickLabel = toggleLabel, onClick = onToggle)
                .padding(horizontal = FamilyCareDimens.SlotHorizontalPadding, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = FcIcons.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.dose_group_all_given),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                slots.forEach { slot ->
                    PatientAvatar(
                        patientId = slot.patientId,
                        name = slot.patientName,
                        size = 26.dp,
                    )
                }
            }
            Icon(
                imageVector = FcIcons.ExpandMore,
                contentDescription = null,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(if (expanded) 180f else 0f),
            )
        }
    }
}

/** The slots of one time; neighbouring compact ones share one rounded block. */
@Composable
private fun SlotColumn(slots: List<DoseSlotUi>) {
    Column(modifier = Modifier.fillMaxWidth()) {
        slots.forEachIndexed { index, slot ->
            val joinsAbove = slot.compact && slots.getOrNull(index - 1)?.compact == true
            val joinsBelow = slot.compact && slots.getOrNull(index + 1)?.compact == true
            if (index > 0) Spacer(Modifier.height(if (joinsAbove) 2.dp else 8.dp))
            val top = if (joinsAbove) JoinedCornerRadius else FamilyCareDimens.CardRadius
            val bottom = if (joinsBelow) JoinedCornerRadius else FamilyCareDimens.CardRadius
            DoseSlot(
                slot = slot,
                shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
            )
        }
    }
}

private val JoinedCornerRadius = 4.dp

@ScalePreviews
@Composable
private fun DoseTimelinePreview() {
    fun later(id: String, name: String, meta: String) = DoseSlotUi(
        patientId = PatientId(id),
        patientName = name,
        meta = meta,
        state = DoseSlotState.UPCOMING,
        compact = true,
        onClick = {},
    )
    Surface {
        DoseTimeline(
            modifier = Modifier.padding(16.dp),
            groups = listOf(
                DoseTimeGroup(
                    time = "08:00",
                    allGiven = true,
                    slots = listOf(
                        DoseSlotUi(
                            patientId = PatientId("antonio"),
                            patientName = "António",
                            meta = "3 medicines",
                            state = DoseSlotState.DONE,
                            givenText = "Given by Mom at 08:04",
                        ),
                    ),
                ),
                DoseTimeGroup(
                    time = "13:00",
                    secondary = "in 48 min",
                    slots = listOf(
                        DoseSlotUi(
                            patientId = PatientId("maria"),
                            patientName = "Maria",
                            meta = "2 medicines",
                            state = DoseSlotState.NEXT,
                            pills = listOf(null, null),
                            actionLabel = "Give all 2",
                            onAction = {},
                            onClick = {},
                        ),
                    ),
                ),
                DoseTimeGroup(
                    time = "21:00",
                    slots = listOf(later("you", "You", "1 medicine"), later("mom", "Mom", "2 medicines")),
                ),
            ),
        )
    }
}
