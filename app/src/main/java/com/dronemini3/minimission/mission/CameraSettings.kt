package com.dronemini3.minimission.mission

/** Balans bieli na czas misji - staly daje rowne kolory na wszystkich zdjeciach (lepsza ortofotomapa). */
enum class WhiteBalance { AUTO, SUNNY, CLOUDY }

/**
 * Ustawienia aparatu podczas misji (ustawienie aplikacji, nie pojedynczej misji).
 * @param maxPhotoSpeed limit predkosci na odcinkach ze zdjeciami [m/s] - mniejsze rozmycie
 *   i znieksztalcenia rolling shutter; przeloty bez zdjec leca normalnie.
 * @param lockExposure blokada ekspozycji od pierwszego zdjecia do konca misji.
 */
data class CameraSettings(
    val maxPhotoSpeed: Double = DEFAULT_MAX_PHOTO_SPEED,
    val whiteBalance: WhiteBalance = WhiteBalance.AUTO,
    val lockExposure: Boolean = false,
) {
    companion object {
        const val DEFAULT_MAX_PHOTO_SPEED = 5.0
        /** Podpowiedz dla Mini 3 (rolling shutter): wolniej = ostrzej. */
        const val RECOMMENDED_MAX_PHOTO_SPEED = 4.0

        fun clampSpeed(v: Double) = MissionLimits.clampSpeed(v)
    }
}
