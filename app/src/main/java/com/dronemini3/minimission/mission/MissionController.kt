package com.dronemini3.minimission.mission

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Stan drona potrzebny do nawigacji. [altitude] wzgledem startu [m], [yaw] w stopniach, [timeSec] monotoniczny. */
data class AircraftState(
    val lat: Double,
    val lng: Double,
    val altitude: Double,
    val yaw: Double,
    val timeSec: Double,
)

/** Predkosci w ukladzie ziemi [m/s] (up dodatnie = w gore) i docelowy kurs [stopnie, -180..180]. */
data class VelocityCommand(val north: Double, val east: Double, val up: Double, val yaw: Double)

sealed interface MissionAction {
    data object TakePhoto : MissionAction
    data class SetGimbal(val pitch: Double) : MissionAction
}

enum class MissionPhase {
    /** Wznoszenie pionowe nad miejscem startu do wysokosci pierwszego punktu. */
    CLIMB,
    /** Dolot do pierwszego punktu (bez zdjec). */
    TRANSIT,
    /** Odcinek miedzy punktami (zdjecia wg ustawien punktu docelowego). */
    LEG,
    /** Zawis w punkcie na zdjecie. */
    HOLD,
    FINISHED,
}

data class ControllerOutput(
    val command: VelocityCommand,
    val actions: List<MissionAction>,
    val phase: MissionPhase,
    /** Indeks punktu, do ktorego leci dron. */
    val targetIndex: Int,
    val distanceToTarget: Double,
)

/**
 * Nawigacja po punktach misji dla sterowania Virtual Stick (predkosci w ukladzie ziemi).
 * Bez zaleznosci od DJI/Androida - wolana cyklicznie (5-25 Hz) z aktualnym stanem drona,
 * zwraca komende predkosci i akcje (zdjecie, kat kamery) do wykonania.
 *
 * Kolejnosc: najpierw pionowo do wysokosci punktu 1 (jesli wyzej niz dron), potem dolot
 * na wyzszej z wysokosci, zejscie nad punktem, dalej kolejne odcinki.
 */
class MissionController(
    private val waypoints: List<Waypoint>,
    private val config: Config = Config(),
) {
    data class Config(
        /** Punkt uznany za osiagniety w tej odleglosci poziomej [m]... */
        val arriveRadius: Double = 1.5,
        /** ...i przy takiej roznicy wysokosci [m]. */
        val altitudeTolerance: Double = 1.0,
        val maxVerticalSpeed: Double = 2.0,
        val verticalGain: Double = 0.8,
        /** Hamowanie przed punktem: v = gain * odleglosc (ale nie mniej niz [minApproachSpeed]). */
        val approachGain: Double = 0.5,
        val minApproachSpeed: Double = 0.5,
        val maxHorizontalSpeed: Double = MissionLimits.MAX_SPEED,
        /** Limit predkosci na odcinkach ze zdjeciami (ostrosc, rolling shutter) - patrz [CameraSettings]. */
        val maxPhotoLegSpeed: Double = MissionLimits.MAX_SPEED,
        /** Najkrotszy odstep miedzy zdjeciami, ktory aparat wytrzyma [s]. */
        val minPhotoIntervalSec: Double = CameraSpec.MINI_3.minPhotoIntervalSec,
        /** Ile ustabilizowac sie w punkcie przed zdjeciem [s] - dron musi wyhamowac, inaczej rozmazane zdjecie. */
        val settleBeforePhotoSec: Double = 1.5,
        /** Jak dlugo wisiec po zdjeciu w punkcie [s]. */
        val holdAfterPhotoSec: Double = 1.5,
        /** Zdjecie w pasie tylko gdy kurs drona zgadza sie z kierunkiem pasa - inaczej obrot rozmazuje kadr
         *  (realny lot 2026-10-17: zdjecia na zawrocie, kurs 79 zamiast 157, ostrosc 17 % mediany). */
        val photoYawToleranceDeg: Double = 10.0,
        /** Wysokosc przelotu do punktu 1 ([Mission.transitAltitude]); null = wysokosc punktu 1. */
        val transitAltitude: Double? = null,
    )

    init {
        require(waypoints.isNotEmpty()) { "Mission without points" }
    }

    var phase = MissionPhase.CLIMB
        private set
    var targetIndex = 0
        private set

    val isFinished get() = phase == MissionPhase.FINISHED

    private var transitAltitude = 0.0
    private var lastGimbal: Double? = null
    private var lastPhotoTime = Double.NEGATIVE_INFINITY
    private var photoPending = false
    private var distanceSincePhoto = 0.0
    private var lastLat = Double.NaN
    private var lastLng = Double.NaN
    private var holdPhotoTaken = false
    private var holdUntil = 0.0
    private var holdStart = 0.0

    fun update(s: AircraftState): ControllerOutput {
        val actions = mutableListOf<MissionAction>()
        val wp = waypoints[targetIndex]
        val (dn, de) = offset(s.lat, s.lng, wp.lat, wp.lng)
        val dist = hypot(dn, de)

        // Przebyta odleglosc pozioma (do zdjec co X m).
        if (!lastLat.isNaN()) {
            val (mn, me) = offset(lastLat, lastLng, s.lat, s.lng)
            distanceSincePhoto += hypot(mn, me)
        }
        lastLat = s.lat
        lastLng = s.lng

        val command: VelocityCommand = when (phase) {
            MissionPhase.CLIMB -> {
                // Pionowo w gore na wysokosc przelotu (nie nizej niz punkt 1), dopiero potem w poziomie.
                val climbTo = max(waypoints[0].altitude, config.transitAltitude ?: 0.0)
                if (s.altitude >= climbTo - config.altitudeTolerance) {
                    transitAltitude = max(s.altitude, climbTo)
                    phase = MissionPhase.TRANSIT
                    setGimbal(waypoints[0], actions)
                    hover(s)
                } else {
                    VelocityCommand(0.0, 0.0, vertical(climbTo - s.altitude), s.yaw)
                }
            }

            MissionPhase.TRANSIT, MissionPhase.LEG -> {
                // Na dolocie trzymamy wyzsza wysokosc az do punktu, potem zejscie nad nim.
                val targetAlt = if (phase == MissionPhase.TRANSIT && dist > config.arriveRadius) transitAltitude else wp.altitude
                if (dist <= config.arriveRadius && abs(s.altitude - wp.altitude) <= config.altitudeTolerance) {
                    onArrived(s, actions)
                    hover(s)
                } else {
                    if (phase == MissionPhase.LEG) legPhotos(wp, s, actions)
                    val photoLeg = phase == MissionPhase.LEG && (wp.photoIntervalM != null || wp.photoIntervalSec != null)
                    val speed = if (photoLeg) min(wp.speed, config.maxPhotoLegSpeed) else wp.speed
                    fly(dn, de, dist, speed, targetAlt - s.altitude, legYaw(s))
                }
            }

            MissionPhase.HOLD -> {
                val settled = s.timeSec - holdStart >= config.settleBeforePhotoSec
                if (!holdPhotoTaken && settled && s.timeSec - lastPhotoTime >= config.minPhotoIntervalSec) {
                    actions += takePhoto(s)
                    holdPhotoTaken = true
                    holdUntil = s.timeSec + config.holdAfterPhotoSec
                }
                if (holdPhotoTaken && s.timeSec >= holdUntil) {
                    advance(s, actions)
                    hover(s)
                } else {
                    // Aktywne trzymanie pozycji nad punktem (samo zero predkosci pozwoliloby dryfowac).
                    fly(dn, de, dist, HOLD_MAX_SPEED, wp.altitude - s.altitude, s.yaw, minSpeed = 0.0)
                }
            }

            MissionPhase.FINISHED -> hover(s)
        }

        return ControllerOutput(command, actions, phase, targetIndex, if (isFinished) 0.0 else dist)
    }

    /** Zdjecia wg odleglosci / czasu na odcinku do [wp]. */
    private fun legPhotos(wp: Waypoint, s: AircraftState, actions: MutableList<MissionAction>) {
        val canShoot = s.timeSec - lastPhotoTime >= config.minPhotoIntervalSec
        wp.photoIntervalM?.let { if (distanceSincePhoto >= it) photoPending = true }
        wp.photoIntervalSec?.let { if (s.timeSec - lastPhotoTime >= max(it, config.minPhotoIntervalSec)) photoPending = true }
        if (photoPending && canShoot && yawAligned(s)) actions += takePhoto(s)
    }

    private fun yawAligned(s: AircraftState): Boolean {
        val diff = kotlin.math.abs(normalizeYaw(s.yaw - legYaw(s)))
        return diff <= config.photoYawToleranceDeg
    }

    private fun onArrived(s: AircraftState, actions: MutableList<MissionAction>) {
        val wp = waypoints[targetIndex]
        // Domkniecie odcinka: zdjecie na koncu, jesli od ostatniego minelo >= pol interwalu -
        // ale tylko na koncu ciagu zdjec (wiele odcinkow z tym samym interwalem).
        if (phase == MissionPhase.LEG && !continuesPhotoRun(targetIndex)) {
            val endPhoto = wp.photoIntervalM?.let { distanceSincePhoto >= it / 2 } ?: false
            if (endPhoto && s.timeSec - lastPhotoTime >= config.minPhotoIntervalSec) actions += takePhoto(s)
        }
        if (wp.photoAtWaypoint) {
            phase = MissionPhase.HOLD
            holdPhotoTaken = false
            holdStart = s.timeSec
            return
        }
        advance(s, actions)
    }

    /** Przejscie do nastepnego punktu albo koniec misji. */
    private fun advance(s: AircraftState, actions: MutableList<MissionAction>) {
        if (targetIndex >= waypoints.lastIndex) {
            phase = MissionPhase.FINISHED
            return
        }
        targetIndex++
        phase = MissionPhase.LEG
        val next = waypoints[targetIndex]
        setGimbal(next, actions)
        // Ciag dalszy przelotu fotograficznego (kolejny odcinek): licznik odleglosci leci dalej,
        // zdjecia rowno co interwal. Nowy ciag: zdjecie na starcie (gdy dron skonczy obrot - legPhotos()).
        if (!continuesPhotoRun(targetIndex - 1)) {
            distanceSincePhoto = 0.0
            photoPending = next.photoIntervalM != null || next.photoIntervalSec != null
        }
    }

    /** Czy odcinek do punktu [i+1] kontynuuje zdjecia odcinka do [i] (ten sam interwal odleglosci). */
    private fun continuesPhotoRun(i: Int): Boolean {
        val cur = waypoints.getOrNull(i)?.photoIntervalM ?: return false
        return i > 0 && waypoints.getOrNull(i + 1)?.photoIntervalM == cur
    }

    private fun takePhoto(s: AircraftState): MissionAction {
        lastPhotoTime = s.timeSec
        photoPending = false
        distanceSincePhoto = 0.0
        return MissionAction.TakePhoto
    }

    private fun setGimbal(wp: Waypoint, actions: MutableList<MissionAction>) {
        val pitch = wp.gimbalPitch ?: return
        if (pitch != lastGimbal) {
            actions += MissionAction.SetGimbal(pitch)
            lastGimbal = pitch
        }
    }

    private fun fly(
        dn: Double, de: Double, dist: Double, speed: Double, dAlt: Double, yaw: Double,
        minSpeed: Double = config.minApproachSpeed,
    ): VelocityCommand {
        val cruise = min(speed, config.maxHorizontalSpeed)
        val v = if (dist < 1e-6) 0.0 else min(cruise, max(minSpeed, config.approachGain * dist))
        val scale = if (dist < 1e-6) 0.0 else v / dist
        return VelocityCommand(dn * scale, de * scale, vertical(dAlt), yaw)
    }

    private fun vertical(dAlt: Double) =
        (config.verticalGain * dAlt).coerceIn(-config.maxVerticalSpeed, config.maxVerticalSpeed)

    private fun hover(s: AircraftState) = VelocityCommand(0.0, 0.0, 0.0, s.yaw)

    /** Na odcinku: kurs wzdluz odcinka (stabilne zdjecia); na dolocie: w strone punktu. */
    private fun legYaw(s: AircraftState): Double {
        val to = waypoints[targetIndex]
        // Punkt obserwacji: przodem (kamera) na POI, liczone z biezacej pozycji.
        to.poi?.let { return normalizeYaw(GeoMath.bearing(s.lat, s.lng, it.lat, it.lng)) }
        // Staly kurs ustawiony w punkcie.
        to.heading?.let { return normalizeYaw(it) }
        val from = if (phase == MissionPhase.LEG) waypoints[targetIndex - 1] else null
        val fromLat = from?.lat ?: s.lat
        val fromLng = from?.lng ?: s.lng
        // Odcinek pionowy (punkt nad punktem) albo dron juz nad punktem - kierunek nieokreslony
        // (bearing skakalby, a dla zerowego wektora wypada polnoc): trzymamy obecny kurs.
        if (GeoMath.distance(fromLat, fromLng, to.lat, to.lng) < Headings.VERTICAL_LEG_M) return normalizeYaw(s.yaw)
        return normalizeYaw(GeoMath.bearing(fromLat, fromLng, to.lat, to.lng))
    }

    companion object {
        private const val EARTH_RADIUS = 6_371_000.0
        private const val HOLD_MAX_SPEED = 1.0

        /** Przesuniecie [polnoc, wschod] w metrach z punktu 1 do 2 (przyblizenie plaskie). */
        fun offset(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Pair<Double, Double> {
            val n = Math.toRadians(lat2 - lat1) * EARTH_RADIUS
            val e = Math.toRadians(lng2 - lng1) * EARTH_RADIUS * cos(Math.toRadians((lat1 + lat2) / 2))
            return n to e
        }

        /** Kat do zakresu -180..180 (tak przyjmuje go Virtual Stick). */
        fun normalizeYaw(deg: Double): Double {
            var d = deg % 360.0
            if (d > 180) d -= 360
            if (d <= -180) d += 360
            return d
        }
    }
}
