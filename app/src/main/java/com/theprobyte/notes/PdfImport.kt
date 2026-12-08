package com.theprobyte.notes

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri

/**
 * Settings › Import › PDFs, and a PDF shared to Notes: each file becomes a note ([Pdf] reads it, [PdfNotes]
 * puts it back together), its photos copied in. A page that has no words to read (a scan, a drawing, a
 * file that won't open any other way) comes as a picture of the page. All on the phone; notes brought in
 * before are skipped.
 */
object PdfImport {
    private const val MAX = 80 * 1024 * 1024

    fun isPdf(type: String, name: String) = type == "application/pdf" || name.lowercase().endsWith(".pdf")

    /** Background thread. */
    fun read(ctx: Context, uris: List<Uri>): MarkdownFiles.Result {
        val seen = Store.all().map { MarkdownImport.fingerprint(it) }.toHashSet()
        val got = ArrayList<Note>()
        var bad = 0
        var skipped = 0
        for (u in uris) {
            val n = try { one(ctx, u, seen) } catch (e: Throwable) { null }
            when {
                n == null -> bad++
                n === SKIP -> skipped++
                else -> got.add(n)
            }
        }
        return MarkdownFiles.Result(got, skipped, bad)
    }

    private val SKIP = Note()

    private fun one(ctx: Context, u: Uri, seen: HashSet<String>): Note? {
        val bytes = readAll(ctx, u) ?: return null
        val (name, modified) = about(ctx, u)
        val doc = try { Pdf.read(bytes) } catch (e: Throwable) { null }
        val shots = Shots(ctx, bytes)
        try {
            val readable = doc != null && !doc.encrypted && doc.pages.isNotEmpty() && words(doc)
            val r = if (readable) PdfNotes.build(doc!!, name, modified) { im -> paper(doc, im) } else {
                // Nothing to read as words: every page as a picture.
                val count = shots.count()
                if (count <= 0) return null
                val (title, at) = PdfNotes.nameOf(name, modified)
                PdfNotes.Result(title, at, (0 until count).map { PdfNotes.Part.Pics(listOf(PdfNotes.Placed(PdfNotes.Src.Shot(it), 0f, 0f, 1f))) }, 0)
            }
            // Already here (brought in before): nothing is copied.
            if (!seen.add(MarkdownImport.fingerprint(PdfNotes.note(r) { null }))) return SKIP
            val n = PdfNotes.note(r) { src ->
                try {
                    when (src) {
                        is PdfNotes.Src.Picture -> picture(ctx, doc!!.reader, src.img)
                        is PdfNotes.Src.Shot -> shots.page(src.page)?.let { Media.keepBitmap(ctx, it) }
                    }
                } catch (e: Throwable) { null }
            }
            return if (n.isEmpty) null else n
        } finally { shots.close() }
    }

    /** Whether the words can be read (not a font with no way back to letters). */
    private fun words(doc: Pdf.Doc): Boolean {
        var all = 0
        var lost = 0
        for (p in doc.pages) for (r in p.runs) { all += r.text.length; lost += r.text.count { it == '�' } }
        if (all == 0) return doc.pages.any { p -> p.images.any { !it.background && !it.broken && it.stream != null } }
        return lost * 3 < all
    }

    private fun readAll(ctx: Context, u: Uri): ByteArray? = ctx.contentResolver.openInputStream(u)?.use { i ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val k = i.read(buf)
            if (k < 0) break
            out.write(buf, 0, k)
            if (out.size() > MAX) return null
        }
        out.toByteArray()
    }

    private fun about(ctx: Context, u: Uri): Pair<String, Long> {
        var name = u.lastPathSegment?.substringAfterLast('/') ?: "PDF"
        var at = System.currentTimeMillis()
        try {
            ctx.contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (n >= 0) c.getString(n)?.let { name = it }
                    val m = c.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (m >= 0 && !c.isNull(m)) c.getLong(m).takeIf { it > 0 }?.let { at = it }
                }
            }
        } catch (e: Exception) { }
        return name to at
    }

    /** The colour of a page's background picture (its first pixel). */
    private fun paper(doc: Pdf.Doc, im: Pdf.Image): Int? {
        val s = im.stream ?: return null
        val cs = doc.reader.get(s.dict["ColorSpace"])
        val n = components(doc.reader, cs) ?: return null
        val f = s.dict["Filter"]
        if ((f as? Pdf.Name)?.s == "DCTDecode") {
            val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 32 }
            val b = Pdf.decode(s) ?: return null
            val bmp = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o) ?: return null
            return bmp.getPixel(0, 0).also { bmp.recycle() }
        }
        val h = Pdf.head(s, n) ?: return null
        if (h.size < n) return null
        fun v(i: Int) = (h[i].toInt() and 0xFF) / 255f
        return when (n) { 1 -> Pdf.rgb(v(0), v(0), v(0)); 3 -> Pdf.rgb(v(0), v(1), v(2)); 4 -> Pdf.cmyk(v(0), v(1), v(2), v(3)); else -> null }
    }

    private fun components(r: Pdf.Reader, cs: Any?): Int? = when (cs) {
        is Pdf.Name -> when (cs.s) { "DeviceRGB", "CalRGB", "RGB" -> 3; "DeviceGray", "CalGray", "G" -> 1; "DeviceCMYK", "CMYK" -> 4; else -> null }
        is List<*> -> when ((cs.firstOrNull() as? Pdf.Name)?.s) {
            "ICCBased" -> (r.dict(cs.getOrNull(1))?.get("N") as? Double)?.toInt()
            "CalRGB" -> 3
            "CalGray" -> 1
            "Indexed", "I" -> 1
            else -> null
        }
        null -> null
        else -> null
    }

    /** A photo from the PDF, kept in Notes. */
    private fun picture(ctx: Context, r: Pdf.Reader, im: Pdf.Image): Attachment? {
        val s = im.stream ?: return null
        val d = s.dict
        val filters = when (val f = d["Filter"]) { is Pdf.Name -> listOf(f.s); is List<*> -> f.mapNotNull { (it as? Pdf.Name)?.s }; else -> emptyList() }
        if ("JPXDecode" in filters || "JBIG2Decode" in filters || "CCITTFaxDecode" in filters) return null
        val data = Pdf.decode(s, r) ?: return null
        if (filters.lastOrNull() == "DCTDecode" || filters.lastOrNull() == "DCT") {
            return Media.readImage(ctx, android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(data)))
        }
        val bmp = raw(r, d, data) ?: return null
        return Media.keepBitmap(ctx, bmp)
    }

    /** Pixels written out plainly (RGB, grey, CMYK, a palette), over white where they're see-through. */
    private fun raw(r: Pdf.Reader, d: Map<String, Any?>, data: ByteArray): Bitmap? {
        if (d["ImageMask"] == true) return null
        val w = r.num(d["Width"]).toInt()
        val h = r.num(d["Height"]).toInt()
        if (w <= 0 || h <= 0 || w.toLong() * h > 40_000_000L) return null
        val bpc = r.num(d["BitsPerComponent"], 8f).toInt()
        val cs = r.get(d["ColorSpace"])
        var palette: IntArray? = null
        val n: Int
        if (cs is List<*> && ((cs.firstOrNull() as? Pdf.Name)?.s == "Indexed" || (cs.firstOrNull() as? Pdf.Name)?.s == "I")) {
            val base = components(r, r.get(cs.getOrNull(1))) ?: 3
            val hi = r.num(cs.getOrNull(2)).toInt()
            val look = when (val l = r.get(cs.getOrNull(3))) { is Pdf.Str -> l.b; is Pdf.Stream -> Pdf.decode(l, r); else -> null } ?: return null
            palette = IntArray(hi + 1) { i ->
                fun c(k: Int) = (look.getOrNull(i * base + k)?.toInt() ?: 0 and 0xFF).let { (it and 0xFF) / 255f }
                when (base) { 1 -> Pdf.rgb(c(0), c(0), c(0)); 4 -> Pdf.cmyk(c(0), c(1), c(2), c(3)); else -> Pdf.rgb(c(0), c(1), c(2)) }
            }
            n = 1
        } else n = components(r, cs) ?: return null
        val invert = (r.get(d["Decode"]) as? List<*>)?.let { (it.firstOrNull() as? Double ?: 0.0) > 0.5 } ?: false
        val row = (w * n * bpc + 7) / 8
        if (data.size < row * h) return null
        val px = IntArray(w * h)
        val max = (1 shl bpc) - 1
        for (y in 0 until h) {
            val base = y * row
            for (x in 0 until w) {
                fun comp(k: Int): Int {
                    val bit = (x * n + k) * bpc
                    return if (bpc == 8) data[base + bit / 8].toInt() and 0xFF
                    else ((data[base + bit / 8].toInt() and 0xFF) shr (8 - bpc - bit % 8)) and max
                }
                px[y * w + x] = when {
                    palette != null -> palette.getOrElse(comp(0)) { 0xFF000000.toInt() }
                    n == 1 -> { var v = comp(0) / max.toFloat(); if (invert) v = 1f - v; Pdf.rgb(v, v, v) }
                    n == 4 -> Pdf.cmyk(comp(0) / 255f, comp(1) / 255f, comp(2) / 255f, comp(3) / 255f)
                    else -> Pdf.rgb(comp(0) / max.toFloat(), comp(1) / max.toFloat(), comp(2) / max.toFloat())
                }
            }
        }
        // A see-through edge (Samsung's rounded corners) goes over white.
        (r.get(d["SMask"]) as? Pdf.Stream)?.let { m ->
            val mw = r.num(m.dict["Width"]).toInt()
            val mh = r.num(m.dict["Height"]).toInt()
            val md = Pdf.decode(m, r)
            if (md != null && mw > 0 && mh > 0 && md.size >= mw * mh && r.num(m.dict["BitsPerComponent"], 8f).toInt() == 8) {
                for (y in 0 until h) for (x in 0 until w) {
                    val a = (md[(y * mh / h) * mw + (x * mw / w)].toInt() and 0xFF) / 255f
                    if (a >= 1f) continue
                    val c = px[y * w + x]
                    fun mix(sh: Int) = ((((c shr sh) and 0xFF) * a + 255 * (1 - a)) + 0.5f).toInt()
                    px[y * w + x] = (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
                }
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Pages drawn as pictures by Android's own PDF reader (opened only if a page is wanted). */
    private class Shots(private val ctx: Context, private val bytes: ByteArray) {
        private var file: java.io.File? = null
        private var fd: android.os.ParcelFileDescriptor? = null
        private var pdf: android.graphics.pdf.PdfRenderer? = null

        private fun open(): android.graphics.pdf.PdfRenderer? {
            pdf?.let { return it }
            return try {
                val f = java.io.File(ctx.cacheDir, "pdf-${newId()}.pdf").also { file = it }
                f.writeBytes(bytes)
                val d = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY).also { fd = it }
                android.graphics.pdf.PdfRenderer(d).also { pdf = it }
            } catch (e: Exception) { null }
        }

        fun count(): Int = open()?.pageCount ?: 0

        fun page(i: Int): Bitmap? {
            val r = open() ?: return null
            if (i !in 0 until r.pageCount) return null
            r.openPage(i).use { p ->
                val w = 1440
                val h = (w * p.height.toFloat() / p.width.coerceAtLeast(1)).toInt().coerceIn(1, 4 * w)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                p.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bmp
            }
        }

        fun close() {
            try { pdf?.close() } catch (e: Exception) { }
            try { fd?.close() } catch (e: Exception) { }
            file?.delete()
        }
    }

    // ---- Bringing in many: one after another, each kept as soon as it's read ----

    private val queue = java.util.ArrayDeque<Uri>()
    private var running = false
    private var total = 0
    private var done = 0
    private val brought = ArrayList<Note>()
    private var skipped = 0
    private var unreadable = 0

    /**
     * Brings [uris] in one by one, in the background: the pill says how far it's got, each note is kept the
     * moment it's read (so nothing read is lost if Notes is closed; picking them again skips those), and
     * it carries on whatever screen you go to. More picked meanwhile join the end. [opened]: one PDF on its own opens.
     */
    fun bringIn(host: MainActivity, uris: List<Uri>, open: Boolean = false) {
        if (uris.isEmpty()) return
        synchronized(queue) { queue.addAll(uris) }
        total += uris.size
        progress(host)
        if (running) return
        running = true
        val app = host.applicationContext
        val openOne = open && uris.size == 1
        Thread {
            val seen = Store.all().map { MarkdownImport.fingerprint(it) }.toHashSet()
            while (true) {
                val u = synchronized(queue) { queue.pollFirst() } ?: break
                val n = try { one(app, u, seen) } catch (e: Throwable) { null }
                host.runOnUiThread {
                    when {
                        n == null -> unreadable++
                        n === SKIP -> skipped++
                        else -> { n.order = Order.top(Store.all()); Store.put(app, n); brought.add(n) }
                    }
                    done++
                    progress(host)
                }
            }
            host.runOnUiThread { finish(host, openOne) }
        }.start()
    }

    private fun progress(host: MainActivity) {
        if (total <= 1) { if (done == 0) host.undo.progress("Reading the PDF…", 0.1f); return }
        host.undo.progress("Reading ${minOf(done + 1, total)} of $total…", done / total.toFloat())
    }

    private fun finish(host: MainActivity, open: Boolean) {
        val got = ArrayList(brought)
        val skip = skipped
        val bad = unreadable
        running = false; total = 0; done = 0; brought.clear(); skipped = 0; unreadable = 0
        val extra = listOfNotNull(
            if (skip > 0) "$skip here already" else null,
            if (bad > 0) "$bad couldn't be read" else null,
        ).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }
        if (got.isEmpty()) {
            host.undo.note(when {
                bad == 0 && skip == 1 -> "That one is here already"
                bad == 0 && skip > 1 -> "All $skip are here already"
                bad == 1 && skip == 0 -> "Couldn't read that PDF"
                else -> "Nothing new brought in$extra"
            }, 4000L)
            return
        }
        if (open && got.size == 1) {
            val n = got[0]
            host.openNote(n.id)
            host.undo.show("Kept as a new note", "Put it in…", forMs = 8000L) { PutIn.open(host, n.id) }
            return
        }
        host.undo.show("Brought in ${got.size} ${if (got.size == 1) "note" else "notes"}$extra", forMs = 9000L) { for (x in got) Store.deleteForever(host, x) }
    }

    /** PDFs shared to Notes: each a new note; one is opened. */
    fun share(host: MainActivity, uris: List<Uri>) = bringIn(host, uris, open = true)
}
