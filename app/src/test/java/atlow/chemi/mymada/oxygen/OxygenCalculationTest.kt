package atlow.chemi.mymada.oxygen

import org.junit.Assert.*
import org.junit.Test

class OxygenCalculationTest {
    @Test fun conversionBoundariesAndInvalidInput() {
        assertEquals(24, OxygenCalculation.minutes("100", false))
        assertEquals(200, OxygenCalculation.minutes("100", true))
        assertEquals(198, OxygenCalculation.minutes(OxygenCalculation.atmFromPsi("1499")!!, true))
        assertEquals("99", OxygenCalculation.atmFromPsi("1499"))
        assertEquals("100", OxygenCalculation.atmFromPsi("1500"))
        assertEquals("0", OxygenCalculation.atmFromPsi("14"))
        assertEquals("1", OxygenCalculation.atmFromPsi("15"))
        assertEquals("999", OxygenCalculation.atmFromPsi("14985"))
        assertNull(OxygenCalculation.atmFromPsi("14986"))
        assertNull(OxygenCalculation.psiFromAtm("1000"))
        assertEquals("14985", OxygenCalculation.psiFromAtm("999"))
        assertEquals(239, OxygenCalculation.minutes("999", false))
        assertEquals(1998, OxygenCalculation.minutes("999", true))
        assertEquals(0, OxygenCalculation.minutes("", true))
        assertEquals(0, OxygenCalculation.minutes("0", false))
        assertNull(OxygenCalculation.atmFromPsi(""))
        listOf("-1", "1.5", "١", "1000", "x", "999999999999999999999").forEach {
            assertFalse(OxygenCalculation.validInput(it, OxygenCalculation.MAX_ATM))
        }
        assertTrue(OxygenCalculation.validInput("999", OxygenCalculation.MAX_ATM))
        assertTrue(OxygenCalculation.validInput("14985", OxygenCalculation.MAX_PSI))
        assertFalse(OxygenCalculation.validInput("14986", OxygenCalculation.MAX_PSI))
        assertTrue(OxygenCalculation.validInput("000", OxygenCalculation.MAX_ATM))
    }
}
