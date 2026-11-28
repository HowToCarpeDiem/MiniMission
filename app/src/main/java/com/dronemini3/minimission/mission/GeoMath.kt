package com.dronemini3.minimission.mission

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Geometria na kuli ziemskiej - wystarczajaca dokladnosc dla tras rzedu kilometrow. */
object GeoMath {

    private const val EARTH_RADIUS = 6_371_000.0

    /** Odleglosc pozioma [m] (haversine). */
    fun distance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val s1 = sin(dLat / 2)
        val s2 = sin(dLng / 2)
        val a = s1 * s1 + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * s2 * s2
        return 2 * EARTH_RADIUS * atan2(sqrt(a), sqrt(1 - a))
    }

    fun distance3d(lat1: Double, lng1: Double, alt1: Double, lat2: Double, lng2: Double, alt2: Double): Double {
        val h = distance(lat1, lng1, lat2, lng2)
        val v = alt2 - alt1
        return sqrt(h * h + v * v)
    }

    /** Azymut poczatkowy z punktu 1 do 2 [stopnie, 0 = polnoc, zgodnie ze wskazowkami zegara]. */
    fun bearing(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lng2 - lng1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Punkt w odleglosci [distance] m od [from] w azymucie [bearingDeg] (0 = polnoc). */
    fun offset(from: GeoPoint, distance: Double, bearingDeg: Double): GeoPoint {
        val b = Math.toRadians(bearingDeg)
        val dn = distance * cos(b)
        val de = distance * sin(b)
        val r = 6_371_000.0
        return GeoPoint(
            from.lat + Math.toDegrees(dn / r),
            from.lng + Math.toDegrees(de / (r * cos(Math.toRadians(from.lat)))),
        )
    }
}
