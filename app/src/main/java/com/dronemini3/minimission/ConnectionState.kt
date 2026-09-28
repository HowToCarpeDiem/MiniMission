package com.dronemini3.minimission

import androidx.lifecycle.MutableLiveData

/**
 * Prosty, globalny most miedzy callbackami SDK (wolane z Application)
 * a UI (MainActivity), zeby nie trzymac stanu polaczenia w dwoch miejscach.
 *
 * Uwaga: onProductConnect z SDKManager przychodzi juz wtedy, gdy podlaczony jest
 * sam pilot (RC) - dlatego stan pilota i drona sledzimy osobno przez KeyConnection.
 */
object ConnectionState {
    val registered = MutableLiveData<Boolean>()
    val rcConnected = MutableLiveData<Boolean>()
    val aircraftConnected = MutableLiveData<Boolean>()
    /** Np. DJI_MINI_3; UNRECOGNIZED gdy SDK nie widzi drona. */
    val productType = MutableLiveData<String>()
}
