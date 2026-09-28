package com.dronemini3.minimission.mission

/**
 * Punkt trasy.
 * @param altitude wysokosc wzgledem punktu startu [m] (tak jak raportuje ja dron).
 * @param speed predkosc lotu DO tego punktu [m/s].
 */
data class Waypoint(
    val lat: Double,
    val lng: Double,
    val altitude: Double,
    val speed: Double,
)

/** Co dron robi po osiagnieciu ostatniego punktu. */
enum class FinishAction { RETURN_HOME, HOVER, LAND }

data class Mission(
    val name: String = "",
    val waypoints: List<Waypoint> = emptyList(),
    val finishAction: FinishAction = FinishAction.RETURN_HOME,
)

/**
 * Twarde ograniczenia planera. Wysokosc 120 m = limit kategorii otwartej w UE.
 * Predkosc ponizej maks. Mini 3 (16 m/s w trybie Sport) - lot automatyczny nie powinien byc na granicy mozliwosci.
 */
object MissionLimits {
    const val MIN_ALTITUDE = 5.0
    const val MAX_ALTITUDE = 120.0
    const val MIN_SPEED = 1.0
    const val MAX_SPEED = 12.0
    const val MAX_WAYPOINTS = 99

    const val DEFAULT_ALTITUDE = 30.0
    const val DEFAULT_SPEED = 5.0

    fun clampAltitude(v: Double) = v.coerceIn(MIN_ALTITUDE, MAX_ALTITUDE)
    fun clampSpeed(v: Double) = v.coerceIn(MIN_SPEED, MAX_SPEED)
}

data class MissionStats(
    val waypointCount: Int,
    /** Dlugosc trasy 3D od pierwszego do ostatniego punktu [m] (bez dolotu z miejsca startu). */
    val distance: Double,
    /** Szacowany czas przelotu trasy [s], bez przyspieszania/hamowania i dolotu. */
    val durationSec: Double,
    val maxAltitude: Double,
)

fun Mission.stats(): MissionStats {
    var distance = 0.0
    var duration = 0.0
    waypoints.zipWithNext { a, b ->
        val d = GeoMath.distance3d(a.lat, a.lng, a.altitude, b.lat, b.lng, b.altitude)
        distance += d
        duration += d / b.speed
    }
    return MissionStats(
        waypointCount = waypoints.size,
        distance = distance,
        durationSec = duration,
        maxAltitude = waypoints.maxOfOrNull { it.altitude } ?: 0.0,
    )
}
