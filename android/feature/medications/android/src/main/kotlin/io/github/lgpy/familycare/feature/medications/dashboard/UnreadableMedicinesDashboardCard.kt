package io.github.lgpy.familycare.feature.medications.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.components.SectionHeader
import io.github.lgpy.familycare.core.ui.dashboard.DashboardActions
import io.github.lgpy.familycare.core.ui.dashboard.DashboardCard
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import io.github.lgpy.familycare.feature.medications.MedicationsRoutes
import org.koin.compose.viewmodel.koinViewModel

/**
 * "Times not known on this phone": the medicines whose schedule this version
 * cannot read, right below today's doses so they are not taken for the whole
 * day (D42). Draws nothing when there are none.
 */
class UnreadableMedicinesDashboardCard : DashboardCard {

    override val order: Int = ORDER

    @Composable
    override fun Content(actions: DashboardActions) {
        val viewModel = koinViewModel<AppVersionsViewModel>()
        val uiState by viewModel.uiState.collectAsState()
        if (uiState.unreadable.isEmpty()) return

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(
                title = stringResource(R.string.meds_unreadable_title),
                icon = FcIcons.Schedule,
            )
            uiState.unreadable.forEach { line ->
                UnreadableRow(
                    line = line,
                    onClick = {
                        actions.onNavigate(
                            MedicationsRoutes.medicationDetail(line.patientId.value, line.medicationId.value),
                        )
                    }.takeIf { line.canOpen },
                )
            }
        }
    }

    companion object {
        /** Right after today's doses (100), before the next seven days (200). */
        const val ORDER: Int = 150
    }
}

/** The attention card's corner radius. */
private val CardRadius = 20.dp

@Composable
private fun UnreadableRow(line: UnreadableLine, onClick: (() -> Unit)?) {
    val outline = FamilyCareTheme.colors.attentionAccent
    val shape = RoundedCornerShape(CardRadius)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .drawWithContent {
                drawContent()
                val stroke = 1.5.dp.toPx()
                val dash = 5.dp.toPx()
                drawRoundRect(
                    color = outline,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(CardRadius.toPx()),
                    style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
                )
            },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = line.medicine.medicine,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.meds_unreadable_supporting, line.medicine.patientName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onClick != null) {
                Icon(
                    imageVector = FcIcons.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}