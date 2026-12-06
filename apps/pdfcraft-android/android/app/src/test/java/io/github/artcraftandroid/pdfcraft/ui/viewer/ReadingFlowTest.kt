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
}
