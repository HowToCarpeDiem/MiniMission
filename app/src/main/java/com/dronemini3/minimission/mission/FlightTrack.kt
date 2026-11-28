package com.dronemini3.minimission.mission

import com.dronemini3.minimission.tr

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Punkt sladu lotu. [timeMs] - czas UTC w ms, [altitude] - wysokosc wzgledem startu [m]. */
data class TrackPoint(val timeMs: Long, val lat: Double, val lng: Double, val altitude: Double, val speed: Double)

/**
 * Slad lotu: zbierany co [minIntervalMs] (lub po przesunieciu o [minDistanceM]), zapis jako GPX.
 * Czysta logika - zapis do pliku i wybor momentu startu/konca sladu robi FlightRecorder w aplikacji.
 */
class FlightTrack(
    private val minIntervalMs: Long = 1000,
    private val minDistanceM: Double = 2.0,
) {
    private val _points = mutableListOf<TrackPoint>()
    val points: List<TrackPoint> get() = _points

    /** Dodaje punkt, jesli minal czas albo dron przelecial kawalek. Zwraca true, gdy dodano. */
    fun add(p: TrackPoint): Boolean {
        val last = _points.lastOrNull()
        if (last != null) {
            val moved = GeoMath.distance3d(last.lat, last.lng, last.altitude, p.lat, p.lng, p.altitude)
            if (p.timeMs - last.timeMs < minIntervalMs && moved < minDistanceM) return false
        }
        _points += p
        return true
    }

    val distance: Double
        get() = _points.zipWithNext { a, b -> GeoMath.distance(a.lat, a.lng, b.lat, b.lng) }.sum()

    val durationSec: Double
        get() = if (_points.size < 2) 0.0 else (_points.last().timeMs - _points.first().timeMs) / 1000.0

    val maxAltitude: Double get() = _points.maxOfOrNull { it.altitude } ?: 0.0

    /**
     * GPX 1.1. Wysokosc w <ele> jest WZGLEDEM STARTU (dron nie zna dokladnej wysokosci n.p.m.),
     * co opisuje <desc>. Predkosc w rozszerzeniu.
     */
    fun toGpx(name: String): String = buildString {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<gpx version="1.1" creator="MiniMission" xmlns="http://www.topografix.com/GPX/1/1">""")
        appendLine("<metadata><name>${esc(name)}</name><desc>${tr("ele = altitude above the take-off point [m]", "ele = wysokość względem miejsca startu [m]")}</desc></metadata>")
        appendLine("<trk><name>${esc(name)}</name><trkseg>")
        _points.forEach {
            appendLine(
                String.format(
                    Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"><ele>%.1f</ele><time>%s</time><extensions><speed>%.1f</speed></extensions></trkpt>",
                    it.lat, it.lng, it.altitude, iso.format(Date(it.timeMs)), it.speed,
                )
            )
        }
        appendLine("</trkseg></trk></gpx>")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
