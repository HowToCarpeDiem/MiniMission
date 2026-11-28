package com.dronemini3.minimission.mission

/**
 * Kurs drona (gdzie patrzy przod i kamera) na odcinku do punktu - ta sama regula co w
 * [MissionController]: punkt obserwacji (POI) > staly kurs punktu > wzdluz odcinka.
 * Odcinek pionowy (punkt nad punktem) nie ma kierunku - dron trzyma kurs z poprzedniego odcinka.
 */
object Headings {

    /** Odcinki krotsze w poziomie sa traktowane jak pionowe. */
    const val VERTICAL_LEG_M = 1.0

    /**
     * Kurs [0, 360) na odcinku DO punktu [i] (w chwili dolotu). null = nieznany: pierwszy punkt bez
     * stalego kursu (dolot z miejsca startu) albo zly indeks.
     */
    fun onLegTo(wps: List<Waypoint>, i: Int): Double? {
        val to = wps.getOrNull(i) ?: return null
        to.poi?.let { return norm(GeoMath.bearing(to.lat, to.lng, it.lat, it.lng)) }
        to.heading?.let { return norm(it) }
        val from = wps.getOrNull(i - 1) ?: return null
        if (GeoMath.distance(from.lat, from.lng, to.lat, to.lng) < VERTICAL_LEG_M) return onLegTo(wps, i - 1)
        return norm(GeoMath.bearing(from.lat, from.lng, to.lat, to.lng))
    }

    fun norm(deg: Double) = ((deg % 360.0) + 360.0) % 360.0
}
