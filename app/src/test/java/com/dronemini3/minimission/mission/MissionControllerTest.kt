package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Testy nawigacji na prostym modelu drona: predkosc dazy do zadanej z opoznieniem (tau),
 * pozycja calkowana co [dt]. Wystarcza, zeby sprawdzic logike - nie aerodynamike.
 */
class MissionControllerTest {

    private val lat0 = 52.0
    private val lng0 = 21.0
    private val mPerDegLat = 111_195.0
    private val mPerDegLng = 111_195.0 * cos(Math.toRadians(lat0))

    /** Punkt [north] m na polnoc i [east] m na wschod od (lat0, lng0). */
    private fun at(north: Double, east: Double, alt: Double = 30.0, speed: Double = 5.0) =
        Waypoint(lat0 + north / mPerDegLat, lng0 + east / mPerDegLng, alt, speed)

    private data class Photo(val t: Double, val north: Double, val east: Double, val speed: Double, val yawError: Double = 0.0)

    private class Run(
        val finished: Boolean,
        val visited: List<Int>,
        val photos: List<Photo>,
        val gimbal: List<Double>,
        val maxHSpeed: Double,
        val maxVSpeed: Double,
        val track: List<DoubleArray>, // [t, north, east, alt, phaseOrdinal]
        val time: Double,
    )

    private fun simulate(
        wps: List<Waypoint>,
        config: MissionController.Config = MissionController.Config(),
        startAlt: Double = 1.2,
        dt: Double = 0.1,
        tau: Double = 0.5,
        maxTime: Double = 1800.0,
    ): Run {
        val c = MissionController(wps, config)
        var n = 0.0; var e = 0.0; var alt = startAlt
        // Kurs dazy do zadanego z ograniczona predkoscia obrotu (jak prawdziwy dron).
        var yaw = 0.0
        val yawRate = 60.0
        var vn = 0.0; var ve = 0.0; var vu = 0.0
        var t = 0.0
        val visited = mutableListOf<Int>()
        val photos = mutableListOf<Photo>()
        val gimbal = mutableListOf<Double>()
        val track = mutableListOf<DoubleArray>()
        var maxH = 0.0; var maxV = 0.0
        while (t < maxTime && !c.isFinished) {
            val out = c.update(AircraftState(lat0 + n / mPerDegLat, lng0 + e / mPerDegLng, alt, yaw, t))
            if (visited.lastOrNull() != out.targetIndex) visited += out.targetIndex
            out.actions.forEach {
                when (it) {
                    MissionAction.TakePhoto -> photos += Photo(t, n, e, hypot(vn, ve), kotlin.math.abs(MissionController.normalizeYaw(yaw - out.command.yaw)))
                    is MissionAction.SetGimbal -> gimbal += it.pitch
                }
            }
            maxH = maxOf(maxH, hypot(out.command.north, out.command.east))
            maxV = maxOf(maxV, abs(out.command.up))
            val k = dt / tau
            vn += (out.command.north - vn) * k
            ve += (out.command.east - ve) * k
            vu += (out.command.up - vu) * k
            n += vn * dt; e += ve * dt; alt += vu * dt
            val dy = MissionController.normalizeYaw(out.command.yaw - yaw)
            yaw = MissionController.normalizeYaw(yaw + dy.coerceIn(-yawRate * dt, yawRate * dt))
            track += doubleArrayOf(t, n, e, alt, out.phase.ordinal.toDouble())
            t += dt
        }
        return Run(c.isFinished, visited, photos, gimbal, maxH, maxV, track, t)
    }

    @Test
    fun `visits all waypoints in order and finishes near the last one`() {
        val wps = listOf(at(0.0, 50.0), at(60.0, 50.0), at(60.0, -20.0, alt = 40.0), at(0.0, 0.0))
        val r = simulate(wps)
        assertTrue(r.finished)
        assertEquals(listOf(0, 1, 2, 3), r.visited)
        val last = r.track.last()
        assertTrue("koniec ${last[1]}, ${last[2]}", hypot(last[1], last[2]) < 2.0)
        assertEquals(30.0, last[3], 1.5)
    }

    @Test
    fun `climbs vertically before moving horizontally`() {
        val r = simulate(listOf(at(0.0, 100.0, alt = 40.0)))
        val climbing = r.track.filter { it[4].toInt() == MissionPhase.CLIMB.ordinal }
        assertTrue(climbing.isNotEmpty())
        climbing.forEach { assertTrue("dryf w czasie wznoszenia", hypot(it[1], it[2]) < 0.5) }
        // Pierwszy wyrazny ruch poziomy dopiero blisko wysokosci punktu.
        val firstMove = r.track.first { hypot(it[1], it[2]) > 1.0 }
        assertTrue("wysokosc przy starcie dolotu: ${firstMove[3]}", firstMove[3] > 38.0)
    }

    @Test
    fun `when above first waypoint holds altitude during transit and descends over it`() {
        val r = simulate(listOf(at(0.0, 100.0, alt = 20.0)), startAlt = 50.0)
        assertTrue(r.finished)
        // W polowie drogi dron nadal jest wysoko.
        val mid = r.track.first { it[2] > 50.0 }
        assertTrue("wysokosc w polowie: ${mid[3]}", mid[3] > 45.0)
        assertEquals(20.0, r.track.last()[3], 1.5)
    }

    @Test
    fun `respects leg speed and vertical limit`() {
        val wps = listOf(at(0.0, 0.0, alt = 30.0, speed = 3.0), at(0.0, 200.0, alt = 60.0, speed = 7.0))
        val r = simulate(wps)
        assertTrue(r.maxHSpeed <= 7.0 + 1e-9)
        assertTrue(r.maxVSpeed <= 2.0 + 1e-9)
    }

    @Test
    fun `survey photos keep spacing and count close to estimate`() {
        val rect = listOf(
            GeoPoint(lat0, lng0), GeoPoint(lat0, lng0 + 150 / mPerDegLng),
            GeoPoint(lat0 + 80 / mPerDegLat, lng0 + 150 / mPerDegLng), GeoPoint(lat0 + 80 / mPerDegLat, lng0),
        )
        val survey = SurveyPlanner.generate(rect, SurveyParams(altitude = 40.0, speed = 5.0, directionDeg = 90.0))
        val r = simulate(survey.waypoints, startAlt = 40.0)
        assertTrue(r.finished)
        val expected = Mission(waypoints = survey.waypoints).stats().photoCount
        assertTrue("zdjec ${r.photos.size}, szacunek $expected", abs(r.photos.size - expected) <= survey.lineCount)
        // Kolejne zdjecia nigdy blizej niz ~interwal (poza przejsciem miedzy liniami) i nie czesciej niz co 2 s.
        val gaps = r.photos.zipWithNext { a, b -> hypot(b.north - a.north, b.east - a.east) }
        val inLine = gaps.filter { it < survey.photoSpacing * 1.5 }.sorted()
        assertEquals("typowy odstep w pasie", survey.photoSpacing, inLine[inLine.size / 2], survey.photoSpacing * 0.1)
        r.photos.zipWithNext { a, b ->
            assertTrue("odstep czasu ${b.t - a.t}", b.t - a.t >= 2.0 - 1e-9)
            val d = hypot(b.north - a.north, b.east - a.east)
            // Zdjecie na koncu pasa celowo juz po polowie odstepu (pokrycie konca pasa), pozostale co pelny odstep.
            assertTrue("odstep $d < polowa ${survey.photoSpacing}", d >= survey.photoSpacing * 0.5 - 0.5)
        }
    }

    @Test
    fun `time interval photos on a leg`() {
        val wps = listOf(at(0.0, 0.0), at(0.0, 100.0).copy(photoIntervalSec = 3.0))
        val r = simulate(wps, startAlt = 30.0)
        assertTrue(r.photos.size >= 6)
        r.photos.zipWithNext { a, b -> assertTrue(b.t - a.t >= 3.0 - 1e-9) }
    }

    @Test
    fun `interval shorter than camera limit is stretched to 2 s`() {
        val wps = listOf(at(0.0, 0.0), at(0.0, 100.0, speed = 10.0).copy(photoIntervalM = 5.0))
        val r = simulate(wps, startAlt = 30.0)
        r.photos.zipWithNext { a, b -> assertTrue(b.t - a.t >= 2.0 - 1e-9) }
    }

    @Test
    fun `photo at waypoint is taken while hovering`() {
        val wps = listOf(at(0.0, 0.0), at(0.0, 60.0).copy(photoAtWaypoint = true), at(0.0, 120.0))
        val r = simulate(wps, startAlt = 30.0)
        assertTrue(r.finished)
        assertEquals(1, r.photos.size)
        val p = r.photos.single()
        assertEquals(60.0, p.east, 2.0)
        assertTrue("predkosc przy zdjeciu ${p.speed}", p.speed < 0.5)
    }

    @Test
    fun `no photos when none are configured`() {
        val r = simulate(listOf(at(0.0, 0.0), at(0.0, 80.0), at(40.0, 80.0)))
        assertTrue(r.photos.isEmpty())
    }

    @Test
    fun `gimbal is set only when the angle changes`() {
        val wps = listOf(
            at(0.0, 0.0).copy(gimbalPitch = -90.0),
            at(0.0, 30.0).copy(gimbalPitch = -90.0),
            at(0.0, 60.0).copy(gimbalPitch = -45.0),
            at(0.0, 90.0),
        )
        val r = simulate(wps, startAlt = 30.0)
        assertEquals(listOf(-90.0, -45.0), r.gimbal)
    }

    @Test
    fun `single waypoint mission finishes`() {
        val r = simulate(listOf(at(10.0, 10.0)))
        assertTrue(r.finished)
        assertFalse(r.photos.isNotEmpty())
    }

    @Test
    fun `photo legs respect camera speed limit, transit legs do not`() {
        val wps = listOf(
            at(0.0, 0.0, speed = 10.0),
            at(0.0, 150.0, speed = 10.0).copy(photoIntervalM = 20.0),
            at(0.0, 300.0, speed = 10.0),
        )
        val r = simulate(wps, startAlt = 30.0, config = MissionController.Config(maxPhotoLegSpeed = 4.0))
        assertTrue(r.finished)
        // Faza LEG do punktu 2 (ze zdjeciami): predkosc <= 4 m/s; do punktu 3 (bez zdjec) szybciej.
        val speeds = r.track.zipWithNext { a, b -> Triple(b[2], hypot(b[1] - a[1], b[2] - a[2]) / (b[0] - a[0]), b[4]) }
        val photoLeg = speeds.filter { it.first in 20.0..130.0 }
        val transit = speeds.filter { it.first in 170.0..280.0 }
        assertTrue("maks. na odcinku ze zdjeciami: ${photoLeg.maxOf { it.second }}", photoLeg.maxOf { it.second } <= 4.0 + 0.05)
        assertTrue("maks. na przelocie: ${transit.maxOf { it.second }}", transit.maxOf { it.second } > 8.0)
    }

    @Test
    fun `no photo is taken while the drone is still turning onto a line`() {
        // Zawrot 180 stopni miedzy pasami (jak w realnym locie), zdjecia na obu pasach.
        val wps = listOf(
            at(0.0, 0.0), at(0.0, 120.0).copy(photoIntervalM = 15.0),
            at(25.0, 120.0), at(25.0, 0.0).copy(photoIntervalM = 15.0),
        )
        val r = simulate(wps, startAlt = 30.0)
        assertTrue(r.finished)
        assertTrue(r.photos.size >= 14)
        r.photos.forEach { assertTrue("zdjecie przy bledzie kursu ${it.yawError}", it.yawError <= 10.0 + 1e-9) }
    }

    @Test
    fun `climbs to transit altitude before flying to a low first point`() {
        val wps = listOf(at(60.0, 0.0, alt = 10.0), at(60.0, 30.0, alt = 10.0))
        val r = simulate(wps, MissionController.Config(transitAltitude = 40.0))
        assertTrue(r.finished)
        // Zanim dron przeleci 5 m w poziomie, jest juz prawie na 40 m.
        val firstMove = r.track.first { hypot(it[1], it[2]) > 5.0 }
        assertTrue("wysokosc przy starcie przelotu: ${firstMove[3]}", firstMove[3] > 38.0)
        // W polowie drogi do punktu 1 nadal na wysokosci przelotu.
        val mid = r.track.first { it[1] > 30.0 }
        assertTrue("wysokosc w polowie: ${mid[3]}", mid[3] > 38.0)
    }
}
