package com.dronemini3.minimission.mission

/**
 * Grupowanie zdjec z karty w "loty": kolejne zdjecia z przerwa <= [maxGapSec] to jeden lot.
 * Dzieki temu cala misje (np. 117 zdjec) pobiera sie jednym przyciskiem.
 */
object PhotoSessions {

    const val DEFAULT_MAX_GAP_SEC = 5 * 60L

    /** @return grupy od najnowszej; w kazdej grupie elementy w kolejnosci czasu. */
    fun <T> group(items: List<T>, timeSec: (T) -> Long, maxGapSec: Long = DEFAULT_MAX_GAP_SEC): List<List<T>> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedBy(timeSec)
        val groups = mutableListOf(mutableListOf(sorted.first()))
        for (item in sorted.drop(1)) {
            val last = groups.last().last()
            if (timeSec(item) - timeSec(last) <= maxGapSec) groups.last() += item
            else groups += mutableListOf(item)
        }
        return groups.reversed()
    }

    /** Nazwa folderu dla lotu, np. "2026-09-30_18-44". */
    fun folderName(year: Int, month: Int, day: Int, hour: Int, minute: Int) =
        "%04d-%02d-%02d_%02d-%02d".format(year, month, day, hour, minute)
}
