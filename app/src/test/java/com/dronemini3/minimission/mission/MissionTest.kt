package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GeoMathTest {

    @Test
    fun `one degree of latitude is about 111 km`() {
        assertEquals(111_195.0, GeoMath.distance(52.0, 21.0, 53.0, 21.0), 50.0)
    }

    @Test
    fun `short distance matches equirectangular approximation`() {
        // Na krotkich dystansach haversine ~ przyblizenie plaskie: dy = dLat*R, dx = dLng*R*cos(lat).
        val lat1 = 52.2318; val lng1 = 21.0060; val lat2 = 52.2480; val lng2 = 21.0152
        val r = 6_371_000.0
        val dy = Math.toRadians(lat2 - lat1) * r
        val dx = Math.toRadians(lng2 - lng1) * r * Math.cos(Math.toRadians((lat1 + lat2) / 2))
        assertEquals(Math.hypot(dx, dy), GeoMath.distance(lat1, lng1, lat2, lng2), 1.0)
    }

    @Test
    fun `distance3d includes altitude difference`() {
        assertEquals(50.0, GeoMath.distance3d(52.0, 21.0, 0.0, 52.0, 21.0, 50.0), 1e-6)
    }

    @Test
    fun `bearing cardinal directions`() {
        assertEquals(0.0, GeoMath.bearing(52.0, 21.0, 53.0, 21.0), 0.01)
        assertEquals(180.0, GeoMath.bearing(53.0, 21.0, 52.0, 21.0), 0.01)
        assertEquals(90.0, GeoMath.bearing(0.0, 21.0, 0.0, 22.0), 0.01)
        assertEquals(270.0, GeoMath.bearing(0.0, 22.0, 0.0, 21.0), 0.01)
    }
}

class MissionEditorTest {

    @Test
    fun `add uses defaults and selects new point`() {
        val e = MissionEditor()
        e.defaultAltitude = 40.0
        e.defaultSpeed = 7.0
        assertTrue(e.add(52.0, 21.0))
        assertEquals(Waypoint(52.0, 21.0, 40.0, 7.0), e.waypoints.single())
        assertEquals(0, e.selected)
    }

    @Test
    fun `defaults are clamped to limits`() {
        val e = MissionEditor()
        e.defaultAltitude = 500.0
        e.defaultSpeed = 0.0
        assertEquals(MissionLimits.MAX_ALTITUDE, e.defaultAltitude, 0.0)
        assertEquals(MissionLimits.MIN_SPEED, e.defaultSpeed, 0.0)
    }

    @Test
    fun `altitude and speed changes are clamped`() {
        val e = MissionEditor()
        e.add(52.0, 21.0)
        e.changeSelectedAltitude(1000.0)
        e.changeSelectedSpeed(-1000.0)
        assertEquals(MissionLimits.MAX_ALTITUDE, e.selectedWaypoint!!.altitude, 0.0)
        assertEquals(MissionLimits.MIN_SPEED, e.selectedWaypoint!!.speed, 0.0)
    }

    @Test
    fun `gimbal pitch starts level and is clamped`() {
        val e = MissionEditor()
        e.add(1.0, 1.0)
        assertNull(e.selectedWaypoint!!.gimbalPitch)
        e.changeSelectedGimbal(-15.0)
        assertEquals(-15.0, e.selectedWaypoint!!.gimbalPitch!!, 0.0)
        e.changeSelectedGimbal(-200.0)
        assertEquals(MissionLimits.MIN_GIMBAL_PITCH, e.selectedWaypoint!!.gimbalPitch!!, 0.0)
        e.changeSelectedGimbal(500.0)
        assertEquals(MissionLimits.MAX_GIMBAL_PITCH, e.selectedWaypoint!!.gimbalPitch!!, 0.0)
    }

    @Test
    fun `apply survey replaces route and clear removes survey`() {
        val e = MissionEditor()
        e.add(1.0, 1.0)
        val plan = SurveyPlan(listOf(GeoPoint(1.0, 1.0), GeoPoint(1.0, 2.0), GeoPoint(2.0, 1.0)), SurveyParams())
        e.applySurvey(plan, listOf(Waypoint(5.0, 5.0, 50.0, 5.0)))
        assertEquals(listOf(5.0), e.waypoints.map { it.lat })
        assertEquals(plan, e.mission.survey)
        assertNull(e.selected)
        e.rename("stara")
        e.clear()
        assertNull(e.mission.survey)
        assertTrue(e.waypoints.isEmpty())
        assertEquals("", e.mission.name)
    }

    @Test
    fun `move and delete affect only the selected point`() {
        val e = MissionEditor()
        e.add(1.0, 1.0)
        e.add(2.0, 2.0)
        e.add(3.0, 3.0)
        e.select(1)
        e.moveSelected(9.0, 9.0)
        assertEquals(listOf(1.0, 9.0, 3.0), e.waypoints.map { it.lat })
        e.deleteSelected()
        assertEquals(listOf(1.0, 3.0), e.waypoints.map { it.lat })
        assertNull(e.selected)
    }

    @Test
    fun `select out of range clears selection`() {
        val e = MissionEditor()
        e.add(1.0, 1.0)
        e.select(5)
        assertNull(e.selected)
    }

    @Test
    fun `user max altitude caps new points, edits and defaults`() {
        val e = MissionEditor()
        e.setMaxAltitude(50.0)
        e.defaultAltitude = 80.0
        assertEquals(50.0, e.defaultAltitude, 0.0)
        e.add(1.0, 1.0)
        e.changeSelectedAltitude(100.0)
        assertEquals(50.0, e.selectedWaypoint!!.altitude, 0.0)
    }

    @Test
    fun `lowering max altitude lowers only points above it`() {
        val e = MissionEditor()
        e.defaultAltitude = 30.0
        e.add(1.0, 1.0)
        e.defaultAltitude = 100.0
        e.add(2.0, 2.0)
        assertEquals(1, e.setMaxAltitude(60.0))
        assertEquals(listOf(30.0, 60.0), e.waypoints.map { it.altitude })
        assertEquals(60.0, e.defaultAltitude, 0.0)
    }

    @Test
    fun `max altitude cannot exceed legal limit or go below minimum`() {
        val e = MissionEditor()
        e.setMaxAltitude(500.0)
        assertEquals(MissionLimits.MAX_ALTITUDE, e.maxAltitude, 0.0)
        e.setMaxAltitude(0.0)
        assertEquals(MissionLimits.MIN_ALTITUDE, e.maxAltitude, 0.0)
    }

    @Test
    fun `loaded mission is clamped to user max altitude`() {
        val e = MissionEditor()
        e.setMaxAltitude(40.0)
        val lowered = e.load(Mission(waypoints = listOf(Waypoint(1.0, 1.0, 90.0, 5.0), Waypoint(2.0, 2.0, 20.0, 5.0))))
        assertEquals(1, lowered)
        assertEquals(listOf(40.0, 20.0), e.waypoints.map { it.altitude })
    }

    @Test
    fun `cannot exceed max waypoints`() {
        val e = MissionEditor()
        repeat(MissionLimits.MAX_WAYPOINTS) { assertTrue(e.add(it.toDouble() / 1000, 0.0)) }
        assertFalse(e.add(1.0, 1.0))
        assertEquals(MissionLimits.MAX_WAYPOINTS, e.waypoints.size)
    }
}

class MissionStatsTest {

    @Test
    fun `stats sum 3d distance and time per segment speed`() {
        val m = Mission(
            waypoints = listOf(
                Waypoint(52.0, 21.0, 30.0, 5.0),
                Waypoint(52.0, 21.0, 60.0, 10.0), // 30 m w gore przy 10 m/s = 3 s
                Waypoint(52.0, 21.0, 30.0, 5.0),  // 30 m w dol przy 5 m/s = 6 s
            )
        )
        val s = m.stats()
        assertEquals(3, s.waypointCount)
        assertEquals(60.0, s.distance, 1e-6)
        assertEquals(9.0, s.durationSec, 1e-6)
        assertEquals(60.0, s.maxAltitude, 0.0)
    }

    @Test
    fun `empty mission has zero stats`() {
        val s = Mission().stats()
        assertEquals(0, s.waypointCount)
        assertEquals(0.0, s.distance, 0.0)
    }
}

class MissionJsonTest {

    private val sample = Mission(
        name = "Test",
        waypoints = listOf(Waypoint(52.1, 21.2, 35.0, 4.0), Waypoint(52.2, 21.3, 50.0, 6.5)),
        finishAction = FinishAction.HOVER,
    )

    @Test
    fun `round trip preserves mission`() {
        assertEquals(sample, MissionJson.fromJson(MissionJson.toJson(sample)))
    }

    @Test
    fun `out of range values from file are clamped`() {
        val json = """{"version":1,"name":"x","waypoints":[{"lat":1,"lng":2,"altitude":999,"speed":99}]}"""
        val wp = MissionJson.fromJson(json).waypoints.single()
        assertEquals(MissionLimits.MAX_ALTITUDE, wp.altitude, 0.0)
        assertEquals(MissionLimits.MAX_SPEED, wp.speed, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown version is rejected`() {
        MissionJson.fromJson("""{"version":42,"waypoints":[]}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `garbage is rejected`() {
        MissionJson.fromJson("to nie jest json")
    }
}

class MissionStoreTest {

    @Test
    fun `save list load delete`() {
        val dir: File = Files.createTempDirectory("missions").toFile()
        try {
            val store = MissionStore(dir)
            val m = Mission(name = "Dom ../../evil", waypoints = listOf(Waypoint(1.0, 2.0, 30.0, 5.0)))
            store.save(m)
            val names = store.list()
            assertEquals(1, names.size)
            // Nazwa pliku oczyszczona - zapis nie wyszedl poza katalog misji.
            assertTrue(File(dir, "missions").listFiles()!!.single().name.endsWith(".json"))
            assertEquals(m.waypoints, store.load(names.single()).waypoints)
            store.delete(names.single())
            assertTrue(store.list().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
