package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

class HeadingsTest {

    private val lat0 = 52.0
    private val lng0 = 21.0
    private val mPerDegLat = 111_195.0
    private val mPerDegLng = 111_195.0 * cos(Math.toRadians(lat0))

    private fun at(north: Double, east: Double, alt: Double = 30.0, heading: Double? = null) =
        Waypoint(lat0 + north / mPerDegLat, lng0 + east / mPerDegLng, alt, 5.0, heading = heading)

    @Test
    fun `heading follows the leg, fixed heading and poi take priority`() {
        val wps = listOf(at(0.0, 0.0), at(0.0, 50.0), at(50.0, 50.0, heading = 270.0))
        assertNull(Headings.onLegTo(wps, 0)) // dolot z miejsca startu - kierunek nieznany
        assertEquals(90.0, Headings.onLegTo(wps, 1)!!, 0.5)
        assertEquals(270.0, Headings.onLegTo(wps, 2)!!, 1e-9)
        val center = GeoPoint(lat0, lng0)
        val withPoi = listOf(at(0.0, 0.0), at(0.0, 20.0, heading = 0.0).copy(poi = center))
        assertEquals(270.0, Headings.onLegTo(withPoi, 1)!!, 0.5)
    }

    @Test
    fun `vertical leg keeps the heading of the previous leg`() {
        val wps = listOf(at(0.0, 0.0), at(50.0, 0.0), at(50.0, 0.0, alt = 60.0))
        assertEquals(0.0, Headings.onLegTo(wps, 2)!!, 0.5)
    }

    @Test
    fun `editor sets exact values and duplicates a point above`() {
        val e = MissionEditor()
        e.add(lat0, lng0)
        e.setSelectedValues(altitude = 37.4, speed = 3.5, gimbalPitch = -45.0, heading = 450.0)
        val wp = e.selectedWaypoint!!
        assertEquals(37.4, wp.altitude, 1e-9)
        assertEquals(3.5, wp.speed, 1e-9)
        assertEquals(-45.0, wp.gimbalPitch!!, 1e-9)
        assertEquals(90.0, wp.heading!!, 1e-9)
        assertTrue(e.duplicateSelected(10.0))
        assertEquals(2, e.waypoints.size)
        assertEquals(1, e.selected)
        assertEquals(47.4, e.waypoints[1].altitude, 1e-9)
        assertEquals(e.waypoints[0].lat, e.waypoints[1].lat, 0.0)
    }

    @Test
    fun `heading survives json round trip`() {
        val m = Mission(name = "h", waypoints = listOf(at(0.0, 0.0, heading = 123.0), at(10.0, 0.0)))
        val back = MissionJson.fromJson(MissionJson.toJson(m))
        assertEquals(123.0, back.waypoints[0].heading!!, 1e-9)
        assertNull(back.waypoints[1].heading)
    }

    @Test
    fun `controller keeps yaw on a vertical leg and uses fixed heading`() {
        // Punkt nad punktem: kurs drona (45) zostaje, zamiast skoku na polnoc.
        val wps = listOf(at(0.0, 0.0), at(0.0, 0.0, alt = 50.0))
        val c = MissionController(wps)
        var out = c.update(AircraftState(lat0, lng0, 30.0, 45.0, 0.0))
        var t = 0.0
        while (out.targetIndex == 0 && t < 30) { t += 0.1; out = c.update(AircraftState(lat0, lng0, 30.0, 45.0, t)) }
        out = c.update(AircraftState(lat0, lng0, 35.0, 45.0, t + 0.1))
        assertEquals(1, out.targetIndex)
        assertEquals(45.0, out.command.yaw, 1e-6)

        val fixed = MissionController(listOf(at(0.0, 0.0), at(0.0, 100.0, heading = 200.0)))
        var o = fixed.update(AircraftState(lat0, lng0, 30.0, 0.0, 0.0))
        t = 0.0
        while (o.targetIndex == 0 && t < 30) { t += 0.1; o = fixed.update(AircraftState(lat0, lng0, 30.0, 0.0, t)) }
        o = fixed.update(AircraftState(lat0, lng0, 30.0, 0.0, t + 0.1))
        assertTrue("yaw ${o.command.yaw}", abs(MissionController.normalizeYaw(o.command.yaw - 200.0)) < 1e-6)
    }
}
