package io.github.lgpy.familycare.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.domain.medication.PillColor
import io.github.lgpy.familycare.core.domain.medication.PillLook
import io.github.lgpy.familycare.core.domain.medication.PillShape
import io.github.lgpy.familycare.core.ui.theme.FamilyCareDimens
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme

/**
 * How a dose slot reads at a glance.
 *
 * - [DONE] neutral, dashed outline, no action: the dose is history.
 * - [NEXT] primary container: the group to give now, or late.
 * - [UPCOMING] surface container: later today, or an earlier day's missed dose.
 *
 * "Done" is deliberately neutral (onSurfaceVariant), never green.
 */
enum class DoseSlotState { DONE, NEXT, UPCOMING }

/**
 * The time at the top of a slot that stands on its own, instead of the patient.
 *
 * @param time "08:00".
 * @param secondary "6 h 8 min late" or "Yesterday", in the attention colour.
 */
@Immutable
data class DoseSlotHeading(val time: String, val secondary: String? = null)

/**
 * Everything one dose slot shows.
 *
 * @param patientId Identifies the patient for the avatar colour.
 * @param patientName The short name shown next to the avatar ("Maria", "Mom").
 * @param meta How many medicines ("2 medicines"): the end of a [compact] row,
 *   and what TalkBack says for the pill pictures.
 * @param state Which of the three looks to use.
 * @param compact One line (avatar, name, [meta], chevron) for a dose that is
 *   not to be given yet. The pictures and names are behind the tap.
 * @param heading Set where the screen is about one person already: the card
 *   starts with the time instead of repeating who it is for.
 * @param pills How each medicine of the dose looks, in dose order. A null
 *   entry (a medicine with no look set) draws the neutral pill glyph, so the
 *   row never has a hole in it.
 * @param givenText For [DoseSlotState.DONE]: "Given by Mom at 08:04".
 * @param actionLabel The button label ("Give all 4"), null for no action.
 * @param onAction What the button does; required when [actionLabel] is set.
 * @param secondaryActionLabel A second, outlined button ("None given") beside
 *   the first.
 * @param onSecondaryAction What the second button does.
 * @param onClick What tapping the slot itself does (opens the dose-slot
 *   screen, with the medicines by name), null when the slot is not a link.
 */
@Immutable
data class DoseSlotUi(
    val patientId: PatientId,
    val patientName: String,
    val meta: String,
    val state: DoseSlotState,
    val compact: Boolean = false,
    val heading: DoseSlotHeading? = null,
    val pills: List<PillLook?> = emptyList(),
    val givenText: String? = null,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val secondaryActionLabel: String? = null,
    val onSecondaryAction: (() -> Unit)? = null,
    val onClick: (() -> Unit)? = null,
)

/**
 * One patient's doses at one time, as a card.
 *
 * An open slot has who it is for (or the time, see [DoseSlotUi.heading]) with a
 * chevron, one pill picture per medicine, and its buttons across the bottom.
 * The medicines are not named here: tapping the card shows the names.
 *
 * A [DoseSlotUi.compact] slot is one line. [DoseSlotState.DONE] is a
 * transparent slot with a 1 dp dashed outline, the name and one check-circle
 * line with [DoseSlotUi.givenText] (or [DoseSlotUi.meta] when nobody is
 * recorded).
 *
 * Names, times and pill rows are never truncated; they wrap. Stateless.
 */
@Composable
fun DoseSlot(
    slot: DoseSlotUi,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(FamilyCareDimens.CardRadius),
) {
    val scheme = MaterialTheme.colorScheme
    val done = slot.state == DoseSlotState.DONE
    val container = when (slot.state) {
        DoseSlotState.DONE -> Color.Transparent
        DoseSlotState.NEXT -> scheme.primaryContainer
        DoseSlotState.UPCOMING -> scheme.surfaceContainerLow
    }
    val contentColor = when (slot.state) {
        DoseSlotState.DONE -> scheme.onSurfaceVariant
        DoseSlotState.NEXT -> scheme.onPrimaryContainer
        DoseSlotState.UPCOMING -> scheme.onSurface
    }

    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(container)
                .then(
                    if (done) {
                        Modifier.dashedOutline(scheme.outlineVariant, FamilyCareDimens.CardRadius)
                    } else {
                        Modifier
                    },
                )
                .then(
                    if (slot.onClick != null) {
                        Modifier.clickable(onClick = slot.onClick)
                    } else {
                        Modifier
                    },
                )
                .heightIn(min = FamilyCareDimens.MinTouchTarget)
                .padding(
                    horizontal = FamilyCareDimens.SlotHorizontalPadding,
                    vertical = FamilyCareDimens.SlotVerticalPadding,
                ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                done -> DoneRow(slot)
                slot.compact -> SlotHeader(slot, trailing = slot.meta)
                else -> {
                    SlotHeader(slot, trailing = null)
                    if (slot.pills.isEmpty()) {
                        Text(text = slot.meta, style = MaterialTheme.typography.bodyMedium)
                    } else {
                        PillRow(slot)
                    }
                    SlotActions(slot)
                }
            }
        }
    }
}

/** Who (or when) the slot is about, an optional count at the end, and the chevron. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlotHeader(slot: DoseSlotUi, trailing: String?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val heading = slot.heading
        if (heading == null) PatientAvatar(patientId = slot.patientId, name = slot.patientName)
        // A long name or a large font puts the count on its own line.
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = if (heading == null) Arrangement.SpaceBetween else Arrangement.spacedBy(10.dp),
        ) {
            if (heading == null) {
                Text(
                    text = slot.patientName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                trailing?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            } else {
                Text(text = heading.time, style = FamilyCareTheme.type.time)
                heading.secondary?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = FamilyCareTheme.colors.attentionAccent,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }
        }
        if (slot.onClick != null) {
            Icon(
                imageVector = FcIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PillRow(slot: DoseSlotUi) {
    FlowRow(
        modifier = Modifier.semantics { contentDescription = slot.meta },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        slot.pills.forEach { look ->
            PillImage(look = look, size = 24.dp, contentDescription = null)
        }
    }
}

@Composable
private fun SlotActions(slot: DoseSlotUi) {
    val label = slot.actionLabel ?: return
    val onAction = slot.onAction ?: return
    val secondaryLabel = slot.secondaryActionLabel
    val onSecondary = slot.onSecondaryAction
    val shape = RoundedCornerShape(percent = 50)
    if (secondaryLabel != null && onSecondary != null) {
        Row(
            // Both as tall as the taller one when a label wraps.
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val buttonModifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .heightIn(min = FamilyCareDimens.MinTouchTarget)
            FilledTonalButton(
                onClick = onAction,
                modifier = buttonModifier,
                shape = shape,
                contentPadding = PairedButtonPadding,
            ) {
                Text(text = label, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            }
            OutlinedButton(
                onClick = onSecondary,
                modifier = buttonModifier,
                shape = shape,
                contentPadding = PairedButtonPadding,
            ) {
                Text(text = secondaryLabel, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            }
        }
    } else {
        Button(
            onClick = onAction,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = FamilyCareDimens.MinTouchTarget),
            shape = shape,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** A given dose is history: who gave it and when is all it needs. */
@Composable
private fun DoneRow(slot: DoseSlotUi) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PatientAvatar(patientId = slot.patientId, name = slot.patientName)
        Column {
            Text(
                text = slot.patientName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
            if (slot.givenText != null) {
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = FcIcons.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(inlineIconSize(MaterialTheme.typography.bodySmall)),
                    )
                    Text(text = slot.givenText, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                Text(
                    text = slot.meta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalContentColor.current.copy(alpha = 0.8f),
                )
            }
        }
    }
}
/** Paired buttons share the card's width, so they keep less side padding. */
private val PairedButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

/** A 1 dp dashed rounded outline, drawn inside the bounds. */
internal fun Modifier.dashedOutline(color: Color, radius: Dp): Modifier = drawBehind {
    val stroke = 1.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(radius.toPx() - stroke / 2f),
        style = Stroke(
            width = stroke,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
        ),
    )
}

@ScalePreviews
@Composable
private fun DoseSlotPreview() {
    val scheme = MaterialTheme.colorScheme
    val losartan = PillLook(
        shape = PillShape.ROUND,
        color = PillColor.WHITE,
        score = true,
    )
    val omeprazole = PillLook(
        shape = PillShape.CAPSULE,
        color = PillColor.PURPLE,
        color2 = PillColor.PINK,
    )
    Surface {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(scheme.surface)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DoseSlot(
                DoseSlotUi(
                    patientId = PatientId("antonio"),
                    patientName = "António",
                    meta = "3 medicines",
                    state = DoseSlotState.DONE,
                    pills = listOf(losartan, omeprazole, null),
                    givenText = "Given by Mom at 08:04",
                ),
            )
            DoseSlot(
                DoseSlotUi(
                    patientId = PatientId("maria"),
                    patientName = "Maria",
                    meta = "2 medicines",
                    state = DoseSlotState.NEXT,
                    heading = DoseSlotHeading(time = "13:00", secondary = "1 h 8 min late"),
                    pills = listOf(omeprazole, losartan),
                    actionLabel = "Give all 2",
                    onAction = {},
                    onClick = {},
                ),
            )
            DoseSlot(
                DoseSlotUi(
                    patientId = PatientId("you"),
                    patientName = "You",
                    meta = "1 medicine",
                    state = DoseSlotState.UPCOMING,
                    compact = true,
                    onClick = {},
                ),
            )
        }
    }
}
