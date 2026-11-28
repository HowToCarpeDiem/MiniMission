package com.dronemini3.minimission

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Zapis zdjec z drona w galerii telefonu: Pictures/MiniMission/<folder>/<nazwa>.
 * Android 10+ przez MediaStore (bez uprawnien), starsze - katalog aplikacji.
 */
class PhotoSaver(private val context: Context) {

    /** Otwarty plik docelowy - [commit] po udanym zapisie, [abort] przy bledzie. */
    interface Target {
        val out: OutputStream
        fun commit()
        fun abort()
    }

    /** Czy plik o tej nazwie i rozmiarze juz jest (pozwala wznowic przerwane pobieranie). */
    fun exists(folder: String, name: String, size: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return legacyFile(folder, name).let { it.exists() && it.length() == size }
        context.contentResolver.query(
            collection(),
            arrayOf(MediaStore.MediaColumns.SIZE),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(relativePath(folder), name),
            null,
        )?.use { c ->
            while (c.moveToNext()) if (c.getLong(0) == size) return true
        }
        return false
    }

    fun open(folder: String, name: String): Target {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val f = legacyFile(folder, name).apply { parentFile?.mkdirs() }
            val out = FileOutputStream(f)
            return object : Target {
                override val out = out
                override fun commit() = out.close()
                override fun abort() { runCatching { out.close() }; f.delete() }
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType(name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath(folder))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(collection(), values) ?: error(tr("Cannot create file ", "Nie można utworzyć pliku ") + name)
        val out = resolver.openOutputStream(uri) ?: error(tr("Cannot write ", "Nie można zapisać ") + name)
        return object : Target {
            override val out = out
            override fun commit() {
                out.close()
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            override fun abort() {
                runCatching { out.close() }
                resolver.delete(uri, null, null)
            }
        }
    }

    private fun collection() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private fun relativePath(folder: String) = "${Environment.DIRECTORY_PICTURES}/$ROOT/$folder/"

    private fun legacyFile(folder: String, name: String) =
        File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "$ROOT/$folder/$name")

    private fun mimeType(name: String) =
        if (name.endsWith(".DNG", ignoreCase = true)) "image/x-adobe-dng" else "image/jpeg"

    companion object {
        const val ROOT = "MiniMission"
    }
}
