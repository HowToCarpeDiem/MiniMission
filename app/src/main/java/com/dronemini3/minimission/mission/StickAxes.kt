package com.dronemini3.minimission.mission

import com.dronemini3.minimission.tr

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Jak pola pitch/roll Virtual Stick (tryb predkosci, uklad GROUND) przekladaja sie na polnoc/wschod.
 * Dokumentacja DJI tego nie precyzuje, wiec mapowanie ustalamy pomiarem w symulatorze
 * ([fromMeasurement]) i dopiero wtedy wolno wykonywac misje.
 */
data class StickAxes(
    /** true: pitch = polnoc, roll = wschod; false: odwrotnie. */
    val pitchIsNorth: Boolean,
    val northSign: Int,
    val eastSign: Int,
) {
    /** Zamienia predkosci polnoc/wschod na (pitch, roll). */
    fun toPitchRoll(north: Double, east: Double): Pair<Double, Double> {
        val n = north * northSign
        val e = east * eastSign
        return if (pitchIsNorth) n to e else e to n
    }

    fun encode() = "$pitchIsNorth,$northSign,$eastSign"

    fun describe(): String {
        fun axis(sign: Int, name: String) = (if (sign < 0) "−" else "+") + name
        val north = tr("north", "północ")
        val east = tr("east", "wschód")
        return if (pitchIsNorth) "pitch = ${axis(northSign, north)}, roll = ${axis(eastSign, east)}"
        else "pitch = ${axis(eastSign, east)}, roll = ${axis(northSign, north)}"
    }

    companion object {
        fun decode(s: String?): StickAxes? = runCatching {
            val (a, b, c) = s!!.split(",")
            StickAxes(a.toBooleanStrict(), b.toInt(), c.toInt()).takeIf { it.northSign in setOf(-1, 1) && it.eastSign in setOf(-1, 1) }
        }.getOrNull()

        /**
         * Wynik testu: sredni ruch [polnoc, wschod] przy dodatnim pitch i przy dodatnim roll.
         * Kazda komenda musi dac wyrazny ruch w jednej osi (>= [minSpeed] m/s, druga os < 30 %),
         * i obie komendy musza wskazywac rozne osie - inaczej null (test nierozstrzygniety).
         */
        fun fromMeasurement(
            pitchNorth: Double, pitchEast: Double,
            rollNorth: Double, rollEast: Double,
            minSpeed: Double = 0.5,
        ): StickAxes? {
            fun dominant(n: Double, e: Double): Pair<Boolean, Int>? {
                if (hypot(n, e) < minSpeed) return null
                return when {
                    abs(n) >= minSpeed && abs(e) < 0.3 * abs(n) -> true to (if (n > 0) 1 else -1)
                    abs(e) >= minSpeed && abs(n) < 0.3 * abs(e) -> false to (if (e > 0) 1 else -1)
                    else -> null
                }
            }
            val (pitchNorthAxis, pitchSign) = dominant(pitchNorth, pitchEast) ?: return null
            val (rollNorthAxis, rollSign) = dominant(rollNorth, rollEast) ?: return null
            if (pitchNorthAxis == rollNorthAxis) return null
            return if (pitchNorthAxis) StickAxes(true, pitchSign, rollSign)
            else StickAxes(false, rollSign, pitchSign)
        }
    }
}
