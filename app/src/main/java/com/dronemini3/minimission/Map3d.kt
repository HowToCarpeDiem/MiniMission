package com.dronemini3.minimission

import com.dronemini3.minimission.mission.Waypoint
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.toColor
import org.maplibre.android.style.expressions.Expression.toNumber
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionBase
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionHeight
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Widok 3D trasy: MapLibre nie rysuje linii na wysokosci, wiec trasa jest budowana z bryl
 * (fill-extrusion): niebieskie slupki od ziemi do wysokosci kazdego punktu i cienkie "wstegi" odcinkow
 * (zolte = przelot, zielone = zdjecia), schodkowo przy zmianie wysokosci. Budynki 3D daje styl mapy (warstwa building-3d) po pochyleniu kamery.
 */
object Map3d {

    private const val SRC = "route-3d-src"
    private const val LYR = "route-3d"
    private const val EARTH_RADIUS = 6_371_000.0

    private const val PILLAR_M = 1.6
    private const val RIBBON_M = 1.0
    private const val RIBBON_THICK_M = 0.8
    private const val STEP_M = 1.5
    private const val MAX_STEPS = 24

    fun setup(s: Style) {
        s.addSource(GeoJsonSource(SRC))
        s.addLayer(
            FillExtrusionLayer(LYR, SRC).withProperties(
                fillExtrusionColor(toColor(get("color"))),
                fillExtrusionBase(toNumber(get("base"))),
                fillExtrusionHeight(toNumber(get("top"))),
                fillExtrusionOpacity(0.85f),
                visibility(Property.NONE),
            )
        )
    }

    fun setVisible(s: Style, on: Boolean) {
        s.getLayer(LYR)?.setProperties(visibility(if (on) Property.VISIBLE else Property.NONE))
    }

    /** Przebudowuje bryly trasy i slupek drona (na jego aktualnej wysokosci). */
    fun update(s: Style, waypoints: List<Waypoint>, droneLat: Double?, droneLng: Double?, droneAlt: Double?) {
        val features = mutableListOf<Feature>()
        waypoints.forEach { features += box(it.lat, it.lng, PILLAR_M, 0.0, it.altitude, WAYPOINT) }
        waypoints.zipWithNext { a, b ->
            val color = if (b.photoIntervalM != null || b.photoIntervalSec != null) PHOTO else TRANSIT
            // Mapa nie rysuje pochylych bryl: odcinek ze zmiana wysokosci = schodki co ok. STEP_M w pionie,
            // kazdy na swojej wysokosci (wczesniej jedna plaska wstega na sredniej wysokosci).
            val steps = (abs(b.altitude - a.altitude) / STEP_M).toInt().coerceIn(1, MAX_STEPS)
            for (k in 0 until steps) {
                val t0 = k.toDouble() / steps
                val t1 = (k + 1).toDouble() / steps
                val alt = a.altitude + (b.altitude - a.altitude) * (t0 + t1) / 2
                ribbon(lerp(a, b, t0), lerp(a, b, t1))?.let {
                    features += feature(it, alt - RIBBON_THICK_M / 2, alt + RIBBON_THICK_M / 2, color)
                }
            }
        }
        if (droneLat != null && droneLng != null && droneAlt != null && droneAlt > 0.5) {
            features += box(droneLat, droneLng, 2.2, 0.0, droneAlt, DRONE)
        }
        s.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    private fun box(lat: Double, lng: Double, size: Double, base: Double, top: Double, color: String): Feature {
        val h = size / 2
        val ring = listOf(-h to -h, -h to h, h to h, h to -h, -h to -h).map { (n, e) -> offset(lat, lng, n, e) }
        return feature(ring, base, top, color)
    }

    private fun lerp(a: Waypoint, b: Waypoint, t: Double) =
        a.copy(lat = a.lat + (b.lat - a.lat) * t, lng = a.lng + (b.lng - a.lng) * t)

    /** Prostokat szerokosci [RIBBON_M] wzdluz odcinka a-b. */
    private fun ribbon(a: Waypoint, b: Waypoint): List<Point>? {
        val dn = Math.toRadians(b.lat - a.lat) * EARTH_RADIUS
        val de = Math.toRadians(b.lng - a.lng) * EARTH_RADIUS * cos(Math.toRadians(a.lat))
        val len = hypot(dn, de)
        if (len < 0.2) return null
        // Wektor prostopadly o dlugosci polowy szerokosci.
        val pn = -de / len * RIBBON_M / 2
        val pe = dn / len * RIBBON_M / 2
        return listOf(
            offset(a.lat, a.lng, pn, pe), offset(b.lat, b.lng, pn, pe),
            offset(b.lat, b.lng, -pn, -pe), offset(a.lat, a.lng, -pn, -pe), offset(a.lat, a.lng, pn, pe),
        )
    }

    private fun feature(ring: List<Point>, base: Double, top: Double, color: String) =
        Feature.fromGeometry(Polygon.fromLngLats(listOf(ring))).apply {
            addNumberProperty("base", base)
            addNumberProperty("top", top)
            addStringProperty("color", color)
        }

    private fun offset(lat: Double, lng: Double, north: Double, east: Double) = Point.fromLngLat(
        lng + Math.toDegrees(east / (EARTH_RADIUS * cos(Math.toRadians(lat)))),
        lat + Math.toDegrees(north / EARTH_RADIUS),
    )

    private const val WAYPOINT = "#1E88E5"
    private const val PHOTO = "#00E676"
    private const val TRANSIT = "#FFC107"
    private const val DRONE = "#D81B60"
}
