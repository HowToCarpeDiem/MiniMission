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
 * Opis (angielski, polski) powodu odmowy startu z KeyTakeoffFailureError / KeyMotorStartFailureError
 * (enum FCMotorStartFailureError). Nieznane kody zwracane sa doslownie.
 */
object TakeoffFailure {
    private val texts = mapOf(
        "SHOULD_CHECK_BLADE_INSTALL" to ("the drone needs confirmation that the propellers are attached" to "dron wymaga potwierdzenia, że śmigła są założone"),
        "MISSING_PROPELLER" to ("a propeller is missing" to "brak śmigła"),
        "COMPASS_ERROR" to ("compass error – calibrate the compass in DJI Fly" to "błąd kompasu – skalibruj kompas w DJI Fly"),
        "COMPASS_ABNORMAL" to ("abnormal compass readings – move the drone away from metal and calibrate the compass" to "nieprawidłowe odczyty kompasu – odsuń drona od metalu i skalibruj kompas"),
        "COMPASS_LARGE_NOISE" to ("compass interference – move the drone away from metal/rebar" to "zakłócenia kompasu – odsuń drona od metalu/zbrojenia"),
        "IMU_NEED_CALIBRATION" to ("IMU needs calibration (DJI Fly)" to "IMU wymaga kalibracji (DJI Fly)"),
        "IMU_WARMING_UP" to ("IMU is warming up – wait a moment" to "IMU się nagrzewa – odczekaj chwilę"),
        "TEMPERATURE_TOO_LOW" to ("battery too cold – warm it up" to "bateria za zimna – rozgrzej ją"),
        "BATTERY_NOT_READY" to ("battery not ready" to "bateria nie jest gotowa"),
        "LOW_VOLTAGE" to ("battery voltage too low" to "za niskie napięcie baterii"),
        "SERIOU_LOW_POWER" to ("critically low battery" to "krytycznie niski poziom baterii"),
        "SIMULATOR_MODE" to ("the drone is in simulator mode" to "dron jest w trybie symulatora"),
        "SIMULATOR_STARTED" to ("the simulator is on" to "symulator jest włączony"),
        "IN_NO_FLY_ZONE" to ("no-fly zone" to "strefa zakazu lotów"),
        "FLYSAFE_DATABASE_FAIL" to ("outdated GEO zone database in the app" to "nieaktualna baza stref GEO w aplikacji"),
        "MOTOR_FAIL_RC_BATTERY_LOW" to ("remote controller battery too low" to "za niska bateria pilota"),
        "RC_THROTTLE_IS_NOT_IN_MIDDLE" to ("throttle stick is not centred – release the sticks" to "drążek gazu nie jest w środku – puść drążki"),
        "ATTITUDE_ABNORMAL" to ("the drone is not level" to "dron nie stoi poziomo"),
        "ATTI_ANGLE_OVER" to ("the drone is tilted too much" to "dron stoi zbyt pochyło"),
        "ARM_NOT_PRESENT" to ("the drone's arms are not unfolded" to "ramiona drona nie są rozłożone"),
        "NOVICE_PROTECTED" to ("beginner mode blocks take-off" to "tryb dla początkujących blokuje start"),
        "COUNTRY_LIMIT" to ("country/region restriction" to "ograniczenie dla kraju/regionu"),
        "DONT_REALNAME" to ("DJI registration/verification required" to "wymagana rejestracja/weryfikacja w DJI"),
        "LOCK_BY_APP" to ("motors locked by an app" to "silniki zablokowane przez aplikację"),
        "USB_CONNECTED" to ("the drone is connected with a USB cable" to "dron jest podłączony kablem USB"),
        "GPS_SIGN_INVALID" to ("invalid GPS signal" to "nieprawidłowy sygnał GPS"),
        "SDCARD_EXCEPTION" to ("SD card problem" to "problem z kartą SD"),
    )

    fun describe(code: String?): String? =
        code?.takeIf { it != "NONE" && it != "UNKNOWN" && it.isNotBlank() }?.let { code -> texts[code]?.let { tr(it.first, it.second) } ?: code }
}

object Takeover {
    fun reason(t: Telemetry): String? = when {
        t.goHomeState == "RETURNING_TO_HOME" -> tr(
            "The drone is returning home (RTH button or automatic return) – mission interrupted.",
            "Dron wraca do startu (przycisk RTH lub automatyczny powrót) – misja przerwana.",
        )
        t.goHomeState == "LANDING" -> tr("The drone is landing – mission interrupted.", "Dron ląduje – misja przerwana.")
        t.landingConfirmationNeeded == true -> tr(
            "The drone is waiting for landing confirmation – mission interrupted.",
            "Dron czeka na potwierdzenie lądowania – misja przerwana.",
        )
        t.isFlying == false -> tr("The drone is on the ground – mission interrupted.", "Dron jest na ziemi – misja przerwana.")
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

        if (wps.isEmpty()) errors += tr("The mission has no points.", "Misja nie ma punktów.")
        if (!aircraftConnected) errors += tr("The drone is not connected.", "Dron nie jest połączony.")
        if (axes == null) errors += tr(
            "No axis test – run it in the simulator on the diagnostics screen.",
            "Brak testu osi – wykonaj go w symulatorze na ekranie diagnostycznym.",
        )
        if (wps.any { it.altitude > maxAltitude }) errors += tr(
            "Points above the ${maxAltitude.toInt()} m altitude limit.",
            "Punkty powyżej limitu wysokości ${maxAltitude.toInt()} m.",
        )

        val t = telemetry
        // Wiek telemetrii nie swiadczy o lacznosci: SDK zglasza tylko zmiany, a stojacy dron
        // (zwlaszcza w symulatorze) potrafi milczec dlugo. Lacznosc = [aircraftConnected] (KeyConnection).
        if (t == null) {
            errors += tr("No current telemetry from the drone.", "Brak aktualnej telemetrii z drona.")
        } else {
            val hasFix = t.lat != null && t.lng != null && Telemetry.isValidCoord(t.lat, t.lng)
            if (!hasFix) errors += tr("No drone GPS position.", "Brak pozycji GPS drona.")
            if ((t.satellites ?: 0) < MIN_SATELLITES) errors += tr(
                "Too few satellites (${t.satellites ?: 0}, min. $MIN_SATELLITES).",
                "Za mało satelitów (${t.satellites ?: 0}, min. $MIN_SATELLITES).",
            )
            val level = gpsLevel(t.gpsLevel)
            if (level != null && level < MIN_GPS_LEVEL) errors += tr(
                "Weak GPS signal (level $level, min. $MIN_GPS_LEVEL).",
                "Słaby sygnał GPS (poziom $level, min. $MIN_GPS_LEVEL).",
            )
            if (t.homeLat == null || t.homeLng == null || !Telemetry.isValidCoord(t.homeLat, t.homeLng)) {
                errors += tr("The home point is not recorded.", "Punkt startu (home) nie jest zapisany.")
            }
            val battery = t.batteryPercent
            if (battery == null) errors += tr("No battery reading.", "Brak odczytu baterii.")
            else {
                val minBattery = if (simulator) MIN_BATTERY_PERCENT_SIMULATOR else MIN_BATTERY_PERCENT
                if (battery < minBattery) errors += tr("Battery $battery % (min. $minBattery %).", "Bateria $battery % (min. $minBattery %).")
            }

            if (t.goHomeState == "RETURNING_TO_HOME" || t.goHomeState == "LANDING") {
                errors += tr(
                    "Return home / landing in progress – wait or cancel the return.",
                    "Trwa powrót do startu / lądowanie – poczekaj albo anuluj powrót.",
                )
            }
            if (t.landingConfirmationNeeded == true) errors += tr(
                "The drone is waiting for landing confirmation.",
                "Dron czeka na potwierdzenie lądowania.",
            )

            t.rcBatteryPercent?.let {
                when {
                    it < MIN_RC_BATTERY_PERCENT -> errors += tr(
                        "Remote battery $it % (min. $MIN_RC_BATTERY_PERCENT %) – charge the remote.",
                        "Bateria pilota $it % (min. $MIN_RC_BATTERY_PERCENT %) – naładuj pilota.",
                    )
                    it < RC_BATTERY_WARNING_PERCENT -> warnings += tr(
                        "Remote battery $it % – charge it before a longer flight.",
                        "Bateria pilota $it % – naładuj przed dłuższym lotem.",
                    )
                }
            }

            if (hasFix && wps.isNotEmpty()) {
                val first = wps.first()
                val d = GeoMath.distance(t.lat!!, t.lng!!, first.lat, first.lng)
                if (d > MAX_FIRST_WAYPOINT_M) errors += tr(
                    "The first point is ${d.toInt()} m from the drone (max. ${MAX_FIRST_WAYPOINT_M.toInt()} m).",
                    "Pierwszy punkt jest ${d.toInt()} m od drona (maks. ${MAX_FIRST_WAYPOINT_M.toInt()} m).",
                )
                val far = wps.maxOf { GeoMath.distance(t.lat, t.lng, it.lat, it.lng) }
                if (far > VLOS_WARNING_M) warnings += tr(
                    "The route goes up to ${far.toInt()} m away – keep the drone within visual line of sight.",
                    "Trasa oddala się do ${far.toInt()} m – utrzymaj drona w zasięgu wzroku.",
                )
            }
        }

        // Ostrzezenia DJI: krytyczne blokuja start (DJI i tak by go odrzucil), pozostale do swiadomego potwierdzenia.
        health.filter { it.level >= HealthItem.CAUTION }.forEach {
            val line = "DJI: ${it.title}" + if (it.description.isNotBlank()) " – ${it.description}" else ""
            if (it.level >= HealthItem.SERIOUS) errors += line else warnings += line
        }

        if (!simulator) {
            warnings += tr(
                "REAL FLIGHT (simulator off). The drone does not avoid obstacles – keep the route clear of trees and buildings.",
                "LOT RZECZYWISTY (symulator wyłączony). Dron nie omija przeszkód – trasa musi mieć zapas od drzew i budynków.",
            )
        }
        return PreflightResult(errors, warnings)
    }

    /** "LEVEL_4" -> 4; nieznane -> null. */
    fun gpsLevel(name: String?): Int? = name?.removePrefix("LEVEL_")?.toIntOrNull()
}
