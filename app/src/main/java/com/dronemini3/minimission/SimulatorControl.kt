package com.dronemini3.minimission

import android.util.Log
import androidx.lifecycle.MutableLiveData
import dji.sdk.keyvalue.value.common.LocationCoordinate2D
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.aircraft.simulator.InitializationSettings
import dji.v5.manager.aircraft.simulator.SimulatorManager
import dji.v5.manager.aircraft.simulator.SimulatorStatusListener
import java.util.Locale

/**
 * Wlaczanie/wylaczanie symulatora DJI (lot "na sucho", dron stoi na ziemi).
 * Potwierdzone 2026-09-29: dziala z DJI Mini 3 + RC-N1 (symulowany GPS takze w budynku).
 */
object SimulatorControl {

    private const val TAG = "SimulatorControl"

    /** Gdy dron nie ma fixa GPS - start symulacji w Warszawie. */
    private const val DEFAULT_LAT = 52.2297
    private const val DEFAULT_LNG = 21.0122
    private const val SATELLITES = 12

    private fun off() = tr("Simulator: off", "Symulator: wyłączony")

    val status = MutableLiveData(off())

    /** Symulator wlaczony przez aplikacje (do odswiezenia napisu po zmianie jezyka). */
    @Volatile
    private var on = false

    /**
     * Napis wg rzeczywistego stanu drona (symulator dziala w dronie takze po restarcie aplikacji)
     * i w biezacym jezyku. Wolane przy otwarciu ekranu glownego.
     */
    fun relabel() {
        on = runCatching { isEnabled() }.getOrDefault(on)
        status.postValue(if (on) tr("Simulator: ON", "Symulator: WŁĄCZONY") else off())
    }

    private val stateListener = SimulatorStatusListener { s ->
        status.postValue(
            String.format(
                Locale.US,
                tr(
                    "Simulator: ON\nmotors=%s flying=%s\npos. x=%.1f y=%.1f z=%.1f\nyaw=%.0f°",
                    "Symulator: WŁĄCZONY\nsilniki=%s lot=%s\npoz. x=%.1f y=%.1f z=%.1f\nyaw=%.0f°",
                ),
                s.areMotorsOn(), s.isFlying, s.positionX, s.positionY, s.positionZ, s.yaw
            )
        )
    }

    fun isEnabled(): Boolean = SimulatorManager.getInstance().isSimulatorEnabled

    /**
     * Start symulacji w [at] (np. wybranym na mapie), a bez tego - w pozycji drona,
     * potem w [fallback] (pozycja telefonu), a na koncu w domyslnej.
     */
    fun start(at: Pair<Double, Double>? = null, fallback: Pair<Double, Double>? = null) {
        val t = TelemetryMonitor.live.value
        val (lat, lng) = when {
            at != null -> at
            t?.lat != null && t.lng != null && Telemetry.isValidCoord(t.lat, t.lng) -> t.lat to t.lng
            fallback != null -> fallback
            else -> DEFAULT_LAT to DEFAULT_LNG
        }
        val settings = InitializationSettings.createInstance(LocationCoordinate2D(lat, lng), SATELLITES)
        status.postValue(tr("Simulator: starting…", "Symulator: uruchamianie…"))
        SimulatorManager.getInstance().addSimulatorStateListener(stateListener)
        SimulatorManager.getInstance().enableSimulator(settings, object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                Log.i(TAG, "Simulator enabled at $lat,$lng")
                on = true
                status.postValue(String.format(Locale.US, tr("Simulator: ON (%.5f, %.5f)", "Symulator: WŁĄCZONY (%.5f, %.5f)"), lat, lng))
            }

            override fun onFailure(error: IDJIError) {
                Log.e(TAG, "Simulator enable failed: $error")
                SimulatorManager.getInstance().removeSimulatorStateListener(stateListener)
                status.postValue(tr("Simulator: ERROR", "Symulator: BŁĄD") + "\n${error.errorCode()}: ${error.description()}")
            }
        })
    }

    fun stop() {
        SimulatorManager.getInstance().disableSimulator(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                Log.i(TAG, "Simulator disabled")
                on = false
                SimulatorManager.getInstance().removeSimulatorStateListener(stateListener)
                status.postValue(off())
            }

            override fun onFailure(error: IDJIError) {
                Log.e(TAG, "Simulator disable failed: $error")
                status.postValue(tr("Simulator: stop failed", "Symulator: błąd wyłączania") + "\n${error.errorCode()}: ${error.description()}")
            }
        })
    }
}
