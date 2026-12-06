package io.github.artcraftandroid.pdfcraft.ui

import io.github.artcraftandroid.pdfcraft.ui.home.DeviceEmpty
import io.github.artcraftandroid.pdfcraft.ui.home.deviceEmptyKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When On device looks at the phone's files again, and what it says with none to show (#5). */
class OnDeviceScanTest {
    private val now = 1_000_000L

    @Test
    fun aForcedScanAlwaysRuns() {
        assertTrue(scanDue(force = true, scanning = true, now = now, lastScan = now))
        assertTrue(scanDue(force = true, scanning = false, now = now, lastScan = now))
    }

    @Test
    fun anUnforcedScanWaitsForTheRunningOneAndForHalfAMinute() {
        // the first one
        assertTrue(scanDue(force = false, scanning = false, now = now, lastScan = 0))
        // not while one runs, however long ago it began
        assertFalse(scanDue(force = false, scanning = true, now = now, lastScan = 0))
        // not again within half a minute, though the last one found nothing
        assertFalse(scanDue(force = false, scanning = false, now = now, lastScan = now - SCAN_EVERY_MS + 1))
        assertTrue(scanDue(force = false, scanning = false, now = now, lastScan = now - SCAN_EVERY_MS))
    }

    @Test
    fun withFoldersButNoPdfsTheFoldersAreSaidToBeEmpty() {
        // Android 11 and later: folders added, no All files access, nothing found
        assertEquals(DeviceEmpty.NoFolderPdfs, deviceEmptyKind(scanning = false, hasFileAccess = true, allFiles = false, offered = true))
        // Android 10 likewise
        assertEquals(DeviceEmpty.NoFolderPdfs, deviceEmptyKind(scanning = false, hasFileAccess = true, allFiles = false, offered = false))
    }

    @Test
    fun theOtherEmptyStates() {
        assertEquals(DeviceEmpty.Looking, deviceEmptyKind(scanning = true, hasFileAccess = true, allFiles = false, offered = true))
        assertEquals(DeviceEmpty.NoDevicePdfs, deviceEmptyKind(scanning = false, hasFileAccess = true, allFiles = true, offered = true))
        assertEquals(DeviceEmpty.AskAllFiles, deviceEmptyKind(scanning = false, hasFileAccess = false, allFiles = false, offered = true))
        // nothing to wait for without access: PdfCraft's own files were looked for already
        assertEquals(DeviceEmpty.AskAllFiles, deviceEmptyKind(scanning = true, hasFileAccess = false, allFiles = false, offered = true))
        assertEquals(DeviceEmpty.AddFolder, deviceEmptyKind(scanning = false, hasFileAccess = false, allFiles = false, offered = false))
    }
}
