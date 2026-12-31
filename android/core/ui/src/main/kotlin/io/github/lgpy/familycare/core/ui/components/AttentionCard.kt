package io.github.lgpy.familycare.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.domain.circle.PatientId
import io.github.lgpy.familycare.core.ui.theme.FamilyCareDimens
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme

/**
 * One row of an [AttentionCard].
 *
 * @param icon The kind (a crossed bell for a phone that will not remind). It
 *   sits in a 36 dp rounded tile tinted with the attention accent.
 * @param patient Set when the row is about one person: their avatar takes the
 *   icon tile's place.
 * @param title The bold one-liner.
 * @param supportingText Optional second line. It wraps; it is never truncated.
 * @param detail Optional short text at the end of the title's line ("11 doses
 *   since 08:00"); it moves under the title when the two do not fit.
 * @param onClick What tapping the row does; the row then shows a chevron.
 */
data class AttentionItem(
    val icon: ImageVector,
    val title: String,
    val supportingText: String? = null,
    val detail: String? = null,
    val onClick: (() -> Unit)? = null,
    val patient: AttentionPatient? = null,
)

/** The person an [AttentionItem] is about. */
data class AttentionPatient(val id: PatientId, val name: String)

/**
 * A small button at the bottom of the card, for what can wait: "5 low".
 *
 * @param description The same in full for TalkBack ("5 medicines are running low").
 */
data class AttentionShortcut(
    val icon: ImageVector,
    val label: String,
    val description: String,
    val onClick: () -> Unit,
)

/**
 * The amber "needs attention" card: the only coloured block at the top of
 * Today.
 *
 * Compact rows separated by thin dividers, then the [shortcuts] side by side.
 * Shortcuts that do not fit on one line continue on the next. Fixed attention
 * colours from [FamilyCareTheme.colors], so an alert looks the same on every
 * phone whatever the wallpaper.
 *
 * Text never truncates: it wraps at word boundaries and the row grows.
 */
@Composable
fun AttentionCard(
    items: List<AttentionItem>,
    modifier: Modifier = Modifier,
    shortcuts: List<AttentionShortcut> = emptyList(),
) {
    val colors = FamilyCareTheme.colors
    val shape = RoundedCornerShape(FamilyCareDimens.CardRadius)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.attentionContainer),
    ) {
        CompositionLocalProvider(LocalContentColor provides colors.onAttentionContainer) {
            items.forEachIndexed { index, item ->
                if (index > 0) AttentionDivider()
                AttentionRowContent(item)
            }
            if (shortcuts.isNotEmpty()) {
                if (items.isNotEmpty()) AttentionDivider()
                ShortcutRow(shortcuts)
            }
        }
    }
}

@Composable
private fun AttentionDivider() {
    HorizontalDivider(color = FamilyCareTheme.colors.onAttentionContainer.copy(alpha = 0.14f))
}

/**
 * The shortcuts at their own widths, sharing what is left of the line equally,
 * so no label wraps while the line has room. What does not fit goes on the next
 * line.
 */
@Composable
private fun ShortcutRow(shortcuts: List<AttentionShortcut>) {
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        content = { shortcuts.forEach { ShortcutButton(it) } },
    ) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val width = constraints.maxWidth
        val lines = mutableListOf<MutableList<Pair<Measurable, Int>>>()
        measurables.forEach { measurable ->
            val natural = measurable.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(width)
            val line = lines.lastOrNull()
            if (line != null && line.sumOf { it.second + gap } + natural <= width) {
                line += measurable to natural
            } else {
                lines += mutableListOf(measurable to natural)
            }
        }
        val placed = lines.map { line ->
            val extra = (width - line.sumOf { it.second } - gap * (line.size - 1)) / line.size
            val height = line.maxOf { (measurable, natural) -> measurable.minIntrinsicHeight(natural + extra) }
            line.map { (measurable, natural) -> measurable.measure(Constraints.fixed(natural + extra, height)) }
        }
        layout(width, placed.sumOf { it.first().height } + gap * (placed.size - 1)) {
            var y = 0
            placed.forEach { line ->
                var x = 0
                line.forEach {
                    it.placeRelative(x, y)
                    x += it.width + gap
                }
                y += line.first().height + gap
            }
        }
    }
}
@Composable
private fun ShortcutButton(shortcut: AttentionShortcut) {
    val accent = FamilyCareTheme.colors.attentionAccent
    val textStyle = MaterialTheme.typography.bodyMedium
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.12f))
            .clickable(role = Role.Button, onClick = shortcut.onClick)
            .heightIn(min = FamilyCareDimens.MinTouchTarget)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            imageVector = shortcut.icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(inlineIconSize(textStyle)),
        )
        Text(
            text = shortcut.label,
            style = textStyle,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { contentDescription = shortcut.description },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttentionRowContent(item: AttentionItem) {
    val colors = FamilyCareTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (item.onClick != null) {
                    Modifier.clickable(onClick = item.onClick)
                } else {
                    Modifier
                },
            )
            .heightIn(min = FamilyCareDimens.MinTouchTarget)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (item.patient != null) {
            PatientAvatar(patientId = item.patient.id, name = item.patient.name)
        } else {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.attentionAccent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = item.icon,
                    contentDescription = null,
                    tint = colors.attentionAccent,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.CenterVertically)
                        .padding(end = 8.dp),
                )
                item.detail?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }
            item.supportingText?.let { supporting ->
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 2.dp),
                    color = LocalContentColor.current.copy(alpha = 0.85f),
                )
            }
        }
        if (item.onClick != null) {
            Icon(
                imageVector = FcIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@ScalePreviews
@Composable
private fun AttentionCardPreview() {
    @Composable
    fun patient(id: String, name: String, detail: String) = AttentionItem(
        icon = FcIcons.MedicationFilled,
        patient = AttentionPatient(PatientId(id), name),
        title = name,
        detail = detail,
        onClick = {},
    )
    FamilyCareTheme(dynamicColor = false) {
        Surface {
            AttentionCard(
                modifier = Modifier.padding(16.dp),
                items = listOf(
                    patient("maria", "Maria", "11 doses since 08:00"),
                    patient("antonio", "António", "1 dose since 13:00"),
                    AttentionItem(
                        icon = FcIcons.Event,
                        title = "Review Metformin",
                        supportingText = "António · keep going or stop?",
                        onClick = {},
                    ),
                ),
                shortcuts = listOf(
                    AttentionShortcut(FcIcons.Schedule, "50 missed", "50 missed doses") {},
                    AttentionShortcut(FcIcons.Inventory2, "5 low", "5 medicines are running low") {},
                    AttentionShortcut(FcIcons.NotificationsOff, "Fix reminders", "Reminders need attention") {},
                ),
            )
        }
    }
}