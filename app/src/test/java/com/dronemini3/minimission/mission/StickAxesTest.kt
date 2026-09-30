package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StickAxesTest {

    /** Symuluje drona z danym "prawdziwym" mapowaniem: jaki ruch da komenda (pitch, roll). */
    private fun response(truth: StickAxes, pitch: Double, roll: Double): Pair<Double, Double> {
        val (a, b) = if (truth.pitchIsNorth) pitch to roll else roll to pitch
        return a * truth.northSign to b * truth.eastSign
    }

    @Test
    fun `measurement recovers every possible mapping and round-trips commands`() {
        for (pitchIsNorth in listOf(true, false)) for (ns in listOf(1, -1)) for (es in listOf(1, -1)) {
            val truth = StickAxes(pitchIsNorth, ns, es)
            val (pn, pe) = response(truth, 2.0, 0.0)
            val (rn, re) = response(truth, 0.0, 2.0)
            val found = StickAxes.fromMeasurement(pn, pe, rn, re)
            assertEquals(truth, found)
            // Komenda "3 m/s na polnoc, 1 m/s na wschod" musi dac dokladnie taki ruch.
            val (p, r) = found!!.toPitchRoll(3.0, 1.0)
            assertEquals(3.0 to 1.0, response(truth, p, r))
        }
    }

    @Test
    fun `too slow or diagonal or same-axis measurements are rejected`() {
        assertNull(StickAxes.fromMeasurement(0.1, 0.0, 0.0, 0.1))     // prawie bez ruchu
        assertNull(StickAxes.fromMeasurement(1.5, 1.5, 0.0, 2.0))     // pitch po skosie
        assertNull(StickAxes.fromMeasurement(2.0, 0.0, -2.0, 0.1))    // obie komendy w osi polnoc
    }

    @Test
    fun `encode decode`() {
        val a = StickAxes(false, -1, 1)
        assertEquals(a, StickAxes.decode(a.encode()))
        assertNull(StickAxes.decode(null))
        assertNull(StickAxes.decode("true,2,1"))
        assertNull(StickAxes.decode("smieci"))
    }
}
