package io.github.artcraftandroid.pdfcraft.ui.viewer

/**
 * Reading Mode's layout decisions, free of Compose and the engine so they can be tested on the
 * JVM: which lines are running headers, footers or page numbers, where a page's pictures go
 * between its paragraphs, which paragraph a page break cut in two, and which text is a heading.
 */

/** A picture a page draws ([rect]: top-left-origin points), as `page_images` lists it. */
data class ReadingImage(val number: Int, val rect: FloatArray) {
    val width: Float get() = rect[2] - rect[0]
    val height: Float get() = rect[3] - rect[1]
    override fun equals(other: Any?) = other is ReadingImage && other.number == number && other.rect.contentEquals(rect)
    override fun hashCode() = number * 31 + rect.contentHashCode()
}

/**
 * What Reading Mode knows of one page: its paragraphs (engine order), its pictures and its size.
 * [reflowed] paragraphs came from the plain text layer and have no boxes.
 */
data class ReadingPage(
    val page: Int,
    val width: Float,
    val height: Float,
    val paragraphs: List<Paragraph>,
    val images: List<ReadingImage>,
    val reflowed: Boolean,
)

/** One thing Reading Mode shows, in reading order. */
sealed interface ReadingBlock {
    data class Text(val paragraph: Paragraph, val text: String, val heading: Boolean) : ReadingBlock
    data class Picture(val image: ReadingImage) : ReadingBlock
}

object ReadingFlow {
    /** The share of the page height at its top and bottom where running headers and footers live. */
    const val MARGIN_SHARE = 0.08f

    /** Longest line treated as a running header or footer. */
    const val RUNNING_MAX_CHARS = 60

    /** Smallest picture side shown, in points: smaller ones are bullets, rules and ornaments. */
    const val MIN_PICTURE_SIDE = 48f

    private val roman = Regex("(?i)^m{0,3}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})$")
    private val pageWords = Regex("(?i)^(página|pagina|pág\\.?|page|seite|s\\.|p\\.?|страница|صفحة)\\s*")
    private val ofWords = Regex("(?i)\\s*/\\s*|\\s+(of|de|von|из|من)\\s+")

    /** Whether [text] reads as a page number: `7`, `vii`, `7/88`, `Page 7`, `Página 7 de 88`, `- 7 -`. */
    fun isPageNumber(text: String): Boolean {
        var t = text.trim().trim('-', '–', '—', '|', '·', '•', '[', ']', '(', ')').trim()
        if (t.isEmpty() || t.length > 24) return false
        t = pageWords.replace(t, "")
        val parts = t.split(ofWords).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.size > 2) return false
        return parts.all { p -> p.all(Char::isDigit) && p.length <= 5 || (p.length <= 7 && roman.matches(p)) }
    }

    /** [text] with digits and case folded away, to compare a running line across pages. */
    fun normalise(text: String): String =
        text.lowercase().replace(Regex("\\d+"), "#").replace(Regex("\\s+"), " ").trim()

    private fun inMargin(p: Paragraph, pageHeight: Float): Boolean {
        if (pageHeight <= 0f) return false
        val top = p.box[1]
        val bottom = p.box[3]
        if (bottom <= top) return false
        return bottom <= pageHeight * MARGIN_SHARE || top >= pageHeight * (1f - MARGIN_SHARE)
    }

    /**
     * The paragraph numbers of [page] that are running headers, footers or page numbers: short
     * lines in the top or bottom margin that read as a page number or repeat (digits aside) on a
     * page of [neighbours]. Reflowed pages have no boxes: only a first or last line that reads as
     * a page number is dropped there. Text set larger than [body] (a chapter's "II" at the top of
     * its page) is a heading, never a running line.
     */
    fun runningLines(page: ReadingPage, neighbours: List<ReadingPage>, body: Float): Set<Int> {
        val ps = page.paragraphs
        if (ps.isEmpty()) return emptySet()
        if (page.reflowed) {
            // without sizes a chapter's "II" can't be told from a page "ii": only figures count here
            return listOf(ps.first(), ps.last()).filter { isPageNumber(it.text) && it.text.any(Char::isDigit) }.map { it.number }.toSet()
        }
        val candidates = ps.filter { it.text.length <= RUNNING_MAX_CHARS && inMargin(it, page.height) && !isHeading(it, body) }
        if (candidates.isEmpty()) return emptySet()
        val elsewhere = neighbours.filter { it.page != page.page && !it.reflowed }.map { n ->
            n.paragraphs.filter { it.text.length <= RUNNING_MAX_CHARS && inMargin(it, n.height) }.map { normalise(it.text) }.toSet()
        }
        return candidates.filter { p ->
            isPageNumber(p.text) || normalise(p.text).let { key -> key.isNotEmpty() && elsewhere.any { key in it } }
        }.map { it.number }.toSet()
    }

    /**
     * Whether [image] is worth showing between the paragraphs: not a speck, and not a picture
     * covering a page that also has text (a background, a watermark, a scanned page under its OCR
     * text). On a page with no text the whole-page picture is the page, and is shown.
     */
    fun showsPicture(image: ReadingImage, page: ReadingPage): Boolean {
        if (image.width < MIN_PICTURE_SIDE || image.height < MIN_PICTURE_SIDE) return false
        val pageArea = page.width * page.height
        if (pageArea <= 0f) return true
        val covers = image.width * image.height >= pageArea * 0.9f
        return !(covers && page.paragraphs.isNotEmpty())
    }

    /**
     * The body text size of a document: the size most of its text is set in (each paragraph
     * weighted by its length), so a title page or a sparse page still compares against the book.
     */
    fun bodySize(pages: Collection<ReadingPage>): Float {
        val sizes = pages.filter { !it.reflowed }.flatMap { p -> p.paragraphs.map { it.size to it.text.length } }.filter { it.first > 0f }
        if (sizes.isEmpty()) return 12f
        val total = sizes.sumOf { it.second.toLong() }
        var seen = 0L
        for ((size, chars) in sizes.sortedBy { it.first }) {
            seen += chars
            if (seen * 2 >= total) return size
        }
        return sizes.last().first
    }

    /** Whether [p] is a heading: set clearly larger than the body, and short. */
    fun isHeading(p: Paragraph, body: Float): Boolean = p.size > body * 1.2f && p.text.length <= 160

    private const val ENDS_SENTENCE = ".!?:;\"”»)]…。！？"

    /**
     * Whether a page break cut [last] (the last paragraph shown on a page) and [next] (the first on
     * the next page) out of one paragraph: [last] ends in a hyphen, or ends without closing a
     * sentence while [next] goes on in lowercase. Scripts without case never join on the second
     * rule; headings never join.
     */
    fun continues(last: String, next: String, lastHeading: Boolean, nextHeading: Boolean): Boolean {
        if (lastHeading || nextHeading) return false
        val a = last.trimEnd()
        val b = next.trimStart()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.endsWith('-') && a.length > 1 && a[a.length - 2].isLetter() && b.first().isLetter()) return true
        if (a.last() in ENDS_SENTENCE) return false
        val first = b.first()
        return first.isLetter() && first.isLowerCase() && first.uppercaseChar() != first
    }

    /** [last] and [next] read as one paragraph (a hyphen that split a word goes). */
    fun joined(last: String, next: String): String {
        val a = last.trimEnd()
        val b = next.trimStart()
        return if (a.endsWith('-') && a.length > 1 && a[a.length - 2].isLetter()) a.dropLast(1) + b else "$a $b"
    }

    /**
     * [page]'s blocks in reading order: its paragraphs in the engine's order (which already reads
     * columns one after the other) without [dropped] ones, each picture placed before the first
     * paragraph that starts below its top. A reflowed page has no boxes: its pictures go first
     * when they sit in the upper half of the page, else last.
     */
    fun blocks(page: ReadingPage, dropped: Set<Int>, body: Float): List<ReadingBlock> {
        val texts = page.paragraphs.filter { it.number !in dropped && it.text.isNotBlank() }
        val pictures = page.images.filter { showsPicture(it, page) }.sortedBy { it.rect[1] }
        val out = mutableListOf<ReadingBlock>()
        fun text(p: Paragraph) = ReadingBlock.Text(p, p.text.replace('\n', ' ').replace(Regex(" {2,}"), " ").trim(), isHeading(p, body))
        if (page.reflowed) {
            val (upper, lower) = pictures.partition { it.rect[1] < page.height / 2f }
            upper.forEach { out += ReadingBlock.Picture(it) }
            texts.forEach { out += text(it) }
            lower.forEach { out += ReadingBlock.Picture(it) }
            return out
        }
        val waiting = pictures.toMutableList()
        for (p in texts) {
            while (waiting.isNotEmpty() && waiting.first().rect[1] <= p.box[1]) out += ReadingBlock.Picture(waiting.removeAt(0))
            out += text(p)
        }
        waiting.forEach { out += ReadingBlock.Picture(it) }
        return out
    }

    /**
     * The page render that shows [image] at [targetWidthPx] wide: its scale and the region in
     * device pixels, kept within [maxPixels] (the engine refuses a larger tile) and the page.
     */
    fun pictureTile(image: ReadingImage, pageWidth: Float, pageHeight: Float, targetWidthPx: Int, maxPixels: Long = 1024L * 1024L): Tile? {
        val x0 = image.rect[0].coerceIn(0f, pageWidth)
        val y0 = image.rect[1].coerceIn(0f, pageHeight)
        val x1 = image.rect[2].coerceIn(0f, pageWidth)
        val y1 = image.rect[3].coerceIn(0f, pageHeight)
        val w = x1 - x0
        val h = y1 - y0
        if (w < 1f || h < 1f || targetWidthPx <= 0) return null
        var scale = (targetWidthPx / w).coerceAtMost(3f)
        val cap = kotlin.math.sqrt(maxPixels * 0.98 / (w.toDouble() * h)).toFloat()
        scale = scale.coerceAtMost(cap)
        if (scale <= 0f || !scale.isFinite()) return null
        val px = (x0 * scale).toInt()
        val py = (y0 * scale).toInt()
        val pw = (w * scale).toInt().coerceAtLeast(1)
        val ph = (h * scale).toInt().coerceAtLeast(1)
        if (pw.toLong() * ph > maxPixels) return null
        return Tile(scale, px, py, pw, ph)
    }

    data class Tile(val scale: Float, val x: Int, val y: Int, val width: Int, val height: Int)
}
