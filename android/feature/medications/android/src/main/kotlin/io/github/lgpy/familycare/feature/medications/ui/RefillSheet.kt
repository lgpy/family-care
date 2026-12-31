package io.github.lgpy.familycare.feature.medications.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.components.FcIcons
import io.github.lgpy.familycare.feature.medications.domain.MedicationField
import io.github.lgpy.familycare.feature.medications.domain.StockMovementKind
import java.math.BigDecimal
import java.text.DecimalFormatSymbols

/**
 * Restocking: a calculator that adds what came in. A plain number works as it
 * is; a sum ("2 × 60 + 14") is worked out while it is typed.
 *
 * [current] is the stock on the screen now, or null when nobody ever counted
 * it. The result goes to [onQuantityChanged] on every key, so the view model
 * validates and saves it like any typed quantity.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RefillSheet(
    medicine: String,
    stockUnit: String,
    current: BigDecimal?,
    saving: Boolean,
    errors: Set<MedicationField>,
    onQuantityChanged: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var sum by rememberSaveable { mutableStateOf("") }
    val result = StockCalculator.evaluate(sum)
    val valid = stockErrors(result, StockMovementKind.REFILL).isEmpty()
    val locale = LocalConfiguration.current.locales[0]
    val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator

    fun change(next: String) {
        sum = next
        onQuantityChanged(StockCalculator.evaluate(next)?.toPlainString().orEmpty())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column {
                Text(
                    text = stringResource(R.string.meds_stock_refill_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = medicine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SumDisplay(
                sum = StockCalculator.display(sum, separator),
                result = result,
                unit = stockUnitLabel(stockUnit, unitCountOf(result)),
            )
            Keypad(
                separator = separator,
                onKey = { change(StockCalculator.press(sum, it)) },
                onDelete = { change(StockCalculator.delete(sum)) },
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                // The two amounts go under each other when large text leaves no room.
                FlowRow(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = current?.let {
                            stringResource(R.string.meds_refill_now, amountWithUnit(it, stockUnit))
                        } ?: stringResource(R.string.meds_refill_not_counted),
                        modifier = Modifier.padding(end = 12.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (valid && result != null) {
                        Text(
                            text = stringResource(
                                R.string.meds_refill_after,
                                amountWithUnit((current ?: BigDecimal.ZERO) + result, stockUnit),
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            FieldError(
                visible = (result != null && !valid) || MedicationField.STOCK_QUANTITY in errors,
                message = R.string.meds_error_stock_quantity_positive,
            )

            Button(
                onClick = onConfirm,
                enabled = valid && !saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = if (valid && result != null) {
                        stringResource(
                            R.string.meds_refill_add,
                            formatQuantity(result),
                            stockUnitLabel(stockUnit, unitCountOf(result)),
                        )
                    } else {
                        stringResource(R.string.meds_stock_refill_action)
                    },
                )
            }
        }
    }
}

private fun unitCountOf(quantity: BigDecimal?): Int =
    if (quantity != null && quantity.signum() > 0 && quantity <= BigDecimal.ONE) 1 else 2

/** The sum as typed, what it comes to and the unit. */
@Composable
private fun SumDisplay(sum: String, result: BigDecimal?, unit: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                text = sum.ifEmpty { "0" },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
            )
            Text(
                text = result?.let { formatQuantity(it) } ?: "0",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.End,
            )
            Text(
                text = unit,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Four rows of four: digits, the decimal separator, delete and the operators. */
@Composable
private fun Keypad(separator: Char, onKey: (Char) -> Unit, onDelete: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("789/", "456*", "123-").forEach { row ->
            KeyRow {
                row.forEach { key -> Key(key, separator, Modifier.weight(1f), onKey) }
            }
        }
        KeyRow {
            Key('0', separator, Modifier.weight(1f), onKey)
            Key('.', separator, Modifier.weight(1f), onKey)
            KeySurface(
                label = stringResource(R.string.meds_key_delete),
                operator = false,
                onClick = onDelete,
                modifier = Modifier.weight(1f),
            ) {
                Icon(imageVector = FcIcons.Backspace, contentDescription = null)
            }
            Key('+', separator, Modifier.weight(1f), onKey)
        }
    }
}

@Composable
private fun KeyRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun Key(key: Char, separator: Char, modifier: Modifier, onKey: (Char) -> Unit) {
    val label = when (key) {
        '+' -> stringResource(R.string.meds_key_plus)
        '-' -> stringResource(R.string.meds_key_minus)
        '*' -> stringResource(R.string.meds_key_times)
        '/' -> stringResource(R.string.meds_key_divide)
        '.' -> stringResource(R.string.meds_key_decimal)
        else -> key.toString()
    }
    KeySurface(
        label = label,
        operator = key in StockCalculator.OPERATORS,
        onClick = { onKey(key) },
        modifier = modifier,
    ) {
        Text(
            text = StockCalculator.display(key.toString(), separator),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun KeySurface(
    label: String,
    operator: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 52.dp)
            .semantics { contentDescription = label },
        shape = RoundedCornerShape(16.dp),
        color = if (operator) colors.secondaryContainer else colors.surfaceContainerHighest,
        contentColor = if (operator) colors.onSecondaryContainer else colors.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}
