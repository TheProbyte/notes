package com.theprobyte.notes

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A PDF's pages made back into a note: lines that only broke because the page ran out of width join up
 * again, empty lines between paragraphs stay, bulleted lines become a list, big or centred bold lines
 * become headings, bold, italic, highlighted, underlined and struck-through words keep their look, and
 * photos sit where they were among the words. A Samsung Notes file's name gives the title and the date,
 * and its page colour the note's colour. A page with no words (a scan) or with drawing on it comes as a
 * picture of the page, so nothing is lost.
 */
object PdfNotes {
    sealed class Src {
        class Picture(val img: Pdf.Image) : Src()
        /** The whole page, drawn as a picture. */
        class Shot(val page: Int) : Src()
    }

    class Placed(val src: Src, val x: Float, val y: Float, val w: Float)

    sealed class Part {
        class Words(val text: String, val spans: List<Span>, val style: Int) : Part()
        class Items(val items: List<Item>) : Part()
        class Pics(val pics: List<Placed>) : Part()
    }

    class Result(val title: String, val created: Long, val parts: List<Part>, val color: Int)

    private class Line(val page: Int, val y: Float, val size: Float) {
        val sb = StringBuilder()
        val xs = ArrayList<Float>()
        val bold = ArrayList<Boolean>()
        val italic = ArrayList<Boolean>()
        var end = 0f
        var hi = BooleanArray(0)
        var under = BooleanArray(0)
        var strike = BooleanArray(0)
        var bullet = false
        var checked = false
        var heading = Block.PLAIN
        val x0 get() = xs.firstOrNull() ?: end
        val text get() = sb.toString()
        /** Where the first word stops (where a line that only wrapped would have had to fit it). */
        fun firstWordEnd(): Float {
            val k = sb.indexOf(' ')
            return if (k > 0) xs[k] else end
        }
    }

    private class Flow(val top: Float, val line: Line?, val pic: Placed?, val page: Int, val pw: Float)

    private val STAMP = Regex("^(.*?)_(\\d{6})_(\\d{6})$")

    /** The title and date a file's name gives ("Groceries_230904_231041.pdf": Samsung Notes' name for a note saved on 4 September 2023). */
    fun nameOf(file: String, fallback: Long): Pair<String, Long> {
        val base = file.substringAfterLast('/').let { if (it.lowercase().endsWith(".pdf")) it.dropLast(4) else it }.trim()
        val m = STAMP.find(base) ?: return base.replace('_', ' ').trim() to fallback
        val (t, d, h) = m.destructured
        val c = java.util.Calendar.getInstance()
        c.set(2000 + d.substring(0, 2).toInt(), d.substring(2, 4).toInt() - 1, d.substring(4, 6).toInt(),
            h.substring(0, 2).toInt(), h.substring(2, 4).toInt(), h.substring(4, 6).toInt())
        c.set(java.util.Calendar.MILLISECOND, 0)
        val at = c.timeInMillis
        val ok = d.substring(2, 4).toInt() in 1..12 && d.substring(4, 6).toInt() in 1..31 && at <= System.currentTimeMillis() + 86_400_000L
        return t.replace('_', ' ').trim() to (if (ok) at else fallback)
    }

    fun build(doc: Pdf.Doc, fileName: String, fallback: Long, pageColor: (Pdf.Image) -> Int?): Result {
        val (title, created) = nameOf(fileName, fallback)
        val pages = doc.pages
        // The page colour: Samsung's background picture, or a box under the whole page.
        var color = 0
        val flows = ArrayList<Flow>()
        val allLines = ArrayList<Line>()
        var offset = 0f
        var skipNext: Pdf.Image? = null
        for ((pi, p) in pages.withIndex()) {
            val area = p.w * p.h
            val runs = p.runs.filter { it.y > -it.size * 0.3f && it.y < p.h + it.size * 0.3f && it.text.isNotBlank() || (it.text.isBlank() && it.y in 0f..p.h) }
            val hasWords = runs.any { it.text.isNotBlank() }
            var bg = 0
            for (im in p.images) if (im.background || (hasWords && !im.broken && im.w * im.h >= 0.85f * area)) { if (bg == 0) bg = pageColor(im) ?: 0 }
            val bigBoxes = p.boxes.filter { (it.x1 - it.x0) >= 0.5f * p.w && (it.y1 - it.y0) >= 0.3f * p.h }
            if (bg == 0) bigBoxes.firstOrNull()?.let { bg = it.color }
            if (color == 0 && bg != 0) color = bg
            val lines = lines(runs, pi)
            marks(lines, p, bg)
            allLines.addAll(lines)
            for (l in lines) flows.add(Flow(offset + (p.h - l.y - l.size), l, null, pi, p.w))
            // Photos (not the background, not Samsung's broken bullets, not ones past the page).
            for (im in p.images) {
                if (im.broken || im.background || im.stream == null) continue
                if (hasWords && im.w * im.h >= 0.85f * area) continue
                if (im.w < 16f || im.h < 16f) continue
                if (im.y1 < 0f || im.y0 > p.h || im.x1 < 0f || im.x0 > p.w) continue
                val skip = skipNext
                if (skip != null && im.y1 > p.h + 1f && abs(im.x0 - skip.x0) < 2f && abs(im.w - skip.w) < 2f) { skipNext = null; continue }
                // A photo cut by the page's end goes on over the next page: it's the same photo there.
                if (im.y0 < -1f) skipNext = im
                val top = offset + (p.h - minOf(im.y1, p.h))
                flows.add(Flow(top, null, Placed(Src.Picture(im), (im.x0 / p.w).coerceIn(0f, 1f), 0f, (im.w / p.w).coerceIn(0.05f, 1f)), pi, p.w))
            }
            // Drawing or handwriting (or a page with nothing readable): a picture of the page, after what's on it.
            val pics = flows.count { it.page == pi && it.pic != null }
            val drawn = p.images.any { !it.background && !it.broken && it.stream != null && it.w >= 16f && it.h >= 16f }
            if (p.strokes >= 12 || (!hasWords && pics == 0 && (drawn || p.strokes > 0))) {
                flows.add(Flow(offset + p.h - 0.5f, null, Placed(Src.Shot(pi), 0f, 0f, 1f), pi, p.w))
            }
            offset += p.h
        }
        flows.sortBy { it.top }
        val body = bodySize(allLines)
        val ratio = pitch(allLines)
        val right = HashMap<Int, Float>()
        for ((pi, p) in pages.withIndex()) {
            val ls = allLines.filter { it.page == pi && !it.bullet }
            val left = ls.minOfOrNull { it.x0 } ?: 0f
            right[pi] = maxOf(p.w - left, ls.maxOfOrNull { it.end } ?: 0f)
        }
        for ((pi, p) in pages.withIndex()) for (l in allLines) if (l.page == pi) heading(l, body, p.w, allLines.filter { it.page == pi && !it.bullet }.minOfOrNull { it.x0 } ?: 0f)
        return Result(title, created, parts(flows, ratio, right), color)
    }

    /** The runs of a page as lines, top to bottom, each run in order across. */
    private fun lines(all: List<Pdf.Run>, page: Int): List<Line> {
        // The same words drawn twice in the same place (a shadow, a fake bold) are one.
        val runs = ArrayList<Pdf.Run>()
        for (r in all) if (runs.none { o -> o.text == r.text && abs(o.x - r.x) < 0.3f * r.size && abs(o.y - r.y) < 0.3f * r.size }) runs.add(r)
        val sorted = runs.sortedWith(compareBy({ -it.y }, { it.x }))
        val groups = ArrayList<ArrayList<Pdf.Run>>()
        for (r in sorted) {
            val g = groups.lastOrNull()
            val y = g?.first()?.y
            if (g != null && y != null && abs(y - r.y) < 0.4f * minOf(r.size, g.first().size)) g.add(r) else groups.add(arrayListOf(r))
        }
        val out = ArrayList<Line>()
        for (g in groups) {
            g.sortBy { it.x }
            val size = g.filter { it.text.isNotBlank() }.maxOfOrNull { it.size } ?: continue
            val l = Line(page, g.first().y, size)
            for (r in g) {
                if (l.sb.isNotEmpty()) {
                    val gap = r.x - l.end
                    val joined = l.sb.last().isWhitespace() || r.text.first().isWhitespace()
                    if (!joined && gap > 0.18f * size) { l.sb.append(' '); l.xs.add(l.end); l.bold.add(false); l.italic.add(false) }
                    if (gap > 4f * size && !joined) { l.sb.append(' '); l.xs.add(l.end); l.bold.add(false); l.italic.add(false) }
                }
                for ((i, ch) in r.text.withIndex()) {
                    l.sb.append(if (ch == ' ' || ch == '\t') ' ' else ch)
                    l.xs.add(r.xs[i]); l.bold.add(r.bold); l.italic.add(r.italic)
                }
                l.end = maxOf(l.end, r.end)
            }
            // No spaces at either end.
            while (l.sb.isNotEmpty() && l.sb.last().isWhitespace()) { val k = l.sb.length - 1; l.end = l.xs[k]; l.sb.setLength(k); l.xs.removeAt(k); l.bold.removeAt(k); l.italic.removeAt(k) }
            while (l.sb.isNotEmpty() && l.sb.first().isWhitespace()) { l.sb.deleteCharAt(0); l.xs.removeAt(0); l.bold.removeAt(0); l.italic.removeAt(0) }
            if (l.sb.isEmpty()) continue
            // Bullets and boxes written as letters.
            val t = l.text
            val mark = Regex("^([•●◦○▪■▫□·\\-–*✓✔☐☑☒])\\s+").find(t)
            if (mark != null && t.length > mark.value.length) {
                l.bullet = true
                l.checked = mark.groupValues[1] in setOf("☑", "☒", "✓", "✔")
                val k = mark.value.length
                l.sb.delete(0, k); repeat(k) { l.xs.removeAt(0); l.bold.removeAt(0); l.italic.removeAt(0) }
            }
            out.add(l)
        }
        return out
    }

    /** Highlights, underlines and strike-throughs from the page's boxes; bullets drawn as small pictures (or boxes) at a line's start. */
    private fun marks(lines: List<Line>, p: Pdf.Page, bg: Int) {
        val boxes = p.boxes.filter { !((it.x1 - it.x0) >= 0.5f * p.w && (it.y1 - it.y0) >= 0.3f * p.h) }
        val paper = if (bg != 0) bg else 0xFFFFFFFF.toInt()
        for (l in lines) {
            val n = l.sb.length
            l.hi = BooleanArray(n); l.under = BooleanArray(n); l.strike = BooleanArray(n)
            val s = l.size
            for (b in boxes) {
                val h = b.y1 - b.y0
                for (i in 0 until n) {
                    val a = l.xs[i]
                    val z = if (i + 1 < n) l.xs[i + 1] else l.end
                    val mid = (a + z) / 2f
                    if (mid < b.x0 || mid > b.x1) continue
                    when {
                        h >= 0.5f * s && h <= 2.6f * s && b.y0 <= l.y + 0.3f * s && b.y1 >= l.y + 0.5f * s && near(b.color, paper) > 40 -> l.hi[i] = true
                        h <= maxOf(0.16f * s, 2.5f) && b.y1 <= l.y + 0.12f * s && b.y1 >= l.y - 0.45f * s -> l.under[i] = true
                        h <= maxOf(0.16f * s, 2.5f) && (b.y0 + b.y1) / 2f in (l.y + 0.18f * s)..(l.y + 0.5f * s) -> l.strike[i] = true
                    }
                }
            }
            // A white highlight on a white page is no highlight; spaces at a highlight's ends aren't either.
            if (l.bullet) continue
            val x0 = l.x0
            val dot = p.images.any { im -> !im.background && im.w <= 0.9f * s && im.h <= 0.9f * s && im.x1 <= x0 + 0.2f * s && im.x0 >= x0 - 3.5f * s &&
                (im.y0 + im.y1) / 2f in (l.y - 0.3f * s)..(l.y + 1.0f * s) } ||
                boxes.any { b -> (b.x1 - b.x0) in (0.08f * s)..(0.6f * s) && (b.y1 - b.y0) in (0.08f * s)..(0.6f * s) && b.x1 <= x0 && b.x0 >= x0 - 3f * s &&
                    (b.y0 + b.y1) / 2f in (l.y - 0.1f * s)..(l.y + 0.8f * s) }
            if (dot) l.bullet = true
        }
    }

    private fun near(a: Int, b: Int): Int = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) + abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) + abs((a and 0xFF) - (b and 0xFF))

    /** The size most of the words are in. */
    private fun bodySize(lines: List<Line>): Float {
        val count = HashMap<Int, Int>()
        for (l in lines) { val k = (l.size * 2).roundToInt(); count[k] = (count[k] ?: 0) + l.sb.length }
        return (count.maxByOrNull { it.value }?.key ?: 24) / 2f
    }

    /** How far apart lines are, as parts of their size (from lines one under another). */
    private fun pitch(lines: List<Line>): Float {
        val r = ArrayList<Float>()
        for (i in 1 until lines.size) {
            val a = lines[i - 1]; val b = lines[i]
            if (a.page != b.page || abs(a.size - b.size) > 0.5f) continue
            val k = (a.y - b.y) / a.size
            if (k in 0.95f..1.9f) r.add(k)
        }
        if (r.isEmpty()) return 1.3f
        r.sort()
        return r[r.size / 4]
    }

    private fun heading(l: Line, body: Float, pageW: Float, left: Float) {
        if (l.bullet) return
        val t = l.text
        if (t.length > 90) return
        l.heading = when {
            l.size >= body * 1.45f -> Block.H1
            l.size >= body * 1.12f -> Block.H2
            else -> {
                val allBold = l.bold.withIndex().all { (i, b) -> b || l.sb[i].isWhitespace() }
                val mid = (l.x0 + l.end) / 2f
                val centred = abs(mid - pageW / 2f) < 0.05f * pageW && l.x0 > left + l.size
                if (allBold && centred && !t.endsWith(".")) Block.H2 else Block.PLAIN
            }
        }
    }

    private fun parts(flows: List<Flow>, ratio: Float, right: Map<Int, Float>): List<Part> {
        val out = ArrayList<Part>()
        val sb = StringBuilder()
        val fmt = ArrayList<IntArray>() // bold, italic, highlight, underline, strike for each letter
        val items = ArrayList<Item>()
        var pics = ArrayList<Placed>()
        var picTop = 0f
        var prev: Line? = null
        var prevPicBottom = -1f

        fun flushWords() {
            // No empty lines at the start or end.
            var a = 0; var z = sb.length
            while (a < z && sb[a] == '\n') a++
            while (z > a && sb[z - 1] == '\n') z--
            if (a < z) {
                val text = sb.substring(a, z)
                val spans = ArrayList<Span>()
                for ((k, kind) in listOf(Span.BOLD, Span.ITALIC, Span.HIGHLIGHT, Span.UNDERLINE, Span.STRIKE).withIndex()) {
                    var s = -1
                    for (i in a..z) {
                        val on = i < z && fmt[i][k] == 1 && !(sb[i] == '\n')
                        if (on && s < 0) s = i
                        if (!on && s >= 0) {
                            var e = i
                            var st = s
                            while (e > st && sb[e - 1] == ' ') e--
                            while (st < e && sb[st] == ' ') st++
                            if (e > st) spans.add(Span(st - a, e - a, kind))
                            s = -1
                        }
                    }
                }
                out.add(Part.Words(text, spans, Block.PLAIN))
            }
            sb.setLength(0); fmt.clear()
        }
        fun flushItems() { if (items.isNotEmpty()) { out.add(Part.Items(ArrayList(items))); items.clear() } }
        fun flushPics() { if (pics.isNotEmpty()) { out.add(Part.Pics(pics)); pics = ArrayList() } }
        fun append(l: Line) {
            for (i in 0 until l.sb.length) {
                sb.append(l.sb[i])
                fmt.add(intArrayOf(if (l.bold[i]) 1 else 0, if (l.italic[i]) 1 else 0, if (l.hi[i]) 1 else 0, if (l.under[i]) 1 else 0, if (l.strike[i]) 1 else 0))
            }
        }
        fun gap(c: Char) { sb.append(c); fmt.add(IntArray(5)) }

        for (f in flows) {
            val pic = f.pic
            if (pic != null) {
                flushWords(); flushItems()
                // Photos one after another (nothing between them) share a canvas, as they were laid out.
                if (pics.isEmpty()) picTop = f.top
                val w = pic.w
                val y = if (pics.isEmpty()) 0f else maxOf(0f, (f.top - picTop) / f.pw)
                pics.add(Placed(pic.src, pic.x, y, w))
                prevPicBottom = f.top
                prev = null
                continue
            }
            val l = f.line ?: continue
            flushPics()
            val p = prev
            val blanks = if (p == null || p.page != l.page) 0 else (((p.y - l.y) / (maxOf(p.size, l.size) * ratio)).roundToInt() - 1).coerceIn(0, 2)
            val wraps = p != null && blanks == 0 && p.heading == Block.PLAIN && l.heading == Block.PLAIN &&
                p.end + 0.25f * p.size + (l.firstWordEnd() - l.x0) > (right[p.page] ?: Float.MAX_VALUE) - 0.5f * p.size &&
                abs(p.size - l.size) < 0.6f
            when {
                l.heading != Block.PLAIN -> {
                    flushWords(); flushItems()
                    out.add(Part.Words(l.text, emptyList(), l.heading))
                }
                l.bullet -> {
                    flushWords()
                    items.add(Item(text = l.text, checked = l.checked))
                }
                items.isNotEmpty() && wraps && p != null && (p.bullet || items.isNotEmpty()) -> {
                    // An item too long for one line goes on under itself.
                    val last = items.last()
                    last.text = last.text + " " + l.text
                    l.bullet = true
                }
                else -> {
                    flushItems()
                    if (sb.isNotEmpty()) {
                        if (wraps && p != null && !p.bullet) gap(' ')
                        else repeat(1 + blanks) { gap('\n') }
                    }
                    append(l)
                }
            }
            prev = l
        }
        flushWords(); flushItems(); flushPics()
        return out
    }

    /** The note: [att] turns each picture into a photo kept in Notes (null if it couldn't be). */
    fun note(r: Result, att: (Src) -> Attachment?): Note {
        val n = Note(title = r.title)
        n.created = r.created
        n.edited = r.created
        n.blocks = ArrayList()
        n.color = nearestColor(r.color)
        for (p in r.parts) when (p) {
            is Part.Words -> {
                val last = n.blocks.lastOrNull()
                if (p.style == Block.PLAIN && last != null && last.kind == Block.TEXT && last.style == Block.PLAIN) {
                    val off = last.text.length + 1
                    last.text = last.text + "\n" + p.text
                    last.spans.addAll(p.spans.map { Span(it.start + off, it.end + off, it.kind) })
                } else n.blocks.add(if (p.style == Block.PLAIN) Block.text(p.text, p.spans) else Block.styled(p.style, p.text))
            }
            is Part.Items -> n.blocks.add(Block.list(p.items))
            is Part.Pics -> {
                val c = Block.canvas(0f)
                for (pl in p.pics) {
                    val a = att(pl.src) ?: continue
                    n.attachments.add(a)
                    c.pics.add(Pic(a.id, pl.x.coerceIn(0f, 0.95f), pl.y, pl.w.coerceIn(0.05f, 1f - pl.x.coerceIn(0f, 0.95f))))
                }
                if (c.pics.isNotEmpty()) { c.tall = Arrange.bottom(c, n); n.blocks.add(c) }
            }
        }
        // A first line that only says the title again goes (the title is already over the note).
        val first = n.blocks.firstOrNull()
        if (first != null && first.kind == Block.TEXT && n.title.isNotBlank()) {
            val line = first.text.substringBefore('\n')
            if (line.trim().trimEnd(':').equals(n.title.trim(), ignoreCase = true)) {
                if (first.text.length <= line.length) n.blocks.removeAt(0)
                else {
                    val cut = line.length + 1
                    first.text = first.text.substring(cut).trimStart('\n').also { rest -> val k = first.text.length - rest.length
                        first.spans = first.spans.mapNotNull { sp -> if (sp.end <= k) null else Span(maxOf(0, sp.start - k), sp.end - k, sp.kind) }.toMutableList() }
                }
            }
        }
        if (n.blocks.isEmpty()) n.blocks.add(Block.text())
        return n
    }

    /** A page colour as the nearest of a note's colours; white, paper and greys as none. */
    fun nearestColor(c: Int): Int {
        if (c == 0) return 0
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        if (maxOf(r, g, b) - minOf(r, g, b) < 28) return 0
        if (minOf(r, g, b) > 225) return 0
        // By hue first (a green page stays green), then by how light and strong it is.
        val want = FloatArray(3).also { hsv(c, it) }
        var best = 0
        var dist = Float.MAX_VALUE
        val have = FloatArray(3)
        for (i in 1 until NoteColor.ALL.size) {
            hsv(NoteColor.ALL[i], have)
            if (have[1] < 0.2f) continue
            val dh = abs(have[0] - want[0]).let { minOf(it, 360f - it) } / 180f
            val d = dh * 3f + abs(have[1] - want[1]) * 0.5f + abs(have[2] - want[2]) * 0.5f
            if (d < dist) { dist = d; best = i }
        }
        return best
    }

    private fun hsv(c: Int, out: FloatArray) {
        val r = ((c shr 16) and 0xFF) / 255f; val g = ((c shr 8) and 0xFF) / 255f; val b = (c and 0xFF) / 255f
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
        out[0] = when {
            d == 0f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }.let { if (it < 0f) it + 360f else it }
        out[1] = if (mx == 0f) 0f else d / mx
        out[2] = mx
    }
}
