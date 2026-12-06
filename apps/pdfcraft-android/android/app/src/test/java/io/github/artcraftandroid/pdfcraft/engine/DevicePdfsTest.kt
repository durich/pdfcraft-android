package io.github.artcraftandroid.pdfcraft.engine

import io.github.artcraftandroid.pdfcraft.engine.DevicePdfs.MediaRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** On device's list built from media-store rows (#5). */
class DevicePdfsTest {
    private fun row(
        id: Long,
        name: String?,
        rel: String? = "Download/",
        mime: String? = "application/pdf",
        modified: Long = id,
        size: Long = 100,
        data: String? = rel?.let { "/storage/emulated/0/$it$name" },
        directory: Boolean = false,
    ) = MediaRow(id, name, mime, size, modified, rel, data, directory)

    private val none = emptyList<String>()

    @Test
    fun theFolderIsTheLastPartOfTheRelativePathElseOfTheFilesFolder() {
        assertEquals("Download", DevicePdfs.folderOf("Download/", null))
        assertEquals("Work", DevicePdfs.folderOf("Documents/Work/", "/storage/emulated/0/Documents/Work/a.pdf"))
        assertEquals("Books", DevicePdfs.folderOf(null, "/storage/1A2B-3C4D/Books/a.pdf"))
        // the top of the storage has no folder name (shown as Internal storage)
        assertEquals("", DevicePdfs.folderOf("", "/storage/emulated/0/a.pdf"))
        assertEquals("", DevicePdfs.folderOf(null, "/storage/emulated/0/a.pdf"))
        assertEquals("", DevicePdfs.folderOf(null, "/storage/1A2B-3C4D/a.pdf"))
        assertEquals("", DevicePdfs.folderOf(null, null))
    }

    @Test
    fun aPdfIsKnownByItsTypeOrByItsName() {
        assertTrue(DevicePdfs.isPdf("a.pdf", "application/pdf"))
        assertTrue(DevicePdfs.isPdf("report", "application/pdf"))
        // a wrong or missing type
        assertTrue(DevicePdfs.isPdf("Scan.PDF", "application/octet-stream"))
        assertTrue(DevicePdfs.isPdf("b.pdf", null))
        assertFalse(DevicePdfs.isPdf("notes.txt", "text/plain"))
        assertFalse(DevicePdfs.isPdf("pdf", null))
    }

    @Test
    fun everyPdfIsListedWithItsFolderSizeAndTimeInMilliseconds() {
        val result = DevicePdfs.fromMedia(sequenceOf(row(7, "a.pdf", modified = 1_700_000_000, size = 2048)), none)
        assertEquals(listOf(DevicePdfs.Entry(7, "a.pdf", "Download", 2048, 1_700_000_000_000, "/storage/emulated/0/Download/a.pdf")), result.entries)
        assertFalse(result.capped)
    }

    @Test
    fun otherFilesHiddenAndAppPlacesAreLeftOut() {
        val rows = sequenceOf(
            row(1, "keep.pdf"),
            row(2, "notes.txt", mime = "text/plain"),
            row(3, ".hidden.pdf"),
            row(4, ".trashed-1700000000-old.pdf"),
            row(5, "a.pdf", rel = ".Trash/"),
            row(6, "b.pdf", rel = "Documents/.private/"),
            row(7, "c.pdf", rel = "Android/data/com.example/files/"),
            row(8, "d.pdf", rel = "Android/media/com.whatsapp/WhatsApp/Media/"),
            row(9, "e.pdf", rel = "Android/obb/x/"),
            row(10, null),
            row(11, "f.pdf", rel = null, data = "/storage/emulated/0/Android/data/x/f.pdf"),
            row(12, "g.pdf", rel = null, data = "/storage/emulated/0/.thumbs/g.pdf"),
        )
        // Android/media is shared: a chat app's documents there are listed
        assertEquals(listOf(1L, 8L), DevicePdfs.fromMedia(rows, none).entries.map { it.id })
        // but a folder named as PdfCraft's own is not
        assertEquals(listOf(1L), DevicePdfs.fromMedia(rows, listOf("/storage/emulated/0/Android/media/com.whatsapp")).entries.map { it.id })
    }

    @Test
    fun theBackupFolderAndItsSubfoldersAreLeftOut() {
        val backup = "/storage/emulated/0/Documents/PdfCraft backups"
        val rows = sequenceOf(
            row(1, "a.pdf", rel = "Documents/PdfCraft backups/"),
            row(2, "b.pdf", rel = "Documents/PdfCraft backups/old/"),
            // a folder whose name only starts the same is another folder
            row(3, "c.pdf", rel = "Documents/PdfCraft backups 2/"),
            row(4, "d.pdf", rel = "Documents/"),
            // known by its relative path only
            row(5, "e.pdf", rel = "Documents/PdfCraft backups/", data = null),
        )
        assertEquals(listOf(3L, 4L), DevicePdfs.fromMedia(rows, listOf(backup)).entries.map { it.id })
    }

    @Test
    fun atMostTheCapIsLookedAtAndEachRowOnce() {
        val rows = (1L..10L).asSequence().map { row(it, "$it.pdf") }
        val capped = DevicePdfs.fromMedia(rows, none, max = 4)
        assertEquals(listOf(1L, 2L, 3L, 4L), capped.entries.map { it.id })
        assertTrue(capped.capped)
        val all = DevicePdfs.fromMedia(rows + row(3, "3.pdf"), none, max = 20)
        assertEquals((1L..10L).toList(), all.entries.map { it.id })
        assertFalse(all.capped)
        // rows that aren't PDFs still count towards the cap
        assertEquals(listOf(2L), DevicePdfs.fromMedia(sequenceOf(row(1, "a.txt", mime = "text/plain"), row(2, "b.pdf"), row(3, "c.pdf")), none, max = 2).entries.map { it.id })
    }

    @Test
    fun aFolderFileTheMediaStoreListsIsShownOnceByItsMediaEntry() {
        val media = DevicePdfs.fromMedia(sequenceOf(row(1, "a.pdf", rel = "Documents/Work/", modified = 10, size = 5)), none).entries
        val others = listOf(
            // the same file, by path
            DevicePdfs.Other("tree-a", "a.pdf", "Work", 5, 10_000, "/storage/emulated/0/Documents/Work/a.pdf"),
            // the same file, from a provider whose address tells no path
            DevicePdfs.Other("cloud-a", "A.pdf", "work", 5, 10_000, null),
            // the same name in another folder is another file
            DevicePdfs.Other("tree-b", "a.pdf", "Old", 5, 10_000, "/storage/emulated/0/Documents/Old/a.pdf"),
            // the same name and folder but another size is another file
            DevicePdfs.Other("sd-c", "a.pdf", "Work", 6, 10_000, null),
        )
        assertEquals(listOf("tree-b", "sd-c"), DevicePdfs.notInMedia(media, others).map { it.item })
    }

    @Test
    fun twoKnownPathsAreTwoFilesEvenWithTheSameNameSizeAndFolder() {
        val media = DevicePdfs.fromMedia(sequenceOf(row(1, "a.pdf", rel = "Documents/Work/", size = 5)), none).entries
        // the same folder names on a memory card: another file
        val card = DevicePdfs.Other("sd-a", "a.pdf", "Work", 5, 10_000, "/storage/1A2B-3C4D/Documents/Work/a.pdf")
        assertEquals(listOf("sd-a"), DevicePdfs.notInMedia(media, listOf(card)).map { it.item })
        // a media entry with no path is still matched by name, size and folder
        val noPath = DevicePdfs.fromMedia(sequenceOf(row(2, "a.pdf", rel = "Documents/Work/", size = 5, data = null)), none).entries
        assertEquals(emptyList<String>(), DevicePdfs.notInMedia(noPath, listOf(card)).map { it.item })
    }

    @Test
    fun aFileInBothIsListedByItsFolderAddressWhenThatIsTheOneToKeep() {
        val media = DevicePdfs.fromMedia(
            sequenceOf(
                row(1, "card.pdf", rel = null, data = "/storage/1A2B-3C4D/Books/card.pdf", modified = 30),
                row(2, "phone.pdf", rel = "Documents/", modified = 20),
            ),
            none,
        ).entries
        val others = listOf(
            DevicePdfs.Other("tree:card", "card.pdf", "Books", 100, 30_000, "/storage/1A2B-3C4D/Books/card.pdf"),
            DevicePdfs.Other("tree:phone", "phone.pdf", "Documents", 100, 20_000, "/storage/emulated/0/Documents/phone.pdf"),
        )
        // a memory card's document keeps its folder's address; the phone's is listed by the media store's
        val onCard = { o: DevicePdfs.Other<String> -> o.path?.startsWith("/storage/emulated/0/") == false }
        assertEquals(listOf("tree:card", "media:2"), DevicePdfs.merge(media, others, onCard) { "media:${it.id}" })
        // without All files access every added folder's document keeps its address
        assertEquals(listOf("tree:card", "tree:phone"), DevicePdfs.merge(media, others, { true }) { "media:${it.id}" })
    }

    @Test
    fun unfinishedSavesTrashedFilesAndFoldersNamedLikeAPdfAreLeftOut() {
        val rows = sequenceOf(
            row(1, "keep.pdf"),
            // a save still being written: its display name is the final one, its file isn't
            row(2, "saving.pdf", data = "/storage/emulated/0/Download/.pending-1700000000-saving.pdf"),
            row(3, "old.pdf", data = "/storage/emulated/0/Download/.trashed-1700000000-old.pdf"),
            // a folder called "Papers.pdf"
            row(4, "Papers.pdf", mime = null, data = "/storage/emulated/0/Download/Papers.pdf", directory = true),
            // a file with no type is still listed
            row(5, "untyped.pdf", mime = null),
        )
        assertEquals(listOf(1L, 5L), DevicePdfs.fromMedia(rows, none).entries.map { it.id })
    }

    @Test
    fun aRelativePathIsTakenToBeInTheUsersOwnPrimaryStorage() {
        val work = "/storage/emulated/10"
        val r = row(1, "a.pdf", rel = "Documents/PdfCraft backups/", data = null)
        assertEquals("$work/Documents/PdfCraft backups/", DevicePdfs.dirOf(r, work))
        // the backup folder of a work profile is left out there too
        val backup = listOf("$work/Documents/PdfCraft backups")
        assertEquals(emptyList<Long>(), DevicePdfs.fromMedia(sequenceOf(r), backup, primary = work).entries.map { it.id })
        assertEquals(listOf(1L), DevicePdfs.fromMedia(sequenceOf(r), backup).entries.map { it.id })
    }

    @Test
    fun theListIsNewestFirstWithAddedFoldersAndOwnFilesMerged() {
        val media = DevicePdfs.fromMedia(
            sequenceOf(row(1, "old.pdf", modified = 100), row(2, "new.pdf", modified = 300), row(3, "saved by PdfCraft.pdf", modified = 200)),
            none,
        ).entries
        val others = listOf(
            DevicePdfs.Other("folder:middle", "middle.pdf", "Card", 1, 250_000, "/storage/1A2B-3C4D/Card/middle.pdf"),
            DevicePdfs.Other("folder:dup", "new.pdf", "Download", 100, 300_000, "/storage/emulated/0/Download/new.pdf"),
        )
        val listed = DevicePdfs.merge(media, others) { "media:${it.id}" }
        assertEquals(listOf("media:2", "folder:middle", "media:3", "media:1"), listed)
    }

    @Test
    fun withoutMediaEntriesTheFoldersFilesAreListed() {
        val others = listOf(DevicePdfs.Other("x", "x.pdf", "Docs", 1, 5, null), DevicePdfs.Other("y", "y.pdf", "Docs", 1, 9, null))
        assertEquals(listOf("y", "x"), DevicePdfs.merge(emptyList(), others) { "media" })
    }
}
