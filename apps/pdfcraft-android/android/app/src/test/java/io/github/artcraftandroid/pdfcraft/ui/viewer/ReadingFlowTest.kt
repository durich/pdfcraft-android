package io.github.artcraftandroid.pdfcraft.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingFlowTest {
    private fun para(n: Int, text: String, top: Float, size: Float = 11f, page: Int = 0, bottom: Float = top + size * 1.2f, italic: Boolean = false) =
        Paragraph(page, n, text, floatArrayOf(72f, top, 520f, bottom), "Serif", size, false, italic, null)

    private fun page(n: Int, vararg ps: Paragraph, images: List<ReadingImage> = emptyList(), reflowed: Boolean = false) =
        ReadingPage(n, 595f, 842f, ps.toList(), images, reflowed)

    @Test
    fun pageNumbersInTheirCommonForms() {
        for (t in listOf("7", "10", "- 7 -", "vii", "XII", "7/88", "7 / 88", "Page 7", "Página 7 de 88", "p. 12", "[3]")) {
            assertTrue(t, ReadingFlow.isPageNumber(t))
        }
        for (t in listOf("Chapter 7", "El Principito", "1984 was a year", "Vide infra", "", "Index")) {
            assertFalse(t, ReadingFlow.isPageNumber(t))
        }
    }

    @Test
    fun aFooterPageNumberAndARepeatedRunningHeadGo() {
        val body = 11f
        val p7 = page(7, para(1, "El Principito", 20f, 9f), para(2, "Cuando yo tenía seis años vi una vez una lámina magnífica.", 120f), para(3, "7", 800f, 9f))
        val p8 = page(8, para(1, "El Principito", 20f, 9f), para(2, "Mostré mi obra maestra a las personas grandes.", 120f), para(3, "8", 800f, 9f))
        assertEquals(setOf(1, 3), ReadingFlow.runningLines(p7, listOf(p8), body))
    }

    @Test
    fun aShortLineInTheMarginThatNeitherRepeatsNorCountsStays() {
        val p = page(3, para(1, "Prologue", 30f, 11f), para(2, "Body text that runs on for a while.", 120f))
        val other = page(4, para(1, "Another opening", 30f, 11f))
        assertEquals(emptySet<Int>(), ReadingFlow.runningLines(p, listOf(other), 11f))
    }

    @Test
    fun aChapterNumeralAtTheTopOfItsPageIsAHeadingNotAPageNumber() {
        val p = page(12, para(1, "II", 30f, 20f), para(2, "Viví así, solo, sin nadie con quien hablar verdaderamente.", 120f))
        assertEquals(emptySet<Int>(), ReadingFlow.runningLines(p, emptyList(), 11f))
    }

    @Test
    fun reflowedPagesDropOnlyFigurePageNumbersAtTheirEnds() {
        val p = page(1, para(1, "II", 0f), para(2, "Some text", 0f), para(3, "12", 0f), reflowed = true)
        assertEquals(setOf(3), ReadingFlow.runningLines(p, emptyList(), 11f))
    }

    @Test
    fun picturesGoBeforeTheFirstParagraphBelowTheirTop() {
        val boa = ReadingImage(1, floatArrayOf(150f, 100f, 450f, 300f))
        val hat = ReadingImage(2, floatArrayOf(150f, 500f, 450f, 600f))
        val p = page(7, para(1, "Cuando yo tenía seis años…", 320f), para(2, "Mostré mi obra maestra…", 620f), images = listOf(hat, boa))
        val blocks = ReadingFlow.blocks(p, emptySet(), 11f)
        assertEquals(listOf("pic1", "Cuando yo tenía seis años…", "pic2", "Mostré mi obra maestra…"), blocks.map {
            when (it) { is ReadingBlock.Picture -> "pic${it.image.number}"; is ReadingBlock.Text -> it.text }
        })
    }

    @Test
    fun specksAndBackgroundsAreLeftOutButACoverPageIsShown() {
        val speck = ReadingImage(1, floatArrayOf(10f, 10f, 30f, 30f))
        val background = ReadingImage(2, floatArrayOf(0f, 0f, 595f, 842f))
        val withText = page(1, para(1, "Text over a background", 100f))
        assertFalse(ReadingFlow.showsPicture(speck, withText))
        assertFalse(ReadingFlow.showsPicture(background, withText))
        assertTrue(ReadingFlow.showsPicture(background, page(0)))
    }

    @Test
    fun aParagraphCutByThePageBreakIsJoined() {
        assertTrue(ReadingFlow.continues("Las personas grandes nunca comprenden nada por", "sí solas y es cansador", false, false))
        assertEquals("comprenden nada por sí solas", ReadingFlow.joined("comprenden nada por", "sí solas"))
        assertTrue(ReadingFlow.continues("a magnifi-", "cent picture", false, false))
        assertEquals("a magnificent picture", ReadingFlow.joined("a magnifi-", "cent picture"))
    }

    @Test
    fun finishedSentencesHeadingsCapitalsAndCaselessScriptsDoNotJoin() {
        assertFalse(ReadingFlow.continues("Era así.", "mostré mi obra", false, false))
        assertFalse(ReadingFlow.continues("an open sentence", "Paris is next", false, false))
        assertFalse(ReadingFlow.continues("an open sentence", "and more", true, false))
        assertFalse(ReadingFlow.continues("an open sentence", "and more", false, true))
        assertFalse(ReadingFlow.continues("جملة مفتوحة", "تكملة النص", false, false))
    }

    private fun texts(arranged: Map<Int, List<ReadingBlock>>, page: Int) = arranged.getValue(page).map { (it as ReadingBlock.Text).text }

    @Test
    fun arrangeShowsACutParagraphWholeOnTheEarlierPage() {
        val a = page(1, para(1, "Primero.", 100f), para(2, "Las personas grandes nunca comprenden nada por", 400f))
        val b = page(2, para(1, "sí solas y es cansador.", 100f), para(2, "Debí, pues, elegir otro oficio.", 200f))
        val out = ReadingFlow.arrange(mapOf(1 to a, 2 to b), 11f)
        assertEquals(listOf("Primero.", "Las personas grandes nunca comprenden nada por sí solas y es cansador."), texts(out, 1))
        assertEquals(listOf("Debí, pues, elegir otro oficio."), texts(out, 2))
    }

    @Test
    fun aParagraphOverThreePagesLosesNothing() {
        val a = page(1, para(1, "one two", 400f))
        val b = page(2, para(1, "three four", 100f))
        val c = page(3, para(1, "five six.", 100f), para(2, "Next.", 200f))
        val out = ReadingFlow.arrange(mapOf(1 to a, 2 to b, 3 to c), 11f)
        val all = (1..3).flatMap { texts(out, it) }.joinToString(" | ")
        assertTrue(all, all.contains("one two three four"))
        assertTrue(all, all.contains("five six."))
        assertEquals(1, Regex("three four").findAll(all).count())
        assertEquals(1, Regex("five six").findAll(all).count())
    }

    @Test
    fun aPlateWhoseOnlyTextIsItsPageNumberKeepsItsPicture() {
        val plate = ReadingImage(1, floatArrayOf(0f, 0f, 595f, 842f))
        val p = page(5, para(1, "5", 815f, 9f), images = listOf(plate))
        val out = ReadingFlow.arrange(mapOf(5 to p), 11f).getValue(5)
        assertEquals(1, out.size)
        assertTrue(out.single() is ReadingBlock.Picture)
    }

    @Test
    fun wordsStartingWithPAreNotPageNumbers() {
        for (t in listOf("pi", "pm", "pc", "px", "PIV")) assertFalse(t, ReadingFlow.isPageNumber(t))
        assertTrue(ReadingFlow.isPageNumber("p 12"))
    }

    // El Principito (docs/samples), as the engine lists it: pages 354 x 496 pt
    private fun book(n: Int, vararg ps: Paragraph, images: List<ReadingImage> = emptyList()) = ReadingPage(n, 354f, 496f, ps.toList(), images, false)

    @Test
    fun aPageNumberSetLargerThanATinyImprintStillGoes() {
        // the imprint page is set in 6.5 pt, its page number in 8 pt
        val imprint = book(2, para(1, "2", 467f, 8f, bottom = 478f), para(2, "Propietario", 212f, 6.5f), para(3, "Biblioteca del Congreso de la Nación", 222f, 6.5f))
        assertEquals(setOf(1), ReadingFlow.runningLines(imprint, emptyList(), ReadingFlow.bodySize(listOf(imprint))))
    }

    @Test
    fun theCoverShowsItsPictureOnceThePageNumberHasGone() {
        val cover = book(1, para(1, "1", 467f, 8f, bottom = 478f), images = listOf(ReadingImage(1, floatArrayOf(0f, 0f, 354.33f, 494.08f))))
        val out = ReadingFlow.arrange(mapOf(1 to cover), 6.5f).getValue(1)
        assertTrue(out.single() is ReadingBlock.Picture)
    }

    @Test
    fun linesTheEngineSplitAreOneParagraphAgain() {
        val p7 = book(7,
            para(1, "Mostré mi obra maestra a las personas grandes y les", 388f, 10f),
            para(2, "pregunté si mi dibujo les asustaba.", 401f, 10f),
            para(3, "Me contestaron: “¿Por qué habrá de asustar un som-", 414f, 10f),
            para(4, "brero?”.", 427f, 10f),
        )
        val out = ReadingFlow.blocks(p7, emptySet(), 10f).map { (it as ReadingBlock.Text).text }
        assertEquals(listOf(
            "Mostré mi obra maestra a las personas grandes y les pregunté si mi dibujo les asustaba.",
            "Me contestaron: “¿Por qué habrá de asustar un sombrero?”.",
        ), out)
    }

    @Test
    fun oneColumnReadsTopToBottomWhateverOrderTheEngineListed() {
        val imprint = book(2, para(1, "Propietario", 212f, 6.5f), para(2, "Saint-Exupéry, Antoine de", 70f, 6f))
        assertEquals(listOf("Saint-Exupéry, Antoine de", "Propietario"), ReadingFlow.blocks(imprint, emptySet(), 6.5f).map { (it as ReadingBlock.Text).text })
        val columns = ReadingPage(1, 595f, 842f, listOf(
            Paragraph(1, 1, "The left column of a paper starts here.", floatArrayOf(40f, 300f, 280f, 600f), "", 10f, false, false, null),
            Paragraph(1, 2, "The right column of the paper goes on.", floatArrayOf(310f, 100f, 550f, 600f), "", 10f, false, false, null),
        ), emptyList(), false)
        assertFalse(ReadingFlow.oneColumn(columns.paragraphs))
        assertEquals(listOf("The left column of a paper starts here.", "The right column of the paper goes on."), ReadingFlow.blocks(columns, emptySet(), 10f).map { (it as ReadingBlock.Text).text })
    }

    @Test
    fun aChapterNumeralAFifthLargerThanTheTextIsAHeadingATenthIsNot() {
        assertTrue(ReadingFlow.isHeading(para(1, "II", 183f, 12f), 10f))
        assertFalse(ReadingFlow.isHeading(para(1, "II", 183f, 11f), 10f))
    }

    @Test
    fun aHyphenBeforeACapitalStaysInTheWord() {
        assertEquals("Antoine de Saint-Exupéry", ReadingFlow.joined("Antoine de Saint-", "Exupéry"))
        assertEquals("un sombrero", ReadingFlow.joined("un som-", "brero"))
    }

    @Test
    fun listItemsBoldLinesAndLinesAcrossAPictureStayApart() {
        fun texts(vararg ps: Paragraph, images: List<ReadingImage> = emptyList()) =
            ReadingFlow.blocks(page(1, *ps, images = images), emptySet(), 11f).filterIsInstance<ReadingBlock.Text>().map { it.text }
        // a) and b) are items, not one paragraph
        assertEquals(2, texts(para(1, "Two things to bring:", 100f), para(2, "a) a hat and", 114f)).size + 0)
        assertEquals(listOf("first item and", "b) second item"), texts(para(1, "first item and", 100f), para(2, "b) second item", 114f)))
        // a body-sized bold subheading followed by lowercase text
        val bold = Paragraph(0, 1, "Getting started with", floatArrayOf(72f, 100f, 520f, 113f), "Serif-Bold", 11f, true, false, null)
        assertEquals(2, ReadingFlow.blocks(page(1, bold, para(2, "the reader opens a file.", 114f)), emptySet(), 11f).size)
        // a drawing between two lines keeps them apart and stays between them
        val drawing = ReadingImage(1, floatArrayOf(100f, 140f, 400f, 300f))
        val out = ReadingFlow.blocks(page(1, para(1, "Then I drew. The little", 100f), para(2, "fellow looked closely.", 310f), images = listOf(drawing)), emptySet(), 11f)
        assertEquals(listOf("text", "picture", "text"), out.map { if (it is ReadingBlock.Picture) "picture" else "text" })
    }

    @Test
    fun cellsOfATableSideBySideAreNotJoined() {
        val key = Paragraph(1, 1, "Weight of the parcel", floatArrayOf(72f, 100f, 250f, 113f), "", 11f, false, false, null)
        val value = Paragraph(1, 2, "under two kilos", floatArrayOf(300f, 114f, 520f, 127f), "", 11f, false, false, null)
        assertEquals(2, ReadingFlow.blocks(page(1, key, value), emptySet(), 11f).size)
    }

    @Test
    fun reflowedTextIsNeverAHeading() {
        val p = page(1, para(1, "A short reflowed line", 0f, 12f), reflowed = true)
        val b = ReadingFlow.blocks(p, emptySet(), 9f).single() as ReadingBlock.Text
        assertFalse(b.heading)
    }

    @Test
    fun wordsInCapitalsAreNotRomanPageNumbersButFrontMatterNumeralsAre() {
        for (t in listOf("MIX", "DIM", "MID", "CD", "DC")) assertFalse(t, ReadingFlow.isPageNumber(t))
        for (t in listOf("i", "xiv", "XL", "cxx")) assertTrue(t, ReadingFlow.isPageNumber(t))
    }

    @Test
    fun runningLinesWithArabicIndicPageNumbersRepeat() {
        assertEquals(ReadingFlow.normalise("الفصل ٣"), ReadingFlow.normalise("الفصل ١٢"))
        assertTrue(ReadingFlow.isPageNumber("١٢"))
    }

    @Test
    fun arrangingAroundOnePageGivesWhatArrangingTheBookGives() {
        val pages = (1..12).associateWith { n ->
            page(n, para(1, "Body of page $n runs on and", 100f), para(2, "ends without a stop on page $n", 400f), para(3, "$n", 800f, 9f))
        }
        val whole = ReadingFlow.arrange(pages, 11f)
        for (n in 1..12) assertEquals("page $n", whole[n], ReadingFlow.arrangeAround(pages, n, 11f))
    }

    @Test
    fun theBodySizeIsTheSizeMostTextIsSetIn() {
        val title = page(0, para(1, "MCH BD 2009", 100f, 40f), para(2, "Manual del Usuario", 200f, 18f))
        val text = page(1, para(1, "A long paragraph of body text ".repeat(20), 100f, 11f), para(2, "A heading", 50f, 16f))
        assertEquals(11f, ReadingFlow.bodySize(listOf(title, text)), 0.01f)
        assertTrue(ReadingFlow.isHeading(para(1, "Capítulo 1", 0f, 16f), 11f))
        assertFalse(ReadingFlow.isHeading(para(1, "Body", 0f, 11.5f), 11f))
    }

    @Test
    fun italicsReachTheBlock() {
        val p = page(2, para(1, "Pido perdón a los niños…", 100f, italic = true))
        val b = ReadingFlow.blocks(p, emptySet(), 11f).single() as ReadingBlock.Text
        assertTrue(b.paragraph.italic)
    }

    @Test
    fun aPictureTileStaysWithinTheEngineLimitAndThePage() {
        val tall = ReadingImage(1, floatArrayOf(0f, 0f, 595f, 842f))
        val t = ReadingFlow.pictureTile(tall, 595f, 842f, 1000)!!
        assertTrue("${t.width}x${t.height}", t.width.toLong() * t.height <= 1024L * 1024L)
        val off = ReadingImage(2, floatArrayOf(500f, 800f, 700f, 900f))
        val o = ReadingFlow.pictureTile(off, 595f, 842f, 1000)!!
        assertTrue((o.x + o.width) / o.scale <= 595.5f && (o.y + o.height) / o.scale <= 842.5f)
        assertNull(ReadingFlow.pictureTile(ReadingImage(3, floatArrayOf(600f, 900f, 700f, 950f)), 595f, 842f, 1000))
    }

    @Test
    fun readingModeKeepsEachPagesNumberAndRunningHeadAndNeverJoinsAcrossPages() {
        val body = 11f
        val p7 = page(7, para(1, "El Principito", 20f, 9f), para(2, "Las personas grandes nunca comprenden nada por", 120f), para(3, "7", 800f, 9f))
        val p8 = page(8, para(1, "El Principito", 20f, 9f), para(2, "sí solas y es cansador explicarles", 120f), para(3, "8", 800f, 9f))
        fun shown(p: ReadingPage) = ReadingFlow.pageBlocks(p, body).map { (it as ReadingBlock.Text).text }
        // as printed: the running head first, the page number last
        assertEquals(listOf("El Principito", "Las personas grandes nunca comprenden nada por", "7"), shown(p7))
        // the paragraph the page break cut stays cut: the next page starts with its own lines
        assertEquals(listOf("El Principito", "sí solas y es cansador explicarles", "8"), shown(p8))
        // Liquid mode, from the same pages, drops both and joins the paragraph
        val liquid = ReadingFlow.arrange(mapOf(7 to p7, 8 to p8), body)
        assertEquals(listOf("Las personas grandes nunca comprenden nada por sí solas y es cansador explicarles"), texts(liquid, 7))
    }

    @Test
    fun readingModeShowsThePicturesWhereThePageDrawsThem() {
        val boa = ReadingImage(1, floatArrayOf(150f, 100f, 450f, 300f))
        val p = page(7, para(1, "Cuando yo tenía seis años…", 320f), para(2, "7", 800f, 9f), images = listOf(boa))
        assertEquals(listOf("pic1", "Cuando yo tenía seis años…", "7"), ReadingFlow.pageBlocks(p, 11f).map {
            when (it) { is ReadingBlock.Picture -> "pic${it.image.number}"; is ReadingBlock.Text -> it.text }
        })
    }

    @Test
    fun readingModeKeepsThePictureOfAPlateWhoseOnlyTextIsItsPageNumber() {
        val plate = ReadingImage(1, floatArrayOf(0f, 0f, 595f, 842f))
        val p = page(5, para(1, "5", 815f, 9f), images = listOf(plate))
        // the plate is the page, and its number is still shown under it, as printed
        assertEquals(listOf("pic1", "5"), ReadingFlow.pageBlocks(p, 11f).map {
            when (it) { is ReadingBlock.Picture -> "pic${it.image.number}"; is ReadingBlock.Text -> it.text }
        })
        // a page with text over a whole-page background still leaves the background out
        val text = page(6, para(1, "Words over a background", 300f), para(2, "6", 815f, 9f), images = listOf(plate))
        assertEquals(listOf("Words over a background", "6"), ReadingFlow.pageBlocks(text, 11f).map { (it as ReadingBlock.Text).text })
    }

    @Test
    fun readingModeNeverRunsARunningHeadIntoTheTextOfAReflowedPage() {
        // the text layer's fallback: no boxes, every line 12 pt, so only the words tell the head apart
        val p7 = page(7, para(1, "El Principito", 0f, 12f), para(2, "Las personas grandes nunca comprenden nada por", 0f, 12f), para(3, "7", 0f, 12f), reflowed = true)
        val p8 = page(8, para(1, "El Principito", 0f, 12f), para(2, "sí solas y es cansador explicarles", 0f, 12f), para(3, "8", 0f, 12f), reflowed = true)
        val shown = ReadingFlow.pageBlocks(p8, 12f, listOf(p7)).map { (it as ReadingBlock.Text).text }
        assertEquals(listOf("El Principito", "sí solas y es cansador explicarles", "8"), shown)
        // and nothing runs on across the page number into a line after it
        val p9 = page(9, para(1, "9", 0f, 12f), para(2, "nada por", 0f, 12f), reflowed = true)
        assertEquals(listOf("9", "nada por"), ReadingFlow.pageBlocks(p9, 12f).map { (it as ReadingBlock.Text).text })
        // lines the engine split on a reflowed page still read as one paragraph
        val split = page(10, para(1, "Las personas grandes nunca comprenden nada por", 0f, 12f), para(2, "sí solas", 0f, 12f), reflowed = true)
        assertEquals(listOf("Las personas grandes nunca comprenden nada por sí solas"), ReadingFlow.pageBlocks(split, 12f).map { (it as ReadingBlock.Text).text })
    }

    @Test
    fun tabsAndUnicodeSpacesBetweenWordsReadAsOneSpace() {
        // a calibre-made El principito sets a tab between words, sometimes a tab and a space
        val calibre = "Las\tpersonas\tmayores\tme\tdesanimaron cuando hace\t seis\t años"
        assertEquals("Las personas mayores me desanimaron cuando hace seis años", ReadingFlow.clean(calibre))
        assertEquals("a b c d", ReadingFlow.clean(" a\u00A0b\u2009c\u3000 d\n"))
        // a zero-width space marks a word break without a gap (Thai): it stays
        assertEquals("ภาษา\u200Bไทย", ReadingFlow.clean("ภาษา\u200Bไทย"))
        val p = page(4, para(1, "Miré,\tpues,\taquella\taparición\tcon\tlos\tojos", 100f))
        assertEquals("Miré, pues, aquella aparición con los ojos", (ReadingFlow.blocks(p, emptySet(), 11f).single() as ReadingBlock.Text).text)
    }

    /** Liquid mode's chapters: every page's headings in order, each with its page, and the one a page is under. */
    @Test fun chaptersAreTheHeadingsOfEveryPageAndAPageIsUnderTheLastOneBefore() {
        val long = "Cuando yo tenía seis años vi en un libro sobre la selva virgen una magnífica lámina."
        val pages = mapOf(
            0 to page(0, para(1, "A Leon Werth", 100f, page = 0), para(2, long, 140f, page = 0)),
            1 to page(1, para(1, "I", 100f, size = 16f, page = 1), para(2, long, 140f, page = 1), para(3, long, 170f, page = 1)),
            2 to page(2, para(1, long, 100f, page = 2), para(2, long, 130f, page = 2)),
            3 to page(3, para(1, "II", 100f, size = 16f, page = 3), para(2, long, 140f, page = 3)),
        )
        val chapters = ReadingFlow.headings(pages, ReadingFlow.bodySize(pages.values))
        assertEquals(listOf("I" to 1, "II" to 3), chapters)
        assertEquals(null, ReadingFlow.sectionAt(chapters, 0))
        assertEquals(0, ReadingFlow.sectionAt(chapters, 1))
        assertEquals(0, ReadingFlow.sectionAt(chapters, 2))
        assertEquals(1, ReadingFlow.sectionAt(chapters, 3))
    }

    private fun centred(n: Int, text: String, top: Float, page: Int, width: Float = 20f) =
        Paragraph(page, n, text, floatArrayOf(297.6f - width / 2, top, 297.6f + width / 2, top + 13f), "Serif", 11f, false, false, null)

    /** Chapters set at the body's size, as El Principito's "I" and "II": centred numerals and capitals count, as the reference guesses. */
    @Test fun centredNumeralsAndCapitalsAtTheBodySizeAreChapters() {
        val long = "Cuando yo tenía seis años vi en un libro sobre la selva virgen una magnífica lámina."
        val pages = mapOf(
            // set at the left like the text, as El Principito sets it
            0 to page(0, para(1, "A LEON WERTH CUANDO ERA NIÑO", 100f, page = 0), para(2, long, 140f, page = 0)),
            1 to page(1, centred(1, "I", 300f, 1), para(2, long, 340f, page = 1), para(3, long, 380f, page = 1)),
            // "II" at the foot of the page, in the margin: still a chapter, not a page number
            2 to page(2, para(1, long, 100f, page = 2), centred(2, "II", 790f, 2)),
            3 to page(3, para(1, long, 100f, page = 3), para(2, "Capítulo tres", 400f, page = 3), para(3, "I", 440f, page = 3)),
        )
        val chapters = ReadingFlow.headings(pages, ReadingFlow.bodySize(pages.values))
        // "I" set at the left, as English writes the word, is not a chapter
        assertEquals(listOf("A LEON WERTH CUANDO ERA NIÑO" to 0, "I" to 1, "II" to 2, "Capítulo tres" to 3), chapters)
    }

    /** A running head in capitals repeated on every page stays out, centred or not. */
    @Test fun aRepeatedRunningHeadInCapitalsIsNotAChapter() {
        val long = "Cuando yo tenía seis años vi en un libro sobre la selva virgen una magnífica lámina."
        val pages = (0..3).associateWith { n -> page(n, centred(1, "EL PRINCIPITO", 20f, n, width = 120f), para(2, long, 140f, page = n)) }
        assertEquals(emptyList<Pair<String, Int>>(), ReadingFlow.headings(pages, ReadingFlow.bodySize(pages.values)))
    }
}
