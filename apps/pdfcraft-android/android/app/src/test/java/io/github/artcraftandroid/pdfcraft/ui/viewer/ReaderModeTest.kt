package io.github.artcraftandroid.pdfcraft.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderModeTest {
    @Test
    fun theDropGoesIntoLiquidAndBackToThePages() {
        val on = ReaderModes.drop(ReaderMode.Pages, ReaderMode.Pages)
        assertEquals(ReaderModeStep(ReaderMode.Liquid, ReaderMode.Pages), on)
        assertEquals(ReaderMode.Pages, ReaderModes.drop(on.mode, on.liquidBack).mode)
    }

    @Test
    fun theDropFromReadingModeGoesBackToReadingMode() {
        val on = ReaderModes.drop(ReaderMode.Reading, ReaderMode.Pages)
        assertEquals(ReaderModeStep(ReaderMode.Liquid, ReaderMode.Reading), on)
        val off = ReaderModes.drop(on.mode, on.liquidBack)
        assertEquals(ReaderModeStep(ReaderMode.Reading, ReaderMode.Pages), off)
        // and from there the drop is Liquid again, which leaves to Reading again
        assertEquals(ReaderMode.Reading, ReaderModes.drop(ReaderMode.Liquid, ReaderModes.drop(off.mode, off.liquidBack).liquidBack).mode)
    }

    @Test
    fun aPageViewOrReadingModeChosenInViewSettingsForgetsTheWayBack() {
        assertEquals(ReaderModeStep(ReaderMode.Pages, ReaderMode.Pages), ReaderModes.pages())
        assertEquals(ReaderModeStep(ReaderMode.Reading, ReaderMode.Pages), ReaderModes.reading())
    }

    @Test
    fun aFileRememberedInReadingModeBeforeItWasSplitReopensInLiquid() {
        // files remembered before Reading mode existed have only "reading": that was the drop's mode
        assertEquals(ReaderMode.Liquid, ReaderMode.remembered(reading = true, pageReflow = false))
        assertEquals(ReaderMode.Reading, ReaderMode.remembered(reading = false, pageReflow = true))
        assertEquals(ReaderMode.Pages, ReaderMode.remembered(reading = false, pageReflow = false))
        for (m in ReaderMode.values()) {
            val (reading, pageReflow) = ReaderModes.remember(m)
            assertEquals(m, ReaderMode.remembered(reading, pageReflow))
        }
    }

    @Test
    fun onlyThePagesAreNotReflowed() {
        assertFalse(ReaderMode.Pages.reflows)
        assertTrue(ReaderMode.Liquid.reflows)
        assertTrue(ReaderMode.Reading.reflows)
    }

    @Test
    fun leavingAReflowForThePagesDropsItsPendingPageOnceTheCanvasIsLaidOut() {
        // Two pages, Present, the drop or a page mode: the laid-out canvas followed the page read
        assertTrue(ReaderModes.dropsPendingPage(ReaderMode.Liquid, ReaderMode.Pages, laidOut = true))
        assertTrue(ReaderModes.dropsPendingPage(ReaderMode.Reading, ReaderMode.Pages, laidOut = true))
        // a canvas never laid out (reopened in a reflow) still needs the page
        assertFalse(ReaderModes.dropsPendingPage(ReaderMode.Liquid, ReaderMode.Pages, laidOut = false))
        // between the reflows, or already on the pages, the page stays pending
        assertFalse(ReaderModes.dropsPendingPage(ReaderMode.Liquid, ReaderMode.Reading, laidOut = true))
        assertFalse(ReaderModes.dropsPendingPage(ReaderMode.Pages, ReaderMode.Pages, laidOut = true))
        assertFalse(ReaderModes.dropsPendingPage(ReaderMode.Pages, ReaderMode.Liquid, laidOut = true))
    }
}
