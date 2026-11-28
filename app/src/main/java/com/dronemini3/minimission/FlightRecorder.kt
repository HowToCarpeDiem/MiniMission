package com.dronemini3.minimission

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.MutableLiveData
import com.dronemini3.minimission.mission.FlightTrack
import com.dronemini3.minimission.mission.TrackPoint
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot

/**
 * Automatyczny zapis sladu kazdego lotu (takze recznego): start, gdy dron jest w powietrzu,
 * koniec po [LANDED_GRACE_MS] na ziemi -> plik GPX w filesDir/tracks. Eksport przez menu planera.
 */
object FlightRecorder {

    private const val TAG = "FlightRecorder"
    private const val LANDED_GRACE_MS = 5000L

    /** Punkty trwajacego lotu (do rysowania na mapie); pusta lista = brak lotu. */
    val live = MutableLiveData<List<TrackPoint>>(emptyList())

    private val main = Handler(Looper.getMainLooper())
    private var dir: File? = null
    private var track: FlightTrack? = null
    private var startedAt = 0L
    private var landedSince = 0L

    fun init(context: Context) {
        if (dir != null) return // rejestracja SDK moze przyjsc ponownie - jeden obserwator
        dir = File(context.filesDir, "tracks").apply { mkdirs() }
        main.post { TelemetryMonitor.live.observeForever(::onTelemetry) }
    }

    /** Zapisane slady, od najnowszego. */
    fun list(): List<File> = dir?.listFiles { f -> f.extension == "gpx" }?.sortedByDescending { it.lastModified() }.orEmpty()

    private fun onTelemetry(t: Telemetry) {
        val now = System.currentTimeMillis()
        val flying = t.isFlying == true
        val current = track
        if (flying) {
            landedSince = 0L
            val lat = t.lat; val lng = t.lng
            if (lat == null || lng == null || !Telemetry.isValidCoord(lat, lng)) return
            val active = current ?: FlightTrack().also {
                track = it
                startedAt = now
                Log.i(TAG, "Track started")
            }
            val speed = hypot(t.velX ?: 0.0, t.velY ?: 0.0)
            if (active.add(TrackPoint(now, lat, lng, t.altitude ?: 0.0, speed))) live.postValue(active.points.toList())
        } else if (current != null) {
            if (landedSince == 0L) landedSince = now
            if (now - landedSince >= LANDED_GRACE_MS) finish(current)
        }
    }

    private fun finish(done: FlightTrack) {
        track = null
        landedSince = 0L
        if (done.points.size < 2) return
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date(startedAt))
        val file = File(dir ?: return, tr("flight_", "lot_") + "$name.gpx")
        runCatching { file.writeText(done.toGpx(tr("Flight ", "Lot ") + name)) }
            .onSuccess { Log.i(TAG, "Track saved: ${file.name}, ${done.points.size} pts, ${done.distance.toInt()} m") }
            .onFailure { Log.e(TAG, "Track save failed", it) }
        live.postValue(emptyList())
    }
}
