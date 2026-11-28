package com.dronemini3.minimission

import java.util.Locale

/**
 * Jezyk komunikatow skladanych w kodzie (statusy misji, kontrola przed lotem, bledy importu).
 * Teksty w XML (ekrany, przyciski) tlumaczy Android: values/ = angielski, values-pl/ = polski.
 *
 * Domyslnie angielski; polski, gdy jezykiem aplikacji jest polski (jezyk telefonu albo
 * Ustawienia > Aplikacje > MiniMission > Jezyk na Androidzie 13+).
 */
object Lang {
    /** Wymuszenie jezyka (testy JVM): true = polski, false = angielski, null = wg [Locale.getDefault]. */
    @Volatile
    var forcePolish: Boolean? = null

    /** Jezyk wybrany w aplikacji (flaga), np. "pl"; null = jak w telefonie. Ustawia [LanguageSwitch]. */
    @Volatile
    var appLanguage: String? = null

    val polish: Boolean get() = forcePolish ?: ((appLanguage ?: Locale.getDefault().language) == "pl")
}

/** Tekst w biezacym jezyku: angielski albo polski. */
fun tr(en: String, pl: String): String = if (Lang.polish) pl else en
