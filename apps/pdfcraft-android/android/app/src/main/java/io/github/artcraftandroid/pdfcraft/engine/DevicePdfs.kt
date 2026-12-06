package io.github.artcraftandroid.pdfcraft.engine

/**
 * The pure part of On device's list (#5): which media-store rows are PDFs to list, under which
 * folder, without the app's own and hidden places, merged with the files of the folders the
 * person added, newest first. No Android types, so it is tested on the JVM.
 */
object DevicePdfs {
    /** At most this many media-store rows are looked at, so a huge storage can't stall the list. */
    const val MAX_ENTRIES = 20_000

    /**
     * Shared storage's primary volume of the first user, where a relative path with no file path
     * is taken to be when no other root is given. The app passes its own user's
     * (`Environment.getExternalStorageDirectory()`, `/storage/emulated/10` in a work profile).
     */
    const val DEFAULT_PRIMARY = "/storage/emulated/0"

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
        /**
         * Whether the row is a folder: the files table lists folders too, with no type, and a
         * folder may be named `x.pdf`.
         */
        val directory: Boolean = false,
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

    /**
     * The folder a row is in, as an absolute path ending in `/`, when it can be told: its file's
     * folder, else its relative path in [primary] (the primary volume of the app's user).
     */
    fun dirOf(row: MediaRow, primary: String = DEFAULT_PRIMARY): String? {
        row.data?.substringBeforeLast('/', "")?.takeIf { it.isNotEmpty() }?.let { return "$it/" }
        val rel = row.relativePath ?: return null
        return "${primary.trimEnd('/')}/${rel.trim('/')}".trimEnd('/') + "/"
    }

    /**
     * Whether [row] is in a place On device doesn't list: a hidden (dot) file or folder (trash
     * included), an app's private storage (Android/data, Android/obb; Android/media is shared, so
     * a chat app's documents there are listed), or one of [excludedDirs] (absolute folder paths:
     * PdfCraft's backup folder and its own storage). A file whose name on disk starts with a dot
     * is left out too, though its display name doesn't: an unfinished save (`.pending-…`) or a
     * trashed file (`.trashed-…`).
     */
    fun excluded(row: MediaRow, excludedDirs: Collection<String>, primary: String = DEFAULT_PRIMARY): Boolean {
        val name = row.name ?: return true
        if (name.startsWith(".")) return true
        if (row.data?.substringAfterLast('/')?.startsWith(".") == true) return true
        val rel = row.relativePath?.trim('/').orEmpty()
        val dir = dirOf(row, primary)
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
     * The PDFs among [rows] (looked at up to [MAX_ENTRIES]), without folders and the [excluded]
     * places, each once by id. The [Result] says whether the cap was reached.
     */
    fun fromMedia(rows: Sequence<MediaRow>, excludedDirs: Collection<String>, max: Int = MAX_ENTRIES, primary: String = DEFAULT_PRIMARY): Result {
        val out = ArrayList<Entry>()
        val seen = HashSet<Long>()
        var looked = 0
        var capped = false
        for (row in rows) {
            if (looked >= max) { capped = true; break }
            looked++
            val name = row.name ?: continue
            if (row.directory || !isPdf(name, row.mime) || excluded(row, excludedDirs, primary) || !seen.add(row.id)) continue
            out.add(Entry(row.id, name, folderOf(row.relativePath, row.data), row.size, row.modifiedSeconds * 1000, row.data))
        }
        return Result(out, capped)
    }

    data class Result(val entries: List<Entry>, val capped: Boolean)

    /**
     * The media entry that is the same file as [other], if any: the same path when both paths are
     * known (two known paths that differ are two files, even with the same name, size and folder:
     * `Documents/Work/a.pdf` on the phone and on a memory card), else the same name, size and
     * folder (a folder's file and the media store's entry for it have different addresses).
     */
    private class Index(media: List<Entry>) {
        val byPath = HashMap<String, Entry>().apply { media.forEach { e -> e.path?.let { putIfAbsent(it.lowercase(), e) } } }
        val byKey = media.groupBy { key(it.name, it.size, it.folder) }

        fun match(other: Other<*>): Entry? {
            val sameKey = byKey[key(other.name, other.size, other.folder)].orEmpty()
            return if (other.path != null) byPath[other.path.lowercase()] ?: sameKey.firstOrNull { it.path == null }
            else sameKey.firstOrNull()
        }
    }

    /** [others] (files of added folders, …) that aren't already among [media] (see [Index.match]). */
    fun <T> notInMedia(media: List<Entry>, others: List<Other<T>>): List<Other<T>> {
        val index = Index(media)
        return others.filter { index.match(it) == null }
    }

    /**
     * On device's list: [media]'s entries (as [item] makes them) and [others], each file once,
     * newest first. A file in both is listed by its media entry, unless [preferOther] says its
     * other address is the one to keep (an added folder's document on a memory card, which All
     * files access may not let PdfCraft change, or any added folder's without that access).
     */
    fun <T> merge(media: List<Entry>, others: List<Other<T>>, preferOther: (Other<T>) -> Boolean = { false }, item: (Entry) -> T): List<T> {
        val index = Index(media)
        val replaced = HashSet<Long>()
        val kept = others.filter { o ->
            val same = index.match(o) ?: return@filter true
            if (preferOther(o)) { replaced.add(same.id); true } else false
        }
        return (media.filter { it.id !in replaced }.map { it.modified to item(it) } + kept.map { it.modified to it.item })
            .sortedByDescending { it.first }.map { it.second }
    }

    private fun key(name: String, size: Long, folder: String) = "${name.lowercase()}|$size|${folder.lowercase()}"
}
