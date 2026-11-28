package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class RouteFormatsTest {

    private val mission = Mission(
        name = "Pole & dom",
        waypoints = listOf(
            Waypoint(52.1, 21.1, 30.0, 5.0),
            Waypoint(52.1005, 21.1, 40.0, 4.0, gimbalPitch = -60.0, photoIntervalM = 10.0),
            Waypoint(52.101, 21.1005, 45.0, 3.0, photoAtWaypoint = true, heading = 90.0),
        ),
    )

    @Test
    fun `kml export is valid xml with every point and its altitude`() {
        val kml = RouteFormats.exportKml(mission)
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(ByteArrayInputStream(kml.toByteArray()))
        assertEquals("Pole & dom", doc.getElementsByTagNameNS("*", "Document").item(0).firstChild.textContent)
        // Linia trasy + 3 punkty.
        assertEquals(4, doc.getElementsByTagNameNS("*", "Placemark").length)
        assertTrue(kml.contains("21.1005000,52.1010000,45.0"))
    }

    @Test
    fun `kmz contains the kml`() {
        val zip = ZipInputStream(ByteArrayInputStream(RouteFormats.exportKmz(mission)))
        val entry = zip.nextEntry
        assertTrue(entry.name.endsWith(".kml"))
        assertTrue(zip.readBytes().toString(Charsets.UTF_8).contains("<kml"))
    }

    @Test
    fun `litchi csv has one row per point with altitude, heading, camera and photos`() {
        val lines = RouteFormats.exportLitchiCsv(mission).trim().lines()
        assertEquals(4, lines.size)
        val header = lines[0].split(',')
        fun col(row: Int, name: String) = lines[row].split(',')[header.indexOf(name)]
        assertEquals("40.0", col(2, "altitude(m)"))
        assertEquals("-60", col(2, "gimbalpitchangle"))
        assertEquals("10.0", col(2, "photo_distinterval"))
        assertEquals("90", col(3, "heading(deg)"))
        assertEquals("1", col(3, "actiontype1")) // zdjecie w punkcie
    }
}
