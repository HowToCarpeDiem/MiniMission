package com.dronemini3.minimission

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * Przelaczanie jezyka w aplikacji (flaga na ekranie glownym, pozycja w menu planera).
 * AppCompat zapamietuje wybor (Android 13+: systemowe ustawienie jezyka aplikacji,
 * starsze: serwis AppLocalesMetadataHolderService z autoStoreLocales w manifescie)
 * i odtwarza aktywnosci w nowym jezyku.
 */
object LanguageSwitch {

    /** Wolane przy starcie aplikacji - teksty skladane w kodzie ([tr]) ida za wyborem uzytkownika. */
    fun init() {
        Lang.appLanguage = AppCompatDelegate.getApplicationLocales()[0]?.language
    }

    /** Etykieta przycisku: flaga i kod biezacego jezyka (stukniecie przelacza na drugi). */
    fun buttonLabel() = if (Lang.polish) "🇵🇱 PL" else "🇬🇧 EN"

    fun toggle() {
        val next = if (Lang.polish) "en" else "pl"
        Lang.appLanguage = next
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(next))
    }
}
