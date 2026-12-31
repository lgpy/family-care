package io.github.lgpy.familycare.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.theme.FamilyCareDimens

/** One segment of a [ChoiceBar]. */
data class ChoiceOption(
    val label: String,
    val selected: Boolean,
    val onClick: () -> Unit,
)

/**
 * A few choices of which one is active, as joined segments of equal width. When
 * a label does not fit in its share, the segments stack instead of wrapping.
 */
@Composable
fun ChoiceBar(options: List<ChoiceOption>, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    Layout(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .clip(shape)
            // Shows through the gaps between the segments as their dividers.
            .background(scheme.outline)
            .border(1.dp, scheme.outline, shape)
            .padding(1.dp),
        content = {
            options.forEach { option ->
                Box(
                    modifier = Modifier
                        .background(if (option.selected) scheme.primaryContainer else scheme.surface)
                        .selectable(
                            selected = option.selected,
                            role = Role.RadioButton,
                            onClick = option.onClick,
                        )
                        .heightIn(min = FamilyCareDimens.MinTouchTarget)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        color = if (option.selected) scheme.onPrimaryContainer else scheme.onSurface,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val gap = 1.dp.roundToPx()
        val width = constraints.maxWidth
        val count = measurables.size.coerceAtLeast(1)
        val share = (width - gap * (count - 1)) / count
        if (measurables.all { it.maxIntrinsicWidth(Constraints.Infinity) <= share }) {
            val height = measurables.maxOfOrNull { it.minIntrinsicHeight(share) } ?: 0
            val placeables = measurables.mapIndexed { index, measurable ->
                // The last segment takes the pixels the division left over.
                val own = if (index == count - 1) width - (share + gap) * (count - 1) else share
                measurable.measure(Constraints.fixed(own, height))
            }
            layout(width, height) {
                placeables.forEachIndexed { index, placeable -> placeable.placeRelative((share + gap) * index, 0) }
            }
        } else {
            val placeables = measurables.map { it.measure(Constraints(minWidth = width, maxWidth = width)) }
            layout(width, placeables.sumOf { it.height } + gap * (count - 1)) {
                var y = 0
                placeables.forEach {
                    it.placeRelative(0, y)
                    y += it.height + gap
                }
            }
        }
    }
}

@ScalePreviews
@Composable
private fun ChoiceBarPreview() {
    Surface {
        Column(Modifier.padding(16.dp)) {
            ChoiceBar(
                options = listOf(
                    ChoiceOption("Now, 14:08", selected = true) {},
                    ChoiceOption("At 13:00", selected = false) {},
                    ChoiceOption("Other time", selected = false) {},
                ),
            )
        }
    }
}