package com.dronemini3.minimission

import android.util.Log
import androidx.lifecycle.MutableLiveData
import dji.v5.manager.aircraft.flysafe.FlySafeNotificationListener
import dji.v5.manager.aircraft.flysafe.FlyZoneManager
import dji.v5.manager.aircraft.flysafe.info.FlySafeReturnToHomeInformation
import dji.v5.manager.aircraft.flysafe.info.FlySafeSeriousWarningInformation
import dji.v5.manager.aircraft.flysafe.info.FlySafeTipInformation
import dji.v5.manager.aircraft.flysafe.info.FlySafeWarningInformation
import dji.v5.manager.aircraft.flysafe.info.FlyZoneInformation
import dji.v5.manager.diagnostic.DJIDeviceHealthInfo
import dji.v5.manager.diagnostic.DJIDeviceHealthInfoChangeListener
import dji.v5.manager.diagnostic.DeviceHealthManager
import dji.v5.manager.diagnostic.WarningLevel

/**
 * Ostrzezenia DJI (diagnostyka HMS - to samo, co DJI Fly pokazuje na zolto/czerwono) i komunikaty
 * o strefach GEO. Potrzebne, bo odmowa startu z SDK to tylko ogolny SYSTEM_ERROR -7
 * (test 2026-10-17: realny start odrzucany przy dobrej baterii i GPS - powod niewidoczny).
 */
object AircraftHealth {

    private const val TAG = "AircraftHealth"

    /** Aktualne ostrzezenia DJI (poziom >= NOTICE). */
    val items = MutableLiveData<List<HealthItem>>(emptyList())

    /** Ostatnie komunikaty o strefach GEO (ostrzezenia / blokady). */
    val flySafe = MutableLiveData<List<String>>(emptyList())

    private val healthListener = DJIDeviceHealthInfoChangeListener { list -> publish(list) }

    private val flySafeListener = object : FlySafeNotificationListener {
        override fun onTipNotificationUpdate(info: FlySafeTipInformation) = note("GEO info", info.description, info.flyZoneInformation)
        override fun onWarningNotificationUpdate(info: FlySafeWarningInformation) =
            note(tr("GEO warning", "GEO ostrzeżenie"), info.description, info.flyZoneInformation)
        override fun onSeriousWarningNotificationUpdate(info: FlySafeSeriousWarningInformation) =
            note(tr("GEO LOCK", "GEO BLOKADA"), info.description, info.flyZoneInformation)
        override fun onReturnToHomeNotificationUpdate(info: FlySafeReturnToHomeInformation) = Unit
        override fun onSurroundingFlyZonesUpdate(zones: List<FlyZoneInformation>) {
            Log.i(TAG, "Fly zones around: " + zones.joinToString { "${it.name} (${it.category}, ${it.flyZoneType})" })
        }
    }

    fun init() {
        runCatching { DeviceHealthManager.getInstance().addDJIDeviceHealthInfoChangeListener(healthListener) }
            .onFailure { Log.e(TAG, "Health listener failed", it) }
        runCatching { FlyZoneManager.getInstance().addFlySafeNotificationListener(flySafeListener) }
            .onFailure { Log.e(TAG, "FlySafe listener failed", it) }
        refresh()
    }

    /** Odczyt na zadanie (np. po odrzuconym starcie). */
    fun refresh(): List<HealthItem> {
        val list = runCatching { DeviceHealthManager.getInstance().currentDJIDeviceHealthInfos }.getOrNull().orEmpty()
        return publish(list)
    }

    /** Krotki opis do komunikatow, np. "Kompas: ...; GEO BLOKADA: ...". */
    fun summary(): String {
        val health = refresh().filter { it.level >= HealthItem.CAUTION }.map { it.title }
        return (health + flySafe.value.orEmpty()).joinToString("; ")
    }

    private fun publish(list: List<DJIDeviceHealthInfo>): List<HealthItem> {
        val mapped = list.map {
            HealthItem(level(it.warningLevel()), it.title().orEmpty(), it.description().orEmpty(), it.informationCode().orEmpty())
        }.filter { it.level >= 1 }.sortedByDescending { it.level }
        if (mapped != items.value) {
            Log.i(TAG, "Health: " + mapped.joinToString { "[${it.level}] ${it.code} ${it.title}" })
        }
        items.postValue(mapped)
        return mapped
    }

    private fun note(kind: String, description: String?, zones: List<FlyZoneInformation>?) {
        val names = zones.orEmpty().joinToString { "${it.name} (${it.category})" }
        val text = "$kind: ${description.orEmpty()}" + if (names.isNotEmpty()) " [$names]" else ""
        Log.w(TAG, text)
        flySafe.postValue((listOf(text) + flySafe.value.orEmpty()).distinct().take(5))
    }

    private fun level(l: WarningLevel?) = when (l) {
        WarningLevel.NOTICE -> 1
        WarningLevel.CAUTION -> 2
        WarningLevel.WARNING -> 3
        WarningLevel.SERIOUS_WARNING -> 4
        else -> 0
    }
}
