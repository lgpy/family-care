package io.github.lgpy.familycare.feature.medications.ui

import io.github.lgpy.familycare.feature.medications.domain.StockRules
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * The sum typed on the restock keypad, as text: digits, `.` and the operators
 * `+ - * /`, with no spaces ("2*60+14"). Pure, so the rules are unit-tested.
 */
internal object StockCalculator {

    const val OPERATORS: String = "+-*/"

    /** Longer than any real count, short enough to stay readable. */
    const val MAX_LENGTH: Int = 32

    /** [sum] after one tap on [key]: a digit, `.` or an operator. */
    fun press(sum: String, key: Char): String {
        val number = sum.takeLastWhile { it !in OPERATORS }
        val next = when (key) {
            in OPERATORS -> {
                val trimmed = sum.trimEnd('.')
                when {
                    trimmed.isEmpty() -> return sum
                    trimmed.last() in OPERATORS -> trimmed.dropLast(1) + key
                    else -> trimmed + key
                }
            }

            '.' -> when {
                '.' in number -> return sum
                number.isEmpty() -> sum + "0."
                else -> "$sum."
            }

            else -> if (number == "0") sum.dropLast(1) + key else sum + key
        }
        return if (next.length > MAX_LENGTH) sum else next
    }

    fun delete(sum: String): String = sum.dropLast(1)

    /**
     * What [sum] comes to, multiplying and dividing first, or null when nothing
     * is typed or it divides by zero. An operator still waiting for its number
     * is ignored. A division that does not come out even is rounded to the
     * decimals the stock ledger keeps.
     */
    fun evaluate(sum: String): BigDecimal? {
        val complete = sum.trimEnd('.', '+', '-', '*', '/')
        if (complete.isEmpty()) return null

        val numbers = complete.split('+', '-', '*', '/').map { it.toBigDecimalOrNull() ?: return null }
        val operators = complete.filter { it in OPERATORS }

        var total = BigDecimal.ZERO
        var term = numbers.first()
        operators.forEachIndexed { index, operator ->
            val number = numbers[index + 1]
            when (operator) {
                '*' -> term = term.multiply(number)
                '/' -> {
                    if (number.signum() == 0) return null
                    term = term.divide(number, MathContext.DECIMAL64)
                }

                else -> {
                    total = total.add(term)
                    term = if (operator == '-') number.negate() else number
                }
            }
        }
        return total.add(term).let {
            if (it.scale() > StockRules.MAX_DECIMAL_PLACES) {
                it.setScale(StockRules.MAX_DECIMAL_PLACES, RoundingMode.HALF_UP)
            } else {
                it
            }
        }
    }

    /** [sum] as it is shown: "2 × 60 + 14", with the language's [decimalSeparator]. */
    fun display(sum: String, decimalSeparator: Char): String = buildString {
        sum.forEach { char ->
            when (char) {
                '+' -> append(" + ")
                '-' -> append(" − ")
                '*' -> append(" × ")
                '/' -> append(" ÷ ")
                '.' -> append(decimalSeparator)
                else -> append(char)
            }
        }
    }.trim()
}
