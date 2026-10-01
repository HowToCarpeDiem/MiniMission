package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.math.tan

class SurveyTest {

    // Prostokat ok. 200 m (wschod-zachod) x 100 m (polnoc-poludnie) w okolicy 52N.
    private val lat0 = 52.0
    private val lng0 = 21.0
    private val dLat = 100.0 / 111_195.0
    private val dLng = 200.0 / (111_195.0 * Math.cos(Math.toRadians(lat0)))
    private val rect = listOf(
        GeoPoint(lat0, lng0),
        GeoPoint(lat0, lng0 + dLng),
        GeoPoint(lat0 + dLat, lng0 + dLng),
        GeoPoint(lat0 + dLat, lng0),
    )

    /** Kadr Mini 3 liczony niezaleznie: FOV po przekatnej 82.1 deg, format 4:3 (szer. = 0.8 przekatnej). */
    private fun widthAt(d: Double) = d * 2 * tan(Math.toRadians(41.05)) * 0.8
    private fun heightAt(d: Double) = d * 2 * tan(Math.toRadians(41.05)) * 0.6

    @Test
    fun `camera footprint matches fov formula`() {
        val cam = CameraSpec.MINI_3
        assertEquals(widthAt(50.0), cam.footprintWidth(50.0), 1e-6)
        assertEquals(heightAt(50.0), cam.footprintHeight(50.0), 1e-6)
    }

    @Test
    fun `longest edge direction of wide rectangle is east-west`() {
        assertEquals(90.0, SurveyPlanner.longestEdgeDirection(rect), 0.5)
    }

    @Test
    fun `area of rectangle`() {
        assertEquals(20_000.0, SurveyPlanner.area(rect), 50.0)
    }

    @Test
    fun `nadir survey spacing, line count and gsd`() {
        val r = SurveyPlanner.generate(rect, SurveyParams(altitude = 50.0, speed = 5.0, directionDeg = 0.0))
        assertEquals(widthAt(50.0) * 0.35, r.lineSpacing, 1e-6)
        assertEquals(heightAt(50.0) * 0.25, r.photoSpacing, 1e-6)
        // Linie polnoc-poludnie rozlozone w poprzek 200 m.
        assertEquals(Math.ceil(200.0 / r.lineSpacing).toInt(), r.lineCount)
        assertEquals(r.lineCount * 2, r.waypoints.size)
        assertEquals(widthAt(50.0) / 4000 * 100, r.gsdCm, 1e-6)
    }

    @Test
    fun `waypoints stay inside the area bounds and alternate direction`() {
        val r = SurveyPlanner.generate(rect, SurveyParams(directionDeg = 0.0))
        val eps = 1e-7
        r.waypoints.forEach {
            assertTrue(it.lat in (lat0 - eps)..(lat0 + dLat + eps))
            assertTrue(it.lng in (lng0 - eps)..(lng0 + dLng + eps))
        }
        val lines = r.waypoints.chunked(2)
        // Pierwsza linia na polnoc, druga na poludnie.
        assertTrue(lines[0][1].lat > lines[0][0].lat)
        assertTrue(lines[1][1].lat < lines[1][0].lat)
    }

    @Test
    fun `photos only on survey lines, not on transit legs`() {
        val r = SurveyPlanner.generate(rect, SurveyParams())
        r.waypoints.chunked(2).forEach { (start, end) ->
            assertEquals(null, start.photoIntervalM)
            assertEquals(r.photoSpacing, end.photoIntervalM!!, 1e-9)
        }
        assertTrue(r.waypoints.all { it.gimbalPitch == -90.0 })
    }

    @Test
    fun `speed is limited so the camera keeps up`() {
        val r = SurveyPlanner.generate(rect, SurveyParams(altitude = 30.0, speed = 12.0))
        assertTrue(r.speedLimited)
        assertEquals(r.photoSpacing / CameraSpec.MINI_3.minPhotoIntervalSec, r.speed, 1e-9)
    }

    @Test
    fun `camera speed limit caps survey speed`() {
        val r = SurveyPlanner.generate(rect, SurveyParams(altitude = 80.0, speed = 10.0), maxPhotoSpeed = 4.0)
        assertEquals(4.0, r.speed, 1e-9)
        assertTrue(r.waypoints.all { it.speed == 4.0 })
    }

    @Test
    fun `oblique camera widens spacing by 1 over sin pitch`() {
        val nadir = SurveyPlanner.generate(rect, SurveyParams(gimbalPitch = -90.0))
        val oblique = SurveyPlanner.generate(rect, SurveyParams(gimbalPitch = -60.0))
        assertEquals(nadir.lineSpacing / sin(Math.toRadians(60.0)), oblique.lineSpacing, 1e-6)
    }

    @Test
    fun `cross grid adds perpendicular lines`() {
        val single = SurveyPlanner.generate(rect, SurveyParams(directionDeg = 0.0))
        val cross = SurveyPlanner.generate(rect, SurveyParams(directionDeg = 0.0, crossGrid = true))
        val perpendicular = SurveyPlanner.generate(rect, SurveyParams(directionDeg = 90.0))
        assertEquals(single.lineCount + perpendicular.lineCount, cross.lineCount)
    }

    @Test
    fun `altitude is clamped to user max`() {
        val r = SurveyPlanner.generate(rect, SurveyParams(altitude = 100.0), maxAltitude = 40.0)
        assertEquals(40.0, r.altitude, 0.0)
        assertTrue(r.waypoints.all { it.altitude == 40.0 })
    }

    @Test(expected = SurveyError.TooFewPoints::class)
    fun `needs at least three vertices`() {
        SurveyPlanner.generate(rect.take(2), SurveyParams())
    }

    @Test(expected = SurveyError.TooManyWaypoints::class)
    fun `huge area at low altitude is rejected`() {
        val big = listOf(GeoPoint(52.0, 21.0), GeoPoint(52.0, 21.1), GeoPoint(52.05, 21.1), GeoPoint(52.05, 21.0))
        SurveyPlanner.generate(big, SurveyParams(altitude = 20.0))
    }

    @Test
    fun `mission stats count photos on survey legs`() {
        val r = SurveyPlanner.generate(rect, SurveyParams(directionDeg = 90.0))
        val stats = Mission(waypoints = r.waypoints).stats()
        // Linie wschod-zachod po ok. 200 m -> ok. 200/odstep + 1 zdjec na linie.
        val perLine = (200.0 / r.photoSpacing).toInt() + 1
        assertEquals(perLine * r.lineCount.toDouble(), stats.photoCount.toDouble(), r.lineCount.toDouble())
    }
}

class MissionJsonV2Test {

    @Test
    fun `survey mission round trip`() {
        val plan = SurveyPlan(
            listOf(GeoPoint(52.0, 21.0), GeoPoint(52.0, 21.01), GeoPoint(52.01, 21.0)),
            SurveyParams(altitude = 60.0, gimbalPitch = -70.0, crossGrid = true, directionDeg = 45.0),
        )
        val m = Mission(
            name = "Pole",
            waypoints = listOf(Waypoint(52.0, 21.0, 60.0, 5.0, -70.0, null), Waypoint(52.0, 21.01, 60.0, 5.0, -70.0, 12.5)),
            survey = plan,
        )
        assertEquals(m, MissionJson.fromJson(MissionJson.toJson(m)))
    }

    @Test
    fun `version 1 files still load`() {
        val v1 = """{"version":1,"name":"stara","finishAction":"HOVER",
            "waypoints":[{"lat":52.0,"lng":21.0,"altitude":30,"speed":5}]}"""
        val m = MissionJson.fromJson(v1)
        assertEquals("stara", m.name)
        assertEquals(Waypoint(52.0, 21.0, 30.0, 5.0, null, null), m.waypoints.single())
        assertEquals(null, m.survey)
    }

    @Test
    fun `gimbal pitch from file is clamped`() {
        val json = """{"version":2,"waypoints":[{"lat":1,"lng":2,"altitude":30,"speed":5,"gimbalPitch":45}]}"""
        assertEquals(0.0, MissionJson.fromJson(json).waypoints.single().gimbalPitch!!, 0.0)
    }
}
