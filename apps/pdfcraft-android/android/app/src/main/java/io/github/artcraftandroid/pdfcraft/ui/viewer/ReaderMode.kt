package io.github.artcraftandroid.pdfcraft.ui.viewer

/**
 * How the viewer shows a document, as the reference has them: its [Pages] (Continuous, Single
 * page or pages in a row, as View settings chose), [Liquid] mode (the water drop: the whole text
 * in one reflowed column, running lines left out, paragraphs joined across pages, an outline) or
 * [Reading] mode (View settings: each page's text reflowed to the screen on its own, page by page,
 * its page number and running lines kept).
 */
enum class ReaderMode {
    Pages,
    Liquid,
    Reading,
    ;

    /** Whether the text is reflowed in place of the pages. */
    val reflows: Boolean get() = this != Pages

    companion object {
        /**
         * The mode a file was remembered in. `reading` was written before Reading mode existed,
         * when it meant the water drop's mode: it still reopens in [Liquid].
         */
        fun remembered(reading: Boolean, pageReflow: Boolean): ReaderMode = when {
            reading -> Liquid
            pageReflow -> Reading
            else -> Pages
        }
    }
}

/** A change of [ReaderMode]: the mode now and the one leaving Liquid goes back to. */
data class ReaderModeStep(val mode: ReaderMode, val liquidBack: ReaderMode)

object ReaderModes {
    /**
     * The water drop pressed in [mode]: into Liquid from the pages or from Reading mode, which
     * leaving it goes back to ([liquidBack]); out of Liquid back to where it came from.
     */
    fun drop(mode: ReaderMode, liquidBack: ReaderMode): ReaderModeStep =
        if (mode == ReaderMode.Liquid) ReaderModeStep(liquidBack.takeIf { it != ReaderMode.Liquid } ?: ReaderMode.Pages, ReaderMode.Pages)
        else ReaderModeStep(ReaderMode.Liquid, mode)

    /** View settings' Reading mode, from any mode: Liquid's way back is then the pages. */
    fun reading(): ReaderModeStep = ReaderModeStep(ReaderMode.Reading, ReaderMode.Pages)

    /** A page view chosen (Continuous, Single page, two pages…) or a tool that needs the pages. */
    fun pages(): ReaderModeStep = ReaderModeStep(ReaderMode.Pages, ReaderMode.Pages)

    /**
     * Whether going from [from] to [to] drops the page a reflow kept pending: leaving Liquid or
     * Reading mode for the pages when the page canvas is [laidOut] already (it followed the page
     * read). Before its first layout the canvas still needs the page, and shows it then.
     */
    fun dropsPendingPage(from: ReaderMode, to: ReaderMode, laidOut: Boolean): Boolean =
        from.reflows && !to.reflows && laidOut

    /** `reading` and `pageReflow` as a file remembers [mode] ([ReaderMode.remembered] reads them back). */
    fun remember(mode: ReaderMode): Pair<Boolean, Boolean> = (mode == ReaderMode.Liquid) to (mode == ReaderMode.Reading)
}
