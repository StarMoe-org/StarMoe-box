package moe.starmoe.box.save

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/**
 * Reads saves through the Storage Access Framework, with no special permission. Used for folders and files the
 * user picks themselves: e.g. the account directory copied out of the game's app-private storage (with root), a
 * PC tool's zip, or a JSON backup exported by Box. The walk enters the folder and its subfolders (skipping the
 * game's asset caches) and offers every small file.
 */
object SafSaveSource {
    /**
     * Walks a picked tree and offers every small file. Directories named like the game's asset caches are
     * skipped; inside a game directory only hex-named account directories are entered.
     */
    fun walkTree(
        resolver: ContentResolver,
        tree: Uri,
        collector: SaveCollector,
        progress: (String) -> Unit,
        maxDepth: Int = 4,
        maxFiles: Int = 400,
    ) {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val inGameDir = rootId.startsWith("primary:Android/data/")
        var files = 0
        fun walk(docId: String, depth: Int) {
            if (files >= maxFiles) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val columns = arrayOf(
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
            )
            val rows = ArrayList<Child>()
            resolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    rows += Child(
                        id = c.getString(0),
                        name = c.getString(1) ?: "",
                        isDir = c.getString(2) == Document.MIME_TYPE_DIR,
                        size = if (c.isNull(3)) -1 else c.getLong(3),
                        modified = if (c.isNull(4)) 0 else c.getLong(4),
                    )
                }
            }
            for (child in rows) {
                if (files >= maxFiles) return
                if (child.isDir) {
                    if (depth >= maxDepth || child.name in SaveCollector.SKIP_DIRS) continue
                    // In the game's own tree the only place with saves is files/<hex>; elsewhere (a copied
                    // folder) any directory may hold them.
                    if (inGameDir && child.name != "files" && !SaveCollector.isAccountDir(child.name)) continue
                    walk(child.id, depth + 1)
                } else {
                    if (child.size == 0L || child.size > SaveCollector.MAX_FILE) continue
                    files++
                    progress("读取 ${child.name.take(16)}")
                    val bytes = readDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, child.id)) ?: continue
                    FileSaveSource.offer(collector, bytes, child.name.take(16), child.modified)
                }
            }
        }
        walk(rootId, 0)
    }

    /** Reads files the user picked one by one (multi-select). */
    fun readDocuments(resolver: ContentResolver, uris: List<Uri>, collector: SaveCollector, progress: (String) -> Unit) {
        for (uri in uris) {
            val name = displayName(resolver, uri) ?: uri.lastPathSegment ?: "file"
            progress("读取 ${name.take(16)}")
            val bytes = readDocument(resolver, uri, limit = 64L shl 20) ?: continue
            FileSaveSource.offer(collector, bytes, name.take(16), 0)
        }
    }

    private class Child(val id: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long)

    private fun readDocument(resolver: ContentResolver, uri: Uri, limit: Long = SaveCollector.MAX_FILE): ByteArray? =
        runCatching { resolver.openInputStream(uri)?.use { FileSaveSource.readLimited(it, limit) } }.getOrNull()

    private fun displayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
