package com.theprobyte.notes

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * Just enough of a PDF to make notes of it, read on the phone: where each piece of text sits, how big it
 * is, bold or not, its colour; the coloured boxes behind words (highlights) and thin ones under them
 * (underlines); the photos and where they're drawn; and what's marked as the page's background. Made
 * for the PDFs Samsung Notes saves, and fine with most others whose words are real text. A scanned
 * page has no words: [PdfNotes] keeps it as a picture.
 */
object Pdf {
    class Ref(val num: Int)
    class Name(val s: String) { override fun toString() = "/$s" }
    class Str(val b: ByteArray)
    class Op(val s: String)
    class Stream(val dict: Map<String, Any?>, val raw: ByteArray)

    /** A piece of text as drawn: [x], [y] its start on the baseline (page units, y up), [xs] where each letter starts and [end] where it stops. */
    class Run(val text: String, val x: Float, val y: Float, val size: Float, val xs: FloatArray, val end: Float,
              val bold: Boolean, val italic: Boolean, val color: Int)

    /** A filled box (a highlight, an underline, a page colour). */
    class Box(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val color: Int)

    /** A picture drawn at [x0]..[x1], [y0]..[y1]. [background]: Samsung's page background (or something under all of the page). [broken]: an image without its pixels, as Samsung's bullets are. */
    class Image(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val stream: Stream?, val background: Boolean, val broken: Boolean) {
        val w get() = x1 - x0
        val h get() = y1 - y0
    }

    class Page(val w: Float, val h: Float) {
        val runs = ArrayList<Run>()
        val boxes = ArrayList<Box>()
        val images = ArrayList<Image>()
        /** Painted lines and curves (not boxes): a drawing or handwriting, kept as a picture of the page. */
        var strokes = 0
    }

    class Doc(val pages: List<Page>, val encrypted: Boolean, val reader: Reader)

    /** Reads [b]; throws if it isn't a PDF this can read at all. */
    fun read(b: ByteArray): Doc {
        val r = Reader(b)
        r.scan()
        if (r.encrypted) return Doc(emptyList(), true, r)
        val pages = ArrayList<Page>()
        for (p in r.pages()) pages.add(r.page(p))
        return Doc(pages, false, r)
    }

    /** A stream's bytes, decoded (photos in JPEG come back as the JPEG itself); null for what this can't decode. */
    fun decode(s: Stream, r: Reader? = null): ByteArray? {
        var data = s.raw
        val filters = when (val f = s.dict["Filter"]) {
            is Name -> listOf(f.s)
            is List<*> -> f.mapNotNull { (it as? Name)?.s }
            else -> emptyList()
        }
        val parms = s.dict["DecodeParms"].let { if (it is List<*>) it else listOf(it) }
        for ((i, f) in filters.withIndex()) {
            data = when (f) {
                "FlateDecode", "Fl" -> unpredict(inflate(data) ?: return null, parms.getOrNull(i) as? Map<*, *>) ?: return null
                "ASCIIHexDecode", "AHx" -> hex(data)
                "ASCII85Decode", "A85" -> a85(data) ?: return null
                "DCTDecode", "DCT" -> if (i == filters.size - 1) return data else return null
                else -> return null
            }
        }
        return data
    }

    // ---- Bytes ----

    private fun inflate(b: ByteArray, limit: Int = Int.MAX_VALUE): ByteArray? {
        val inf = Inflater()
        inf.setInput(b)
        val out = ByteArrayOutputStream(maxOf(64, minOf(b.size * 4, limit)))
        val buf = ByteArray(64 * 1024)
        try {
            while (!inf.finished() && out.size() < limit) {
                val n = inf.inflate(buf, 0, minOf(buf.size, limit - out.size()))
                if (n == 0) { if (inf.needsInput() || inf.needsDictionary()) break }
                out.write(buf, 0, n)
            }
        } catch (e: Exception) {
            if (out.size() == 0) return null
        } finally { inf.end() }
        return out.toByteArray()
    }

    /** The first [n] bytes of a Flate stream, without the rest (the colour of a page-sized background). */
    fun head(s: Stream, n: Int): ByteArray? {
        val f = s.dict["Filter"]
        val name = (f as? Name)?.s ?: ((f as? List<*>)?.singleOrNull() as? Name)?.s
        if (name != "FlateDecode") return null
        val pred = ((s.dict["DecodeParms"] as? Map<*, *>)?.get("Predictor") as? Double ?: 1.0).toInt()
        val got = inflate(s.raw, n + 1) ?: return null
        return if (pred >= 10) got.copyOfRange(minOf(1, got.size), got.size) else got
    }

    private fun unpredict(b: ByteArray, p: Map<*, *>?): ByteArray? {
        val pred = ((p?.get("Predictor") as? Double) ?: 1.0).toInt()
        if (pred < 10) return b
        val colors = ((p?.get("Colors") as? Double) ?: 1.0).toInt()
        val bpc = ((p?.get("BitsPerComponent") as? Double) ?: 8.0).toInt()
        val cols = ((p?.get("Columns") as? Double) ?: 1.0).toInt()
        val bpp = maxOf(1, colors * bpc / 8)
        val row = (cols * colors * bpc + 7) / 8
        val out = ByteArrayOutputStream(b.size)
        var prev = ByteArray(row)
        var i = 0
        while (i + row < b.size + 1 && i < b.size) {
            val type = b[i].toInt() and 0xFF
            val cur = ByteArray(row)
            val n = minOf(row, b.size - i - 1)
            System.arraycopy(b, i + 1, cur, 0, n)
            for (k in 0 until row) {
                val a = if (k >= bpp) cur[k - bpp].toInt() and 0xFF else 0
                val up = prev[k].toInt() and 0xFF
                val c = if (k >= bpp) prev[k - bpp].toInt() and 0xFF else 0
                val x = cur[k].toInt() and 0xFF
                cur[k] = when (type) {
                    1 -> x + a
                    2 -> x + up
                    3 -> x + (a + up) / 2
                    4 -> { val pp = a + up - c; val pa = Math.abs(pp - a); val pb = Math.abs(pp - up); val pc = Math.abs(pp - c)
                        x + if (pa <= pb && pa <= pc) a else if (pb <= pc) up else c }
                    else -> x
                }.toByte()
            }
            out.write(cur)
            prev = cur
            i += row + 1
        }
        return out.toByteArray()
    }

    private fun hex(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var hi = -1
        for (x in b) {
            val v = Character.digit(x.toInt().toChar(), 16)
            if (x.toInt().toChar() == '>') break
            if (v < 0) continue
            if (hi < 0) hi = v else { out.write(hi * 16 + v); hi = -1 }
        }
        if (hi >= 0) out.write(hi * 16)
        return out.toByteArray()
    }

    private fun a85(b: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream()
        val g = IntArray(5)
        var n = 0
        var i = 0
        if (b.size > 1 && b[0] == '<'.code.toByte() && b[1] == '~'.code.toByte()) i = 2
        while (i < b.size) {
            val c = b[i++].toInt().toChar()
            if (c == '~') break
            if (c.isWhitespace()) continue
            if (c == 'z' && n == 0) { repeat(4) { out.write(0) }; continue }
            if (c < '!' || c > 'u') return null
            g[n++] = c - '!'
            if (n == 5) {
                var v = 0L
                for (k in 0 until 5) v = v * 85 + g[k]
                for (k in 3 downTo 0) out.write(((v shr (8 * k)) and 0xFF).toInt())
                n = 0
            }
        }
        if (n > 1) {
            for (k in n until 5) g[k] = 84
            var v = 0L
            for (k in 0 until 5) v = v * 85 + g[k]
            for (k in 0 until n - 1) out.write(((v shr (8 * (3 - k))) and 0xFF).toInt())
        }
        return out.toByteArray()
    }

    // ---- Objects ----

    /** Reads PDF objects out of [b], from [at]. */
    open class Lexer(val b: ByteArray, var at: Int = 0, val end: Int = b.size) {
        fun white(c: Int) = c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32
        private fun delim(c: Int) = c == '('.code || c == ')'.code || c == '<'.code || c == '>'.code || c == '['.code ||
            c == ']'.code || c == '{'.code || c == '}'.code || c == '/'.code || c == '%'.code

        fun skip() {
            while (at < end) {
                val c = b[at].toInt() and 0xFF
                if (white(c)) at++
                else if (c == '%'.code) { while (at < end && b[at] != 10.toByte() && b[at] != 13.toByte()) at++ }
                else break
            }
        }

        fun peek(): Int { skip(); return if (at < end) b[at].toInt() and 0xFF else -1 }

        private fun word(): String {
            val s = at
            while (at < end) { val c = b[at].toInt() and 0xFF; if (white(c) || delim(c)) break; at++ }
            return String(b, s, at - s, Charsets.ISO_8859_1)
        }

        /** The next object, an [Op] for a bare word, or null at the end (or a closing bracket, left in place). */
        fun next(refs: Boolean = true): Any? {
            skip()
            if (at >= end) return null
            when (b[at].toInt().toChar()) {
                '/' -> { at++; return Name(nameOf(word())) }
                '(' -> return Str(literal())
                '[' -> {
                    at++
                    val l = ArrayList<Any?>()
                    while (true) {
                        val c = peek()
                        if (c == -1) break
                        if (c == ']'.code) { at++; break }
                        val v = next(refs)
                        if (v is Op && v.s.isEmpty()) { at++; continue }
                        l.add(v)
                    }
                    return l
                }
                '<' -> {
                    if (at + 1 < end && b[at + 1] == '<'.code.toByte()) {
                        at += 2
                        val m = LinkedHashMap<String, Any?>()
                        while (true) {
                            val c = peek()
                            if (c == -1) break
                            if (c == '>'.code) { at += 2; break }
                            val k = next(refs)
                            if (k !is Name) { if (k is Op && k.s.isEmpty()) at++; continue }
                            m[k.s] = next(refs)
                        }
                        return m
                    }
                    at++
                    val s = at
                    while (at < end && b[at] != '>'.code.toByte()) at++
                    val h = hex(b.copyOfRange(s, at))
                    at++
                    return Str(h)
                }
                ']', '>', ')', '{', '}' -> { if (b[at].toInt().toChar() == '{' || b[at].toInt().toChar() == '}') { at++; return Op(b[at - 1].toInt().toChar().toString()) }; return Op("") }
            }
            val w = word()
            if (w.isEmpty()) { at++; return Op("") }
            val num = w.toDoubleOrNull() ?: (if (w.startsWith(".") || w.startsWith("-.")) w.replace(".", "0.").toDoubleOrNull() else null)
            if (num != null) {
                // "12 0 R" is a reference.
                if (refs && num >= 0 && num == Math.floor(num) && !w.contains('.')) {
                    val save = at
                    skip()
                    val g = word()
                    if (g.isNotEmpty() && g.all { it.isDigit() }) {
                        skip()
                        if (at < end && b[at] == 'R'.code.toByte() && (at + 1 >= end || white(b[at + 1].toInt() and 0xFF) || delim(b[at + 1].toInt() and 0xFF))) {
                            at++
                            return Ref(num.toInt())
                        }
                    }
                    at = save
                }
                return num
            }
            return when (w) {
                "true" -> true
                "false" -> false
                "null" -> null
                else -> Op(w)
            }
        }

        private fun nameOf(w: String): String {
            if (!w.contains('#')) return w
            val sb = StringBuilder()
            var i = 0
            while (i < w.length) {
                if (w[i] == '#' && i + 2 < w.length + 0 && i + 2 <= w.length - 1) { sb.append(w.substring(i + 1, i + 3).toIntOrNull(16)?.toChar() ?: '#'); i += 3 }
                else { sb.append(w[i]); i++ }
            }
            return sb.toString()
        }

        private fun literal(): ByteArray {
            at++
            val out = ByteArrayOutputStream()
            var depth = 1
            while (at < end) {
                val c = b[at++].toInt() and 0xFF
                when (c) {
                    '('.code -> { depth++; out.write(c) }
                    ')'.code -> { depth--; if (depth == 0) break; out.write(c) }
                    '\\'.code -> {
                        if (at >= end) break
                        val e = b[at++].toInt() and 0xFF
                        when (e.toChar()) {
                            'n' -> out.write(10); 'r' -> out.write(13); 't' -> out.write(9); 'b' -> out.write(8); 'f' -> out.write(12)
                            '\r' -> { if (at < end && b[at] == 10.toByte()) at++ }
                            '\n' -> {}
                            in '0'..'7' -> {
                                var v = e - '0'.code
                                var k = 0
                                while (k < 2 && at < end && b[at].toInt().toChar() in '0'..'7') { v = v * 8 + (b[at++] - '0'.code.toByte()); k++ }
                                out.write(v and 0xFF)
                            }
                            else -> out.write(e)
                        }
                    }
                    else -> out.write(c)
                }
            }
            return out.toByteArray()
        }
    }

    /** The whole file: its objects (found by scanning, so a broken cross-reference table doesn't matter), its pages. */
    class Reader(private val b: ByteArray) {
        val objects = HashMap<Int, Any?>()
        var encrypted = false
        private var root: Map<String, Any?>? = null

        fun get(x: Any?): Any? {
            var v = x
            var hops = 0
            while (v is Ref && hops++ < 32) v = objects[v.num]
            return v
        }

        @Suppress("UNCHECKED_CAST")
        fun dict(x: Any?): Map<String, Any?>? = when (val v = get(x)) {
            is Map<*, *> -> v as Map<String, Any?>
            is Stream -> v.dict
            else -> null
        }

        fun num(x: Any?, or: Float = 0f): Float = (get(x) as? Double)?.toFloat() ?: or

        fun scan() {
            var i = 0
            val n = b.size
            while (i < n - 3) {
                // "N G obj"
                if (b[i] == 'o'.code.toByte() && b[i + 1] == 'b'.code.toByte() && b[i + 2] == 'j'.code.toByte() && (i + 3 >= n || !isLetter(b[i + 3]))) {
                    var k = i - 1
                    while (k >= 0 && isWhite(b[k])) k--
                    val gEnd = k + 1
                    while (k >= 0 && isDigit(b[k])) k--
                    val gStart = k + 1
                    if (gStart < gEnd) {
                        while (k >= 0 && isWhite(b[k])) k--
                        val nEnd = k + 1
                        while (k >= 0 && isDigit(b[k])) k--
                        val nStart = k + 1
                        if (nStart < nEnd && (k < 0 || !isLetter(b[k]))) {
                            val num = String(b, nStart, nEnd - nStart, Charsets.ISO_8859_1).toIntOrNull()
                            if (num != null) {
                                val endAt = parseObject(num, i + 3)
                                if (endAt > i) { i = endAt; continue }
                            }
                        }
                    }
                }
                if (b[i] == 't'.code.toByte() && matches(i, "trailer")) {
                    val l = Lexer(b, i + 7)
                    (l.next() as? Map<*, *>)?.let { t -> trailer(t) }
                }
                i++
            }
            // Objects packed into object streams.
            for (o in objects.values.toList()) {
                val s = o as? Stream ?: continue
                if ((s.dict["Type"] as? Name)?.s == "XRef") trailer(s.dict)
                if ((s.dict["Type"] as? Name)?.s != "ObjStm") continue
                val data = decode(s) ?: continue
                val count = num(s.dict["N"]).toInt()
                val first = num(s.dict["First"]).toInt()
                val l = Lexer(data, 0, minOf(first, data.size))
                val heads = ArrayList<Pair<Int, Int>>()
                repeat(count) {
                    val on = l.next(false) as? Double ?: return@repeat
                    val off = l.next(false) as? Double ?: return@repeat
                    heads.add(on.toInt() to off.toInt())
                }
                for ((on, off) in heads) {
                    if (objects.containsKey(on)) continue
                    if (first + off >= data.size) continue
                    objects[on] = Lexer(data, first + off).next()
                }
            }
            if (root == null) root = objects.values.firstNotNullOfOrNull { v -> (v as? Map<*, *>)?.takeIf { (it["Type"] as? Name)?.s == "Catalog" } }?.let { dict(it) }
        }

        private fun trailer(t: Map<*, *>) {
            if (t["Encrypt"] != null) encrypted = true
            if (root == null) (t["Root"] as? Ref)?.let { r -> root = dict(objects[r.num]) }
        }

        private fun isWhite(x: Byte) = x == 32.toByte() || x == 10.toByte() || x == 13.toByte() || x == 9.toByte() || x == 12.toByte() || x == 0.toByte()
        private fun isDigit(x: Byte) = x >= '0'.code.toByte() && x <= '9'.code.toByte()
        private fun isLetter(x: Byte) = (x >= 'a'.code.toByte() && x <= 'z'.code.toByte()) || (x >= 'A'.code.toByte() && x <= 'Z'.code.toByte()) || isDigit(x)
        private fun matches(i: Int, s: String): Boolean {
            if (i + s.length > b.size) return false
            for (k in s.indices) if (b[i + k] != s[k].code.toByte()) return false
            return true
        }

        /** Parses object [num] starting at [from] (just after "obj"); returns where it ends. */
        private fun parseObject(num: Int, from: Int): Int {
            val l = Lexer(b, from)
            val v = try { l.next() } catch (e: Exception) { return -1 }
            var at = l.at
            if (v is Map<*, *>) {
                // A stream follows its dictionary.
                var k = at
                while (k < b.size && (b[k] == 32.toByte() || b[k] == 10.toByte() || b[k] == 13.toByte() || b[k] == 9.toByte())) k++
                if (matches(k, "stream")) {
                    k += 6
                    if (k < b.size && b[k] == 13.toByte()) k++
                    if (k < b.size && b[k] == 10.toByte()) k++
                    val len = (v["Length"] as? Double)?.toInt() ?: -1
                    var stop = -1
                    if (len >= 0 && k + len <= b.size) {
                        var e = k + len
                        while (e < b.size && isWhite(b[e])) e++
                        if (matches(e, "endstream")) stop = k + len
                    }
                    if (stop < 0) {
                        // The length is elsewhere (or wrong): up to "endstream".
                        var e = k
                        while (e < b.size - 9 && !matches(e, "endstream")) e++
                        stop = e
                        while (stop > k && (b[stop - 1] == 10.toByte() || b[stop - 1] == 13.toByte())) stop--
                    }
                    @Suppress("UNCHECKED_CAST")
                    objects[num] = Stream(v as Map<String, Any?>, b.copyOfRange(k, stop))
                    at = stop + 9
                    return at
                }
            }
            objects[num] = v
            return at
        }

        /** The pages in order, each with what it inherits from above (resources, size). */
        fun pages(): List<Map<String, Any?>> {
            val out = ArrayList<Map<String, Any?>>()
            val top = dict(root?.get("Pages")) ?: run {
                // No catalog: every page object found.
                return objects.values.mapNotNull { v -> (v as? Map<*, *>)?.takeIf { (it["Type"] as? Name)?.s == "Page" }?.let { dict(it) } }
            }
            fun walk(n: Map<String, Any?>, inherit: Map<String, Any?>, depth: Int) {
                if (depth > 32) return
                val here = HashMap(inherit)
                for (k in listOf("Resources", "MediaBox", "CropBox", "Rotate")) n[k]?.let { here[k] = it }
                val kids = get(n["Kids"]) as? List<*>
                if (kids == null || (n["Type"] as? Name)?.s == "Page") {
                    out.add(HashMap(n).also { for ((k, v) in here) if (!it.containsKey(k)) it[k] = v })
                    return
                }
                for (k in kids) dict(k)?.let { walk(it, here, depth + 1) }
            }
            walk(top, emptyMap(), 0)
            return out
        }

        fun page(p: Map<String, Any?>): Page {
            val box = (get(p["CropBox"]) as? List<*> ?: get(p["MediaBox"]) as? List<*>)?.map { num(it) } ?: listOf(0f, 0f, 612f, 792f)
            val x0 = minOf(box[0], box[2]); val y0 = minOf(box[1], box[3])
            val page = Page(Math.abs(box[2] - box[0]), Math.abs(box[3] - box[1]))
            val content = ByteArrayOutputStream()
            val c = get(p["Contents"])
            val parts = if (c is List<*>) c.map { get(it) } else listOf(c)
            for (s in parts) (s as? Stream)?.let { st -> decode(st)?.let { content.write(it); content.write(10) } }
            val ctm = floatArrayOf(1f, 0f, 0f, 1f, -x0, -y0)
            Painter(this, page).run(content.toByteArray(), dict(p["Resources"]) ?: emptyMap(), ctm, 0)
            return page
        }
    }

    // ---- Fonts ----

    class Font(val two: Boolean, val uni: Map<Int, String>, val simple: Array<String?>?, val widths: Map<Int, Float>, val dw: Float,
               val bold: Boolean, val italic: Boolean) {
        /** The codes in [s], each with its text (null if this font can't say) and width (thousandths of the size). */
        fun codes(s: ByteArray): List<Triple<Int, String?, Float>> {
            val out = ArrayList<Triple<Int, String?, Float>>()
            var i = 0
            while (i < s.size) {
                val code = if (two && i + 1 < s.size) ((s[i].toInt() and 0xFF) shl 8) or (s[i + 1].toInt() and 0xFF) else s[i].toInt() and 0xFF
                i += if (two) 2 else 1
                val t = uni[code] ?: simple?.getOrNull(code) ?: if (!two && code in 32..126) code.toChar().toString() else null
                out.add(Triple(code, t, widths[code] ?: dw))
            }
            return out
        }
    }

    // ---- Drawing a page's content, writing down what's on it ----

    class Painter(private val r: Reader, private val page: Page) {
        private class G(var ctm: FloatArray, var fill: Int = 0xFF000000.toInt(), var lw: Float = 1f, var font: Font? = null, var size: Float = 0f,
                        var mode: Int = 0, var tc: Float = 0f, var tw: Float = 0f, var th: Float = 1f, var tl: Float = 0f, var rise: Float = 0f) {
            fun copy() = G(ctm.copyOf(), fill, lw, font, size, mode, tc, tw, th, tl, rise)
        }

        private val fonts = HashMap<Any, Font>()
        private var g = G(floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f))
        private val stack = ArrayList<G>()
        private var tm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        private var tlm = tm.copyOf()
        private val marks = ArrayList<String>()
        private val rects = ArrayList<FloatArray>()
        private var curves = 0

        fun run(content: ByteArray, res: Map<String, Any?>, ctm: FloatArray, depth: Int) {
            if (depth > 8) return
            g.ctm = ctm
            val l = Lexer(content)
            val args = ArrayList<Any?>()
            var guard = 0
            while (guard++ < 2_000_000) {
                val t = try { l.next(refs = false) } catch (e: Exception) { break } ?: break
                if (t !is Op) { args.add(t); continue }
                if (t.s.isEmpty()) { if (l.at < l.end) l.at++; args.clear(); continue }
                if (t.s == "BI") { skipInline(l); args.clear(); continue }
                try { op(t.s, args, res, depth) } catch (e: Exception) { }
                args.clear()
            }
        }

        private fun skipInline(l: Lexer) {
            val b = l.b
            var i = l.at
            while (i < l.end - 2) {
                if (b[i] == 'E'.code.toByte() && b[i + 1] == 'I'.code.toByte() && l.white(b[i - 1].toInt() and 0xFF) && (i + 2 >= l.end || l.white(b[i + 2].toInt() and 0xFF))) { l.at = i + 2; return }
                i++
            }
            l.at = l.end
        }

        private fun f(a: List<Any?>, i: Int) = (a.getOrNull(i) as? Double)?.toFloat() ?: 0f

        private fun op(o: String, a: List<Any?>, res: Map<String, Any?>, depth: Int) {
            when (o) {
                "q" -> stack.add(g.copy())
                "Q" -> stack.removeLastOrNull()?.let { g = it }
                "cm" -> g.ctm = mul(floatArrayOf(f(a, 0), f(a, 1), f(a, 2), f(a, 3), f(a, 4), f(a, 5)), g.ctm)
                "w" -> g.lw = f(a, 0)
                "rg" -> g.fill = rgb(f(a, 0), f(a, 1), f(a, 2))
                "g" -> g.fill = rgb(f(a, 0), f(a, 0), f(a, 0))
                "k" -> g.fill = cmyk(f(a, 0), f(a, 1), f(a, 2), f(a, 3))
                "sc", "scn" -> {
                    val n = a.filterIsInstance<Double>()
                    when (n.size) { 1 -> g.fill = rgb(n[0].toFloat(), n[0].toFloat(), n[0].toFloat()); 3 -> g.fill = rgb(n[0].toFloat(), n[1].toFloat(), n[2].toFloat()); 4 -> g.fill = cmyk(n[0].toFloat(), n[1].toFloat(), n[2].toFloat(), n[3].toFloat()) }
                }
                "BMC", "BDC" -> marks.add((a.firstOrNull() as? Name)?.s ?: "")
                "EMC" -> marks.removeLastOrNull()
                // Paths: boxes are kept (highlights, underlines, a page's colour); anything else counts as drawing.
                "re" -> rects.add(floatArrayOf(f(a, 0), f(a, 1), f(a, 2), f(a, 3)))
                "m", "l" -> curves++
                "c", "v", "y" -> curves += 2
                "h" -> {}
                "f", "F", "f*", "B", "B*", "b", "b*" -> paint(true)
                "S", "s" -> paint(false)
                "n" -> { rects.clear(); curves = 0 }
                // Text.
                "BT" -> { tm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f); tlm = tm.copyOf() }
                "ET" -> {}
                "Tf" -> { g.font = font(a.getOrNull(0) as? Name, res); g.size = f(a, 1) }
                "Tr" -> g.mode = f(a, 0).toInt()
                "Tc" -> g.tc = f(a, 0)
                "Tw" -> g.tw = f(a, 0)
                "Tz" -> g.th = f(a, 0) / 100f
                "TL" -> g.tl = f(a, 0)
                "Ts" -> g.rise = f(a, 0)
                "Tm" -> { tm = floatArrayOf(f(a, 0), f(a, 1), f(a, 2), f(a, 3), f(a, 4), f(a, 5)); tlm = tm.copyOf() }
                "Td" -> { tlm = mul(floatArrayOf(1f, 0f, 0f, 1f, f(a, 0), f(a, 1)), tlm); tm = tlm.copyOf() }
                "TD" -> { g.tl = -f(a, 1); tlm = mul(floatArrayOf(1f, 0f, 0f, 1f, f(a, 0), f(a, 1)), tlm); tm = tlm.copyOf() }
                "T*" -> { tlm = mul(floatArrayOf(1f, 0f, 0f, 1f, 0f, -g.tl), tlm); tm = tlm.copyOf() }
                "Tj" -> (a.lastOrNull() as? Str)?.let { show(listOf(it)) }
                "TJ" -> (a.lastOrNull() as? List<*>)?.let { show(it) }
                "'" -> { op("T*", emptyList(), res, depth); (a.lastOrNull() as? Str)?.let { show(listOf(it)) } }
                "\"" -> { g.tw = f(a, 0); g.tc = f(a, 1); op("T*", emptyList(), res, depth); (a.lastOrNull() as? Str)?.let { show(listOf(it)) } }
                "Do" -> (a.firstOrNull() as? Name)?.let { draw(it.s, res, depth) }
            }
        }

        private fun paint(fill: Boolean) {
            if (fill && curves == 0 && rects.isNotEmpty()) {
                for (q in rects) {
                    val (ax, ay) = at(g.ctm, q[0], q[1])
                    val (bx, by) = at(g.ctm, q[0] + q[2], q[1] + q[3])
                    page.boxes.add(Box(minOf(ax, bx), minOf(ay, by), maxOf(ax, bx), maxOf(ay, by), g.fill))
                }
            } else if (curves > 0 && !marks.contains("SPenSDK_PAGE_BACKGROUND")) page.strokes += curves
            rects.clear(); curves = 0
        }

        private fun show(parts: List<Any?>) {
            val font = g.font ?: return
            val trm0 = mul(floatArrayOf(g.size * g.th, 0f, 0f, g.size, 0f, g.rise), mul(tm, g.ctm))
            val size = Math.hypot(trm0[2].toDouble(), trm0[3].toDouble()).toFloat()
            if (size <= 0.01f) return
            val start = at(mul(tm, g.ctm), 0f, g.rise)
            val sb = StringBuilder()
            val xs = ArrayList<Float>()
            var anyKnown = false
            for (p in parts) {
                if (p is Double) {
                    val tx = (-p.toFloat() / 1000f) * g.size * g.th
                    // A wide gap is a space where none was written.
                    if (p < -180 && sb.isNotEmpty() && !sb.last().isWhitespace()) { xs.add(at(mul(tm, g.ctm), 0f, 0f).first); sb.append(' ') }
                    tm = mul(floatArrayOf(1f, 0f, 0f, 1f, tx, 0f), tm)
                    continue
                }
                val s = p as? Str ?: continue
                for ((code, text, w) in font.codes(s.b)) {
                    val x = at(mul(tm, g.ctm), 0f, 0f).first
                    val t = text ?: "�"
                    if (text != null) anyKnown = true
                    for (ch in t) { xs.add(x); sb.append(ch) }
                    val space = if (!font.two && code == 32) g.tw else 0f
                    val tx = (w / 1000f * g.size + g.tc + space) * g.th
                    tm = mul(floatArrayOf(1f, 0f, 0f, 1f, tx, 0f), tm)
                }
            }
            if (sb.isEmpty()) return
            val end = at(mul(tm, g.ctm), 0f, 0f).first
            // Invisible text (mode 3, as under a scan) is still the words on the page.
            val bold = font.bold || ((g.mode == 1 || g.mode == 2) && g.lw > 0f)
            val italic = font.italic || Math.abs(tm[2]) > 0.05f * Math.abs(tm[3])
            if (!anyKnown && sb.all { it == '�' }) return
            page.runs.add(Run(sb.toString(), start.first, start.second, size, xs.toFloatArray(), end, bold, italic, g.fill))
        }

        private fun draw(name: String, res: Map<String, Any?>, depth: Int) {
            val xo = r.dict(res["XObject"]) ?: return
            val o = r.get(xo[name])
            val s = o as? Stream
            val d = s?.dict ?: (o as? Map<*, *>)?.let { r.dict(it) } ?: return
            when ((d["Subtype"] as? Name)?.s) {
                "Form" -> {
                    if (s == null) return
                    val data = decode(s) ?: return
                    val m = (r.get(d["Matrix"]) as? List<*>)?.map { r.num(it) }?.takeIf { it.size == 6 }?.toFloatArray() ?: floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
                    val inner = r.dict(d["Resources"]) ?: res
                    val save = g.copy()
                    val saveStack = ArrayList(stack)
                    run(data, inner, mul(m, g.ctm), depth + 1)
                    g = save
                    stack.clear(); stack.addAll(saveStack)
                }
                else -> {
                    val (ax, ay) = at(g.ctm, 0f, 0f)
                    val (bx, by) = at(g.ctm, 1f, 1f)
                    val img = (d["Subtype"] as? Name)?.s == "Image" && d["Width"] != null
                    page.images.add(Image(minOf(ax, bx), minOf(ay, by), maxOf(ax, bx), maxOf(ay, by), if (img) s else null,
                        background = marks.contains("SPenSDK_PAGE_BACKGROUND"), broken = !img))
                }
            }
        }

        private fun font(n: Name?, res: Map<String, Any?>): Font? {
            n ?: return null
            val ref = r.dict(res["Font"])?.get(n.s) ?: return null
            val key: Any = (ref as? Ref)?.num ?: ref ?: return null
            fonts[key]?.let { return it }
            val d = r.dict(ref) ?: return null
            val made = makeFont(d)
            fonts[key] = made
            return made
        }

        private fun makeFont(d: Map<String, Any?>): Font {
            val base = ((d["BaseFont"] as? Name)?.s ?: "").substringAfter('+')
            val type0 = (d["Subtype"] as? Name)?.s == "Type0"
            val uni = (r.get(d["ToUnicode"]) as? Stream)?.let { s -> decode(s)?.let { cmap(it) } } ?: emptyMap()
            val widths = HashMap<Int, Float>()
            var dw = 1000f
            var desc: Map<String, Any?>? = null
            var simple: Array<String?>? = null
            if (type0) {
                val df = r.dict((r.get(d["DescendantFonts"]) as? List<*>)?.firstOrNull())
                desc = r.dict(df?.get("FontDescriptor"))
                dw = r.num(df?.get("DW"), 1000f)
                val w = r.get(df?.get("W")) as? List<*>
                if (w != null) {
                    var i = 0
                    while (i < w.size) {
                        val first = r.num(w[i]).toInt()
                        val next = r.get(w.getOrNull(i + 1))
                        if (next is List<*>) { for ((k, v) in next.withIndex()) widths[first + k] = r.num(v); i += 2 }
                        else { val last = r.num(next).toInt(); val v = r.num(w.getOrNull(i + 2)); for (c in first..minOf(last, first + 65535)) widths[c] = v; i += 3 }
                    }
                }
            } else {
                desc = r.dict(d["FontDescriptor"])
                val first = r.num(d["FirstChar"]).toInt()
                (r.get(d["Widths"]) as? List<*>)?.forEachIndexed { k, v -> widths[first + k] = r.num(v) }
                dw = r.num(desc?.get("MissingWidth"), if (widths.isEmpty()) 500f else 0f)
                if (base.startsWith("Courier")) dw = 600f
                simple = encoding(r.get(d["Encoding"]), base)
            }
            val flags = r.num(desc?.get("Flags")).toInt()
            val weight = r.num(desc?.get("FontWeight"))
            val lower = base.lowercase()
            val bold = lower.contains("bold") || lower.contains("black") || lower.contains("heavy") || lower.contains("semibold") || weight >= 600f || (flags and (1 shl 18)) != 0
            val italic = lower.contains("italic") || lower.contains("oblique") || (flags and (1 shl 6)) != 0
            return Font(type0, uni, simple, widths, dw, bold, italic)
        }

        /** A ToUnicode map: each code to its text. */
        private fun cmap(b: ByteArray): Map<Int, String> {
            val out = HashMap<Int, String>()
            val l = Lexer(b)
            val prev = ArrayList<Any?>()
            fun utf16(s: Str): String = String(s.b, Charsets.UTF_16BE)
            fun code(s: Str): Int { var v = 0; for (x in s.b) v = (v shl 8) or (x.toInt() and 0xFF); return v }
            var guard = 0
            while (guard++ < 1_000_000) {
                val t = l.next(refs = false) ?: break
                if (t is Op) {
                    when (t.s) {
                        "beginbfchar" -> while (true) {
                            val a = l.next(false); if (a !is Str) break
                            val v = l.next(false)
                            if (v is Str) out[code(a)] = utf16(v)
                        }
                        "beginbfrange" -> while (true) {
                            val a = l.next(false); if (a !is Str) break
                            val z = l.next(false) as? Str ?: break
                            val lo = code(a); val hi = minOf(code(z), lo + 65535)
                            when (val v = l.next(false)) {
                                is Str -> {
                                    val base = utf16(v)
                                    if (base.isEmpty()) continue
                                    for (c in lo..hi) out[c] = base.dropLast(1) + (base.last() + (c - lo))
                                }
                                is List<*> -> for ((k, x) in v.withIndex()) if (x is Str && lo + k <= hi) out[lo + k] = utf16(x)
                            }
                        }
                        "" -> { if (l.at < l.end) l.at++ }
                    }
                    prev.clear()
                } else prev.add(t)
            }
            return out
        }

        private fun encoding(e: Any?, base: String): Array<String?> {
            val symbolic = base.startsWith("Symbol") || base.startsWith("ZapfDingbats")
            val table = arrayOfNulls<String>(256)
            val baseName = when (e) { is Name -> e.s; is Map<*, *> -> (e["BaseEncoding"] as? Name)?.s ?: ""; else -> "" }
            for (c in 0..255) table[c] = when (baseName) {
                "MacRomanEncoding" -> macRoman(c)
                "StandardEncoding" -> if (c == 39) "’" else if (c == 96) "‘" else winAnsi(c)
                else -> if (symbolic && c >= 128) null else winAnsi(c)
            }
            val diffs = (e as? Map<*, *>)?.let { r.get(it["Differences"]) as? List<*> }
            if (diffs != null) {
                var c = 0
                for (x in diffs) when (val v = r.get(x)) {
                    is Double -> c = v.toInt()
                    is Name -> { if (c in 0..255) table[c] = glyph(v.s); c++ }
                }
            }
            return table
        }
    }

    // ---- Encodings ----

    private val WIN_HIGH = "€\u0000‚ƒ„…†‡ˆ‰Š‹Œ\u0000Ž\u0000\u0000‘’“”•–—˜™š›œ\u0000žŸ"

    fun winAnsi(c: Int): String? = when {
        c in 32..126 -> c.toChar().toString()
        c in 128..159 -> WIN_HIGH[c - 128].takeIf { it != '\u0000' }?.toString()
        c in 160..255 -> c.toChar().toString()
        c == 9 || c == 10 || c == 13 -> " "
        else -> null
    }

    private const val MAC_HIGH = "ÄÅÇÉÑÖÜáàâäãåçéèêëíìîïñóòôöõúùûü†°¢£§•¶ß®©™´¨≠ÆØ∞±≤≥¥µ∂∑∏π∫ªºΩæø¿¡¬√ƒ≈∆«»… ÀÃÕŒœ–—“”‘’÷◊ÿŸ⁄€‹›ﬁﬂ‡·‚„‰ÂÊÁËÈÍÎÏÌÓÔÒÚÛÙıˆ˜¯˘˙˚¸˝˛ˇ"

    private fun macRoman(c: Int): String? = when {
        c in 32..126 -> c.toChar().toString()
        c in 128..255 -> MAC_HIGH.getOrNull(c - 128)?.toString()
        else -> null
    }

    private val GLYPHS = mapOf(
        "space" to " ", "exclam" to "!", "quotedbl" to "\"", "numbersign" to "#", "dollar" to "$", "percent" to "%", "ampersand" to "&",
        "quotesingle" to "'", "quoteright" to "’", "quoteleft" to "‘", "parenleft" to "(", "parenright" to ")", "asterisk" to "*",
        "plus" to "+", "comma" to ",", "hyphen" to "-", "minus" to "−", "period" to ".", "slash" to "/", "colon" to ":", "semicolon" to ";",
        "less" to "<", "equal" to "=", "greater" to ">", "question" to "?", "at" to "@", "bracketleft" to "[", "backslash" to "\\",
        "bracketright" to "]", "asciicircum" to "^", "underscore" to "_", "grave" to "`", "braceleft" to "{", "bar" to "|", "braceright" to "}",
        "asciitilde" to "~", "bullet" to "•", "endash" to "–", "emdash" to "—", "quotedblleft" to "“",
        "quotedblright" to "”", "quotesinglbase" to "‚", "quotedblbase" to "„", "ellipsis" to "…", "fi" to "fi", "fl" to "fl",
        "ff" to "ff", "ffi" to "ffi", "ffl" to "ffl", "copyright" to "©", "registered" to "®", "trademark" to "™", "degree" to "°",
        "Euro" to "€", "sterling" to "£", "yen" to "¥", "cent" to "¢", "section" to "§", "paragraph" to "¶", "dagger" to "†",
        "nbspace" to " ", "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6",
        "seven" to "7", "eight" to "8", "nine" to "9", "checkmark" to "✓",
    )

    /** A glyph's name to its letter ("a", "eacute", "uni00E9", "g42" can't be known). */
    fun glyph(n: String): String? {
        GLYPHS[n]?.let { return it }
        if (n.length == 1 && n[0].isLetter()) return n
        if (n.startsWith("uni") && n.length >= 7) n.substring(3, 7).toIntOrNull(16)?.let { return it.toChar().toString() }
        if (n.startsWith("u") && n.length in 5..7) n.substring(1).toIntOrNull(16)?.let { return String(Character.toChars(it)) }
        // Accented letters by their usual names.
        val accents = mapOf("acute" to '́', "grave" to '̀', "circumflex" to '̂', "dieresis" to '̈', "tilde" to '̃',
            "cedilla" to '̧', "ring" to '̊', "caron" to '̌')
        for ((k, m) in accents) if (n.length == k.length + 1 && n.endsWith(k)) return java.text.Normalizer.normalize("${n[0]}$m", java.text.Normalizer.Form.NFC)
        return null
    }

    // ---- Small sums ----

    fun mul(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
        a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3],
        a[4] * b[0] + a[5] * b[2] + b[4], a[4] * b[1] + a[5] * b[3] + b[5],
    )

    fun at(m: FloatArray, x: Float, y: Float) = Pair(m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5])

    private fun c255(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    fun rgb(r: Float, g: Float, b: Float) = (0xFF shl 24) or (c255(r) shl 16) or (c255(g) shl 8) or c255(b)
    fun cmyk(c: Float, m: Float, y: Float, k: Float) = rgb((1 - c) * (1 - k), (1 - m) * (1 - k), (1 - y) * (1 - k))
}
