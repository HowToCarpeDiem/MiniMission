package com.dronemini3.minimission

import com.dronemini3.minimission.mission.Mission
import com.dronemini3.minimission.mission.StickAxes
import com.dronemini3.minimission.mission.Waypoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

class PreflightTest {

    // Asercje tekstow ponizej sa po polsku; test jezyka angielskiego - osobno.
    @Before fun polish() { Lang.forcePolish = true }
    @After fun reset() { Lang.forcePolish = null }

    @Test
    fun `messages are english when the app language is not polish`() {
        Lang.forcePolish = false
        assertTrue(TakeoffFailure.describe("SHOULD_CHECK_BLADE_INSTALL")!!.contains("propellers"))
        assertTrue(check(t = goodTelemetry.copy(satellites = 3)).errors.any { it.contains("satellites") })
    }

    private val goodTelemetry = Telemetry(
        lat = 52.0, lng = 21.0, altitude = 0.0, homeLat = 52.0, homeLng = 21.0,
        satellites = 14, gpsLevel = "LEVEL_5", batteryPercent = 90,
    )
    private val mission = Mission(waypoints = listOf(Waypoint(52.0005, 21.0, 30.0, 5.0)))
    private val axes = StickAxes(true, 1, 1)

    private fun check(
        m: Mission = mission,
        t: Telemetry? = goodTelemetry,
        age: Long = 100,
        connected: Boolean = true,
        axes: StickAxes? = this.axes,
        sim: Boolean = true,
        maxAlt: Double = 120.0,
    ) = Preflight.check(m, maxAlt, t, age, connected, axes, sim)

    @Test
    fun `all good in simulator`() {
        val r = check()
        assertTrue(r.errors.toString(), r.canStart)
        assertTrue(r.warnings.isEmpty())
    }

    @Test
    fun `blocking problems`() {
        assertFalse(check(m = Mission()).canStart)
        assertFalse(check(connected = false).canStart)
        assertFalse(check(axes = null).canStart)
        assertFalse(check(t = null).canStart)
        // Stojacy dron moze dlugo nie wysylac zmian - o lacznosci decyduje KeyConnection.
        assertTrue(check(age = 60_000).canStart)
        assertFalse(check(t = goodTelemetry.copy(lat = 0.0, lng = 0.0)).canStart)
        assertFalse(check(t = goodTelemetry.copy(satellites = 5)).canStart)
        assertFalse(check(t = goodTelemetry.copy(gpsLevel = "LEVEL_2")).canStart)
        assertFalse(check(t = goodTelemetry.copy(homeLat = null)).canStart)
        assertFalse(check(t = goodTelemetry.copy(batteryPercent = 30), sim = false).canStart)
        assertTrue(check(t = goodTelemetry.copy(batteryPercent = 30), sim = true).canStart)
        assertFalse(check(t = goodTelemetry.copy(batteryPercent = 15), sim = true).canStart)
        assertFalse(check(maxAlt = 20.0).canStart)
        val far = Mission(waypoints = listOf(Waypoint(52.02, 21.0, 30.0, 5.0)))
        assertFalse(check(m = far).canStart)
    }

    @Test
    fun `real flight and long route produce warnings but can start`() {
        val longRoute = Mission(waypoints = listOf(Waypoint(52.0005, 21.0, 30.0, 5.0), Waypoint(52.006, 21.0, 30.0, 5.0)))
        val r = check(m = longRoute, sim = false)
        assertTrue(r.canStart)
        assertTrue(r.warnings.size == 2)
    }

    @Test
    fun `blocked while returning home or waiting to land`() {
        assertFalse(check(t = goodTelemetry.copy(goHomeState = "RETURNING_TO_HOME")).canStart)
        assertFalse(check(t = goodTelemetry.copy(goHomeState = "LANDING")).canStart)
        assertFalse(check(t = goodTelemetry.copy(landingConfirmationNeeded = true)).canStart)
        assertTrue(check(t = goodTelemetry.copy(goHomeState = "IDLE")).canStart)
    }

    @Test
    fun `remote controller battery warning and block`() {
        val r = check(t = goodTelemetry.copy(rcBatteryPercent = 25))
        assertTrue(r.canStart)
        assertTrue(r.warnings.single().contains("pilota"))
        assertFalse(check(t = goodTelemetry.copy(rcBatteryPercent = 15)).canStart)
    }

    @Test
    fun `takeover detection during a mission`() {
        val flying = goodTelemetry.copy(isFlying = true, goHomeState = "IDLE")
        assertTrue(Takeover.reason(flying) == null)
        assertTrue(Takeover.reason(flying.copy(goHomeState = "RETURNING_TO_HOME")) != null)
        assertTrue(Takeover.reason(flying.copy(goHomeState = "LANDING")) != null)
        assertTrue(Takeover.reason(flying.copy(landingConfirmationNeeded = true)) != null)
        assertTrue(Takeover.reason(flying.copy(isFlying = false)) != null)
        // Brak odczytu (null) nie przerywa misji - decyduja inne zabezpieczenia.
        assertTrue(Takeover.reason(flying.copy(isFlying = null, goHomeState = null)) == null)
    }

    @Test
    fun `dji health warnings - serious blocks, caution warns, notice ignored`() {
        val serious = Preflight.check(mission, 120.0, goodTelemetry, 0, true, axes, true,
            health = listOf(HealthItem(HealthItem.SERIOUS, "Kompas wymaga kalibracji")))
        assertFalse(serious.canStart)
        assertTrue(serious.errors.single().contains("Kompas"))

        val caution = Preflight.check(mission, 120.0, goodTelemetry, 0, true, axes, true,
            health = listOf(HealthItem(HealthItem.CAUTION, "Silny wiatr"), HealthItem(1, "Info")))
        assertTrue(caution.canStart)
        assertTrue(caution.warnings.single().contains("Silny wiatr"))
    }

    @Test
    fun `takeoff failure codes are described in polish`() {
        assertTrue(TakeoffFailure.describe("SHOULD_CHECK_BLADE_INSTALL")!!.contains("śmigła"))
        assertTrue(TakeoffFailure.describe("SOME_NEW_CODE") == "SOME_NEW_CODE")
        assertTrue(TakeoffFailure.describe("NONE") == null)
        assertTrue(TakeoffFailure.describe(null) == null)
    }

    @Test
    fun `gps level parsing`() {
        assertTrue(Preflight.gpsLevel("LEVEL_4") == 4)
        assertTrue(Preflight.gpsLevel("UNKNOWN") == null)
        assertTrue(Preflight.gpsLevel(null) == null)
    }
}
