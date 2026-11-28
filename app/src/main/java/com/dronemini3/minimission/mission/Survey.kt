package com.dronemini3.minimission.mission

import com.dronemini3.minimission.tr

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class GeoPoint(val lat: Double, val lng: Double)

/**
 * Geometria kamery potrzebna do liczenia pokrycia zdjec.
 * Liczona z przekatnego kata widzenia (dane producenta), nie z wymiarow matrycy -
 * do pokrycia liczy sie tylko stosunek rozmiaru kadru do odleglosci.
 */
data class CameraSpec(
    val diagonalFovDeg: Double,
    val imageWidthPx: Int,
    val imageHeightPx: Int,
    /** Najkrotszy odstep miedzy kolejnymi zdjeciami, ktory aparat realnie wytrzymuje [s]. */
    val minPhotoIntervalSec: Double,
) {
    private val diag = sqrt(imageWidthPx.toDouble() * imageWidthPx + imageHeightPx.toDouble() * imageHeightPx)
    private val diagRatio = 2 * tan(Math.toRadians(diagonalFovDeg / 2))

    /** Szerokosc kadru (dluzszy bok) w metrach z odleglosci [distance]. */
    fun footprintWidth(distance: Double) = distance * diagRatio * imageWidthPx / diag

    /** Wysokosc kadru (krotszy bok) w metrach z odleglosci [distance]. */
    fun footprintHeight(distance: Double) = distance * diagRatio * imageHeightPx / diag

    companion object {
        /**
         * DJI Mini 3 (specyfikacja DJI): FOV 82.1 deg (24 mm ekw.), zdjecia 4:3 12 MP = 4000x3000
         * (szerokosc potwierdzona w EXIF zdjec, aparat FC3682). 2 s = najkrotszy interwal zdjec (JPEG).
         * Aplikacja ustawia format 4:3 przed misja - domyslne 16:9 zmniejsza pokrycie wzdluz linii.
         */
        val MINI_3 = CameraSpec(82.1, 4000, 3000, 2.0)
    }
}

/**
 * Parametry misji fotograficznej obszaru.
 * @param gimbalPitch -90 = zdjecia pionowe (ortofotomapa); np. -60 dla modeli 3D.
 * @param frontOverlap pokrycie kolejnych zdjec wzdluz linii (0..1).
 * @param sideOverlap pokrycie sasiednich linii (0..1).
 * @param directionDeg kierunek linii lotu, azymut 0..180 (0 = polnoc-poludnie).
 * @param crossGrid druga siatka prostopadla do pierwszej (lepsze modele 3D, 2x dluzszy lot).
 */
data class SurveyParams(
    val altitude: Double = 50.0,
    val speed: Double = 5.0,
    val gimbalPitch: Double = -90.0,
    val frontOverlap: Double = 0.75,
    val sideOverlap: Double = 0.65,
    val directionDeg: Double = 0.0,
    val crossGrid: Boolean = false,
) {
    companion object {
        const val MIN_OVERLAP = 0.5
        const val MAX_OVERLAP = 0.9
        /** Ponizej ok. -30 kamera patrzy bardziej przed siebie niz w dol - pokrycie traci sens. */
        const val MAX_SURVEY_PITCH = -30.0
    }
}

data class SurveyPlan(val polygon: List<GeoPoint>, val params: SurveyParams)

data class SurveyResult(
    val waypoints: List<Waypoint>,
    val lineCount: Int,
    val areaM2: Double,
    /** Rozstaw linii [m]. */
    val lineSpacing: Double,
    /** Odstep miedzy zdjeciami wzdluz linii [m]. */
    val photoSpacing: Double,
    /** Rozdzielczosc terenowa w srodku kadru [cm/px]. */
    val gsdCm: Double,
    /** Faktycznie uzyta predkosc (moze byc nizsza od zadanej - patrz [speedLimited]). */
    val speed: Double,
    val speedLimited: Boolean,
    /** Wysokosc po przycieciu do limitu. */
    val altitude: Double,
)

sealed class SurveyError(message: String) : Exception(message) {
    class TooFewPoints : SurveyError(tr("The area needs at least 3 corners", "Obszar musi mieć co najmniej 3 wierzchołki"))
    class TooManyWaypoints(val needed: Int) :
        SurveyError(tr("Too many route points", "Za dużo punktów trasy") + " ($needed > ${MissionLimits.MAX_WAYPOINTS})")
}

/**
 * Generuje trase "kosiarka" (boustrophedon) pokrywajaca wielokat.
 * Liczy w lokalnym ukladzie plaskim (metry) wokol srodka obszaru - dla obszarow
 * rzedu kilometrow blad jest pomijalny.
 */
object SurveyPlanner {

    private const val EARTH_RADIUS = 6_371_000.0

    /**
     * @param maxAltitude limit uzytkownika - wysokosc misji jest do niego przycinana.
     * @throws SurveyError gdy obszar jest niepoprawny albo wymagalby za wielu punktow.
     */
    fun generate(
        polygon: List<GeoPoint>,
        params: SurveyParams,
        maxAltitude: Double = MissionLimits.MAX_ALTITUDE,
        /** Limit predkosci przy zdjeciach z ustawien aparatu (patrz [CameraSettings.maxPhotoSpeed]). */
        maxPhotoSpeed: Double = MissionLimits.MAX_SPEED,
        camera: CameraSpec = CameraSpec.MINI_3,
    ): SurveyResult {
        if (polygon.size < 3) throw SurveyError.TooFewPoints()

        val altitude = params.altitude.coerceIn(MissionLimits.MIN_ALTITUDE, maxAltitude)
        val pitch = params.gimbalPitch.coerceIn(MissionLimits.MIN_GIMBAL_PITCH, SurveyParams.MAX_SURVEY_PITCH)
        val front = params.frontOverlap.coerceIn(SurveyParams.MIN_OVERLAP, SurveyParams.MAX_OVERLAP)
        val side = params.sideOverlap.coerceIn(SurveyParams.MIN_OVERLAP, SurveyParams.MAX_OVERLAP)

        // Przy pochylonej kamerze odleglosc do srodka kadru rosnie: d = h / sin(|pitch|).
        // To przyblizenie (kadr ukosny jest trapezem), ale wystarcza do rozstawu linii.
        val distance = altitude / sin(Math.toRadians(abs(pitch)))
        // Dluzszy bok kadru w poprzek linii lotu -> mniej linii.
        val lineSpacing = camera.footprintWidth(distance) * (1 - side)
        val photoSpacing = camera.footprintHeight(distance) * (1 - front)
        val gsdCm = camera.footprintWidth(distance) / camera.imageWidthPx * 100

        val maxSpeedForPhotos = photoSpacing / camera.minPhotoIntervalSec
        val requested = MissionLimits.clampSpeed(minOf(params.speed, maxPhotoSpeed))
        val speed = minOf(requested, maxSpeedForPhotos).coerceAtLeast(MissionLimits.MIN_SPEED)

        val origin = centroid(polygon)
        val local = polygon.map { toLocal(it, origin) }

        val passes = mutableListOf(params.directionDeg)
        if (params.crossGrid) passes += params.directionDeg + 90.0

        val waypoints = mutableListOf<Waypoint>()
        var lineCount = 0
        for (dir in passes) {
            val lines = sweepLines(local, dir, lineSpacing)
            lineCount += lines.size
            lines.forEach { (start, end) ->
                val a = toGeo(start, origin)
                val b = toGeo(end, origin)
                // Dolot do poczatku linii bez zdjec, linia ze zdjeciami.
                waypoints += Waypoint(a.lat, a.lng, altitude, speed, pitch, null)
                waypoints += Waypoint(b.lat, b.lng, altitude, speed, pitch, photoSpacing)
            }
        }
        if (waypoints.size > MissionLimits.MAX_WAYPOINTS) throw SurveyError.TooManyWaypoints(waypoints.size)

        return SurveyResult(
            waypoints = waypoints,
            lineCount = lineCount,
            areaM2 = localArea(local),
            lineSpacing = lineSpacing,
            photoSpacing = photoSpacing,
            gsdCm = gsdCm,
            speed = speed,
            speedLimited = speed < requested,
            altitude = altitude,
        )
    }

    /**
     * Azymut najdluzszego boku (0..180) - linie rownolegle do niego daja najmniej zawrotek.
     */
    fun longestEdgeDirection(polygon: List<GeoPoint>): Double {
        if (polygon.size < 2) return 0.0
        val (a, b) = polygon.indices
            .map { polygon[it] to polygon[(it + 1) % polygon.size] }
            .maxBy { (p, q) -> GeoMath.distance(p.lat, p.lng, q.lat, q.lng) }
        return GeoMath.bearing(a.lat, a.lng, b.lat, b.lng) % 180.0
    }

    /** Pole wielokata [m2]. */
    fun area(polygon: List<GeoPoint>): Double =
        if (polygon.size < 3) 0.0 else centroid(polygon).let { o -> localArea(polygon.map { toLocal(it, o) }) }

    // ---------- Geometria w ukladzie lokalnym (x = wschod, y = polnoc, metry) ----------

    private data class Xy(val x: Double, val y: Double)

    /**
     * Linie rownolegle do azymutu [dirDeg] co [spacing] m, przyciete do wielokata,
     * w kolejnosci "kosiarki" (co druga odwrocona).
     */
    private fun sweepLines(poly: List<Xy>, dirDeg: Double, spacing: Double): List<Pair<Xy, Xy>> {
        val t = Math.toRadians(dirDeg)
        val ux = sin(t); val uy = cos(t)   // wzdluz linii
        val vx = -uy; val vy = ux          // w poprzek linii
        fun along(p: Xy) = p.x * ux + p.y * uy
        fun across(p: Xy) = p.x * vx + p.y * vy
        fun back(u: Double, v: Double) = Xy(u * ux + v * vx, u * uy + v * vy)

        val vs = poly.map(::across)
        val vMin = vs.min(); val vMax = vs.max()
        val width = vMax - vMin
        val count = maxOf(1, ceil(width / spacing).toInt())
        // Rozklad linii symetrycznie w pasie obszaru.
        val step = width / count
        val result = mutableListOf<Pair<Xy, Xy>>()
        for (i in 0 until count) {
            val v = vMin + step * (i + 0.5)
            val hits = mutableListOf<Double>()
            for (k in poly.indices) {
                val p = poly[k]; val q = poly[(k + 1) % poly.size]
                val pv = across(p); val qv = across(q)
                if ((pv <= v && qv > v) || (qv <= v && pv > v)) {
                    val f = (v - pv) / (qv - pv)
                    hits += along(p) + f * (along(q) - along(p))
                }
            }
            if (hits.size < 2) continue
            // Dla wielokatow wkleslych leci od skrajnego do skrajnego przeciecia (przelatuje nad wcieciem).
            val u0 = hits.min(); val u1 = hits.max()
            val seg = if (result.size % 2 == 0) back(u0, v) to back(u1, v) else back(u1, v) to back(u0, v)
            result += seg
        }
        return result
    }

    private fun localArea(poly: List<Xy>): Double {
        var s = 0.0
        for (i in poly.indices) {
            val p = poly[i]; val q = poly[(i + 1) % poly.size]
            s += p.x * q.y - q.x * p.y
        }
        return abs(s) / 2
    }

    private fun centroid(poly: List<GeoPoint>) = GeoPoint(poly.map { it.lat }.average(), poly.map { it.lng }.average())

    private fun toLocal(p: GeoPoint, o: GeoPoint) = Xy(
        x = Math.toRadians(p.lng - o.lng) * EARTH_RADIUS * cos(Math.toRadians(o.lat)),
        y = Math.toRadians(p.lat - o.lat) * EARTH_RADIUS,
    )

    private fun toGeo(p: Xy, o: GeoPoint) = GeoPoint(
        lat = o.lat + Math.toDegrees(p.y / EARTH_RADIUS),
        lng = o.lng + Math.toDegrees(p.x / (EARTH_RADIUS * cos(Math.toRadians(o.lat)))),
    )
}
