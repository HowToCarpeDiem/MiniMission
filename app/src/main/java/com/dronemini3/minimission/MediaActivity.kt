package com.dronemini3.minimission

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.dronemini3.minimission.databinding.ActivityMediaBinding
import com.dronemini3.minimission.mission.PhotoSessions
import dji.sdk.keyvalue.value.camera.CameraStorageLocation
import dji.sdk.keyvalue.value.camera.DateTime
import dji.sdk.keyvalue.value.camera.MediaFileType
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.datacenter.media.MediaFile
import dji.v5.manager.datacenter.media.MediaFileDownloadListener
import dji.v5.manager.datacenter.media.MediaFileListDataSource
import dji.v5.manager.datacenter.media.MediaManager
import dji.v5.manager.datacenter.media.PullMediaFileListParam
import java.util.Calendar
import java.util.Locale

/**
 * Pobieranie zdjec z karty drona na telefon (oryginalne pliki z pelnymi metadanymi EXIF/XMP).
 * Zdjecia sa pogrupowane w loty; pliki juz pobrane sa pomijane, wiec przerwane pobieranie
 * wystarczy uruchomic ponownie. Dziala tylko na ziemi - aparat przechodzi w tryb odtwarzania.
 */
class MediaActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMediaBinding
    private lateinit var saver: PhotoSaver
    private val media get() = MediaManager.getInstance()

    private var mediaEnabled = false
    private var downloading = false
    private var cancelled = false
    private var queue = ArrayDeque<MediaFile>()
    private var currentFile: MediaFile? = null
    private var currentTarget: PhotoSaver.Target? = null
    private var folder = ""
    private var total = 0
    private var done = 0
    private var skipped = 0
    private var failed = 0
    private var bytesDone = 0L
    private var startMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMediaBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()
        saver = PhotoSaver(this)
        binding.btnCancelDownload.setOnClickListener { cancelDownload() }

        when {
            ConnectionState.aircraftConnected.value != true -> status(getString(R.string.sim_needs_drone))
            MissionRunner.status.value?.isActive == true || TelemetryMonitor.latest().isFlying == true ->
                status(getString(R.string.media_only_on_ground))
            else -> loadList()
        }
    }

    // ---------- Lista plikow ----------

    private fun loadList() {
        status(getString(R.string.media_loading))
        media.setMediaFileDataSource(
            MediaFileListDataSource.Builder()
                .setLocation(CameraStorageLocation.SDCARD)
                .setIndexType(ComponentIndexType.LEFT_OR_MAIN)
                .build()
        )
        // Aparat przechodzi w tryb odtwarzania (wylaczany w onDestroy).
        media.enable(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                mediaEnabled = true
                media.pullMediaFileListFromCamera(
                    PullMediaFileListParam.Builder().mediaFileIndex(-1).count(-1).build(),
                    object : CommonCallbacks.CompletionCallback {
                        override fun onSuccess() = runOnUiThread { showSessions(media.mediaFileListData.data.orEmpty()) }
                        override fun onFailure(error: IDJIError) = fail(tr("file list", "lista plików"), error)
                    },
                )
            }

            override fun onFailure(error: IDJIError) = fail(tr("playback mode", "tryb odtwarzania"), error)
        })
    }

    private fun showSessions(all: List<MediaFile>) {
        val photos = all.filter { it.fileType == MediaFileType.JPEG || it.fileType == MediaFileType.DNG }
        Log.i(TAG, "Files on card: ${all.size}, photos: ${photos.size}")
        binding.sessionList.removeAllViews()
        if (photos.isEmpty()) {
            status(getString(R.string.media_empty))
            return
        }
        val sessions = PhotoSessions.group(photos, ::epochSec)
        status(getString(R.string.media_summary, photos.size, sessions.size))
        sessions.forEach { addSessionRow(it) }
    }

    private fun addSessionRow(files: List<MediaFile>) {
        val first = files.first().date
        val last = files.last().date
        val mb = files.sumOf { it.fileSize } / 1_000_000.0
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val label = TextView(this).apply {
            text = String.format(
                Locale.US, tr("%02d.%02d.%d  %02d:%02d–%02d:%02d  ·  %d photos  ·  %.0f MB", "%02d.%02d.%d  %02d:%02d–%02d:%02d  ·  %d zdj.  ·  %.0f MB"),
                first.day ?: 0, first.month ?: 0, first.year ?: 0, first.hour ?: 0, first.minute ?: 0,
                last.hour ?: 0, last.minute ?: 0, files.size, mb,
            )
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val button = Button(this).apply {
            setText(R.string.media_download)
            setOnClickListener {
                startDownload(files, PhotoSessions.folderName(first.year ?: 0, first.month ?: 0, first.day ?: 0, first.hour ?: 0, first.minute ?: 0))
            }
        }
        row.addView(label)
        row.addView(button)
        binding.sessionList.addView(row)
    }

    // ---------- Pobieranie ----------

    private fun startDownload(files: List<MediaFile>, folderName: String) {
        if (downloading) return
        downloading = true
        cancelled = false
        folder = folderName
        queue = ArrayDeque(files)
        total = files.size
        done = 0; skipped = 0; failed = 0; bytesDone = 0
        startMs = SystemClock.elapsedRealtime()
        binding.panelDownload.visibility = View.VISIBLE
        setRowsEnabled(false)
        next()
    }

    private fun next() {
        if (cancelled) return finishDownload(getString(R.string.media_cancelled))
        val file = queue.removeFirstOrNull() ?: return finishDownload(getString(R.string.media_finished, folder))
        if (saver.exists(folder, file.fileName, file.fileSize)) {
            skipped++
            progress(0, 0)
            return next()
        }
        val target = try {
            saver.open(folder, file.fileName)
        } catch (e: Exception) {
            Log.e(TAG, "Open failed: ${file.fileName}", e)
            failed++
            return next()
        }
        currentFile = file
        currentTarget = target
        file.pullOriginalMediaFileFromCamera(0, object : MediaFileDownloadListener {
            override fun onStart() = Unit
            override fun onProgress(total: Long, current: Long) = runOnUiThread { progress(current, total) }
            override fun onRealtimeDataUpdate(data: ByteArray, position: Long) {
                runCatching { target.out.write(data) }.onFailure { Log.e(TAG, "Write failed", it) }
                bytesDone += data.size
            }

            override fun onFinish() {
                runCatching { target.commit() }.onFailure { Log.e(TAG, "Commit failed", it); failed++ }
                done++
                runOnUiThread { currentFile = null; currentTarget = null; next() }
            }

            override fun onFailure(error: IDJIError) {
                Log.w(TAG, "Download failed ${file.fileName}: $error")
                target.abort()
                failed++
                runOnUiThread { currentFile = null; currentTarget = null; next() }
            }
        })
    }

    private fun progress(current: Long, fileTotal: Long) {
        val sec = (SystemClock.elapsedRealtime() - startMs) / 1000.0
        val speed = if (sec > 0) bytesDone / sec / 1_000_000 else 0.0
        val filePct = if (fileTotal > 0) (current * 100 / fileTotal).toInt() else 0
        binding.tvDownload.text = String.format(
            Locale.US, tr("%d/%d (%d%%) · %.1f MB/s · skipped %d · errors %d", "%d/%d (%d%%) · %.1f MB/s · pominięte %d · błędy %d"),
            done + skipped + failed + 1, total, filePct, speed, skipped, failed,
        )
    }

    private fun cancelDownload() {
        cancelled = true
        queue.clear()
        currentFile?.stopPullOriginalMediaFileFromCamera(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() = Unit
            override fun onFailure(error: IDJIError) = Unit
        })
        currentTarget?.abort()
        currentFile = null
        currentTarget = null
        finishDownload(getString(R.string.media_cancelled))
    }

    private fun finishDownload(message: String) {
        if (!downloading) return
        downloading = false
        binding.tvDownload.text = getString(R.string.media_result, message, done, skipped, failed)
        binding.btnCancelDownload.visibility = View.GONE
        setRowsEnabled(true)
    }

    // ---------- Pomocnicze ----------

    private fun setRowsEnabled(enabled: Boolean) {
        for (i in 0 until binding.sessionList.childCount) {
            (binding.sessionList.getChildAt(i) as? LinearLayout)?.getChildAt(1)?.isEnabled = enabled
        }
        binding.btnCancelDownload.visibility = if (enabled) View.GONE else View.VISIBLE
    }

    private fun epochSec(f: MediaFile): Long {
        val d: DateTime = f.date ?: return 0
        return Calendar.getInstance().apply {
            clear()
            set(d.year ?: 1970, (d.month ?: 1) - 1, d.day ?: 1, d.hour ?: 0, d.minute ?: 0, d.second ?: 0)
        }.timeInMillis / 1000
    }

    private fun fail(what: String, error: IDJIError) {
        Log.e(TAG, "Media $what failed: $error")
        runOnUiThread { status(getString(R.string.media_error, what, error.errorCode())) }
    }

    private fun status(text: String) {
        binding.tvMediaStatus.text = text
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        if (downloading) cancelDownload()
        // Aparat wraca z trybu odtwarzania do normalnej pracy.
        if (mediaEnabled) media.disable(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() { Log.i(TAG, "Media mode disabled") }
            override fun onFailure(error: IDJIError) { Log.w(TAG, "Media disable failed: $error") }
        })
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MediaActivity"
    }
}
