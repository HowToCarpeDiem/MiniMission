package com.dronemini3.minimission

import android.content.Context
import android.util.Log
import dji.sdk.keyvalue.key.DJIKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.ProductKey
import dji.sdk.keyvalue.key.RemoteControllerKey
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import dji.v5.common.register.DJISDKInitEvent
import dji.v5.manager.SDKManager
import dji.v5.manager.interfaces.SDKManagerCallback

/** Inicjalizacja i rejestracja DJI MSDK V5. Wolane z [DroneApplication.onCreate]. */
object DjiSdk {

    private const val TAG = "DroneApplication"
    private const val REGISTER_RETRY_MS = 10_000L

    fun init(context: Context) {
        SDKManager.getInstance().init(context, object : SDKManagerCallback {

            override fun onInitProcess(event: DJISDKInitEvent, totalProcess: Int) {
                Log.i(TAG, "SDK init process: $event ($totalProcess%)")
                if (event == DJISDKInitEvent.INITIALIZE_COMPLETE) {
                    // Rejestracja wymaga internetu przy pierwszym uruchomieniu.
                    SDKManager.getInstance().registerApp()
                }
            }

            override fun onRegisterSuccess() {
                Log.i(TAG, "DJI SDK registered successfully")
                ConnectionState.registered.postValue(true)
                watchLinks()
                MissionRunner.init(context.applicationContext)
                AircraftHealth.init()
                FlightRecorder.init(context.applicationContext)
            }

            override fun onRegisterFailure(error: IDJIError) {
                Log.e(TAG, "DJI SDK registration failed: $error")
                ConnectionState.registered.postValue(false)
                // Np. brak internetu przy pierwszym uruchomieniu (telefon uspiony, Wi-Fi jeszcze nie wstalo) -
                // ponawiamy, zeby nie trzeba bylo restartowac aplikacji.
                android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed({ SDKManager.getInstance().registerApp() }, REGISTER_RETRY_MS)
            }

            // Przychodzi juz przy samym pilocie - faktyczny stan pilota/drona w watchLinks().
            override fun onProductConnect(productId: Int) {
                Log.i(TAG, "Product connected: $productId")
            }

            override fun onProductDisconnect(productId: Int) {
                Log.i(TAG, "Product disconnected: $productId")
            }

            override fun onProductChanged(productId: Int) {
                Log.i(TAG, "Product changed: $productId")
            }

            override fun onDatabaseDownloadProgress(current: Long, total: Long) {
                // Baza danych map/geofence pobierana przy pierwszej rejestracji.
            }
        })
    }

    /**
     * Sledzi, co SDK faktycznie widzi: pilota, kontroler lotu drona i typ produktu.
     * Telemetria startuje dopiero gdy odpowiada kontroler lotu (sam pilot to za malo).
     */
    private fun watchLinks() {
        fun <T> watch(name: String, key: DJIKey<T>, onValue: (T) -> Unit = {}) {
            KeyManager.getInstance().listen(key, this, true, CommonCallbacks.KeyListener<T> { _, new ->
                Log.i(TAG, "Link: $name = $new")
                if (new != null) onValue(new)
            })
        }
        watch("rcConnected", KeyTools.createKey(RemoteControllerKey.KeyConnection)) {
            ConnectionState.rcConnected.postValue(it)
        }
        watch("fcConnected", KeyTools.createKey(FlightControllerKey.KeyConnection)) {
            ConnectionState.aircraftConnected.postValue(it)
            if (it) TelemetryMonitor.start() else TelemetryMonitor.stop()
        }
        watch("productType", KeyTools.createKey(ProductKey.KeyProductType)) {
            ConnectionState.productType.postValue(it.name)
        }
        watch("fcFirmware", KeyTools.createKey(FlightControllerKey.KeyFirmwareVersion))
    }
}
