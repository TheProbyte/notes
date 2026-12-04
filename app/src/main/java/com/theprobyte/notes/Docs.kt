package com.theprobyte.notes

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * Files in a folder you picked with Android's folder picker (Syncthing's, say), reached through the
 * document provider: Notes needs no storage permission, only the folder you gave it. Called on a
 * background thread.
 */
object Docs {
    /** A file or folder in a picked folder: its name, its address, and its size and last change (0 if not known). */
    /** [size] is -1 when the folder's app doesn't say. */
    class Doc(val name: String, val uri: Uri, val dir: Boolean, val size: Long, val modified: Long)

    /** The picked folder itself (from the tree address the picker gave). */
    fun root(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** What's in [dir] (a folder inside [tree], or the tree's own root). */
    fun list(ctx: Context, tree: Uri, dir: Uri): List<Doc> {
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir))
        val out = ArrayList<Doc>()
        ctx.contentResolver.query(kids, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                out.add(Doc(name, DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), c.getString(2) == Document.MIME_TYPE_DIR,
                    if (c.isNull(3)) -1L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4)))
            }
        } ?: throw FileNotFoundException("can't list")
        return out
    }

    /** The folder called [name] in [parent], made if it isn't there. */
    fun dir(ctx: Context, tree: Uri, parent: Uri, name: String): Uri {
        list(ctx, tree, parent).firstOrNull { it.dir && it.name == name }?.let { return it.uri }
        return DocumentsContract.createDocument(ctx.contentResolver, parent, Document.MIME_TYPE_DIR, name)
            ?: throw FileNotFoundException("can't make $name")
    }

    /** The folder called [name] in [parent], or null. */
    fun findDir(ctx: Context, tree: Uri, parent: Uri, name: String): Uri? =
        list(ctx, tree, parent).firstOrNull { it.dir && it.name.equals(name, true) }?.uri

    /**
     * Writes a file called [name] into [dir], whole or not at all: it's written under "[name].part" and
     * only renamed once complete, so a sync app never carries half a file. One already called [name]
     * (among [siblings], what's in [dir] now) is replaced. [body] may be called twice (if the folder can't rename files).
     */
    fun write(ctx: Context, dir: Uri, name: String, mime: String, siblings: List<Doc>, body: (OutputStream) -> Unit): Uri {
        val cr = ctx.contentResolver
        for (s in siblings) if (s.name == "$name.part") delete(ctx, s.uri)
        val part = DocumentsContract.createDocument(cr, dir, "application/octet-stream", "$name.part")
            ?: throw FileNotFoundException("can't make $name")
        try {
            cr.openOutputStream(part, "wt")?.use(body) ?: throw FileNotFoundException("can't write $name")
        } catch (e: Exception) {
            delete(ctx, part)
            throw e
        }
        for (s in siblings) if (s.name == name) delete(ctx, s.uri)
        val renamed = try { DocumentsContract.renameDocument(cr, part, name) } catch (e: UnsupportedOperationException) { null } catch (e: IllegalStateException) { null }
        if (renamed != null) return renamed
        // A folder that can't rename: written again under its own name, then the part goes.
        val whole = DocumentsContract.createDocument(cr, dir, mime, name) ?: throw FileNotFoundException("can't make $name")
        cr.openOutputStream(whole, "wt")?.use(body) ?: throw FileNotFoundException("can't write $name")
        delete(ctx, part)
        return whole
    }

    fun delete(ctx: Context, uri: Uri): Boolean = try { DocumentsContract.deleteDocument(ctx.contentResolver, uri) } catch (e: Exception) { false }

    /** Follows a relative path ("media/photo.jpg") down from [dir]; null if any step isn't there. */
    fun walk(ctx: Context, tree: Uri, dir: Uri, path: String): Doc? {
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        var at = dir
        for ((i, p) in parts.withIndex()) {
            val kids = list(ctx, tree, at)
            val hit = kids.firstOrNull { it.name == p } ?: kids.firstOrNull { it.name.equals(p, true) } ?: return null
            if (i == parts.size - 1) return hit
            if (!hit.dir) return null
            at = hit.uri
        }
        return null
    }
}
