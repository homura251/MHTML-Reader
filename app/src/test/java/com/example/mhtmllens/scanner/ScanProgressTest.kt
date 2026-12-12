package com.example.mhtmllens.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanProgressTest {
    @Test
    fun emptyQueueDoesNotInventAFraction() {
        val progress = ArchiveScanner.Progress(0, 0)
        assertNull(progress.fraction)
        assertTrue(progress.isFinishing)
    }

    @Test
    fun usesTheActualQueueSize() {
        val progress = ArchiveScanner.Progress(2, 5)
        assertEquals(0.4f, requireNotNull(progress.fraction), 0.0001f)
        assertFalse(progress.isFinishing)
    }

    @Test
    fun completesAndStaysWithinTheValidRange() {
        assertEquals(0f, requireNotNull(ArchiveScanner.Progress(0, 2).fraction), 0f)
        val completed = ArchiveScanner.Progress(2, 2)
        assertEquals(1f, requireNotNull(completed.fraction), 0f)
        assertTrue(completed.isFinishing)
        assertEquals(1f, requireNotNull(ArchiveScanner.Progress(3, 2).fraction), 0f)
    }
}
