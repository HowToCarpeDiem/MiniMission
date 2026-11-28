package com.dronemini3.minimission

import androidx.lifecycle.MutableLiveData
import com.dronemini3.minimission.mission.GeoMath
import dji.sdk.keyvalue.key.BatteryKey
import dji.sdk.keyvalue.key.DJIKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.RemoteControllerKey
import dji.v5.common.callback.CommonCallbacks
import dji.v5.manager.KeyManager
import java.util.Locale
import kotlin.math.sqrt

/** Migawka telemetrii drona. Pola null = jeszcze nie odczytane. */
data class Telemetry(
    val lat: Double? = null,
    val lng: Double? = null,
    /** Wysokosc wzgledem punktu startu [m]. */
    val altitude: Double? = null,
    val homeLat: Double? = null,
    val homeLng: Double? = null,
    val satellites: Int? = null,
    val gpsLevel: String? = null,
    val flightMode: String? = null,
    val batteryPercent: Int? = null,
    /** Bateria pilota (RC) [%]. */
    val rcBatteryPercent: Int? = null,
    val isFlying: Boolean? = null,
    val motorsOn: Boolean? = null,
    /** Predkosci w ukladzie NED [m/s] (z dodatnie = w dol). */
    val velX: Double? = null,
    val velY: Double? = null,
    val velZ: Double? = null,
    val yaw: Double? = null,
    val flightTimeSec: Int? = null,
    /** Dron zawisl tuz nad ziemia i czeka na potwierdzenie ladowania (ochrona ladowania DJI). */
    val landingConfirmationNeeded: Boolean? = null,
    /** Stan powrotu do domu wg DJI: IDLE, RETURNING_TO_HOME, LANDING, COMPLETED. */
    val goHomeState: String? = null,
) {
    val horizontalSpeed: Double?
        get() = if (velX != null && velY != null) sqrt(velX * velX + velY * velY) else null

    val distanceToHome: Double?
        get() {
            if (lat == null || lng == null || homeLat == null || homeLng == null) return null
            if (!isValidCoord(lat, lng) || !isValidCoord(homeLat, homeLng)) return null
            return GeoMath.distance(lat, lng, homeLat, homeLng)
        }

    fun format(): String {
        fun d(v: Double?, pattern: String) = v?.let { String.format(Locale.US, pattern, it) } ?: "—"
        fun <T> o(v: T?) = v?.toString() ?: "—"
        val pos = if (lat != null && lng != null && isValidCoord(lat, lng))
            String.format(Locale.US, "%.6f, %.6f", lat, lng) else tr("no fix", "brak fixa")
        return buildString {
            appendLine(tr("Position:    ", "Pozycja:     ") + pos)
            appendLine(tr("Altitude:    ", "Wysokość:    ") + d(altitude, "%.1f m"))
            appendLine(tr("From home:   ", "Od startu:   ") + d(distanceToHome, "%.0f m"))
            appendLine("GPS:         ${o(satellites)} sat, ${o(gpsLevel)}")
            appendLine(
                tr("Battery:     ", "Bateria:     ") + (batteryPercent?.let { "$it %" } ?: "—") +
                    tr("   remote: ", "   pilot: ") + (rcBatteryPercent?.let { "$it %" } ?: "—")
            )
            appendLine(tr("Mode:        ", "Tryb:        ") + o(flightMode))
            appendLine(tr("Flying:      ", "W locie:     ") + o(isFlying) + tr("   motors: ", "   silniki: ") + o(motorsOn))
            appendLine(tr("Hor. speed:  ", "Pręd. poz.:  ") + d(horizontalSpeed, "%.1f m/s"))
            appendLine(tr("Vert. speed: ", "Pręd. pion.: ") + d(velZ?.let { -it }, "%+.1f m/s"))
            appendLine(tr("Heading:     ", "Kurs (yaw):  ") + d(yaw, "%.0f°"))
            append(tr("Flight time: ", "Czas lotu:   ") + (flightTimeSec?.let { "%d:%02d".format(it / 60, it % 60) } ?: "—"))
        }
    }

    companion object {
        /** DJI zwraca 0,0 lub NaN gdy nie ma fixa GPS. */
        fun isValidCoord(lat: Double, lng: Double) =
            !lat.isNaN() && !lng.isNaN() && (lat != 0.0 || lng != 0.0) &&
                lat in -90.0..90.0 && lng in -180.0..180.0
    }
}

/**
 * Subskrybuje klucze MSDK i sklada je w jeden [Telemetry] publikowany przez [live].
 * Startowane przy polaczeniu drona, zatrzymywane przy rozlaczeniu (patrz [DjiSdk]).
 */
object TelemetryMonitor {

    val live = MutableLiveData(Telemetry())

    private var current = Telemetry()
    private var running = false

    /** Czas (SystemClock.elapsedRealtime) ostatniej aktualizacji dowolnego pola - do wykrywania zamrozonej telemetrii. */
    @Volatile
    var lastUpdateMs = 0L
        private set

    /** Biezacy stan bez czekania na LiveData (dla petli sterowania). */
    @Synchronized
    fun latest(): Telemetry = current

    @Synchronized
    private fun update(transform: (Telemetry) -> Telemetry) {
        current = transform(current)
        lastUpdateMs = android.os.SystemClock.elapsedRealtime()
        live.postValue(current)
    }

    private fun <T> listen(key: DJIKey<T>, onValue: (Telemetry, T) -> Telemetry) {
        // getOnce=true: od razu pobierz biezaca wartosc (bez tego przychodza tylko zmiany,
        // a np. bateria czy tryb lotu przy stojacym dronie moga sie dlugo nie zmieniac).
        KeyManager.getInstance().listen(key, this, true, CommonCallbacks.KeyListener<T> { _, new ->
            if (new != null) update { onValue(it, new) }
        })
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        listen(KeyTools.createKey(FlightControllerKey.KeyAircraftLocation3D)) { t, v ->
            t.copy(lat = v.latitude, lng = v.longitude, altitude = v.altitude)
        }
        listen(KeyTools.createKey(FlightControllerKey.KeyHomeLocation)) { t, v ->
            t.copy(homeLat = v.latitude, homeLng = v.longitude)
        }
        listen(KeyTools.createKey(FlightControllerKey.KeyGPSSatelliteCount)) { t, v -> t.copy(satellites = v) }
        listen(KeyTools.createKey(FlightControllerKey.KeyGPSSignalLevel)) { t, v -> t.copy(gpsLevel = v.name) }
        listen(KeyTools.createKey(FlightControllerKey.KeyFlightModeString)) { t, v -> t.copy(flightMode = v) }
        listen(KeyTools.createKey(FlightControllerKey.KeyIsFlying)) { t, v -> t.copy(isFlying = v) }
        listen(KeyTools.createKey(FlightControllerKey.KeyAreMotorsOn)) { t, v -> t.copy(motorsOn = v) }
        listen(KeyTools.createKey(FlightControllerKey.KeyAircraftVelocity)) { t, v ->
            t.copy(velX = v.x, velY = v.y, velZ = v.z)
        }
        listen(KeyTools.createKey(FlightControllerKey.KeyAircraftAttitude)) { t, v -> t.copy(yaw = v.yaw) }
        listen(KeyTools.createKey(FlightControllerKey.KeyFlightTimeInSeconds)) { t, v -> t.copy(flightTimeSec = v) }
        listen(KeyTools.createKey(BatteryKey.KeyChargeRemainingInPercent)) { t, v -> t.copy(batteryPercent = v) }
        listen(KeyTools.createKey(RemoteControllerKey.KeyBatteryInfo)) { t, v -> t.copy(rcBatteryPercent = v.batteryPercent) }
        listen(KeyTools.createKey(FlightControllerKey.KeyIsLandingConfirmationNeeded)) { t, v -> t.copy(landingConfirmationNeeded = v) }
        listen(KeyTools.createKey(FlightControllerKey.KeyGoHomeStatus)) { t, v -> t.copy(goHomeState = v.name) }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        KeyManager.getInstance().cancelListen(this)
        current = Telemetry()
        live.postValue(current)
    }
}
