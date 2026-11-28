package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class FlightTrackTest {

    private val t0 = 1_760_000_000_000L
    private val mPerDegLat = 111_195.0

    @Test
    fun `samples are thinned by time and distance`() {
        val t = FlightTrack(minIntervalMs = 1000, minDistanceM = 2.0)
        assertTrue(t.add(TrackPoint(t0, 52.0, 21.0, 10.0, 0.0)))
        assertFalse(t.add(TrackPoint(t0 + 200, 52.0, 21.0, 10.0, 0.0)))            // za szybko, w miejscu
        assertTrue(t.add(TrackPoint(t0 + 300, 52.0 + 5 / mPerDegLat, 21.0, 10.0, 5.0))) // szybko, ale 5 m dalej
        assertTrue(t.add(TrackPoint(t0 + 1500, 52.0 + 5 / mPerDegLat, 21.0, 10.0, 0.0))) // po >= 1 s
        assertEquals(3, t.points.size)
    }

    @Test
    fun `stats and valid gpx`() {
        val t = FlightTrack()
        for (i in 0..10) t.add(TrackPoint(t0 + i * 1000L, 52.0 + i * 10 / mPerDegLat, 21.0, 30.0 + i, 10.0))
        assertEquals(100.0, t.distance, 0.5)
        assertEquals(10.0, t.durationSec, 1e-9)
        assertEquals(40.0, t.maxAltitude, 0.0)

        val gpx = t.toGpx("Lot <test>")
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(gpx.byteInputStream())
        assertEquals(11, doc.getElementsByTagNameNS("*", "trkpt").length)
        assertTrue(gpx.contains("<ele>30.0</ele>"))
        assertTrue(gpx.contains("2025-10-09T08:53:20Z")) // t0 w UTC
        assertTrue(gpx.contains("Lot &lt;test&gt;"))
    }
}
