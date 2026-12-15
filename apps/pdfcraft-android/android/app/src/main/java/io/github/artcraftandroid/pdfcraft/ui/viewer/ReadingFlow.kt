package io.github.artcraftandroid.pdfcraft.ui.viewer

/**
 * Liquid and Reading mode's layout decisions, free of Compose and the engine so they can be tested
 * on the JVM: which lines are running headers, footers or page numbers, where a page's pictures go
 * between its paragraphs, which paragraph a page break cut in two, and which text is a heading.
 * Liquid mode uses all of them ([arrange]); Reading mode reflows each page alone ([pageBlocks]).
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

    // front matter runs to a few hundred at most: without D and M, words like "MIX" or "DIM" never read as numerals
    private val roman = Regex("(?i)^c{0,3}(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})$")
    private val pageWords = Regex("(?i)^(página|pagina|pág\\.?|page|seite|s\\.|p\\.(?=\\s*\\p{Nd})|p(?=\\s+\\p{Nd})|страница|صفحة)\\s*")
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
    // any script's digits (Arabic-Indic ٠-٩ too), not only ASCII
    private val digits = Regex("\\p{Nd}+")
    private val spaces = Regex("\\s+")
    // tabs, line breaks and the Unicode spaces some PDFs set between words (calibre writes a tab for
    // each one): any run of them reads as one space. Zero-width spaces stay, as they mark word
    // breaks in scripts such as Thai that show no gap.
    private val gaps = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")

    /** [text] as Reading Mode shows it: every gap between words a single space, none at the ends. */
    fun clean(text: String): String = text.replace(gaps, " ").trim()

    fun normalise(text: String): String =
        text.lowercase().replace(digits, "#").replace(spaces, " ").trim()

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
        // a page number set larger than the text around it (common on a sparse page) still goes:
        // only figures count there, so a chapter's "II" stays a heading
        val candidates = ps.filter {
            it.text.length <= RUNNING_MAX_CHARS && inMargin(it, page.height) &&
                (!isHeading(it, body) || (isPageNumber(it.text) && it.text.any(Char::isDigit)))
        }
        if (candidates.isEmpty()) return emptySet()
        val elsewhere = neighbours.filter { it.page != page.page && !it.reflowed }.map { n ->
            n.paragraphs.filter { it.text.length <= RUNNING_MAX_CHARS && inMargin(it, n.height) }.map { normalise(it.text) }.toSet()
        }
        fun repeats(p: Paragraph) = normalise(p.text).let { key -> key.isNotEmpty() && elsewhere.any { key in it } }
        // a chapter's "II" centred at the foot of a page is a heading unless the pages around repeat it
        return candidates.filter { p -> if (isChapterMark(p, page.width)) repeats(p) else isPageNumber(p.text) || repeats(p) }
            .map { it.number }.toSet()
    }

    /**
     * Whether [image] is worth showing between the paragraphs: not a speck, and not a picture
     * covering a page that also has text (a background, a watermark, a scanned page under its OCR
     * text). On a page with no text the whole-page picture is the page, and is shown.
     */
    fun showsPicture(image: ReadingImage, page: ReadingPage, hasText: Boolean = page.paragraphs.isNotEmpty()): Boolean {
        if (image.width < MIN_PICTURE_SIDE || image.height < MIN_PICTURE_SIDE) return false
        val pageArea = page.width * page.height
        if (pageArea <= 0f) return true
        val covers = image.width * image.height >= pageArea * 0.9f
        return !(covers && hasText)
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
    fun isHeading(p: Paragraph, body: Float): Boolean = p.size >= body * 1.15f && p.text.length <= 160

    private val romanNumeral = Regex("""^[IVXLCDM]{1,8}\.?$""")
    private val chapterWord = Regex(
        """^(cap[ií]tulo|chapter|parte|part|libro|book|pr[oó]logo|prologue|ep[ií]logo|epilogue|introducci[oó]n|introduction)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Whether [p] marks a chapter though it is set at the body's size, as the reference guesses
     * them: a line centred on a [pageWidth] page that is only a Roman numeral ("IV"), or a short
     * line that starts with a word like Chapter or Capítulo, or is all in capitals ("A LEON WERTH").
     */
    fun isChapterMark(p: Paragraph, pageWidth: Float): Boolean {
        val text = clean(p.text)
        if (text.isEmpty() || text.length > 80 || pageWidth <= 0f) return false
        val centre = (p.box[0] + p.box[2]) / 2f
        val centred = kotlin.math.abs(centre - pageWidth / 2f) <= pageWidth * 0.1f && p.box[2] - p.box[0] < pageWidth * 0.75f
        // a lone "I" is a chapter only when centred: in English it is also a word
        if (romanNumeral.matches(text)) return centred
        if (text.length > 60 || text.last() in ".,;") return false
        if (chapterWord.containsMatchIn(text)) return true
        // a short line in capitals, centred or long enough not to be an acronym ("A LEON WERTH")
        val letters = text.filter { it.isLetter() }
        return letters.none { it.isLowerCase() } && (letters.length >= 8 || centred && letters.length >= 3)
    }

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

    /**
     * [last] and [next] read as one paragraph. A hyphen that split a word goes; before a capital it
     * belongs to the word ("Saint-" + "Exupéry" is "Saint-Exupéry").
     */
    fun joined(last: String, next: String): String {
        val a = last.trimEnd()
        val b = next.trimStart()
        if (a.endsWith('-') && a.length > 1 && a[a.length - 2].isLetter()) {
            return if (b.firstOrNull()?.isLowerCase() == true) a.dropLast(1) + b else a + b
        }
        return "$a $b"
    }

    private val listMarker = Regex("^(\\(?[\\p{Nd}]{1,3}[.)]|\\(?[a-zA-Z][.)]|\\(?[ivxIVX]{1,5}[.)]|[•·▪◦‣*+\\-–—])\\s")

    /** Whether [text] starts like an item of a list: `a)`, `2.`, `iv.`, `•`. */
    fun startsListItem(text: String): Boolean = listMarker.containsMatchIn(text.trimStart())

    /** Whether [a] and [b] are set alike: same weight, slant and (within half a point) size. */
    fun sameStyle(a: Paragraph, b: Paragraph): Boolean =
        a.bold == b.bold && a.italic == b.italic && kotlin.math.abs(a.size - b.size) < 0.6f

    /**
     * [page]'s blocks in reading order: its paragraphs in the engine's order (which already reads
     * columns one after the other) without [dropped] ones, each picture placed before the first
     * paragraph that starts below its top. A reflowed page has no boxes: its pictures go first
     * when they sit in the upper half of the page, else last.
     */
    /**
     * Whether [ps] sit in one column: no two of them side by side (overlapping down the page
     * without overlapping across it). Text beside a picture is still one column.
     */
    fun oneColumn(ps: List<Paragraph>): Boolean {
        // a bullet beside its text or a contents entry beside its page number is not a column
        val wide = ps.filter { it.text.trim().length >= 25 }
        for (i in wide.indices) for (j in i + 1 until wide.size) {
            val a = wide[i].box
            val b = wide[j].box
            val down = minOf(a[3], b[3]) - maxOf(a[1], b[1])
            val across = minOf(a[2], b[2]) - maxOf(a[0], b[0])
            if (down > 1f && across <= 0f) return false
        }
        return true
    }

    /**
     * [ps] with the paragraphs the engine split at a line (an indented first line read as a
     * paragraph of its own, a word hyphenated at the line's end) put back together: one goes on
     * into the next when [continues] says so and both are set alike.
     */
    fun mergeLines(ps: List<Paragraph>, body: Float, pictures: List<ReadingImage> = emptyList(), reflowed: Boolean = false, apart: Set<Int> = emptySet(), pageWidth: Float = 0f): List<Paragraph> {
        fun heading(p: Paragraph) = !reflowed && (isHeading(p, body) || isChapterMark(p, pageWidth))
        val out = mutableListOf<Paragraph>()
        for (p in ps) {
            val last = out.lastOrNull()
            // a running line or page number Reading mode keeps ([apart]) is a line of its own: nothing goes on into it or across it
            if (last != null && last.number !in apart && p.number !in apart && sameStyle(last, p) && !startsListItem(p.text) && (reflowed || adjoins(last, p, pictures)) &&
                continues(last.text, p.text, heading(last), heading(p))
            ) {
                out[out.size - 1] = last.copy(text = joined(last.text, p.text), box = floatArrayOf(
                    minOf(last.box[0], p.box[0]), minOf(last.box[1], p.box[1]), maxOf(last.box[2], p.box[2]), maxOf(last.box[3], p.box[3]),
                ))
            } else out += p
        }
        return out
    }

    /**
     * Whether [b] goes on right under [a]: no more than about a line's gap between them, side by
     * side across the page (not cells of a table), and no picture in between.
     */
    fun adjoins(a: Paragraph, b: Paragraph, pictures: List<ReadingImage>): Boolean {
        val gap = b.box[1] - a.box[3]
        if (gap > maxOf(a.size, b.size) * 1.6f) return false
        val across = minOf(a.box[2], b.box[2]) - maxOf(a.box[0], b.box[0])
        if (across <= 0f) return false
        val top = minOf(a.box[3], b.box[1])
        val bottom = maxOf(a.box[3], b.box[1])
        return pictures.none { it.rect[1] >= top - 1f && it.rect[3] <= bottom + 1f && it.rect[3] - it.rect[1] > 1f }
    }

    /**
     * [page]'s blocks: [dropped] paragraphs left out (Liquid's running lines), and [running] ones
     * (Reading mode's, kept as the page prints them) shown as lines of their own that don't count
     * as the page's text when deciding whether a whole-page picture is the page.
     */
    fun blocks(page: ReadingPage, dropped: Set<Int>, body: Float, running: Set<Int> = emptySet()): List<ReadingBlock> {
        val kept = page.paragraphs.filter { it.number !in dropped && it.text.isNotBlank() }
        // one column reads top to bottom (the engine lists text in the order it was drawn, which on
        // an imprint page can put the top block last); columns keep the engine's order
        val ordered = if (!page.reflowed && oneColumn(kept)) kept.sortedBy { it.box[1] } else kept
        // a plate whose only text is its page number (or running head) is still a picture page
        val pictures = page.images.filter { showsPicture(it, page, ordered.any { p -> p.number !in running }) }.sortedBy { it.rect[1] }
        val texts = mergeLines(ordered, body, pictures, page.reflowed, apart = running, pageWidth = page.width)
        val out = mutableListOf<ReadingBlock>()
        // the text layer's fallback has no sizes (each paragraph says 12 pt): never a heading
        fun text(p: Paragraph) = ReadingBlock.Text(p, clean(p.text), !page.reflowed && (isHeading(p, body) || isChapterMark(p, page.width)))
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
     * Every loaded page's blocks as Reading Mode shows them: running lines left out (compared with
     * the pages around it), and a paragraph a page break cut shown whole on the earlier page and
     * left out of the later one. A page whose only paragraph went back to the page before never
     * passes a paragraph on itself, so a paragraph over three pages loses nothing. A page whose
     * next page isn't loaded yet keeps its last paragraph as it is.
     */
    fun arrange(pages: Map<Int, ReadingPage>, body: Float): Map<Int, List<ReadingBlock>> {
        val raw = pages.mapValues { (k, p) -> blocks(p, runningLines(p, (k - 2..k + 2).mapNotNull { pages[it] }, body), body) }
        val joinsNext = HashMap<Int, Boolean>()
        for (k in raw.keys.sorted()) {
            val rest = if (joinsNext[k - 1] == true) raw.getValue(k).drop(1) else raw.getValue(k)
            val last = rest.lastOrNull() as? ReadingBlock.Text
            val next = raw[k + 1]?.firstOrNull() as? ReadingBlock.Text
            // a footnote at the foot of a page never runs on into the text of the next
            joinsNext[k] = last != null && next != null && sameStyle(last.paragraph, next.paragraph) &&
                !startsListItem(next.text) && continues(last.text, next.text, last.heading, next.heading)
        }
        return raw.mapValues { (k, blocks) ->
            var shown = if (joinsNext[k - 1] == true) blocks.drop(1) else blocks
            if (joinsNext[k] == true) {
                val last = shown.last() as ReadingBlock.Text
                val next = raw.getValue(k + 1).first() as ReadingBlock.Text
                shown = shown.dropLast(1) + last.copy(text = joined(last.text, next.text))
            }
            shown
        }
    }

    /**
     * The headings Liquid mode shows, in reading order, each with its page: page numbers and
     * running heads are left out, as in the text. Text without font sizes (the text layer's
     * fallback) has none.
     */
    fun headings(pages: Map<Int, ReadingPage>, body: Float): List<Pair<String, Int>> =
        arrange(pages, body).toSortedMap().flatMap { (page, blocks) ->
            blocks.filterIsInstance<ReadingBlock.Text>()
                .filter { it.heading && it.text.isNotBlank() && !it.paragraph.box.all { v -> v == 0f } }
                .map { it.text to page }
        }

    /** The heading [page] is under: the last one on that page or before it, or null before the first. */
    fun sectionAt(headings: List<Pair<String, Int>>, page: Int): Int? =
        headings.indexOfLast { it.second <= page }.takeIf { it >= 0 }

    /**
     * [page]'s blocks as Reading mode shows them: every line kept (its page number and running
     * header or footer too, as the page prints them, each a line of its own), pictures where the
     * page draws them, and nothing joined with the pages before or after it. [neighbours] (the
     * pages around it that are loaded) only tell its running lines apart.
     */
    fun pageBlocks(page: ReadingPage, body: Float, neighbours: List<ReadingPage> = emptyList()): List<ReadingBlock> =
        blocks(page, emptySet(), body, running = keptRunningLines(page, neighbours, body))

    /**
     * The running lines Reading mode keeps on [page]: [runningLines], and on a reflowed page
     * (no boxes, no sizes) a short line among its first or last two that a reflowed neighbour
     * also has there, digits aside ("El Principito" over every page).
     */
    fun keptRunningLines(page: ReadingPage, neighbours: List<ReadingPage>, body: Float): Set<Int> {
        val running = runningLines(page, neighbours, body)
        if (!page.reflowed) return running
        fun ends(ps: List<Paragraph>) = (ps.take(2) + ps.takeLast(2)).filter { it.text.length <= RUNNING_MAX_CHARS }
        val elsewhere = neighbours.filter { it.page != page.page && it.reflowed }.map { n -> ends(n.paragraphs).map { normalise(it.text) }.toSet() }
        return running + ends(page.paragraphs).filter { p ->
            normalise(p.text).let { key -> key.isNotEmpty() && elsewhere.any { key in it } }
        }.map { it.number }
    }

    /** How many pages before one [arrangeAround] reads, for a paragraph that runs over several. */
    const val JOIN_REACH = 4

    /**
     * [page]'s blocks as [arrange] gives them, worked out from the pages around it only (a few
     * before, for a paragraph that runs on from them, and the one after), so a page that arrives
     * costs the same in a long book as in a short one. Null while [page] isn't loaded.
     */
    fun arrangeAround(pages: Map<Int, ReadingPage>, page: Int, body: Float): List<ReadingBlock>? {
        if (!pages.containsKey(page)) return null
        val near = (page - JOIN_REACH - 2..page + 3).mapNotNull { k -> pages[k]?.let { k to it } }.toMap()
        // the pages at the window's edges only lend their neighbours' running lines and joins
        return arrange(near, body)[page]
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
