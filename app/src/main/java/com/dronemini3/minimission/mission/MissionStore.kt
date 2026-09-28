package com.dronemini3.minimission.mission

import java.io.File

/** Misje zapisane jako pliki JSON w prywatnym katalogu aplikacji. */
class MissionStore(baseDir: File) {

    private val dir = File(baseDir, "missions").apply { mkdirs() }

    /** Nazwy zapisanych misji, od najnowszej. */
    fun list(): List<String> =
        dir.listFiles { f -> f.extension == "json" }
            ?.sortedByDescending { it.lastModified() }
            ?.map { it.nameWithoutExtension }
            ?: emptyList()

    fun save(m: Mission) {
        require(m.name.isNotBlank()) { "Misja musi miec nazwe" }
        fileFor(m.name).writeText(MissionJson.toJson(m))
    }

    fun load(name: String): Mission = MissionJson.fromJson(fileFor(name).readText())

    fun delete(name: String) = fileFor(name).delete()

    private fun fileFor(name: String): File {
        // Tylko bezpieczne znaki w nazwie pliku (bez "/" , ".." itd.).
        val safe = name.trim().replace(Regex("[^\\p{L}\\p{N} _-]"), "_").ifEmpty { "misja" }
        return File(dir, "$safe.json")
    }
}
