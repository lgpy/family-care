package io.github.lgpy.familycare.feature.medications.ui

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.core.ui.theme.FamilyCareTheme
import java.math.BigDecimal

/**
 * "9 tablets a day · 3 tablets, 3 times a day", under the amount taken each time.
 *
 * It is there because a daily total typed as the amount of each time looks
 * fine until it is added up. Nothing is shown for a single time, where the two
 * are the same number.
 */
@Composable
fun DailyTotal(quantities: List<BigDecimal>, stockUnit: String, modifier: Modifier = Modifier) {
    if (quantities.size < 2) return
    val total = quantities.fold(BigDecimal.ZERO, BigDecimal::add)
    val colors = FamilyCareTheme.colors

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.attentionContainer,
        contentColor = colors.onAttentionContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = FcIcons.Info,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Column {
                Text(
                    text = stringResource(R.string.meds_daily_total, amountWithUnit(total, stockUnit)),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                )
                if (quantities.all { it.compareTo(quantities.first()) == 0 }) {
                    Text(
                        text = stringResource(
                            R.string.meds_daily_total_detail,
                            amountWithUnit(quantities.first(), stockUnit),
                            quantities.size,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
