package com.dronemini3.minimission

import com.dronemini3.minimission.mission.GeoMath
import com.dronemini3.minimission.mission.Mission
import com.dronemini3.minimission.mission.StickAxes

/**
 * Kontrola przed lotem. [errors] blokuja start, [warnings] wymagaja swiadomego potwierdzenia.
 * Czysta funkcja (bez DJI) - testowana na JVM.
 */
data class PreflightResult(val errors: List<String>, val warnings: List<String>) {
    val canStart get() = errors.isEmpty()
}

object Preflight {

    const val MIN_BATTERY_PERCENT = 40
    /** W symulatorze dron nie leci naprawde - wystarczy bateria na zasilanie elektroniki. */
    const val MIN_BATTERY_PERCENT_SIMULATOR = 20
    const val MIN_SATELLITES = 8
    /** Minimalny poziom sygnalu GPS wg DJI (LEVEL_0..5). */
    const val MIN_GPS_LEVEL = 3
    /** Zasieg widocznosci (VLOS) - dalej planer ostrzega. */
    const val VLOS_WARNING_M = 500.0
    /** Pierwszy punkt dalej niz to = prawie na pewno pomylka (zla misja / zle miejsce startu). */
    const val MAX_FIRST_WAYPOINT_M = 1000.0
    /** Dlugi limit: SDK zglasza tylko zmiany, nieruchomy dron moze chwile milczec. */
    const val MAX_TELEMETRY_AGE_MS = 10_000L

    fun check(
        mission: Mission,
        maxAltitude: Double,
        telemetry: Telemetry?,
        telemetryAgeMs: Long,
        aircraftConnected: Boolean,
        axes: StickAxes?,
        simulator: Boolean,
    ): PreflightResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val wps = mission.waypoints

        if (wps.isEmpty()) errors += "Misja nie ma punktów."
        if (!aircraftConnected) errors += "Dron nie jest połączony."
        if (axes == null) errors += "Brak testu osi – wykonaj go w symulatorze na ekranie diagnostycznym."
        if (wps.any { it.altitude > maxAltitude }) errors += "Punkty powyżej limitu wysokości ${maxAltitude.toInt()} m."

        val t = telemetry
        if (t == null || telemetryAgeMs > MAX_TELEMETRY_AGE_MS) {
            errors += "Brak aktualnej telemetrii z drona."
        } else {
            val hasFix = t.lat != null && t.lng != null && Telemetry.isValidCoord(t.lat, t.lng)
            if (!hasFix) errors += "Brak pozycji GPS drona."
            if ((t.satellites ?: 0) < MIN_SATELLITES) errors += "Za mało satelitów (${t.satellites ?: 0}, min. $MIN_SATELLITES)."
            val level = gpsLevel(t.gpsLevel)
            if (level != null && level < MIN_GPS_LEVEL) errors += "Słaby sygnał GPS (poziom $level, min. $MIN_GPS_LEVEL)."
            if (t.homeLat == null || t.homeLng == null || !Telemetry.isValidCoord(t.homeLat, t.homeLng)) {
                errors += "Punkt startu (home) nie jest zapisany."
            }
            val battery = t.batteryPercent
            if (battery == null) errors += "Brak odczytu baterii."
            else {
                val minBattery = if (simulator) MIN_BATTERY_PERCENT_SIMULATOR else MIN_BATTERY_PERCENT
                if (battery < minBattery) errors += "Bateria $battery % (min. $minBattery %)."
            }

            if (hasFix && wps.isNotEmpty()) {
                val first = wps.first()
                val d = GeoMath.distance(t.lat!!, t.lng!!, first.lat, first.lng)
                if (d > MAX_FIRST_WAYPOINT_M) errors += "Pierwszy punkt jest ${d.toInt()} m od drona (maks. ${MAX_FIRST_WAYPOINT_M.toInt()} m)."
                val far = wps.maxOf { GeoMath.distance(t.lat, t.lng, it.lat, it.lng) }
                if (far > VLOS_WARNING_M) warnings += "Trasa oddala się do ${far.toInt()} m – utrzymaj drona w zasięgu wzroku."
            }
        }

        if (!simulator) {
            warnings += "LOT RZECZYWISTY (symulator wyłączony). Dron nie omija przeszkód – trasa musi mieć zapas od drzew i budynków."
        }
        return PreflightResult(errors, warnings)
    }

    /** "LEVEL_4" -> 4; nieznane -> null. */
    fun gpsLevel(name: String?): Int? = name?.removePrefix("LEVEL_")?.toIntOrNull()
}
