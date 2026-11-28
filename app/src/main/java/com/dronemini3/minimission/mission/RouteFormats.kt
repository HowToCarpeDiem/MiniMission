package com.dronemini3.minimission.mission

import com.dronemini3.minimission.tr

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Eksport tras: KML/KMZ (Google Earth) i Litchi CSV. Bez Androida - testowane na JVM.
 * Wysokosci sa zawsze wzgledem startu (tak jak w misji).
 */
object RouteFormats {

    fun exportKml(m: Mission): String = buildString {
        val name = esc(m.name.ifBlank { "MiniMission" })
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<kml xmlns="http://www.opengis.net/kml/2.2">""")
        appendLine("<Document><name>$name</name>")
        if (m.waypoints.size >= 2) {
            appendLine("<Placemark><name>${tr("Route", "Trasa")}</name><LineString><altitudeMode>relativeToGround</altitudeMode><coordinates>")
            m.waypoints.forEach { appendLine(String.format(Locale.US, "%.7f,%.7f,%.1f", it.lng, it.lat, it.altitude)) }
            appendLine("</coordinates></LineString></Placemark>")
        }
        m.waypoints.forEachIndexed { i, w ->
            append("<Placemark><name>${i + 1}</name><ExtendedData>")
            append(data("speed", w.speed)); w.gimbalPitch?.let { append(data("gimbalPitch", it)) }
            w.photoIntervalM?.let { append(data("photoIntervalM", it)) }; w.photoIntervalSec?.let { append(data("photoIntervalSec", it)) }
            if (w.photoAtWaypoint) append("<Data name=\"photoAtWaypoint\"><value>true</value></Data>")
            append("</ExtendedData><Point><altitudeMode>relativeToGround</altitudeMode><coordinates>")
            append(String.format(Locale.US, "%.7f,%.7f,%.1f", w.lng, w.lat, w.altitude))
            appendLine("</coordinates></Point></Placemark>")
        }
        m.survey?.polygon?.takeIf { it.size >= 3 }?.let { poly ->
            appendLine("<Placemark><name>${tr("Area", "Obszar")}</name><Polygon><outerBoundaryIs><LinearRing><coordinates>")
            (poly + poly.first()).forEach { appendLine(String.format(Locale.US, "%.7f,%.7f,0", it.lng, it.lat)) }
            appendLine("</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>")
        }
        appendLine("</Document></kml>")
    }

    fun exportKmz(m: Mission): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("doc.kml"))
            zip.write(exportKml(m).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    // ---------- Litchi CSV ----------

    private val litchiHeader = listOf(
        "latitude", "longitude", "altitude(m)", "heading(deg)", "curvesize(m)", "rotationdir",
        "gimbalmode", "gimbalpitchangle",
    ) + (1..15).flatMap { listOf("actiontype$it", "actionparam$it") } + listOf(
        "altitudemode", "speed(m/s)", "poi_latitude", "poi_longitude", "poi_altitude(m)", "poi_altitudemode",
        "photo_timeinterval", "photo_distinterval",
    )

    fun exportLitchiCsv(m: Mission): String = buildString {
        appendLine(litchiHeader.joinToString(","))
        m.waypoints.forEach { w ->
            val cols = mutableListOf<String>()
            cols += f(w.lat, 7); cols += f(w.lng, 7); cols += f(w.altitude, 1)
            // heading(deg) - Litchi uzywa go w trybie kursu "Custom"; curvesize, rotationdir.
            cols += f(w.heading ?: 0.0, 0); cols += "0"; cols += "0"
            // gimbalmode 2 = interpolacja do kata w punkcie; 0 = bez sterowania.
            cols += if (w.gimbalPitch != null) "2" else "0"; cols += f(w.gimbalPitch ?: 0.0, 0)
            val actions = if (w.photoAtWaypoint) listOf(1 to 0) else emptyList() // 1 = zrob zdjecie
            for (i in 0 until 15) {
                val a = actions.getOrNull(i)
                cols += (a?.first ?: -1).toString(); cols += (a?.second ?: 0).toString()
            }
            cols += "1" // wysokosc wzgledem startu
            cols += f(w.speed, 1)
            cols += f(w.poi?.lat ?: 0.0, 7); cols += f(w.poi?.lng ?: 0.0, 7); cols += "0"; cols += "0"
            cols += f(w.photoIntervalSec ?: -1.0, 1); cols += f(w.photoIntervalM ?: -1.0, 1)
            appendLine(cols.joinToString(","))
        }
    }

    private fun data(n: String, v: Double) = "<Data name=\"$n\"><value>${f(v, 2)}</value></Data>"
    private fun f(v: Double, decimals: Int) = String.format(Locale.US, "%.${decimals}f", v)
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
