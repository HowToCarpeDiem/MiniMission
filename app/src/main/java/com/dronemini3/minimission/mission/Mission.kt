package com.dronemini3.minimission.mission

/**
 * Punkt trasy.
 * @param altitude wysokosc wzgledem punktu startu [m] (tak jak raportuje ja dron).
 * @param speed predkosc lotu DO tego punktu [m/s].
 * @param gimbalPitch nachylenie kamery na odcinku DO tego punktu [stopnie, -90 = pionowo w dol];
 *   null = bez zmiany.
 * @param photoIntervalM na odcinku DO tego punktu zdjecie na jego poczatku i potem co tyle metrow;
 *   null = bez zdjec wg odleglosci.
 * @param photoIntervalSec jw., ale co tyle sekund; null = bez zdjec wg czasu.
 * @param photoAtWaypoint po dolocie do punktu: zawis i jedno zdjecie.
 * @param poi punkt obserwacji: na odcinku DO tego punktu dron kieruje sie przodem (kamera) na POI
 *   zamiast wzdluz trasy; null = kurs wzdluz odcinka.
 * @param heading staly kurs drona (przod = kamera) na odcinku DO tego punktu [stopnie, 0 = polnoc,
 *   90 = wschod]; null = wzdluz odcinka. [poi] ma pierwszenstwo.
 */
data class Waypoint(
    val lat: Double,
    val lng: Double,
    val altitude: Double,
    val speed: Double,
    val gimbalPitch: Double? = null,
    val photoIntervalM: Double? = null,
    val photoIntervalSec: Double? = null,
    val photoAtWaypoint: Boolean = false,
    val poi: GeoPoint? = null,
    val heading: Double? = null,
)

/** Co dron robi po osiagnieciu ostatniego punktu. */
enum class FinishAction { RETURN_HOME, HOVER, LAND }

data class Mission(
    val name: String = "",
    val waypoints: List<Waypoint> = emptyList(),
    val finishAction: FinishAction = FinishAction.RETURN_HOME,
    /** Obszar i parametry, z ktorych wygenerowano trase fotograficzna (do ponownej edycji). */
    val survey: SurveyPlan? = null,
    /**
     * Wysokosc przelotu od miejsca startu do punktu 1 [m]: dron wznosi sie na nia pionowo, leci na niej
     * i dopiero nad punktem 1 schodzi/wznosi sie do jego wysokosci. null = wysokosc punktu 1.
     */
    val transitAltitude: Double? = null,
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

    /** Gimbal Mini 3 sterowalny od -90 do +60; w gore nie ma sensu przy fotografowaniu terenu. */
    const val MIN_GIMBAL_PITCH = -90.0
    const val MAX_GIMBAL_PITCH = 0.0

    const val DEFAULT_ALTITUDE = 30.0
    const val DEFAULT_SPEED = 5.0

    fun clampAltitude(v: Double) = v.coerceIn(MIN_ALTITUDE, MAX_ALTITUDE)
    fun clampSpeed(v: Double) = v.coerceIn(MIN_SPEED, MAX_SPEED)
    fun clampGimbalPitch(v: Double) = v.coerceIn(MIN_GIMBAL_PITCH, MAX_GIMBAL_PITCH)
}

data class MissionStats(
    val waypointCount: Int,
    /** Dlugosc trasy 3D od pierwszego do ostatniego punktu [m] (bez dolotu z miejsca startu). */
    val distance: Double,
    /** Szacowany czas przelotu trasy [s], bez przyspieszania/hamowania i dolotu. */
    val durationSec: Double,
    val maxAltitude: Double,
    /** Szacowana liczba zdjec (interwaly na odcinkach + zdjecia w punktach). */
    val photoCount: Int,
)

fun Mission.stats(): MissionStats {
    var distance = 0.0
    var duration = 0.0
    var photos = 0
    // Kolejne odcinki z tym samym interwalem = jeden ciagly przelot - liczone razem.
    var runLength = 0.0
    var runInterval: Double? = null
    fun closeRun() {
        runInterval?.let { photos += (runLength / it).toInt() + 1 }
        runInterval = null
        runLength = 0.0
    }
    waypoints.zipWithNext { a, b ->
        val d = GeoMath.distance3d(a.lat, a.lng, a.altitude, b.lat, b.lng, b.altitude)
        distance += d
        duration += d / b.speed
        if (b.photoIntervalM != runInterval) closeRun()
        b.photoIntervalM?.let { runInterval = it; runLength += d }
        b.photoIntervalSec?.let { photos += (d / b.speed / it).toInt() + 1 }
        if (b.photoAtWaypoint) photos += 1
    }
    closeRun()
    return MissionStats(
        waypointCount = waypoints.size,
        distance = distance,
        durationSec = duration,
        maxAltitude = waypoints.maxOfOrNull { it.altitude } ?: 0.0,
        photoCount = photos,
    )
}
