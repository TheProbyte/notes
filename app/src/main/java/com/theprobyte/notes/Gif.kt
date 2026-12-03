package com.theprobyte.notes

import java.io.OutputStream

/**
 * GIFs, read and written by Notes itself (standard GIF89a, nothing borrowed): trimming a GIF and making
 * one from a video both go through here. Pixels are plain ARGB ints, so all of it runs (and is tested)
 * off the phone too. Frames are kept to [MAX_SIDE] pixels on their longer side and [MAX_FRAMES] frames.
 */
object Gif {
    const val MAX_SIDE = 480
    const val MAX_FRAMES = 200

    /** What [read] found: the picture's size, the frames it handed over, and how long they last. */
    class Info(val w: Int, val h: Int, val frames: Int, val loops: Int, val totalMs: Long)

    /** A frame on its own (only the tests and small GIFs keep whole lists of these). */
    class Frame(val px: IntArray, val w: Int, val h: Int, val ms: Int)

    class Bad(msg: String) : java.io.IOException(msg)

    private class In(val b: ByteArray) {
        var p = 0
        fun u8(): Int { if (p >= b.size) throw Bad("short"); return b[p++].toInt() and 0xFF }
        fun u16(): Int = u8() or (u8() shl 8)
        /** Skips a run of data sub-blocks, up to and including the empty one that ends it. */
        fun skipBlocks() { while (true) { val n = u8(); if (n == 0) return; p += n } }
    }

    private fun table(s: In, n: Int): IntArray = IntArray(n) { 0xFF shl 24 or (s.u8() shl 16) or (s.u8() shl 8) or s.u8() }

    /** How many frames [data] holds, without decoding them. */
    fun count(data: ByteArray): Int {
        val s = In(data)
        var n = 0
        try {
            header(s)
            while (true) {
                when (s.u8()) {
                    0x21 -> { s.u8(); s.skipBlocks() }
                    0x2C -> {
                        s.p += 8
                        val pk = s.u8()
                        if (pk and 0x80 != 0) s.p += 3 * (2 shl (pk and 7))
                        s.u8()
                        s.skipBlocks()
                        n++
                    }
                    0x00 -> {}
                    else -> return n
                }
            }
        } catch (e: Exception) { return n }
    }

    /** Reads the header; returns width, height and the global colours (or null). */
    private fun header(s: In): Triple<Int, Int, IntArray?> {
        if (s.b.size < 13 || s.b[0] != 'G'.code.toByte() || s.b[1] != 'I'.code.toByte() || s.b[2] != 'F'.code.toByte()) throw Bad("not a gif")
        s.p = 6
        val w = s.u16()
        val h = s.u16()
        val pk = s.u8()
        s.u8(); s.u8()
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384 || w.toLong() * h > 40_000_000L) throw Bad("size")
        val gct = if (pk and 0x80 != 0) table(s, 2 shl (pk and 7)) else null
        return Triple(w, h, gct)
    }

    /**
     * Reads [data] frame by frame: [each] gets the whole picture as it looks at that frame (every earlier
     * frame drawn in, with their disposal and transparency), its size, how long it shows (ms) and its
     * number. The array is reused for the next frame: copy what you keep. Return false to stop early.
     * A file cut short keeps the frames that were whole.
     */
    fun read(data: ByteArray, maxFrames: Int = Int.MAX_VALUE, each: (px: IntArray, w: Int, h: Int, ms: Int, i: Int) -> Boolean): Info {
        val s = In(data)
        val (w, h, gct) = header(s)
        val canvas = IntArray(w * h)
        var saved: IntArray? = null
        var disposal = 0
        var delay = 0
        var trans = -1
        var prevDisposal = 0
        var px0 = 0; var py0 = 0; var pw0 = 0; var ph0 = 0
        var loops = 1
        var n = 0
        var total = 0L
        var idx = ByteArray(0)
        try {
            loop@ while (true) {
                when (s.u8()) {
                    0x21 -> when (s.u8()) {
                        0xF9 -> {
                            val size = s.u8()
                            val pk = s.u8()
                            delay = s.u16()
                            val ti = s.u8()
                            s.p += (size - 4).coerceAtLeast(0)
                            s.skipBlocks()
                            disposal = (pk shr 2) and 7
                            trans = if (pk and 1 != 0) ti else -1
                        }
                        0xFF -> {
                            val size = s.u8()
                            val id = String(data, s.p, size.coerceAtMost(data.size - s.p), Charsets.ISO_8859_1)
                            s.p += size
                            if (id == "NETSCAPE2.0" || id == "ANIMEXTS1.0") {
                                while (true) {
                                    val k = s.u8()
                                    if (k == 0) break
                                    val at = s.p
                                    if (k >= 3 && s.u8() == 1) loops = s.u16()
                                    s.p = at + k
                                }
                            } else s.skipBlocks()
                        }
                        else -> s.skipBlocks()
                    }
                    0x2C -> {
                        val fx = s.u16(); val fy = s.u16(); val fw = s.u16(); val fh = s.u16()
                        val pk = s.u8()
                        val colors = if (pk and 0x80 != 0) table(s, 2 shl (pk and 7)) else gct ?: GREYS
                        val interlaced = pk and 0x40 != 0
                        val minCode = s.u8()
                        // The picture's data, its sub-blocks joined.
                        var len = 0
                        val start = s.p
                        while (true) { val k = s.u8(); if (k == 0) break; len += k; s.p += k }
                        if (s.p > data.size) throw Bad("short")
                        val lzw = ByteArray(len)
                        var q = start
                        var o = 0
                        while (true) { val k = data[q++].toInt() and 0xFF; if (k == 0) break; System.arraycopy(data, q, lzw, o, k); o += k; q += k }

                        // What the frame before asked to be done once it had been shown.
                        when (prevDisposal) {
                            2 -> clearRect(canvas, w, h, px0, py0, pw0, ph0)
                            3 -> saved?.let { System.arraycopy(it, 0, canvas, 0, canvas.size) }
                        }
                        if (disposal == 3) saved = (saved ?: IntArray(canvas.size)).also { System.arraycopy(canvas, 0, it, 0, canvas.size) }
                        val count = fw * fh
                        if (count > 0) {
                            if (idx.size < count) idx = ByteArray(count)
                            // A frame cut short shows what it has; the rest stays as it was (the transparent colour, if there is one).
                            val got = lzwUnpack(lzw, minCode, idx, count)
                            if (got < count) java.util.Arrays.fill(idx, got, count, (if (trans >= 0) trans else 0).toByte())
                            val rows = if (interlaced) rowOrder(fh) else null
                            for (r in 0 until fh) {
                                val y = fy + (rows?.get(r) ?: r)
                                if (y < 0 || y >= h) continue
                                val line = y * w
                                val from = r * fw
                                for (c in 0 until fw) {
                                    val x = fx + c
                                    if (x >= w) break
                                    val k = idx[from + c].toInt() and 0xFF
                                    if (k == trans || k >= colors.size) continue
                                    canvas[line + x] = colors[k]
                                }
                            }
                        }
                        // Browsers show a frame asking for 0 or 10ms for a tenth of a second: so do we.
                        val ms = if (delay <= 1) 100 else delay * 10
                        total += ms
                        val go = each(canvas, w, h, ms, n)
                        n++
                        prevDisposal = disposal
                        px0 = fx; py0 = fy; pw0 = fw; ph0 = fh
                        disposal = 0; delay = 0; trans = -1
                        if (!go || n >= maxFrames) break@loop
                    }
                    0x3B -> break@loop
                    0x00 -> {}
                    else -> break@loop
                }
            }
        } catch (e: Bad) {
            if (n == 0) throw e
        } catch (e: IndexOutOfBoundsException) {
            if (n == 0) throw Bad("broken")
        }
        if (n == 0) throw Bad("no frames")
        return Info(w, h, n, loops, total)
    }

    private val GREYS = IntArray(256) { 0xFF shl 24 or (it shl 16) or (it shl 8) or it }

    private fun clearRect(px: IntArray, w: Int, h: Int, x: Int, y: Int, fw: Int, fh: Int) {
        for (yy in maxOf(0, y) until minOf(h, y + fh)) {
            val a = yy * w + maxOf(0, x)
            val b = yy * w + minOf(w, x + fw)
            if (b > a) java.util.Arrays.fill(px, a, b, 0)
        }
    }

    /** An interlaced picture's rows, in the order they're stored: every 8th from 0, every 8th from 4, every 4th from 2, every 2nd from 1. */
    fun rowOrder(h: Int): IntArray {
        val out = IntArray(h)
        var i = 0
        for ((start, step) in arrayOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) {
            var y = start
            while (y < h) { out[i++] = y; y += step }
        }
        return out
    }

    /** Every frame of [data], made to fit [maxSide] (for small GIFs and the tests). */
    fun decode(data: ByteArray, maxSide: Int = MAX_SIDE, maxFrames: Int = MAX_FRAMES): List<Frame> {
        val out = ArrayList<Frame>()
        read(data, maxFrames) { px, w, h, ms, _ ->
            val (tw, th) = fit(w, h, maxSide)
            out.add(Frame(if (tw == w && th == h) px.copyOf(w * h) else scale(px, w, h, tw, th), tw, th, ms))
            true
        }
        return out
    }

    /** [w] by [h] made to fit inside [max] on its longer side (never made bigger). */
    fun fit(w: Int, h: Int, max: Int): Pair<Int, Int> {
        val big = maxOf(w, h)
        if (big <= max) return w to h
        val k = max.toFloat() / big
        return (w * k).toInt().coerceAtLeast(1) to (h * k).toInt().coerceAtLeast(1)
    }

    /** [px] ([w] by [h]) made smaller to [tw] by [th], each new pixel the average of the ones it covers. */
    fun scale(px: IntArray, w: Int, h: Int, tw: Int, th: Int): IntArray {
        val out = IntArray(tw * th)
        for (ty in 0 until th) {
            val y0 = ty * h / th
            val y1 = maxOf(y0 + 1, (ty + 1) * h / th)
            for (tx in 0 until tw) {
                val x0 = tx * w / tw
                val x1 = maxOf(x0 + 1, (tx + 1) * w / tw)
                var a = 0L; var r = 0L; var g = 0L; var b = 0L
                var n = 0
                for (y in y0 until minOf(y1, h)) {
                    val line = y * w
                    for (x in x0 until minOf(x1, w)) {
                        val c = px[line + x]
                        val al = c ushr 24
                        // Weighted by how opaque each pixel is, so see-through ones don't darken the edges.
                        a += al
                        r += ((c shr 16) and 0xFF) * al
                        g += ((c shr 8) and 0xFF) * al
                        b += (c and 0xFF) * al
                        n++
                    }
                }
                out[ty * tw + tx] = if (a == 0L) 0 else
                    ((a / n).toInt() shl 24) or ((r / a).toInt() shl 16) or ((g / a).toInt() shl 8) or (b / a).toInt()
            }
        }
        return out
    }

    // ---- LZW, GIF's way: variable-length codes of up to 12 bits, packed from the low bit up ----

    /** The compressed bytes (no sub-blocks) for the first [n] colour numbers of [idx]. */
    fun lzwPack(idx: ByteArray, n: Int, minCode: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(n / 2 + 16)
        val clear = 1 shl minCode
        val eoi = clear + 1
        var size = minCode + 1
        var next = eoi + 1
        val keys = IntArray(HASH) { -1 }
        val vals = IntArray(HASH)
        var acc = 0L
        var bits = 0
        fun emit(code: Int) {
            acc = acc or (code.toLong() shl bits)
            bits += size
            while (bits >= 8) { out.write((acc and 0xFF).toInt()); acc = acc ushr 8; bits -= 8 }
        }
        emit(clear)
        if (n > 0) {
            var prefix = idx[0].toInt() and 0xFF
            for (j in 1 until n) {
                val k = idx[j].toInt() and 0xFF
                val key = (prefix shl 8) or k
                var hh = (key * -0x61c88647) ushr (32 - HASH_BITS)
                var found = -1
                while (true) {
                    val kk = keys[hh]
                    if (kk == -1) break
                    if (kk == key) { found = vals[hh]; break }
                    hh = (hh + 1) and (HASH - 1)
                }
                if (found >= 0) { prefix = found; continue }
                emit(prefix)
                if (next == 4096) {
                    // The table is full: start a fresh one.
                    emit(clear)
                    java.util.Arrays.fill(keys, -1)
                    size = minCode + 1
                    next = eoi + 1
                } else {
                    if (next >= (1 shl size)) size++
                    keys[hh] = key
                    vals[hh] = next++
                }
                prefix = k
            }
            emit(prefix)
        }
        emit(eoi)
        if (bits > 0) out.write((acc and 0xFF).toInt())
        return out.toByteArray()
    }

    private const val HASH_BITS = 13
    private const val HASH = 1 shl HASH_BITS

    /** Unpacks [data] into [out] (at most [n] colour numbers); returns how many it got. */
    fun lzwUnpack(data: ByteArray, minCode: Int, out: ByteArray, n: Int): Int {
        if (minCode < 1 || minCode > 11) return 0
        val clear = 1 shl minCode
        val eoi = clear + 1
        val prefix = IntArray(4096)
        val suffix = ByteArray(4096)
        val first = ByteArray(4096)
        for (i in 0 until clear) { suffix[i] = i.toByte(); first[i] = i.toByte() }
        val stack = ByteArray(4097)
        var size = minCode + 1
        var mask = (1 shl size) - 1
        var next = eoi + 1
        var prev = -1
        var acc = 0
        var bits = 0
        var pos = 0
        var o = 0
        while (o < n) {
            while (bits < size) {
                if (pos >= data.size) return o
                acc = acc or ((data[pos++].toInt() and 0xFF) shl bits)
                bits += 8
            }
            val code = acc and mask
            acc = acc ushr size
            bits -= size
            if (code == clear) { size = minCode + 1; mask = (1 shl size) - 1; next = eoi + 1; prev = -1; continue }
            if (code == eoi) break
            if (prev == -1) {
                if (code >= clear) return o
                out[o++] = code.toByte()
                prev = code
                continue
            }
            var top = 0
            var c: Int
            if (code < next) c = code
            else if (code == next) { stack[top++] = first[prev]; c = prev }
            else return o
            while (c > eoi && top < 4096) { stack[top++] = suffix[c]; c = prefix[c] }
            if (c >= clear) return o
            stack[top++] = c.toByte()
            while (top > 0 && o < n) out[o++] = stack[--top]
            if (next < 4096) {
                prefix[next] = prev
                suffix[next] = c.toByte()
                first[next] = first[prev]
                next++
                if (next > mask && size < 12) { size++; mask = (1 shl size) - 1 }
            }
            prev = code
        }
        return o
    }

    // ---- Colours: each frame gets its own 256 ----

    /**
     * The colours for a frame: its own, if it has 256 or fewer ([max]); otherwise 256 picked by median
     * cut (the colour space split again and again where it's most crowded), each the average of its part.
     * See-through pixels (alpha under half) don't count.
     */
    fun palette(px: IntArray, n: Int, max: Int): IntArray {
        exact(px, n, max)?.let { return it }
        val hist = IntArray(32768)
        for (i in 0 until n) {
            val c = px[i]
            if (c ushr 24 < 128) continue
            hist[((c shr 9) and 0x7C00) or ((c shr 6) and 0x3E0) or ((c shr 3) and 0x1F)]++
        }
        var m = 0
        for (v in hist) if (v > 0) m++
        val cs = IntArray(m)
        m = 0
        for (k in hist.indices) if (hist[k] > 0) cs[m++] = k
        if (m == 0) return intArrayOf(0)
        // Boxes over cs: [lo, hi).
        val lo = IntArray(max); val hi = IntArray(max)
        lo[0] = 0; hi[0] = m
        var boxes = 1
        val sortBuf = IntArray(m)
        while (boxes < max) {
            // The box with the most pixels times its widest spread is split next.
            var best = -1; var bestScore = 0L; var bestCh = 0
            for (b in 0 until boxes) {
                if (hi[b] - lo[b] < 2) continue
                var rMin = 31; var rMax = 0; var gMin = 31; var gMax = 0; var bMin = 31; var bMax = 0
                var pop = 0L
                for (i in lo[b] until hi[b]) {
                    val k = cs[i]
                    val r = k shr 10; val g = (k shr 5) and 31; val bb = k and 31
                    if (r < rMin) rMin = r; if (r > rMax) rMax = r
                    if (g < gMin) gMin = g; if (g > gMax) gMax = g
                    if (bb < bMin) bMin = bb; if (bb > bMax) bMax = bb
                    pop += hist[k]
                }
                val rr = rMax - rMin; val gg = gMax - gMin; val br = bMax - bMin
                val spread = maxOf(rr, gg, br)
                val score = pop * (spread + 1)
                if (spread > 0 && score > bestScore) {
                    bestScore = score; best = b
                    bestCh = if (gg >= rr && gg >= br) 1 else if (rr >= br) 0 else 2
                }
            }
            if (best < 0) break
            val a = lo[best]; val z = hi[best]
            val shift = when (bestCh) { 0 -> 10; 1 -> 5; else -> 0 }
            for (i in a until z) sortBuf[i] = (((cs[i] shr shift) and 31) shl 15) or cs[i]
            java.util.Arrays.sort(sortBuf, a, z)
            var total = 0L
            for (i in a until z) { cs[i] = sortBuf[i] and 0x7FFF; total += hist[cs[i]] }
            // Split where half the pixels are on each side.
            var run = 0L
            var cut = a + 1
            for (i in a until z - 1) {
                run += hist[cs[i]]
                cut = i + 1
                if (run * 2 >= total) break
            }
            lo[boxes] = cut; hi[boxes] = z
            hi[best] = cut
            boxes++
        }
        return IntArray(boxes) { b ->
            var r = 0L; var g = 0L; var bb = 0L; var pop = 0L
            for (i in lo[b] until hi[b]) {
                val k = cs[i]; val c = hist[k].toLong()
                r += ((k shr 10) * 8 + 4) * c; g += (((k shr 5) and 31) * 8 + 4) * c; bb += ((k and 31) * 8 + 4) * c
                pop += c
            }
            if (pop == 0L) pop = 1
            (0xFF shl 24) or ((r / pop).toInt() shl 16) or ((g / pop).toInt() shl 8) or (bb / pop).toInt()
        }
    }

    /** The frame's own colours, if there are no more than [max] of them; null otherwise. */
    internal fun exact(px: IntArray, n: Int, max: Int): IntArray? {
        val set = IntArray(1024) { 0 }
        var used = 0
        val out = IntArray(max)
        for (i in 0 until n) {
            val c = px[i]
            if (c ushr 24 < 128) continue
            val key = c or (0xFF shl 24)
            var h = (key * -0x61c88647) ushr 22
            while (true) {
                val k = set[h]
                if (k == key) break
                if (k == 0) {
                    if (used == max) return null
                    set[h] = key
                    out[used++] = key
                    break
                }
                h = (h + 1) and 1023
            }
        }
        return if (used == 0) intArrayOf(0xFF000000.toInt()) else out.copyOf(used)
    }

    private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    /**
     * Writes a GIF to [out] a frame at a time, so only one frame is ever in memory: each with its own
     * colours, looping [loop] times (0 = for ever). [dither]: an ordered pattern softens bands in
     * gradients (off unless asked: it makes files bigger).
     */
    class Writer(private val out: OutputStream, val w: Int, val h: Int, loop: Int = 0, private val dither: Boolean = false) {
        private var carry = 0
        private val idx = ByteArray(w * h)
        private val near = IntArray(32768)
        private val keys = IntArray(1024)
        private val vals = IntArray(1024)
        var frames = 0
            private set

        init {
            out.write("GIF89a".toByteArray(Charsets.ISO_8859_1))
            u16(w); u16(h)
            out.write(0x70); out.write(0); out.write(0)
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
            out.write("NETSCAPE2.0".toByteArray(Charsets.ISO_8859_1))
            out.write(byteArrayOf(3, 1)); u16(loop); out.write(0)
        }

        private fun u16(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }

        /** Adds [px] ([w] by [h], ARGB), shown for [ms]. */
        fun add(px: IntArray, ms: Int) {
            require(px.size >= w * h)
            val n = w * h
            var see = false
            for (i in 0 until n) if (px[i] ushr 24 < 128) { see = true; break }
            val max = if (see) 255 else 256
            val own = exact(px, n, max)
            val pal = own ?: palette(px, n, max)
            val count = pal.size + (if (see) 1 else 0)
            var bits = 1
            while ((1 shl bits) < count) bits++
            val trans = if (see) pal.size else -1
            map(px, n, pal, trans, own != null)

            // GIF counts in hundredths: what's lost rounding is carried on to the next frame.
            val want = ms + carry
            val cs = maxOf(2, (want + 5) / 10)
            carry = want - cs * 10
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4))
            // Each frame is whole and cleared after it shows, so see-through parts never show the one before.
            out.write((2 shl 2) or (if (see) 1 else 0))
            u16(cs.coerceAtMost(65535))
            out.write(if (see) trans else 0)
            out.write(0)

            out.write(0x2C); u16(0); u16(0); u16(w); u16(h)
            out.write(0x80 or (bits - 1))
            for (i in 0 until (1 shl bits)) {
                val c = if (i < pal.size) pal[i] else 0
                out.write((c shr 16) and 0xFF); out.write((c shr 8) and 0xFF); out.write(c and 0xFF)
            }
            val minCode = maxOf(2, bits)
            out.write(minCode)
            val data = lzwPack(idx, n, minCode)
            var p = 0
            while (p < data.size) {
                val k = minOf(255, data.size - p)
                out.write(k)
                out.write(data, p, k)
                p += k
            }
            out.write(0)
            frames++
        }

        /**
         * Each pixel to its colour: the very one, when the frame kept its own colours ([exactly]);
         * otherwise the nearest, looked up once per 15-bit colour a frame.
         */
        private fun map(px: IntArray, n: Int, pal: IntArray, trans: Int, exactly: Boolean) {
            if (exactly) {
                java.util.Arrays.fill(keys, 0)
                for (j in pal.indices) {
                    var hh = (pal[j] * -0x61c88647) ushr 22
                    while (keys[hh] != 0) hh = (hh + 1) and 1023
                    keys[hh] = pal[j]; vals[hh] = j
                }
            } else java.util.Arrays.fill(near, -1)
            for (i in 0 until n) {
                val c = px[i]
                if (trans >= 0 && c ushr 24 < 128) { idx[i] = trans.toByte(); continue }
                if (exactly) {
                    val key = c or (0xFF shl 24)
                    var hh = (key * -0x61c88647) ushr 22
                    while (keys[hh] != key && keys[hh] != 0) hh = (hh + 1) and 1023
                    idx[i] = (if (keys[hh] == key) vals[hh] else 0).toByte()
                    continue
                }
                var r = (c shr 16) and 0xFF; var g = (c shr 8) and 0xFF; var b = c and 0xFF
                if (dither) {
                    val t = (BAYER[((i / w) and 3) * 4 + ((i % w) and 3)] - 8) * 2
                    r = (r + t).coerceIn(0, 255); g = (g + t).coerceIn(0, 255); b = (b + t).coerceIn(0, 255)
                }
                val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
                var k = near[key]
                if (k < 0) { k = nearest(pal, r, g, b); near[key] = k }
                idx[i] = k.toByte()
            }
        }

        private fun nearest(pal: IntArray, r: Int, g: Int, b: Int): Int {
            var best = 0
            var bestD = Int.MAX_VALUE
            for (j in pal.indices) {
                val c = pal[j]
                val dr = ((c shr 16) and 0xFF) - r
                val dg = ((c shr 8) and 0xFF) - g
                val db = (c and 0xFF) - b
                // Green counts most, blue least, as eyes do.
                val dd = 3 * dr * dr + 4 * dg * dg + 2 * db * db
                if (dd < bestD) { bestD = dd; best = j; if (dd == 0) break }
            }
            return best
        }

        fun finish() {
            out.write(0x3B)
            out.flush()
        }
    }

    /**
     * Writes frames [from] to [to] (counted from 0) of [data] to [out] as a new GIF, made to fit
     * [maxSide]; a span longer than [maxFrames] keeps every second (or third…) frame, the dropped
     * ones' time added to the one kept. Returns the new GIF's width and height.
     */
    fun trim(data: ByteArray, from: Int, to: Int, out: OutputStream, maxSide: Int = MAX_SIDE, maxFrames: Int = MAX_FRAMES,
             stop: () -> Boolean = { false }): Pair<Int, Int> {
        val span = to - from + 1
        require(span >= 1)
        val stride = (span + maxFrames - 1) / maxFrames
        var writer: Writer? = null
        var tw = 0; var th = 0
        var held: IntArray? = null
        var heldMs = 0
        read(data, to + 1) { px, w, h, ms, i ->
            if (stop()) return@read false
            if (i < from) return@read true
            if (writer == null) {
                val (a, b) = fit(w, h, maxSide)
                tw = a; th = b
                writer = Writer(out, tw, th)
            }
            if ((i - from) % stride == 0) {
                held?.let { writer!!.add(it, heldMs) }
                held = if (tw == w && th == h) px.copyOf(w * h) else scale(px, w, h, tw, th)
                heldMs = ms
            } else heldMs += ms
            true
        }
        if (stop()) throw Bad("stopped")
        val wr = writer ?: throw Bad("no frames")
        held?.let { wr.add(it, heldMs) }
        wr.finish()
        return tw to th
    }
}
