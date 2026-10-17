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

/**
 * Czy dron jest juz pod kontrola kogos innego niz misja. Sprawdzane w kazdym cyklu sterowania,
 * bo DJI nie zawsze zglasza utrate Virtual Stick: przy RTH z pilota stan VS zostawal "wlaczony"
 * (test 2026-10-01), a aplikacja myslala, ze dalej leci misje.
 * @return powod przerwania misji albo null, gdy misja moze trwac.
 */
/**
 * Ostrzezenie z diagnostyki DJI (to samo, co DJI Fly pokazuje na zolto/czerwono).
 * [level]: 0 NORMAL, 1 NOTICE, 2 CAUTION, 3 WARNING, 4 SERIOUS_WARNING.
 */
data class HealthItem(val level: Int, val title: String, val description: String = "", val code: String = "") {
    companion object {
        const val CAUTION = 2
        const val SERIOUS = 4
    }
}

/**
 * Opis po polsku powodu odmowy startu z KeyTakeoffFailureError / KeyMotorStartFailureError
 * (enum FCMotorStartFailureError). Nieznane kody zwracane sa doslownie.
 */
object TakeoffFailure {
    private val pl = mapOf(
        "SHOULD_CHECK_BLADE_INSTALL" to "dron wymaga potwierdzenia, że śmigła są założone",
        "MISSING_PROPELLER" to "brak śmigła",
        "COMPASS_ERROR" to "błąd kompasu – skalibruj kompas w DJI Fly",
        "COMPASS_ABNORMAL" to "nieprawidłowe odczyty kompasu – odsuń drona od metalu i skalibruj kompas",
        "COMPASS_LARGE_NOISE" to "zakłócenia kompasu – odsuń drona od metalu/zbrojenia",
        "IMU_NEED_CALIBRATION" to "IMU wymaga kalibracji (DJI Fly)",
        "IMU_WARMING_UP" to "IMU się nagrzewa – odczekaj chwilę",
        "TEMPERATURE_TOO_LOW" to "bateria za zimna – rozgrzej ją",
        "BATTERY_NOT_READY" to "bateria nie jest gotowa",
        "LOW_VOLTAGE" to "za niskie napięcie baterii",
        "SERIOU_LOW_POWER" to "krytycznie niski poziom baterii",
        "SIMULATOR_MODE" to "dron jest w trybie symulatora",
        "SIMULATOR_STARTED" to "symulator jest włączony",
        "IN_NO_FLY_ZONE" to "strefa zakazu lotów",
        "FLYSAFE_DATABASE_FAIL" to "nieaktualna baza stref GEO w aplikacji",
        "MOTOR_FAIL_RC_BATTERY_LOW" to "za niska bateria pilota",
        "RC_THROTTLE_IS_NOT_IN_MIDDLE" to "drążek gazu nie jest w środku – puść drążki",
        "ATTITUDE_ABNORMAL" to "dron nie stoi poziomo",
        "ATTI_ANGLE_OVER" to "dron stoi zbyt pochyło",
        "ARM_NOT_PRESENT" to "ramiona drona nie są rozłożone",
        "NOVICE_PROTECTED" to "tryb dla początkujących blokuje start",
        "COUNTRY_LIMIT" to "ograniczenie dla kraju/regionu",
        "DONT_REALNAME" to "wymagana rejestracja/weryfikacja w DJI",
        "LOCK_BY_APP" to "silniki zablokowane przez aplikację",
        "USB_CONNECTED" to "dron jest podłączony kablem USB",
        "GPS_SIGN_INVALID" to "nieprawidłowy sygnał GPS",
        "SDCARD_EXCEPTION" to "problem z kartą SD",
    )

    fun describe(code: String?): String? =
        code?.takeIf { it != "NONE" && it != "UNKNOWN" && it.isNotBlank() }?.let { pl[it] ?: it }
}

object Takeover {
    fun reason(t: Telemetry): String? = when {
        t.goHomeState == "RETURNING_TO_HOME" -> "Dron wraca do startu (przycisk RTH lub automatyczny powrót) – misja przerwana."
        t.goHomeState == "LANDING" -> "Dron ląduje – misja przerwana."
        t.landingConfirmationNeeded == true -> "Dron czeka na potwierdzenie lądowania – misja przerwana."
        t.isFlying == false -> "Dron jest na ziemi – misja przerwana."
        else -> null
    }
}

object Preflight {

    const val MIN_BATTERY_PERCENT = 40
    /** W symulatorze dron nie leci naprawde - wystarczy bateria na zasilanie elektroniki. */
    const val MIN_BATTERY_PERCENT_SIMULATOR = 20
    /** Ponizej - ostrzezenie: rozladowany pilot = utrata lacznosci w trakcie lotu. */
    const val RC_BATTERY_WARNING_PERCENT = 30
    /** Ponizej - blokada: z rozladowanym pilotem DJI odrzucal start (SYSTEM_ERROR -7, testy 2026-09-30). */
    const val MIN_RC_BATTERY_PERCENT = 20
    const val MIN_SATELLITES = 8
    /** Minimalny poziom sygnalu GPS wg DJI (LEVEL_0..5). */
    const val MIN_GPS_LEVEL = 3
    /** Zasieg widocznosci (VLOS) - dalej planer ostrzega. */
    const val VLOS_WARNING_M = 500.0
    /** Pierwszy punkt dalej niz to = prawie na pewno pomylka (zla misja / zle miejsce startu). */
    const val MAX_FIRST_WAYPOINT_M = 1000.0

    fun check(
        mission: Mission,
        maxAltitude: Double,
        telemetry: Telemetry?,
        telemetryAgeMs: Long,
        aircraftConnected: Boolean,
        axes: StickAxes?,
        simulator: Boolean,
        health: List<HealthItem> = emptyList(),
    ): PreflightResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val wps = mission.waypoints

        if (wps.isEmpty()) errors += "Misja nie ma punktów."
        if (!aircraftConnected) errors += "Dron nie jest połączony."
        if (axes == null) errors += "Brak testu osi – wykonaj go w symulatorze na ekranie diagnostycznym."
        if (wps.any { it.altitude > maxAltitude }) errors += "Punkty powyżej limitu wysokości ${maxAltitude.toInt()} m."

        val t = telemetry
        // Wiek telemetrii nie swiadczy o lacznosci: SDK zglasza tylko zmiany, a stojacy dron
        // (zwlaszcza w symulatorze) potrafi milczec dlugo. Lacznosc = [aircraftConnected] (KeyConnection).
        if (t == null) {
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

            if (t.goHomeState == "RETURNING_TO_HOME" || t.goHomeState == "LANDING") {
                errors += "Trwa powrót do startu / lądowanie – poczekaj albo anuluj powrót."
            }
            if (t.landingConfirmationNeeded == true) errors += "Dron czeka na potwierdzenie lądowania."

            t.rcBatteryPercent?.let {
                when {
                    it < MIN_RC_BATTERY_PERCENT -> errors += "Bateria pilota $it % (min. $MIN_RC_BATTERY_PERCENT %) – naładuj pilota."
                    it < RC_BATTERY_WARNING_PERCENT -> warnings += "Bateria pilota $it % – naładuj przed dłuższym lotem."
                }
            }

            if (hasFix && wps.isNotEmpty()) {
                val first = wps.first()
                val d = GeoMath.distance(t.lat!!, t.lng!!, first.lat, first.lng)
                if (d > MAX_FIRST_WAYPOINT_M) errors += "Pierwszy punkt jest ${d.toInt()} m od drona (maks. ${MAX_FIRST_WAYPOINT_M.toInt()} m)."
                val far = wps.maxOf { GeoMath.distance(t.lat, t.lng, it.lat, it.lng) }
                if (far > VLOS_WARNING_M) warnings += "Trasa oddala się do ${far.toInt()} m – utrzymaj drona w zasięgu wzroku."
            }
        }

        // Ostrzezenia DJI: krytyczne blokuja start (DJI i tak by go odrzucil), pozostale do swiadomego potwierdzenia.
        health.filter { it.level >= HealthItem.CAUTION }.forEach {
            val line = "DJI: ${it.title}" + if (it.description.isNotBlank()) " – ${it.description}" else ""
            if (it.level >= HealthItem.SERIOUS) errors += line else warnings += line
        }

        if (!simulator) {
            warnings += "LOT RZECZYWISTY (symulator wyłączony). Dron nie omija przeszkód – trasa musi mieć zapas od drzew i budynków."
        }
        return PreflightResult(errors, warnings)
    }

    /** "LEVEL_4" -> 4; nieznane -> null. */
    fun gpsLevel(name: String?): Int? = name?.removePrefix("LEVEL_")?.toIntOrNull()
}
