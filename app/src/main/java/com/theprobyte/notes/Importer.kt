package com.theprobyte.notes

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream

/**
 * Bringing your Google Keep notes in, from a Google Takeout download (the .zip, as it comes): every
 * note with its text or checklist, colour, labels, pin, archive and trash, its times, and its photos
 * and voice recordings. Nothing is sent anywhere; the zip is read on the phone.
 */
object KeepImport {
    class Result(val notes: List<Note>, val skipped: Int)

    /** One of Takeout's Keep notes (its .json), as a note here; [files] maps its attachment paths to what was stored. */
    fun parse(o: JSONObject, files: Map<String, Attachment> = emptyMap()): Note? {
        if (!o.has("textContent") && !o.has("listContent") && !o.has("title")) return null
        val created = (o.optLong("createdTimestampUsec") / 1000).takeIf { it > 0 } ?: System.currentTimeMillis()
        val edited = (o.optLong("userEditedTimestampUsec") / 1000).takeIf { it > 0 } ?: created
        val n = Note(created = created, edited = edited)
        n.title = o.optString("title")
        val list = o.optJSONArray("listContent")
        if (list != null) {
            val b = Block.list(emptyList())
            for (i in 0 until list.length()) {
                val j = list.getJSONObject(i)
                b.items.add(Item(text = j.optString("text"), checked = j.optBoolean("isChecked")))
            }
            n.blocks = arrayListOf(b)
        } else {
            n.blocks = arrayListOf(Block.text(o.optString("textContent")))
        }
        n.color = NoteColor.fromKeep(o.optString("color"))
        n.pinned = o.optBoolean("isPinned")
        n.archived = o.optBoolean("isArchived")
        if (o.optBoolean("isTrashed")) n.trashed = System.currentTimeMillis()
        o.optJSONArray("labels")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).optString("name").takeIf { it.isNotBlank() }?.let { n.labels.add(it) } }
        o.optJSONArray("attachments")?.let { a ->
            for (i in 0 until a.length()) {
                val path = a.getJSONObject(i).optString("filePath")
                files[path]?.let { n.attachments.add(it) }
            }
        }
        n.tidyPics()
        // Links Keep found in the note are already in its text; nothing else to bring.
        return if (n.isEmpty) null else n
    }

    /** Reads the Takeout zip at [uri] (on a background thread). Notes already brought in before are skipped. */
    fun read(ctx: Context, uri: Uri): Result {
        // First pass: the notes' json and which files they need; second: the files themselves.
        val jsons = ArrayList<JSONObject>()
        val wanted = HashSet<String>()
        ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val name = e.name
                    if (!e.isDirectory && name.contains("Keep/") && name.endsWith(".json")) {
                        try {
                            val o = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                            jsons.add(o)
                            o.optJSONArray("attachments")?.let { a -> for (i in 0 until a.length()) wanted.add(a.getJSONObject(i).optString("filePath")) }
                        } catch (x: Exception) { }
                    }
                }
            }
        } ?: throw IllegalStateException("unreadable")
        val files = HashMap<String, Attachment>()
        if (wanted.isNotEmpty()) ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val short = e.name.substringAfterLast('/')
                    if (e.isDirectory || short !in wanted) continue
                    try {
                        val bytes = z.readBytes()
                        val lower = short.lowercase()
                        files[short] = if (lower.endsWith(".3gp") || lower.endsWith(".m4a") || lower.endsWith(".amr") || lower.endsWith(".mp3") || lower.endsWith(".aac")) {
                            val ext = lower.substringAfterLast('.')
                            val keep = newId() + "." + ext
                            File(Store.media(ctx), keep).writeBytes(bytes)
                            Attachment(kind = Attachment.AUDIO, file = keep, ms = audioMs(Media.file(ctx, keep)), wave = FloatArray(0))
                        } else Media.readImage(ctx, ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
                    } catch (x: Exception) { }
                }
            }
        }
        // Skips notes brought in before (same title, text and creation time).
        val seen = Store.all().map { fingerprint(it) }.toHashSet()
        val out = ArrayList<Note>()
        var skipped = 0
        for (o in jsons) {
            val n = parse(o, files) ?: continue
            if (fingerprint(n) in seen) { skipped++; continue }
            out.add(n)
        }
        return Result(out, skipped)
    }

    private fun fingerprint(n: Note) = "${n.created / 1000}|${n.title}|${n.text.take(200)}|${n.allItems.joinToString { it.text }.take(200)}"

    fun audioMs(f: File): Long = try {
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(f.absolutePath)
        val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        r.release()
        ms
    } catch (e: Exception) { 0L }
}

/**
 * Markdown (and plain text) brought in as notes: the inverse of [Export.markdown]. A `# ` line at the
 * top is the title (otherwise the file's name is); `##` and `###` become headings, `- [ ]` and `- [x]`
 * a checklist (and `- `, `* `, `1. ` items in one), `>` a quote, `---` a divider, `**bold**` and
 * `*italic*` stay so, and `![photo](path)` lines photos (voice notes too, as Notes' own folder export
 * links them) if the files are found beside it. Plain Kotlin, so it's tested off the phone.
 */
object MarkdownImport {
    /** A piece of the note being read. */
    sealed class Part {
        class Text(val style: Int, val text: String, val spans: List<Span>) : Part()
        class Items(val items: List<Item>) : Part()
        object Rule : Part()
        /** Photos, by the path they're linked with, and each link as written (kept as words if it can't be found). */
        class Photos(val paths: List<String>, val links: List<String>) : Part()
        class Voice(val path: String, val line: String, var said: String = "") : Part()
    }

    class Draft(val title: String, val parts: List<Part>)

    private val HEADING = Regex("^(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val RULE = Regex("^\\s{0,3}(([-*_])\\s*){3,}$")
    private val TASK = Regex("^(\\s*)[-*+]\\s+\\[([ xX])]\\s?(.*)$")
    private val BULLET = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
    private val QUOTE = Regex("^\\s{0,3}>\\s?(.*)$")
    private val IMAGE = Regex("!\\[([^\\]]*)]\\(\\s*<?([^)>\\s]+)>?(?:\\s+\"[^\"]*\")?\\s*\\)")
    private val IMAGES_LINE = Regex("^\\s*(!\\[[^\\]]*]\\([^)]*\\)\\s*)+$")
    private val AUDIO = Regex("^\\s*\\[([^\\]]*)]\\(\\s*<?([^)>\\s]+\\.(?:m4a|mp3|aac|3gp|amr|ogg|opus|wav))>?\\s*\\)\\s*$", RegexOption.IGNORE_CASE)
    private val SAID = Regex("^\\*Voice note:\\*\\s*(.*)$")
    private val FENCE = Regex("^\\s{0,3}(```|~~~)")

    /** Plain text: the file's name as the title, all its words as they are. */
    fun plainText(text: String, name: String): Draft {
        val body = text.replace("\r\n", "\n").replace('\r', '\n').trim('\n')
        return Draft(name, if (body.isBlank()) emptyList() else listOf(Part.Text(Block.PLAIN, body, emptyList())))
    }

    /** Reads [text] (Markdown); [name] is the title if the text has none of its own. */
    fun parse(text: String, name: String): Draft {
        var lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        lines = frontMatterOff(lines)
        // A single "# " line at the top is the title; then "##" is a heading and "###" a smaller one.
        val first = lines.indexOfFirst { it.isNotBlank() }
        var title = name
        var shift = 0
        if (first >= 0) {
            val m = HEADING.find(lines[first])
            if (m != null && m.groupValues[1].length == 1 && topHeadings(lines) == 1) {
                title = m.groupValues[2].trim()
                shift = 1
                lines = lines.toMutableList().also { it.removeAt(first) }
            }
        }
        val parts = ArrayList<Part>()
        val text = ArrayList<String>()
        val quote = ArrayList<String>()
        val items = ArrayList<Item>()
        var listGap = false
        var fence = false
        var lastVoice: Part.Voice? = null

        fun flushText() {
            while (text.isNotEmpty() && text.first().isBlank()) text.removeAt(0)
            while (text.isNotEmpty() && text.last().isBlank()) text.removeAt(text.size - 1)
            if (text.isNotEmpty()) { val (t, s) = inlineLines(text); parts.add(Part.Text(Block.PLAIN, t, s)) }
            text.clear()
        }
        fun flushQuote() {
            while (quote.isNotEmpty() && quote.last().isBlank()) quote.removeAt(quote.size - 1)
            if (quote.isNotEmpty()) { val (t, s) = inlineLines(quote); parts.add(Part.Text(Block.QUOTE, t, s)) }
            quote.clear()
        }
        fun flushList() {
            if (items.isNotEmpty()) parts.add(Part.Items(ArrayList(items)))
            items.clear()
            listGap = false
        }
        fun flushAll() { flushText(); flushQuote(); flushList() }

        for (raw in lines) {
            if (fence) {
                if (FENCE.containsMatchIn(raw)) { fence = false; continue }
                text.add(raw)
                continue
            }
            if (FENCE.containsMatchIn(raw)) { flushQuote(); flushList(); fence = true; continue }
            val line = raw.trimEnd()
            if (line.isBlank()) {
                if (items.isNotEmpty()) listGap = true
                else if (quote.isNotEmpty()) flushQuote()
                else text.add("")
                continue
            }
            // A voice note's words, said just under it.
            val said = SAID.find(line)
            val voice = lastVoice
            lastVoice = null
            if (said != null && voice != null) { voice.said = unescape(said.groupValues[1].trim()); continue }
            val task = TASK.find(line)
            val bullet = if (task == null) BULLET.find(line) else null
            if (task != null || bullet != null) {
                flushText(); flushQuote()
                val lead = (task ?: bullet)!!.groupValues[1].replace("\t", "    ").length
                val words = if (task != null) task.groupValues[3] else bullet!!.groupValues[3]
                items.add(Item(text = inlineLines(listOf(words)).first, checked = task != null && task.groupValues[2] != " ", indent = if (lead >= 2) 1 else 0))
                listGap = false
                continue
            }
            if (items.isNotEmpty()) {
                // A line indented under an item carries on its words.
                if (!listGap && raw.startsWith("  ")) {
                    val last = items.last()
                    last.text = last.text + " " + inlineLines(listOf(line.trim())).first
                    continue
                }
                flushList()
            }
            if (RULE.matches(line) || line.trim() == "———") { flushAll(); parts.add(Part.Rule); continue }
            val h = HEADING.find(line)
            if (h != null) {
                flushAll()
                val level = h.groupValues[1].length - shift
                val (t, s) = inlineLines(listOf(h.groupValues[2]))
                parts.add(Part.Text(if (level <= 1) Block.H1 else Block.H2, t, s))
                continue
            }
            val q = QUOTE.find(line)
            if (q != null) { flushText(); flushList(); quote.add(q.groupValues[1]); continue }
            if (quote.isNotEmpty()) flushQuote()
            if (IMAGES_LINE.matches(line)) {
                flushText()
                val found = IMAGE.findAll(line).toList()
                val paths = found.map { it.groupValues[2] }
                val links = found.map { it.value }
                val prev = parts.lastOrNull()
                if (prev is Part.Photos) parts[parts.size - 1] = Part.Photos(prev.paths + paths, prev.links + links)
                else parts.add(Part.Photos(paths, links))
                continue
            }
            val audio = AUDIO.find(line)
            if (audio != null) {
                flushText()
                val v = Part.Voice(audio.groupValues[2], line)
                parts.add(v)
                lastVoice = v
                continue
            }
            text.add(line.removeSuffix("\\"))
        }
        flushAll()
        return Draft(title, parts)
    }

    /** How many "# " lines there are (outside code). */
    private fun topHeadings(lines: List<String>): Int {
        var fence = false
        var n = 0
        for (l in lines) {
            if (FENCE.containsMatchIn(l)) { fence = !fence; continue }
            if (!fence && HEADING.find(l)?.groupValues?.get(1)?.length == 1) n++
        }
        return n
    }

    /** "---" at the very top, some "key: value" lines, "---": a header other apps write. It's left out. */
    private fun frontMatterOff(lines: List<String>): List<String> {
        if (lines.isEmpty() || lines[0].trim() != "---") return lines
        val end = (1 until minOf(lines.size, 40)).firstOrNull { lines[it].trim() == "---" } ?: return lines
        if ((1 until end).any { lines[it].isNotBlank() && !lines[it].contains(':') && !lines[it].trimStart().startsWith("-") }) return lines
        return lines.drop(end + 1)
    }

    /** Lines of words: their marks taken out as bold and italic spans, joined by newlines. */
    fun inlineLines(lines: List<String>): Pair<String, List<Span>> {
        val sb = StringBuilder()
        val spans = ArrayList<Span>()
        for ((i, l) in lines.withIndex()) {
            if (i > 0) sb.append('\n')
            val (t, s) = inline(l.trimEnd())
            for (x in s) spans.add(Span(x.start + sb.length, x.end + sb.length, x.kind))
            sb.append(t)
        }
        return sb.toString() to spans
    }

    /** One line's words, with `**bold**`, `__bold__`, `*italic*`, `_italic_` made into spans, escapes undone and links kept as words. */
    fun inline(s: String): Pair<String, List<Span>> {
        val out = StringBuilder()
        val spans = ArrayList<Span>()
        val open = HashMap<String, Int>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] in "\\`*_{}[]()#+-.!>~|") { out.append(s[i + 1]); i += 2; continue }
            // A link: its words, and the address if they aren't it.
            if (c == '[') {
                val close = s.indexOf("](", i)
                val end = if (close > i) s.indexOf(')', close) else -1
                if (close > i && end > close) {
                    val words = s.substring(i + 1, close)
                    val url = s.substring(close + 2, end).trim()
                    out.append(if (words.isBlank() || words == url) url else "$words ($url)")
                    i = end + 1
                    continue
                }
            }
            if (c == '*' || c == '_') {
                var n = 1
                while (i + n < s.length && s[i + n] == c && n < 3) n++
                val mark = c.toString().repeat(n)
                val before = if (i > 0) s[i - 1] else ' '
                val after = if (i + n < s.length) s[i + n] else ' '
                // Underscores inside a word (snake_case) are only underscores.
                val inWord = c == '_' && before.isLetterOrDigit() && after.isLetterOrDigit()
                val at = open[mark]
                if (!inWord && at != null && !before.isWhitespace()) {
                    open.remove(mark)
                    if (n >= 2) spans.add(Span(at, out.length, Span.BOLD))
                    if (n != 2) spans.add(Span(at, out.length, Span.ITALIC))
                    i += n
                    continue
                }
                if (!inWord && at == null && !after.isWhitespace() && s.indexOf(mark, i + n) > i + n) {
                    open[mark] = out.length
                    i += n
                    continue
                }
                out.append(mark)
                i += n
                continue
            }
            out.append(c)
            i++
        }
        return out.toString() to spans.filter { it.end > it.start }
    }

    private fun unescape(s: String) = inline(s).first

    /**
     * The note a [Draft] makes. [resolve] finds a photo or voice note by the path it was linked with
     * (null if it isn't there: the line stays as words, so nothing is lost).
     */
    fun build(d: Draft, resolve: (String) -> Attachment?): Note {
        val n = Note(title = d.title)
        n.blocks = ArrayList()
        for (p in d.parts) when (p) {
            is Part.Text -> n.blocks.add(Block.text(p.text, p.spans).also { it.style = p.style })
            is Part.Items -> n.blocks.add(Block.list(p.items))
            is Part.Rule -> n.blocks.add(Block.rule())
            is Part.Photos -> {
                val got = p.paths.map { path -> resolve(path)?.takeIf { it.kind == Attachment.IMAGE } }
                if (got.any { it != null }) {
                    val c = Block.canvas(0f)
                    for (a in got) if (a != null) { n.attachments.add(a); Arrange.place(c, a, n) }
                    n.blocks.add(c)
                }
                val lost = p.links.filterIndexed { i, _ -> got[i] == null }
                if (lost.isNotEmpty()) n.blocks.add(Block.text(lost.joinToString("\n")))
            }
            is Part.Voice -> {
                val a = resolve(p.path)?.takeIf { it.kind == Attachment.AUDIO }
                if (a != null) { a.transcript = p.said; n.attachments.add(a) }
                else n.blocks.add(Block.text(if (p.said.isNotEmpty()) "Voice note: ${p.said}" else p.line))
            }
        }
        if (n.blocks.isEmpty()) n.blocks.add(Block.text())
        return n
    }

    /** What makes two notes the same import (brought in twice, it's skipped). */
    fun fingerprint(n: Note) = "${n.title.trim()}|${n.text.trim().take(200)}|${n.allItems.joinToString { it.text }.take(200)}"

    /** The title a file's name gives: its name without the extension. */
    fun titleOf(fileName: String): String = fileName.substringAfterLast('/').let { if (it.contains('.')) it.substringBeforeLast('.') else it }.trim()

    fun isMarkdown(name: String) = name.lowercase().let { it.endsWith(".md") || it.endsWith(".markdown") || it.endsWith(".mdown") }
    fun isText(name: String) = name.lowercase().endsWith(".txt")
}

/**
 * Settings › Import › Markdown or text files: files you pick (or every one in a folder you pick) read
 * on the phone and made into notes with [MarkdownImport]. From a folder, the photos and voice notes they
 * link to come too. Notes brought in before are skipped.
 */
object MarkdownFiles {
    class Result(val notes: List<Note>, val skipped: Int, val unreadable: Int)

    private const val MAX = 4 * 1024 * 1024

    /** Files picked one by one (their photos can't be reached: only the files themselves were handed over). Background thread. */
    fun read(ctx: Context, uris: List<Uri>): Result {
        val got = ArrayList<Note>()
        var bad = 0
        for (u in uris) {
            val name = displayName(ctx, u) ?: "Note"
            val text = try { readText(ctx, u) } catch (e: Exception) { null }
            if (text == null) { bad++; continue }
            note(text, name, System.currentTimeMillis()) { null }?.let { got.add(it) }
        }
        return dedupe(got, bad)
    }

    /** Every Markdown and text file in the folder [tree], with what they link to from beside them. Background thread. */
    fun readFolder(ctx: Context, tree: Uri): Result {
        val root = Docs.root(tree)
        val got = ArrayList<Note>()
        var bad = 0
        val found = HashMap<String, Attachment?>()
        for (d in Docs.list(ctx, tree, root)) {
            if (d.dir || !(MarkdownImport.isMarkdown(d.name) || MarkdownImport.isText(d.name))) continue
            val text = try { readText(ctx, d.uri) } catch (e: Exception) { null }
            if (text == null) { bad++; continue }
            val at = if (d.modified > 0) d.modified else System.currentTimeMillis()
            note(text, d.name, at) { path ->
                val clean = try { java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") } catch (e: Exception) { path }
                if (clean.contains("://")) return@note null
                // The same photo linked twice is copied in once; each note gets its own attachment of it.
                val a = found.getOrPut(clean) { try { Docs.walk(ctx, tree, root, clean)?.let { copyIn(ctx, it) } } catch (e: Exception) { null } }
                a?.let { Attachment(kind = it.kind, file = it.file, w = it.w, h = it.h, ms = it.ms) }
            }?.let { got.add(it) }
        }
        return dedupe(got, bad)
    }

    private fun note(text: String, name: String, at: Long, resolve: (String) -> Attachment?): Note? {
        val title = MarkdownImport.titleOf(name)
        val d = if (MarkdownImport.isText(name)) MarkdownImport.plainText(text, title) else MarkdownImport.parse(text, title)
        val n = MarkdownImport.build(d, resolve)
        n.created = at
        n.edited = at
        return if (n.isEmpty) null else n
    }

    private fun dedupe(got: List<Note>, bad: Int): Result {
        val seen = Store.all().map { MarkdownImport.fingerprint(it) }.toHashSet()
        val out = ArrayList<Note>()
        var skipped = 0
        for (n in got) if (seen.add(MarkdownImport.fingerprint(n))) out.add(n) else skipped++
        return Result(out, skipped, bad)
    }

    private fun readText(ctx: Context, u: Uri): String {
        ctx.contentResolver.openInputStream(u)?.use { i ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val k = i.read(buf)
                if (k < 0) break
                out.write(buf, 0, k)
                if (out.size() > MAX) throw IllegalStateException("too big")
            }
            return out.toString("UTF-8").removePrefix("\uFEFF")
        }
        throw IllegalStateException("unreadable")
    }

    private fun displayName(ctx: Context, u: Uri): String? = try {
        ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) { null }

    /** A photo or voice note from the folder, copied into Notes' own storage. */
    private fun copyIn(ctx: Context, d: Docs.Doc): Attachment? {
        if (d.dir) return null
        val lower = d.name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        return when {
            ext in setOf("m4a", "mp3", "aac", "3gp", "amr", "ogg", "opus", "wav") -> {
                val keep = newId() + "." + ext
                val f = Media.file(ctx, keep)
                ctx.contentResolver.openInputStream(d.uri)?.use { i -> f.outputStream().use { i.copyTo(it) } } ?: return null
                Attachment(kind = Attachment.AUDIO, file = keep, ms = KeepImport.audioMs(f), wave = FloatArray(0))
            }
            // A GIF keeps moving: copied as it is.
            ext == "gif" -> {
                val keep = newId() + ".gif"
                val f = Media.file(ctx, keep)
                ctx.contentResolver.openInputStream(d.uri)?.use { i -> f.outputStream().use { i.copyTo(it) } } ?: return null
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
                Attachment(kind = Attachment.IMAGE, file = keep, w = o.outWidth.coerceAtLeast(0), h = o.outHeight.coerceAtLeast(0))
            }
            ext in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp") ->
                Media.readImage(ctx, ImageDecoder.createSource(ctx.contentResolver, d.uri))
            else -> null
        }
    }
}
