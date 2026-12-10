package atlow.chemi.mymada.settings

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class HourClockTest {
    @Test fun allHoursRingBoundariesAndDragHitBands() {
        // Independent clock-face oracle: outer noon/1..11, inner midnight/13..23.
        for (tick in 0..11) {
            val angle = tick * Math.PI / 6
            assertEquals(if (tick == 0) 12 else tick,
                hourAtPoint((83 * sin(angle)).toFloat(), (-83 * cos(angle)).toFloat(), 100f))
            assertEquals(if (tick == 0) 0 else tick + 12,
                hourAtPoint((60 * sin(angle)).toFloat(), (-60 * cos(angle)).toFloat(), 100f))
        }
        assertEquals(0, hourAtPoint(0f, -71.49f, 100f))
        // Actual fractional midnight tap from baseline run 48507953853.
        assertEquals(0, hourAtPoint(0f, -137.70001f, 229.5f))
        assertEquals(12, hourAtPoint(0f, -71.51f, 100f))
        assertEquals(12, hourAtPoint(21f, -80f, 100f)) // Just before the 15-degree tie.
        assertEquals(1, hourAtPoint(22f, -80f, 100f))
        assertEquals(11, hourAtPoint(-22f, -80f, 100f))
        assertNull(hourAtPoint(0f, 0f, 100f))
        assertNull(hourAtPoint(0f, 43f, 100f))
        assertNull(hourAtPoint(0f, 100f, 100f))
        assertEquals(6, hourAtPoint(0f, 200f, 100f, dragging = true))
        assertEquals(18, hourAtPoint(0f, 10f, 100f, dragging = true))
        assertNull(hourAtPoint(0f, 0f, 100f, dragging = true))
        assertNull(hourAtPoint(Float.NaN, 50f, 100f))
        assertNull(hourAtPoint(50f, 50f, 0f))
    }
}
