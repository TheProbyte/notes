package com.theprobyte.notes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A note saved as a file you choose: Markdown (plain text any notes app reads: headings, lists with
 * ticks, bold and italic, photos by name) or a PDF on white paper, set in Notes' own fonts, with its
 * lists, photos and drawings, ready to print or send.
 */
object Export {

    /** Asks where to put [note] (as a PDF, or Markdown), writes it there in the background, and says when it's done. */
    fun toFile(host: MainActivity, note: Note, pdf: Boolean) {
        val n = note.copy()
        val name = fileName(n) + if (pdf) ".pdf" else ".md"
        host.createFile(name, if (pdf) "application/pdf" else "text/markdown") { uri ->
            if (uri == null || uri == Uri.EMPTY) return@createFile
            val app = host.applicationContext
            Thread {
                val ok = try {
                    app.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        if (pdf) pdf(app, n, out) else out.write(markdown(n).toByteArray())
                    } != null
                } catch (e: Exception) { false }
                host.runOnUiThread { host.note(if (!ok) "Couldn't save it there" else if (pdf) "Saved as PDF" else "Saved as Markdown") }
            }.start()
        }
    }

    /** The title (or the first words), as a file name. */
    fun fileName(n: Note): String {
        val first = n.title.ifBlank { n.plainBody().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty() }
        val clean = first.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").replace(Regex("\\s+"), " ").trim().trimStart('#', '>', ' ').take(60).trim()
        return clean.ifEmpty { "Note" }
    }

    // ---- Markdown ----

    /**
     * [n] as Markdown: the title as `# `, headings below it, quotes, dividers, `- [ ]` lists, bold and
     * italic, photos as `![photo](name)`. With [media] (a folder beside it), photos point into it and
     * each voice note is linked there too, its words under it.
     */
    fun markdown(n: Note, media: String? = null): String {
        val dir = if (media == null) "" else "$media/"
        val parts = ArrayList<String>()
        if (n.title.isNotBlank()) parts.add("# " + n.title.trim().replace('\n', ' '))
        for (b in n.blocks + n.pageBlocks()) when (b.kind) {
            Block.TEXT -> {
                if (b.text.isBlank()) continue
                val lines = inline(b).trimEnd().split('\n')
                parts.add(when (b.style) {
                    Block.H1 -> lines.filter { it.isNotBlank() }.joinToString("\n\n") { "## " + it.trim() }
                    Block.H2 -> lines.filter { it.isNotBlank() }.joinToString("\n\n") { "### " + it.trim() }
                    Block.QUOTE -> lines.joinToString("\n") { if (it.isBlank()) ">" else "> $it" }
                    else -> lines.joinToString("\n") { line -> if (line.isNotEmpty()) line + "  " else line }.replace(Regex(" {2}$"), "")
                        .let { headed(b, it) }
                })
            }
            Block.LIST -> {
                val items = b.items.filter { it.text.isNotBlank() }
                if (items.isNotEmpty()) parts.add(items.joinToString("\n") { (if (it.indent > 0) "  " else "") + (if (it.checked) "- [x] " else "- [ ] ") + escape(it.text.trim().replace('\n', ' ')) })
            }
            Block.RULE -> parts.add("---")
            // A video, as its link on a line of its own (read back in, it's a video again).
            Block.VIDEO -> parts.add(b.text.trim())
            Block.CANVAS -> {
                val lines = ArrayList<String>()
                for (p in b.pics) n.attachment(p.id)?.let { lines.add("![photo]($dir${it.file})") }
                for (c in b.captions) if (c.text.isNotBlank()) lines.add(escape(c.text.trim()).replace("\n", "  \n"))
                if (lines.isNotEmpty()) parts.add(lines.joinToString("\n\n"))
            }
        }
        for (v in n.voices) {
            if (media != null) parts.add("[Voice note, ${clock(v.ms)}]($dir${v.file})")
            if (v.transcript.isNotBlank()) parts.add("*Voice note:* " + escape(v.transcript.trim()))
        }
        return parts.joinToString("\n\n") + "\n"
    }

    private fun clock(ms: Long): String { val s = ms / 1000; return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }

    // ---- Every note as Markdown, into a folder ----

    /**
     * Settings › Backups › Save everything as Markdown: a folder you pick gets one .md file per note
     * (the trash left out) and a media folder beside them with their photos and voice notes, linked from
     * each file. Locked notes go too only if you unlock with your fingerprint as it starts.
     */
    fun saveAll(host: MainActivity) {
        host.openFolder { tree ->
            if (tree == null || tree == Uri.EMPTY) return@openFolder
            val anyLocked = Store.all().any { it.locked && !it.inTrash && it.sealed == null }
            if (!anyLocked) { writeAll(host, tree, false); return@openFolder }
            Locks.unlock(host, "Include locked notes?", cancelled = { writeAll(host, tree, false) }) { writeAll(host, tree, true) }
        }
    }

    private fun writeAll(host: MainActivity, tree: Uri, withLocked: Boolean) {
        val notes = Store.all().filter { !it.inTrash && it.sealed == null && (withLocked || !it.locked) }.map { it.copy() }
        val left = Store.all().count { !it.inTrash && it.locked && !withLocked }
        val app = host.applicationContext
        host.note("Saving…")
        Thread {
            var saved = 0
            val ok = try {
                val root = Docs.root(tree)
                val there = Docs.list(app, tree, root)
                val media = Docs.dir(app, tree, root, Backup.MEDIA)
                val mediaThere = Docs.list(app, tree, media)
                val have = mediaThere.map { it.name }.toHashSet()
                val names = HashSet<String>()
                for (n in notes) {
                    val name = uniqueName(fileName(n), names) + ".md"
                    val md = markdown(n, Backup.MEDIA)
                    Docs.write(app, root, name, "text/markdown", there) { it.write(md.toByteArray()) }
                    for (a in n.attachments) {
                        if (!BackupFormat.safeName(a.file) || !have.add(a.file)) continue
                        val f = Media.file(app, a.file)
                        if (f.exists()) Docs.write(app, media, a.file, Media.mime(a.file), mediaThere) { o -> f.inputStream().use { it.copyTo(o) } }
                    }
                    saved++
                }
                true
            } catch (e: Exception) { false }
            host.runOnUiThread {
                host.undo.note(when {
                    !ok && saved == 0 -> "Couldn't write to that folder"
                    !ok -> "Saved $saved notes, then the folder stopped taking them"
                    else -> "Saved $saved ${if (saved == 1) "note" else "notes"} as Markdown" + if (left > 0) " ($left locked left out)" else ""
                }, 4000L)
            }
        }.start()
    }

    /** [base], or "[base] 2", "[base] 3"… if it's been used already. */
    fun uniqueName(base: String, used: MutableSet<String>): String {
        var name = base
        var k = 2
        while (!used.add(name.lowercase())) name = "$base ${k++}"
        return name
    }

    /** Lines an older note made into headings with a heading span get Markdown's heading marks. */
    private fun headed(b: Block, md: String): String {
        val heads = b.spans.filter { it.kind == Span.H1 || it.kind == Span.H2 }
        if (heads.isEmpty()) return md
        val src = b.text.split('\n')
        val out = md.split('\n').toMutableList()
        var at = 0
        for (i in src.indices) {
            val h = heads.firstOrNull { it.start <= at && it.end > at && src[i].isNotBlank() }
            if (h != null && i < out.size) out[i] = (if (h.kind == Span.H1) "## " else "### ") + out[i].trim().removeSuffix("  ").replace("**", "")
            at += src[i].length + 1
        }
        return out.joinToString("\n")
    }

    private fun escape(s: String): String = s.replace("\\", "\\\\").replace("*", "\\*").replace("_", "\\_").replace("`", "\\`")

    /** The block's words with `**bold**`, `*italic*`, `~~struck~~`, `==highlighted==` and code where it has them (marks kept inside each line, off the spaces). */
    fun inline(b: Block): String {
        val t = b.text
        if (t.isEmpty()) return ""
        val bold = BooleanArray(t.length)
        val italic = BooleanArray(t.length)
        val strike = BooleanArray(t.length)
        val high = BooleanArray(t.length)
        val code = BooleanArray(t.length)
        for (s in b.spans) for (i in s.start.coerceAtLeast(0) until s.end.coerceAtMost(t.length)) when (s.kind) {
            Span.BOLD -> bold[i] = true
            Span.ITALIC -> italic[i] = true
            Span.STRIKE -> strike[i] = true
            Span.HIGHLIGHT -> high[i] = true
            Span.CODE -> code[i] = true
        }
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            if (t[i] == '\n') { sb.append('\n'); i++; continue }
            var j = i
            while (j < t.length && t[j] != '\n' && bold[j] == bold[i] && italic[j] == italic[i] && strike[j] == strike[i] && high[j] == high[i] && code[j] == code[i]) j++
            val run = t.substring(i, j)
            // Bold, italic, struck through (~~), highlighted (==) and code (backticks, its words as they are).
            val mark = (if (bold[i]) "**" else "") + (if (italic[i]) "*" else "") + (if (strike[i]) "~~" else "") + (if (high[i]) "==" else "") + (if (code[i]) "`" else "")
            val core = run.trim()
            if (mark.isEmpty() || core.isEmpty()) sb.append(escape(run))
            else {
                val lead = run.substring(0, run.indexOf(core))
                val tail = run.substring(run.indexOf(core) + core.length)
                sb.append(lead).append(mark).append(if (code[i]) core else escape(core)).append(mark.reversed()).append(tail)
            }
            i = j
        }
        return sb.toString()
    }

    // ---- PDF ----

    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 56f
    private val INK = 0xFF1E1B18.toInt()
    private val DIM = 0xFF6B635A.toInt()
    private val FAINT = 0xFFA8A096.toInt()
    private val BAR = 0xFFC99A2E.toInt()

    /** [n] as an A4 PDF on white paper, written to [out]. Runs on a background thread. */
    fun pdf(ctx: Context, n: Note, out: OutputStream) {
        val doc = PdfDocument()
        try {
            val p = Pager(ctx, doc)
            p.newPage()
            p.note(n)
            p.finish()
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    /** Lays a note down the pages, starting a new one whenever the next line or picture doesn't fit. */
    private class Pager(private val ctx: Context, private val doc: PdfDocument) {
        private var page: PdfDocument.Page? = null
        private lateinit var c: Canvas
        private var y = 0f
        private var number = 0
        private val top = 60f
        private val bottom = PAGE_H - 66f
        private val width = PAGE_W - 2 * MARGIN
        private val bitmaps = ArrayList<Bitmap>()
        private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 11.5f; color = INK }
        private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 9f; color = DIM }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val img = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val r = RectF()
        private val clip = Path()
        private val stroke = Path()

        fun newPage() {
            finish()
            number++
            val pg = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, number).create())
            page = pg
            c = pg.canvas
            c.drawColor(Color.WHITE)
            y = top
        }

        fun finish() {
            val pg = page ?: return
            small.color = FAINT
            val s = number.toString()
            c.drawText(s, (PAGE_W - small.measureText(s)) / 2f, PAGE_H - 34f, small)
            small.color = DIM
            doc.finishPage(pg)
            page = null
            for (b in bitmaps) b.recycle()
            bitmaps.clear()
        }

        /** Room for [h] more on this page, or onto the next. */
        private fun room(h: Float) { if (y + h > bottom && y > top) newPage() }

        fun note(n: Note) {
            if (n.title.isNotBlank()) {
                text(n.title.trim(), paint(Fonts.display, 24f, INK), MARGIN, width)
                y += 2f
            }
            val meta = ArrayList<String>()
            meta.add("Edited " + SimpleDateFormat("d MMMM yyyy, HH:mm", Locale.getDefault()).format(Date(n.edited)))
            if (n.labels.isNotEmpty()) meta.add(n.labels.joinToString(", "))
            text(meta.joinToString("  ·  "), small, MARGIN, width)
            y += 16f
            for (b in n.blocks + n.pageBlocks()) block(n, b)
            for (v in n.voices) {
                val s = v.ms / 1000
                y += 4f
                text("Voice note, ${s / 60}:${(s % 60).toString().padStart(2, '0')}", paint(Fonts.bodyMedium, 10f, DIM), MARGIN, width)
                if (v.transcript.isNotBlank()) text("“" + v.transcript.trim() + "”", paint(Fonts.body, 11.5f, INK, italic = true), MARGIN, width)
                y += 6f
            }
        }

        private fun paint(face: Typeface, size: Float, color: Int, italic: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = if (italic) Typeface.create(face, Typeface.ITALIC) else face
            textSize = size
            this.color = color
        }

        private fun block(n: Note, b: Block) {
            when (b.kind) {
                Block.TEXT -> {
                    if (b.text.isBlank()) return
                    when (b.style) {
                        Block.H1 -> { y += 6f; text(b.text.trim(), paint(Fonts.display, 17f, INK), MARGIN, width); y += 4f }
                        Block.H2 -> { y += 4f; text(b.text.trim(), paint(Fonts.display, 14f, INK), MARGIN, width); y += 3f }
                        Block.QUOTE -> text(Format.styled(b), paint(Fonts.body, 11.5f, DIM, italic = true), MARGIN + 14f, width - 14f, bar = true)
                        else -> text(Format.styled(b), body, MARGIN, width)
                    }
                    y += 9f
                }
                Block.LIST -> {
                    for (it in b.items) {
                        if (it.text.isBlank()) continue
                        val indent = it.indent * 20f
                        val tp = paint(Fonts.body, 11.5f, if (it.checked) DIM else INK)
                        if (it.checked) tp.isStrikeThruText = true
                        val l = layout(it.text.trim(), tp, (width - indent - 22f).toInt())
                        room((l.getLineBottom(0) - l.getLineTop(0)).toFloat())
                        tick(MARGIN + indent + 6f, y + (l.getLineTop(0) + l.getLineBottom(0)) / 2f, it.checked)
                        lines(l, MARGIN + indent + 22f)
                        y += 4f
                    }
                    y += 7f
                }
                Block.RULE -> {
                    room(24f)
                    y += 8f
                    line.color = FAINT; line.strokeWidth = 0.7f
                    c.drawLine(MARGIN, y, MARGIN + width, y, line)
                    y += 16f
                }
                Block.CANVAS -> if (!b.isBlank) art(n, b)
                Block.VIDEO -> { text("Video: " + b.text.trim(), body, MARGIN, width); y += 9f }
            }
        }

        private fun layout(s: CharSequence, tp: TextPaint, w: Int): StaticLayout =
            StaticLayout.Builder.obtain(s, 0, s.length, tp, w.coerceAtLeast(10)).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.22f).setIncludePad(false).build()

        private fun text(s: CharSequence, tp: TextPaint, x: Float, w: Float, bar: Boolean = false) = lines(layout(s, tp, w.toInt()), x, bar)

        /** A paragraph's lines, as many on this page as fit, the rest on the next. */
        private fun lines(l: StaticLayout, x: Float, bar: Boolean = false) {
            var i = 0
            while (i < l.lineCount) {
                room((l.getLineBottom(i) - l.getLineTop(i)).toFloat())
                val from = l.getLineTop(i)
                var j = i
                while (j < l.lineCount && y + (l.getLineBottom(j) - from) <= bottom) j++
                if (j == i) j = i + 1
                val h = (l.getLineBottom(j - 1) - from).toFloat()
                if (bar) { fill.color = BAR; r.set(x - 14f, y + 1f, x - 11.5f, y + h - 1f); c.drawRoundRect(r, 1.2f, 1.2f, fill) }
                c.save()
                c.clipRect(x - 2f, y, x + l.width + 4f, y + h)
                c.translate(x, y - from)
                l.draw(c)
                c.restore()
                y += h
                i = j
            }
        }

        /** A list item's box: empty, or filled with a white check. */
        private fun tick(cx: Float, cy: Float, on: Boolean) {
            r.set(cx - 5.5f, cy - 5.5f, cx + 5.5f, cy + 5.5f)
            if (on) {
                fill.color = DIM
                c.drawRoundRect(r, 2.5f, 2.5f, fill)
                line.color = Color.WHITE; line.strokeWidth = 1.3f
                Glyphs.drawCheck(c, cx, cy, 10f, line, 1f)
            } else {
                line.color = DIM; line.strokeWidth = 0.9f
                c.drawRoundRect(r, 2.5f, 2.5f, line)
            }
        }

        /** Light ink (drawn for the dark page) turns dark on paper; colours stay. */
        private fun onPaper(color: Int): Int {
            if (color == 0) return INK
            val lum = (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f
            return if (lum > 0.72f) INK else color or 0xFF000000.toInt()
        }

        /** A canvas the page's width (smaller if it's taller than a page): photos, drawings, placed words. */
        private fun art(n: Note, b: Block) {
            val tall = maxOf(b.tall, Arrange.bottom(b, n)).coerceAtLeast(0.05f)
            var w = width
            if (w * tall > bottom - top) w = (bottom - top) / tall
            val h = w * tall
            room(h)
            val x0 = MARGIN
            val y0 = y
            for (p in b.pics) {
                val a = n.attachment(p.id) ?: continue
                r.set(x0 + p.x * w, y0 + p.y * w, x0 + (p.x + p.w) * w, y0 + (p.y + p.w * Arrange.aspect(a)) * w)
                val bmp = photo(a, (r.width() * 3f).toInt())
                c.save()
                if (p.r != 0f) c.rotate(p.r, r.centerX(), r.centerY())
                clip.reset(); clip.addRoundRect(r, 6f, 6f, Path.Direction.CW); c.clipPath(clip)
                if (bmp == null) { fill.color = Color.rgb(0xEE, 0xEA, 0xE4); c.drawRect(r, fill) }
                else {
                    val k = maxOf(r.width() / bmp.width, r.height() / bmp.height)
                    val sw = r.width() / k; val sh = r.height() / k
                    val src = android.graphics.Rect(((bmp.width - sw) / 2f).toInt(), ((bmp.height - sh) / 2f).toInt(), ((bmp.width + sw) / 2f).toInt(), ((bmp.height + sh) / 2f).toInt())
                    c.drawBitmap(bmp, src, r, img)
                }
                c.restore()
            }
            for (k in b.drawings) {
                if (k.strokes.isEmpty()) continue
                c.save()
                if (k.r != 0f) { val bb = k.bounds(); c.rotate(k.r, x0 + (bb[0] + bb[2]) / 2f * w, y0 + (bb[1] + bb[3]) / 2f * w) }
                c.translate(x0 + k.x * w, y0 + k.y * w)
                c.scale(k.s * w, k.s * w)
                for (pass in 0..1) for (st in k.strokes) {
                    if ((st.pen == Stroke.HIGHLIGHT) != (pass == 0)) continue
                    line.strokeWidth = st.width
                    line.strokeCap = if (st.pen == Stroke.HIGHLIGHT) Paint.Cap.SQUARE else Paint.Cap.ROUND
                    val col = onPaper(st.color)
                    line.color = when (st.pen) { Stroke.HIGHLIGHT -> Retro.withAlpha(col, 0.36f); Stroke.MARKER -> Retro.withAlpha(col, 0.92f); else -> col }
                    c.drawPath(Ink.smooth(st.pts, st.pts.size, stroke), line)
                }
                c.restore()
            }
            line.strokeCap = Paint.Cap.ROUND
            val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body }
            for (k in b.captions) {
                if (k.text.isBlank()) continue
                words.textSize = k.size * w
                words.color = onPaper(k.color)
                c.save()
                if (k.r != 0f) c.rotate(k.r, x0 + (k.x + Ink.captionWidth(k) / 2f) * w, y0 + (k.y + k.bottom) / 2f * w)
                var ty = y0 + k.y * w - words.ascent()
                for (s in k.text.split('\n')) { c.drawText(s, x0 + k.x * w, ty, words); ty += k.size * w * 1.35f }
                c.restore()
            }
            y += h + 12f
        }

        /** A photo at about [px] wide (at most 2048), kept until its page is done. */
        private fun photo(a: Attachment, px: Int): Bitmap? = try {
            val want = px.coerceIn(64, 2048)
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(Media.file(ctx, a.file))) { dec, info, _ ->
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (info.size.width > want) dec.setTargetSize(want, (info.size.height * want.toFloat() / info.size.width).toInt().coerceAtLeast(1))
            }.also { bitmaps.add(it) }
        } catch (e: Exception) { null }
    }
}

/**
 * A note's Send: a small menu of how it goes to another app. As words (its text, and its photos), as a
 * PDF (made on the phone, handed over once), or with its voice notes too. A locked note asks for your
 * fingerprint first. Nothing is sent by Notes itself: Android's share sheet hands it to the app you pick.
 */
object Send {
    /** Asks for the fingerprint if [n] is locked, then opens the menu over [screen] from [anchor]. */
    fun choose(host: MainActivity, screen: Screen, anchor: android.view.View, n: Note, save: ((pdf: Boolean) -> Unit)? = null) {
        if (Capsule.closed(n)) { host.note("Sealed until ${Capsule.day(n.opensAt)}"); return }
        if (n.locked) Locks.unlock(host, Locks.name(n)) { menu(host, screen, anchor, n, save) } else menu(host, screen, anchor, n, save)
    }

    /** With [save] (from inside the note), saving it as a file to a place you pick comes under the ways to send it. */
    fun menu(host: MainActivity, screen: Screen, anchor: android.view.View, n: Note, save: ((pdf: Boolean) -> Unit)? = null) {
        val rows = ArrayList<MenuPop.Row>()
        rows.add(MenuPop.Row("As words", Glyphs.G.TEXT, detail = if (n.images.isNotEmpty()) "with photos" else null) { words(host, n) })
        rows.add(MenuPop.Row("As a PDF", Glyphs.G.NOTE) { pdf(host, n) })
        if (n.voices.isNotEmpty()) rows.add(MenuPop.Row(if (n.voices.size == 1) "Words and voice note" else "Words and ${n.voices.size} voice notes", Glyphs.G.MIC) { words(host, n, voices = true) })
        if (save != null) {
            rows.add(MenuPop.Row("Save as a PDF", Glyphs.G.DOWNLOAD, gap = true) { save(true) })
            rows.add(MenuPop.Row("Save as Markdown", Glyphs.G.DOWNLOAD) { save(false) })
        }
        MenuPop(host, anchor, rows, { host.note(it) }).open(screen)
    }

    /** The note's words (and its photos); with [voices], its voice notes go too, as files. */
    fun words(host: MainActivity, n: Note, voices: Boolean = false) {
        val text = n.plain()
        val files = n.images + if (voices) n.voices else emptyList()
        val uris = files.map { Media.shareUri(it) }
        val i = when {
            uris.isEmpty() -> android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            uris.size == 1 -> android.content.Intent(android.content.Intent.ACTION_SEND).setType(Media.mime(files[0].file)).putExtra(android.content.Intent.EXTRA_STREAM, uris[0])
            else -> android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).setType(mimeOf(files.map { Media.mime(it.file) }))
                .putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList(uris))
        }
        hand(host, i, uris, text, n.title)
    }

    /** The note as a PDF, made in the background into Notes' cache and handed over through its own provider. */
    fun pdf(host: MainActivity, n: Note) {
        val copy = n.copy()
        val app = host.applicationContext
        host.note("Making the PDF…")
        Thread {
            val f = try {
                val dir = java.io.File(app.cacheDir, "send").also { it.mkdirs() }
                // Only the newest is kept.
                for (old in dir.listFiles() ?: emptyArray()) old.delete()
                val out = java.io.File(dir, Export.fileName(copy).replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "Note" } + ".pdf")
                out.outputStream().use { Export.pdf(app, copy, it) }
                out
            } catch (e: Exception) { null }
            host.runOnUiThread {
                if (f == null) { host.note("Couldn't make the PDF"); return@runOnUiThread }
                val uri = Media.sendUri(f.name)
                val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/pdf").putExtra(android.content.Intent.EXTRA_STREAM, uri)
                hand(host, i, listOf(uri), null, copy.title)
            }
        }.start()
    }

    private fun hand(host: MainActivity, i: android.content.Intent, uris: List<Uri>, text: String?, title: String) {
        if (!text.isNullOrBlank()) i.putExtra(android.content.Intent.EXTRA_TEXT, text)
        if (title.isNotBlank()) i.putExtra(android.content.Intent.EXTRA_SUBJECT, title)
        if (uris.isNotEmpty()) {
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri("", uris[0]).also { c -> for (u in uris.drop(1)) c.addItem(android.content.ClipData.Item(u)) }
        }
        host.launchOutside(android.content.Intent.createChooser(i, null))
    }

    /** One type for several files: any image for photos only, anything at all otherwise. */
    fun mimeOf(types: List<String>): String {
        val tops = types.map { it.substringBefore('/') }.toSet()
        return if (tops.size == 1) tops.first() + "/*" else "*/*"
    }
}
