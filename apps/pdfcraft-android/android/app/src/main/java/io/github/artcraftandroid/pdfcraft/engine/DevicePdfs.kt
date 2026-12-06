package io.github.artcraftandroid.pdfcraft.engine

/**
 * The pure part of On device's list (#5): which media-store rows are PDFs to list, under which
 * folder, without the app's own and hidden places, merged with the files of the folders the
 * person added, newest first. No Android types, so it is tested on the JVM.
 */
object DevicePdfs {
    /** At most this many media-store rows are looked at, so a huge storage can't stall the list. */
    const val MAX_ENTRIES = 20_000

    /** Shared storage's primary volume, where a relative path with no file path is taken to be. */
    private const val PRIMARY = "/storage/emulated/0"

    /** One row of the media store's files table, as queried. */
    data class MediaRow(
        val id: Long,
        val name: String?,
        val mime: String?,
        val size: Long,
        /** Seconds since the epoch, as the media store keeps it. */
        val modifiedSeconds: Long,
        /** `Download/` or `Documents/Work/`; null on old Android versions. */
        val relativePath: String?,
        /** The file's path (`/storage/emulated/0/Download/a.pdf`), when reported. */
        val data: String?,
    )

    /** A PDF to list: its media-store id, name, folder, size, last change (ms) and path when known. */
    data class Entry(val id: Long, val name: String, val folder: String, val size: Long, val modified: Long, val path: String?)

    /** A file from a folder the person added, or another source, to merge with the media store's. */
    data class Other<T>(val item: T, val name: String, val folder: String, val size: Long, val modified: Long, val path: String?)

    /** Whether [name] / [mime] is a PDF: the type says so, or the name ends in .pdf (a wrong or missing type). */
    fun isPdf(name: String, mime: String?): Boolean =
        mime.equals("application/pdf", ignoreCase = true) || name.endsWith(".pdf", ignoreCase = true)

    /**
     * The folder a row is listed under: the last part of its relative path ("Download"), else of
     * its file's folder. Empty at the top of storage (shown as Internal storage).
     */
    fun folderOf(relativePath: String?, data: String?): String {
        relativePath?.trim('/')?.let { return it.substringAfterLast('/') }
        val parent = data?.substringBeforeLast('/', "")?.trimEnd('/') ?: return ""
        if (parent.isEmpty() || isVolumeRoot(parent)) return ""
        return parent.substringAfterLast('/')
    }

    /** `/storage/emulated/0`, `/storage/1A2B-3C4D`, `/sdcard`: the top of a storage volume. */
    private fun isVolumeRoot(dir: String): Boolean =
        Regex("^/storage/emulated/\\d+$").matches(dir) || Regex("^/storage/[^/]+$").matches(dir) || dir == "/sdcard"

    /** The folder a row is in, as an absolute path ending in `/`, when it can be told. */
    fun dirOf(row: MediaRow): String? {
        row.data?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() }?.let { return "$it/" }
        val rel = row.relativePath ?: return null
        return "$PRIMARY/${rel.trim('/')}".trimEnd('/') + "/"
    }

    /**
     * Whether [row] is in a place On device doesn't list: a hidden (dot) file or folder (trash
     * included), an app's private storage (Android/data, Android/obb; Android/media is shared, so
     * a chat app's documents there are listed), or one of [excludedDirs] (absolute folder paths:
     * PdfCraft's backup folder and its own storage).
     */
    fun excluded(row: MediaRow, excludedDirs: Collection<String>): Boolean {
        val name = row.name ?: return true
        if (name.startsWith(".")) return true
        val rel = row.relativePath?.trim('/').orEmpty()
        val dir = dirOf(row)
        val parts = (rel.split('/') + (dir?.split('/') ?: emptyList())).filter { it.isNotEmpty() }
        if (parts.any { it.startsWith(".") }) return true
        if (appSpecific(rel) || dir != null && Regex("/Android/(data|obb)/", RegexOption.IGNORE_CASE).containsMatchIn(dir)) return true
        if (dir != null) {
            for (ex in excludedDirs) {
                val prefix = ex.trimEnd('/') + "/"
                if (dir.startsWith(prefix, ignoreCase = true)) return true
            }
        }
        return false
    }

    private fun appSpecific(rel: String): Boolean {
        val parts = rel.split('/')
        return parts.size >= 2 && parts[0].equals("Android", ignoreCase = true) && parts[1].lowercase() in setOf("data", "obb")
    }

    /**
     * The PDFs among [rows] (looked at up to [MAX_ENTRIES]), without the [excluded] places, each
     * once by id. The [Result] says whether the cap was reached.
     */
    fun fromMedia(rows: Sequence<MediaRow>, excludedDirs: Collection<String>, max: Int = MAX_ENTRIES): Result {
        val out = ArrayList<Entry>()
        val seen = HashSet<Long>()
        var looked = 0
        var capped = false
        for (row in rows) {
            if (looked >= max) { capped = true; break }
            looked++
            val name = row.name ?: continue
            if (!isPdf(name, row.mime) || excluded(row, excludedDirs) || !seen.add(row.id)) continue
            out.add(Entry(row.id, name, folderOf(row.relativePath, row.data), row.size, row.modifiedSeconds * 1000, row.data))
        }
        return Result(out, capped)
    }

    data class Result(val entries: List<Entry>, val capped: Boolean)

    /**
     * [others] (files of added folders, …) that aren't already among [media]: the same file is
     * the same path when both are known, else the same name, size and folder (a folder's file and
     * the media store's entry for it have different addresses).
     */
    fun <T> notInMedia(media: List<Entry>, others: List<Other<T>>): List<Other<T>> {
        val paths = media.mapNotNullTo(HashSet()) { it.path?.lowercase() }
        val keys = media.mapTo(HashSet()) { key(it.name, it.size, it.folder) }
        return others.filter { o ->
            val samePath = o.path != null && o.path.lowercase() in paths
            !samePath && key(o.name, o.size, o.folder) !in keys
        }
    }

    /**
     * On device's list: [media]'s entries (as [item] makes them) and the [others] not among them
     * ([notInMedia]), newest first.
     */
    fun <T> merge(media: List<Entry>, others: List<Other<T>>, item: (Entry) -> T): List<T> =
        (media.map { it.modified to item(it) } + notInMedia(media, others).map { it.modified to it.item })
            .sortedByDescending { it.first }.map { it.second }

    private fun key(name: String, size: Long, folder: String) = "${name.lowercase()}|$size|${folder.lowercase()}"
}
