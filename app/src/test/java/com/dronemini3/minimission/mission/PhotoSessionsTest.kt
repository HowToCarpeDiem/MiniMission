package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSessionsTest {

    @Test
    fun `photos with short gaps form one flight, newest flight first`() {
        // Lot 1: 0..20 s co 5 s; przerwa 1 h; lot 2: 3600..3610 s.
        val times = listOf(0L, 5, 10, 15, 20, 3600, 3605, 3610)
        val groups = PhotoSessions.group(times.shuffled(), { it })
        assertEquals(listOf(listOf(3600L, 3605, 3610), listOf(0L, 5, 10, 15, 20)), groups)
    }

    @Test
    fun `gap exactly at the limit stays in the same flight`() {
        val groups = PhotoSessions.group(listOf(0L, 300L, 601L), { it }, maxGapSec = 300)
        assertEquals(listOf(listOf(601L), listOf(0L, 300L)), groups)
    }

    @Test
    fun `empty input`() {
        assertTrue(PhotoSessions.group(emptyList<Long>(), { it }).isEmpty())
    }

    @Test
    fun `folder name`() {
        assertEquals("2026-09-30_18-44", PhotoSessions.folderName(2026, 9, 30, 18, 44))
    }
}
