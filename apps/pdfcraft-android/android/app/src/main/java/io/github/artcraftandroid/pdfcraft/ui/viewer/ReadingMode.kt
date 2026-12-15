package io.github.artcraftandroid.pdfcraft.ui.viewer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.pdfcraft.R
import io.github.artcraftandroid.pdfcraft.core.TileRect
import io.github.artcraftandroid.pdfcraft.ui.AppViewModel
import io.github.artcraftandroid.pdfcraft.ui.HintToast
import io.github.artcraftandroid.pdfcraft.ui.OpenDocument
import io.github.artcraftandroid.pdfcraft.ui.paragraphsFromJson
import io.github.artcraftandroid.pdfcraft.ui.pdfColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * How [ReadingModeContent] reflows the text: [Liquid] as one column with running lines left out
 * and paragraphs joined across pages, [Reading] page by page with each page's own lines kept.
 */
enum class ReflowStyle(
    /** The text size it opens at, in sp. */
    val textSize: Float,
    /** Where a double tap past the largest size starts again, in sp. */
    val smallest: Float,
) {
    Liquid(17f, 13f),
    // close to the printed size, a bit smaller than Liquid's, as the reference's Reading Mode
    Reading(14f, 11f),
}

/** Pictures Liquid and Reading mode keep drawn, at most this many bytes (the rest are drawn again on the way back). */
private const val PICTURE_CACHE_BYTES = 32 * 1024 * 1024

/**
 * One page as Reading Mode reads it: its paragraphs (the engine's editable paragraphs, else the
 * text layer joined into paragraphs) and the pictures it draws. Null when the engine is gone.
 */
/** [block]'s result, or null when it fails; a cancellation still cancels. */
private inline fun <T> orNull(block: () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

private suspend fun loadReadingPage(vm: AppViewModel, doc: OpenDocument, page: Int): ReadingPage? {
    val eng = vm.engine ?: return null
    val size = doc.info.pages.getOrNull(page) ?: return null
    var reflowed = false
    val paragraphs = orNull { eng.tool("text_paragraphs", mapOf("doc" to doc.id, "page" to page + 1)) }
        ?.optJSONArray("paragraphs")?.let { paragraphsFromJson(page, it) }.orEmpty()
        .ifEmpty {
            // most PDFs from browsers, and files that refuse copying: the text layer's lines
            reflowed = true
            vm.commenting.reflowParagraphs(doc, page)
        }
    val list = orNull { eng.tool("page_images", mapOf("doc" to doc.id, "page" to page + 1)) }?.optJSONArray("images")
    val images = (0 until (list?.length() ?: 0)).mapNotNull { i ->
        val o = list?.optJSONObject(i) ?: return@mapNotNull null
        // a picture its clip hides entirely has no visible rect: nothing to show
        val r = (if (o.isNull("visible_rect")) null else o.optJSONArray("visible_rect")) ?: return@mapNotNull null
        ReadingImage(o.optInt("image", i + 1), FloatArray(4) { k -> r.optDouble(k).toFloat() })
    }
    return ReadingPage(page, size.width, size.height, paragraphs, images, reflowed && paragraphs.isNotEmpty())
}

/** [page]'s text only, for the chapter index: no pictures, no fallback to the text layer (it has no sizes). */
private suspend fun loadReadingText(vm: AppViewModel, doc: OpenDocument, page: Int): ReadingPage? {
    val eng = vm.engine ?: return null
    val size = doc.info.pages.getOrNull(page) ?: return null
    val paragraphs = orNull { eng.tool("text_paragraphs", mapOf("doc" to doc.id, "page" to page + 1)) }
        ?.optJSONArray("paragraphs")?.let { paragraphsFromJson(page, it) }.orEmpty()
    return ReadingPage(page, size.width, size.height, paragraphs, emptyList(), false)
}

/** Each document's chapter index, by its generation: worked out once, kept while the document is open. */
private val chapterIndexes = java.util.WeakHashMap<OpenDocument, Pair<Int, List<Pair<String, Int>>>>()

/**
 * The text reflowed in the viewer in place of the pages, in one of two [style]s as the reference
 * has them. [ReflowStyle.Liquid] (Liquid Mode): the document's text in one column, with its
 * pictures between the paragraphs, headings set larger, italics kept, and running headers,
 * footers and page numbers left out; a paragraph a page break cut in two reads as one, and
 * [outlineOpen] shows the document's headings. [ReflowStyle.Reading] (Reading Mode): each page's
 * text reflowed on its own, page after page with a thin line between them, its page number and
 * running lines kept, a paragraph cut by a page break left cut, headings only bold. The viewer's
 * bars stay (a tap hides them). Pinch or double tap changes the text size.
 */
@Composable
fun ReadingModeContent(
    vm: AppViewModel,
    doc: OpenDocument,
    top: Dp,
    bottom: Dp,
    onTap: () -> Unit,
    outlineOpen: Boolean = false,
    onOutlineClose: () -> Unit = {},
    /** Where the outline starts: under the bars and the tab strip. */
    outlineTop: Dp = top,
    style: ReflowStyle = ReflowStyle.Liquid,
) {
    val liquid = style == ReflowStyle.Liquid
    val night = doc.controller.nightMode
    val colors = doc.controller.readingColors
    val palette = colors.takeIf { it.recolorsDocument }
    val paper = palette?.let { Color(it.background) } ?: if (night) Color(0xFF1E1E1E) else Color.White
    val ink = palette?.let { Color(it.text) } ?: if (night) Color(0xFFE6E6E6) else Color(0xFF1B1B1B)
    // a file reopened in Liquid or Reading mode has its page pending (the page canvas never lays out here)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (vm.pendingPage ?: doc.viewer.currentPage).coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0)))
    var size by remember { mutableFloatStateOf(style.textSize) }
    var hint by remember { mutableStateOf<String?>(null) }
    val pinchHint = stringResource(R.string.viewer_reading_hint)
    val scope = rememberCoroutineScope()
    LaunchedEffect(doc) {
        delay(400)
        hint = pinchHint
        delay(3000)
        hint = null
    }
    // each page as read, loaded as it comes into view (and the one after, for a paragraph it continues)
    val pages = remember(doc, doc.info.generation) { mutableStateMapOf<Int, ReadingPage>() }
    val loading = remember(doc, doc.info.generation) { mutableSetOf<Int>() }
    val pictures = remember(doc) {
        object : android.util.LruCache<String, ImageBitmap>(PICTURE_CACHE_BYTES) {
            override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
        }
    }
    // one page is read at a time, so a fast fling doesn't queue dozens of reads ahead of the page
    // now on screen in the engine's one command queue
    val reading = remember(doc) { kotlinx.coroutines.sync.Mutex() }
    // loads run in this view's scope, not an item's: a page scrolled away mid-load still arrives
    // for the page next to it that waits on it, and a load another item already started is not lost
    fun ensure(page: Int) {
        if (page !in 0 until doc.pageCount || pages.containsKey(page) || !loading.add(page)) return
        val into = pages
        val generation = doc.info.generation
        scope.launch {
            try {
                reading.withLock {
                    // by its turn the reader may be far away, or the document changed: then it waits
                    // until an item asks for it again
                    val first = list.firstVisibleItemIndex
                    if (doc.info.generation != generation || page !in first - 3..first + 6) return@withLock
                    loadReadingPage(vm, doc, page)?.let { into[page] = it }
                }
            } finally {
                loading.remove(page)
            }
        }
    }
    val body by remember(pages) { derivedStateOf { ReadingFlow.bodySize(pages.values) } }
    suspend fun goTo(page: Int) = list.scrollToItem(page.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0)))
    val start = remember(doc) { list.firstVisibleItemIndex }
    var settled by remember(doc) { mutableStateOf(false) }
    LaunchedEffect(doc, doc.info.generation) {
        // the pages above the first one grow as their text arrives: once they have, come back to
        // the top of the page the viewer was on, unless the reader has moved on already
        if (settled) return@LaunchedEffect
        val around = maxOf(0, start - 1)..minOf(doc.pageCount - 1, start + 1)
        around.forEach { ensure(it) }
        kotlinx.coroutines.withTimeoutOrNull(4000) { snapshotFlow { around.all { pages.containsKey(it) } }.first { it } }
        androidx.compose.runtime.withFrameNanos { }
        if (!settled) goTo(start)
        settled = true
    }
    // a scroll by the reader settles the list too: it is where they are now
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.first { it }
        settled = true
    }
    // the page being read is kept pending for the canvas (and for reopening) and shown on it now if it can be
    LaunchedEffect(list, settled) {
        if (settled) snapshotFlow { list.firstVisibleItemIndex }.collect {
            vm.pendingPage = it
            doc.viewer.goToPage(it)
        }
    }
    // Liquid mode's chapters: every page's headings, read in the background a page at a time
    // (sharing the one engine queue with the pages on screen), as the reference guesses them
    val generation = doc.info.generation.toInt()
    var chapters by remember(doc, generation) { mutableStateOf(chapterIndexes[doc]?.takeIf { it.first == generation }?.second) }
    if (liquid) LaunchedEffect(doc, generation) {
        if (chapters != null) return@LaunchedEffect
        val read = HashMap<Int, ReadingPage>()
        for (page in 0 until doc.pageCount) {
            val p = pages[page] ?: reading.withLock { loadReadingText(vm, doc, page) } ?: continue
            read[page] = p
        }
        val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            ReadingFlow.headings(read, ReadingFlow.bodySize(read.values))
        }
        chapterIndexes[doc] = generation to found
        chapters = found
    }
    // the chapter being read, named in the top bar
    val section by remember(doc) {
        derivedStateOf { chapters?.let { ReadingFlow.sectionAt(it, list.firstVisibleItemIndex) }?.let { chapters?.get(it)?.first } }
    }
    if (liquid) {
        LaunchedEffect(section) { doc.controller.readingSection = section }
        androidx.compose.runtime.DisposableEffect(doc) { onDispose { doc.controller.readingSection = null } }
    }
    // the page being read, "4/47", while the text moves and a moment after, as the reference shows it
    var pageShown by remember(doc) { mutableStateOf(false) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.collect { moving ->
            if (moving) pageShown = true else { delay(1200); pageShown = false }
        }
    }
    androidx.activity.compose.BackHandler(enabled = outlineOpen) { onOutlineClose() }
    val textStyle = TextStyle(textDirection = TextDirection.Content)
    Box(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columnPx = with(LocalDensity.current) { (maxWidth - 40.dp).roundToPx() }
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().background(paper)
                    .pointerInput(Unit) {
                        // only a pinch changes the size: one finger is left to scroll
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size > 1) {
                                    val zoom = event.calculateZoom()
                                    if (zoom != 1f) size = (size * zoom).coerceIn(10f, 40f)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { onTap() },
                            onDoubleTap = { size = if (size * 4f / 3f > 40f) style.smallest else size * 4f / 3f },
                        )
                    },
                contentPadding = PaddingValues(top = top, bottom = bottom),
            ) {
                items(doc.pageCount) { page ->
                    LaunchedEffect(page, doc.info.generation) {
                        ensure(page)
                        // the next page decides whether this one's last paragraph goes on there (Liquid), and
                        // tells a running line from the text (Reading mode)
                        ensure(page + 1)
                    }
                    // this page from the pages around it only: an arriving page costs the same in any book;
                    // Reading mode's page from itself alone
                    val arranged by remember(page, pages) {
                        derivedStateOf { if (liquid) ReadingFlow.arrangeAround(pages, page, body) else pages[page]?.let { ReadingFlow.pageBlocks(it, body, listOfNotNull(pages[page - 1], pages[page + 1])) } }
                    }
                    val blocks = arranged
                    // a page still loading holds a screen's height, so the list can't settle on the wrong page
                    Column(
                        Modifier.fillMaxWidth().then(if (blocks == null) Modifier.fillParentMaxHeight() else Modifier)
                            .padding(horizontal = 20.dp).padding(top = (size * 0.8f).dp),
                    ) {
                        // Reading mode: a thin line where one page ends and the next begins
                        if (!liquid && page > 0) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(ink.copy(alpha = 0.15f)))
                            Spacer(Modifier.height((size * 0.8f).dp))
                        }
                        when {
                            blocks == null -> Unit
                            blocks.isEmpty() && pages[page]?.paragraphs.isNullOrEmpty() && pages[page]?.images.isNullOrEmpty() ->
                                Text(stringResource(R.string.viewer_reading_no_text), color = ink.copy(alpha = 0.6f), fontSize = size.sp, style = textStyle)
                            else -> for ((i, b) in blocks.withIndex()) {
                                if (i > 0) Spacer(Modifier.height((size * 0.8f).dp))
                                when (b) {
                                    is ReadingBlock.Text -> {
                                        // Reading mode keeps the text's own size: a heading is only bold there
                                        val font = size * if (b.heading && liquid) (b.paragraph.size / body).coerceIn(1.15f, 1.8f) else 1f
                                        Text(
                                        b.text,
                                        // the column's width: right-to-left text lines up on the right
                                        modifier = Modifier.fillMaxWidth(),
                                        color = ink,
                                        style = textStyle,
                                        fontSize = font.sp,
                                        // from the line's own size, so a heading that wraps never overlaps itself
                                        lineHeight = (font * if (b.heading) 1.3f else 1.5f).sp,
                                        fontWeight = if (b.heading || b.paragraph.bold) FontWeight.SemiBold else FontWeight.Normal,
                                        fontStyle = if (b.paragraph.italic) FontStyle.Italic else FontStyle.Normal,
                                        )
                                    }
                                    is ReadingBlock.Picture -> pages[page]?.let { p ->
                                        ReadingPicture(doc, p, b.image, columnPx, colorsKey = colors.hashCode(), night = night && palette == null, cache = pictures)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (outlineOpen && liquid) ReadingOutline(
            vm, doc, pages, body, chapters, current = list.firstVisibleItemIndex, top = outlineTop,
            onPick = { page ->
                onOutlineClose()
                settled = true
                scope.launch { goTo(page) }
            },
            onClose = onOutlineClose,
        )
        androidx.compose.animation.AnimatedVisibility(
            pageShown && !outlineOpen,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 24.dp),
            enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut(),
        ) {
            Text(
                stringResource(R.string.viewer_reading_page_of, list.firstVisibleItemIndex + 1, doc.pageCount),
                color = Color.White, fontSize = 14.sp,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xCC5F5F5F)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        HintToast(hint, Modifier.padding(start = 16.dp, end = 16.dp, bottom = bottom + 48.dp), alignment = Alignment.BottomCenter, corner = 10.dp)
    }
}

/** A picture of [page] drawn across the column, kept in [cache] while the document is read. */
@Composable
private fun ReadingPicture(
    doc: OpenDocument,
    page: ReadingPage,
    image: ReadingImage,
    columnPx: Int,
    colorsKey: Int,
    night: Boolean,
    cache: android.util.LruCache<String, ImageBitmap>,
) {
    val tile = remember(image, columnPx, page.width, page.height) { ReadingFlow.pictureTile(image, page.width, page.height, columnPx) } ?: return
    val key = "${doc.info.generation}:${page.page}:${image.number}:$columnPx:$colorsKey"
    var bitmap by remember(key) { mutableStateOf(cache.get(key)) }
    LaunchedEffect(key) {
        if (bitmap != null) return@LaunchedEffect
        val drawn = doc.images.renderRegion(
            page.page, tile.scale,
            TileRect(tile.x.toUInt(), tile.y.toUInt(), tile.width.toUInt(), tile.height.toUInt()),
        ) ?: return@LaunchedEffect
        cache.put(key, drawn)
        bitmap = drawn
    }
    // the picture's own width when it is narrower than the column, centred; never wider
    // its printed size (a point is 1/72 inch, a dp 1/160), never wider than the column
    val column = with(LocalDensity.current) { columnPx.toDp() }
    // the part of it on the page (the tile is clamped to the page; so is this)
    val shown = minOf(column, (tile.width / tile.scale * 160f / 72f).dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val modifier = Modifier.width(shown).aspectRatio(tile.width.toFloat() / tile.height).clip(RoundedCornerShape(2.dp))
        val b = bitmap
        if (b == null) Box(modifier.background(Color.Gray.copy(alpha = 0.12f)))
        else Image(b, null, modifier, contentScale = ContentScale.Fit, colorFilter = if (night) nightInvertFilter else null)
    }
}

/**
 * The document's outline over Reading Mode: its bookmarks when it has some, else the headings
 * read so far. A tap goes to that page in Reading Mode.
 */
@Composable
private fun ReadingOutline(
    vm: AppViewModel,
    doc: OpenDocument,
    pages: Map<Int, ReadingPage>,
    body: Float,
    /** Every page's headings once read; until then the headings of the pages read so far. */
    chapters: List<Pair<String, Int>>?,
    /** The page being read: its chapter is marked. */
    current: Int,
    top: Dp,
    onPick: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val c = pdfColors
    var bookmarks by remember(doc, doc.info.generation) { mutableStateOf<List<Triple<String, Int, Int>>?>(null) }
    LaunchedEffect(doc, doc.info.generation) {
        bookmarks = if (doc.info.hasOutline) vm.outline(doc).mapNotNull { e -> e.page?.let { Triple(e.title, it.toInt(), e.level.toInt()) } } else emptyList()
    }
    // nothing until the bookmarks are read, so the headings don't flash before them
    val marks = bookmarks ?: return
    // the headings as Reading Mode shows them: page numbers and running heads are already gone
    // worked out once while the outline is open, not as pages arrive
    val sofar = remember(pages.size, body, chapters) { if (chapters != null) emptyList() else ReadingFlow.headings(pages.toMap(), body) }
    val entries = marks.takeIf { it.isNotEmpty() } ?: (chapters ?: sofar).map { (text, page) -> Triple(text, page, 0) }
    val here = remember(entries, current) { ReadingFlow.sectionAt(entries.map { it.first to it.second }, current) }
    val outlineList = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, (here ?: 0) - 2))
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClose),
    ) {
        Column(
            Modifier.padding(top = top).fillMaxWidth().heightIn(max = 520.dp).background(c.surface)
                .clickable(remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Text(stringResource(R.string.viewer_reading_outline), color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp))
            if (entries.isEmpty()) {
                Text(stringResource(R.string.viewer_reading_outline_empty), color = c.textSecondary, fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp))
            } else LazyColumn(Modifier.fillMaxWidth(), state = outlineList, verticalArrangement = Arrangement.Top) {
                items(entries.size) { i ->
                    val (title, page, level) = entries[i]
                    Text(
                        title, color = c.text, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = TextStyle(textDirection = TextDirection.Content),
                        fontWeight = if (i == here) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth()
                            // the chapter being read, marked as the reference marks it
                            .then(if (i == here) Modifier.background(c.text.copy(alpha = 0.07f)) else Modifier)
                            .clickable { onPick(page) }
                            .padding(start = (20 + outlineIndentDp(level)).dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
                    )
                }
            }
        }
    }
}
