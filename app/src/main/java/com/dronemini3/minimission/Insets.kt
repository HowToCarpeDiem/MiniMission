package com.dronemini3.minimission

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Android 15 (targetSdk 35) rysuje aplikacje pod paskami systemowymi i wycieciem aparatu.
 * Dodaje ich wymiary do paddingu widoku, zeby tresc nie wchodzila pod zegar/pasek nawigacji.
 */
fun View.applySystemBarPadding() {
    val base = intArrayOf(paddingLeft, paddingTop, paddingRight, paddingBottom)
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        v.setPadding(base[0] + bars.left, base[1] + bars.top, base[2] + bars.right, base[3] + bars.bottom)
        insets
    }
}
