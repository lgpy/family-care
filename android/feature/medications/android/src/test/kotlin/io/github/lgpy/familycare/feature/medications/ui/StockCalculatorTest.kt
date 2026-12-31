package io.github.lgpy.familycare.feature.medications.ui

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The restock keypad: what each key does to the sum, and what the sum comes to. */
class StockCalculatorTest {

    private fun typed(keys: String): String = keys.fold("", StockCalculator::press)

    private fun result(keys: String): BigDecimal? = StockCalculator.evaluate(typed(keys))

    private fun assertResult(expected: String, keys: String) {
        val actual = result(keys)
        assertEquals("$keys = $actual", 0, BigDecimal(expected).compareTo(actual))
    }

    @Test
    fun `a plain number is itself`() {
        assertResult("30", "30")
        assertResult("0.5", ".5")
        assertResult("7", "007")
    }

    @Test
    fun `multiplies and divides before adding and subtracting`() {
        assertResult("134", "2*60+14")
        assertResult("134", "14+2*60")
        assertResult("50", "60-2*5")
        assertResult("35", "10+100/4")
        assertResult("5", "10-3-2")
        assertResult("8", "16/4*2")
    }

    @Test
    fun `a sum still being typed counts what is complete`() {
        assertResult("2", "2*")
        assertResult("2", "2.")
        assertNull(result(""))
        assertNull(result("+"))
    }

    @Test
    fun `a second operator replaces the first`() {
        assertEquals("2*", typed("2+*"))
        assertEquals("2+", typed("2.+"))
    }

    @Test
    fun `a number has one decimal point`() {
        assertEquals("1.25+0.5", typed("1.2.5+.5"))
    }

    @Test
    fun `dividing by zero has no result and uneven divisions keep three decimals`() {
        assertNull(result("6/0"))
        assertResult("3.333", "10/3")
    }

    @Test
    fun `delete takes back one key and length is limited`() {
        assertEquals("2*6", StockCalculator.delete("2*60"))
        assertEquals("", StockCalculator.delete(""))
        assertEquals(StockCalculator.MAX_LENGTH, typed("9".repeat(100)).length)
    }

    @Test
    fun `is shown with real signs and the language's separator`() {
        assertEquals("2 × 60 + 1,5", StockCalculator.display("2*60+1.5", ','))
        assertEquals("9 ÷ 3 − 1", StockCalculator.display("9/3-1", '.'))
    }
}
