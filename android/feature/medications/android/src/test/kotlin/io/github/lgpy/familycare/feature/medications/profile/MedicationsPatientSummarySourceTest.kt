package io.github.lgpy.familycare.feature.medications.profile

import io.github.lgpy.familycare.core.ui.R
import io.github.lgpy.familycare.core.ui.patient.PatientSummaryText
import io.github.lgpy.familycare.feature.medications.FakeStockRepository
import io.github.lgpy.familycare.feature.medications.medication
import io.github.lgpy.familycare.feature.medications.stockOverview
import io.github.lgpy.familycare.feature.medications.stockSummary
import io.github.lgpy.familycare.feature.medications.withRegimens
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The low-stock tag on the Patients list: one medicine by name, more by number. */
class MedicationsPatientSummarySourceTest {

    private val text = object : PatientSummaryText {
        override fun get(id: Int, vararg args: Any?): String = "${args.single()} low"

        override fun quantity(id: Int, quantity: Int, vararg args: Any?): String =
            if (id == R.plurals.patients_summary_medicines_low) "$quantity medicines low" else "$quantity medicines"
    }

    private suspend fun summary(vararg low: Boolean): List<String> {
        val stock = FakeStockRepository()
        stock.overviewsFlow.value = low.mapIndexed { index, isLow ->
            stockOverview(
                item = withRegimens(med = medication(id = "m-$index", name = "Medicine $index")),
                summary = stockSummary(low = isLow),
            )
        }
        return MedicationsPatientSummarySource(stock, text).summary(medication().patientId).first().map { it.text }
    }

    @Test
    fun `one low medicine is named`() = runTest {
        assertEquals(listOf("2 medicines", "Medicine 1 low"), summary(false, true))
    }

    @Test
    fun `several low medicines are counted`() = runTest {
        assertEquals(listOf("3 medicines", "2 medicines low"), summary(true, false, true))
    }

    @Test
    fun `nothing low adds no tag`() = runTest {
        assertEquals(listOf("1 medicines"), summary(false))
    }
}
