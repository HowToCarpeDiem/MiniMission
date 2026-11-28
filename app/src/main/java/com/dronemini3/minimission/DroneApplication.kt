package com.dronemini3.minimission

import android.app.Application
import android.content.Context

/**
 * Ta klasa NIE moze bezposrednio odwolywac sie do klas dji.* - sa one dostepne
 * dopiero po Helper.install(), a ART laduje/weryfikuje klase Application wczesniej.
 * Cala logika SDK siedzi w [DjiSdk].
 */
class DroneApplication : Application() {

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        // Klasy MSDK V5 sa spakowane/szyfrowane - bez tego SDKManager rzuca ClassNotFoundException.
        com.cySdkyc.clx.Helper.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        LanguageSwitch.init()
        DjiSdk.init(this)
    }
}
