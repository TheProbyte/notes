package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** The parts that must never lose a note: how notes are written and read back, found, reminded and brought over from Keep. */
class CoreTest {

    @Test fun noteSurvivesJson() {
        val n = Note(title = "Groceries", body = "Bold bit and the rest", color = 4, pinned = true, labels = mutableListOf("Home", "Weekly"),
            remindAt = 1_800_000_000_000L, repeat = Repeat.WEEKLY)
        n.blocks[0].spans.add(Span(0, 8, Span.BOLD))
        n.blocks[0].spans.add(Span(0, 4, Span.H1))
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a", ms = 4200, wave = floatArrayOf(0.1f, 0.5f, 1f)))
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "b.jpg", w = 800, h = 600))
        val back = Note.fromJson(JSONObject(n.toJson().toString()))
        assertEquals(n.id, back.id)
        assertEquals("Groceries", back.title)
        assertEquals(n.text, back.text)
        val spans = back.blocks.first { it.kind == Block.TEXT }.spans
        assertEquals(2, spans.size)
        assertEquals(Span.BOLD, spans[0].kind)
        assertEquals(8, spans[0].end)
        // Its photo sits on a canvas.
        assertEquals(back.images[0].id, back.blocks.first { it.kind == Block.CANVAS }.pics[0].id)
        assertEquals(4, back.color)
        assertTrue(back.pinned)
        assertEquals(listOf("Home", "Weekly"), back.labels)
        assertEquals(1_800_000_000_000L, back.remindAt)
        assertEquals(Repeat.WEEKLY, back.repeat)
        assertEquals(2, back.attachments.size)
        assertEquals(4200L, back.voices[0].ms)
        assertEquals(0.5f, back.voices[0].wave[1], 0.01f)
        assertEquals(600, back.images[0].h)
    }

    @Test fun listSurvivesJson() {
        val n = Note(title = "Trip")
        n.blocks = arrayListOf(Block.list(listOf(Item(text = "Tent"), Item(text = "Pegs", checked = true, indent = 1))))
        val back = Note.fromJson(n.toJson())
        assertTrue(back.isList)
        assertEquals(2, back.allItems.size)
        assertTrue(back.allItems[1].checked)
        assertEquals(1, back.allItems[1].indent)
        assertEquals(n.allItems[1].id, back.allItems[1].id)
    }

    @Test fun spansPastTheTextAreDropped() {
        val o = JSONObject().put("id", "x").put("body", "short")
        o.put("spans", org.json.JSONArray().put(org.json.JSONArray().put(2).put(99).put(Span.BOLD)))
        val back = Note.fromJson(o)
        val b = back.blocks.first()
        assertTrue(b.spans.all { it.end <= b.text.length })
    }

    @Test fun olderNotesBecomeBlocks() {
        // A list note from before notes could mix words and lists, with 2 photos (one wide).
        val o = JSONObject("""{"id":"n1","title":"Old","list":true,"items":[{"id":"i1","t":"Milk","c":false,"i":0},{"id":"i2","t":"Eggs","c":true,"i":1}],
            "files":[{"id":"p1","kind":"image","file":"a.jpg","w":800,"h":600,"size":1},{"id":"p2","kind":"image","file":"b.jpg","w":600,"h":600}],
            "created":1,"edited":2}""")
        val n = Note.fromJson(o)
        assertEquals(listOf(Block.CANVAS, Block.LIST), n.blocks.map { it.kind })
        assertEquals(listOf("Milk", "Eggs"), n.allItems.map { it.text })
        val c = n.blocks[0]
        assertEquals(listOf("p1", "p2"), c.pics.map { it.id })
        assertEquals(1f, c.pics[0].w, 0.001f)
        // The small one sits under the wide one.
        assertTrue(c.pics[1].y >= 0.75f)
        // And it reads back the same.
        val back = Note.fromJson(n.toJson())
        assertEquals(n.toJson().toString(), back.toJson().toString())
    }

    @Test fun mixedNotesAndDrawingsSurviveJson() {
        val n = Note(title = "Mixed")
        n.blocks = arrayListOf(Block.text("Before"), Block.list(listOf(Item(text = "One"))), Block.text("After"),
            Block.canvas(0.5f).apply {
                drawings.add(Drawing(x = 0.2f, y = 0.1f, s = 0.5f, strokes = mutableListOf(Stroke(0xFF112233.toInt(), 0.01f, Stroke.MARKER, floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)))))
                captions.add(Caption(x = 0.1f, y = 0.3f, text = "Here"))
            }, Block.rule(), Block.styled(Block.QUOTE, "Said"))
        val back = Note.fromJson(JSONObject(n.toJson().toString()))
        assertEquals(listOf(Block.TEXT, Block.LIST, Block.TEXT, Block.CANVAS, Block.RULE, Block.TEXT), back.blocks.map { it.kind })
        assertEquals(Block.QUOTE, back.blocks[5].style)
        assertEquals("Before\nAfter\nSaid", back.text)
        assertEquals("Here", back.blocks[3].captions[0].text)
        assertFalse(back.isList)
        assertTrue(back.hasList)
        val dr = back.blocks[3].drawings[0]
        assertEquals(0.5f, dr.s, 0.0002f)
        val k = dr.strokes[0]
        assertEquals(Stroke.MARKER, k.pen)
        assertEquals(0.3f, k.pts[2], 0.0002f)
        // Where it reaches on the canvas: its own space moved and halved.
        val b = dr.bounds()
        assertEquals(0.2f + 0.5f * (0.1f - 0.005f), b[0], 0.0002f)
        assertTrue(back.drawn)
        assertTrue(back.plain().contains("☐ One"))
    }

    @Test fun photosAlwaysSitOnACanvas() {
        val n = Note(body = "Text")
        val a = Attachment(kind = Attachment.IMAGE, file = "a.jpg", w = 400, h = 300)
        val b = Attachment(kind = Attachment.IMAGE, file = "b.jpg", w = 300, h = 400)
        n.attachments.add(a)
        n.tidyPics()
        assertEquals(Block.CANVAS, n.blocks[0].kind)
        assertEquals(1f, n.blocks[0].pics[0].w, 0.001f)
        n.attachments.add(b)
        n.tidyPics()
        assertEquals(2, n.blocks[0].pics.size)
        // Gone from the note, gone from the canvas.
        n.attachments.remove(a)
        n.tidyPics()
        assertEquals(listOf(b.id), n.blocks[0].pics.map { it.id })
    }

    @Test fun emptyNotesAreEmpty() {
        assertTrue(Note().isEmpty)
        assertTrue(Note(title = "  ").isEmpty)
        assertFalse(Note(body = "x").isEmpty)
        assertFalse(Note().apply { attachments.add(Attachment(kind = Attachment.IMAGE, file = "x.jpg")) }.isEmpty)
    }

    @Test fun repeatsLandInTheFuture() {
        val c = Calendar.getInstance().apply { set(2026, Calendar.JANUARY, 31, 9, 0, 0); set(Calendar.MILLISECOND, 0) }
        val at = c.timeInMillis
        val now = at + 3 * 86_400_000L + 1000
        val daily = Repeat.next(at, Repeat.DAILY, now)
        assertTrue(daily > now)
        assertTrue(daily - now <= 86_400_000L)
        // Monthly from the 31st: the end of February, then back to the 31st in March.
        val feb = Calendar.getInstance().apply { timeInMillis = Repeat.next(at, Repeat.MONTHLY, at + 1000) }
        assertEquals(Calendar.FEBRUARY, feb.get(Calendar.MONTH))
        assertEquals(28, feb.get(Calendar.DAY_OF_MONTH))
        val mar = Calendar.getInstance().apply { timeInMillis = Repeat.next(at, Repeat.MONTHLY, feb.timeInMillis + 1000) }
        assertEquals(31, mar.get(Calendar.DAY_OF_MONTH))
        // Once: left as it is.
        assertEquals(at, Repeat.next(at, Repeat.NONE, now))
    }

    @Test fun searchForgivesCaseAndAccents() {
        val n = Note(title = "Crème brûlée", body = "Sugar on top")
        assertTrue(Search.matches(n, "creme"))
        assertTrue(Search.matches(n, "BRULEE sugar"))
        assertFalse(Search.matches(n, "custard"))
        val l = Note().apply { blocks = arrayListOf(Block.list(listOf(Item(text = "Tomatoes")))) }
        assertTrue(Search.matches(l, "tomato"))
    }

    @Test fun boardShowsTheRightPlace() {
        val now = System.currentTimeMillis()
        val a = Note(title = "a", pinned = true, edited = now - 5000)
        val b = Note(title = "b", edited = now)
        val c = Note(title = "c", archived = true)
        val d = Note(title = "d", trashed = now)
        val e = Note(title = "e", remindAt = now + 1000, labels = mutableListOf("Home"))
        val all = listOf(a, b, c, d, e)
        val main = Search.board(all, Filter()).map { it.title }
        assertEquals("a", main.first())
        assertFalse("c" in main)
        assertFalse("d" in main)
        assertEquals(listOf("c"), Search.board(all, Filter(Filter.Place.ARCHIVE)).map { it.title })
        assertEquals(listOf("d"), Search.board(all, Filter(Filter.Place.TRASH)).map { it.title })
        assertEquals(listOf("e"), Search.board(all, Filter(Filter.Place.REMINDERS)).map { it.title })
        assertEquals(listOf("e"), Search.board(all, Filter(Filter.Place.LABEL, "Home")).map { it.title })
        assertEquals(listOf("e"), Search.board(all, Filter(kinds = setOf(Filter.Kind.REMINDERS))).map { it.title })
    }

    @Test fun filtersAreRemembered() {
        val labels = listOf("Home")
        assertEquals(Filter.Place.LABEL, Filter.fromKey(Filter(Filter.Place.LABEL, "Home").key(), labels).place)
        assertEquals(Filter.Place.ALL, Filter.fromKey("label:Gone", labels).place)
        assertEquals(Filter.Place.TRASH, Filter.fromKey("trash", labels).place)
        for (p in Filter.SMART) assertEquals(p, Filter.fromKey(Filter(p).key(), labels).place)
    }

    @Test fun smartPlacesGatherByWhatsInside() {
        val photo = Note(title = "p").apply { attachments.add(Attachment(kind = Attachment.IMAGE, file = "a.jpg")) }
        val voice = Note(title = "v").apply { attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a")) }
        val list = Note(title = "l", isList = true)
        val drawn = Note(title = "d").apply { blocks.add(Block.canvas().also { it.drawings.add(Drawing(strokes = mutableListOf(Stroke(0, 0.01f, 0, floatArrayOf(0f, 0f, 1f, 1f))))) }) }
        val old = Note(title = "o", archived = true, isList = true)
        val all = listOf(photo, voice, list, drawn, old)
        fun at(p: Filter.Place) = Search.board(all, Filter(p)).map { it.title }
        assertEquals(listOf("p"), at(Filter.Place.PHOTOS))
        assertEquals(listOf("v"), at(Filter.Place.VOICE))
        assertEquals(listOf("l"), at(Filter.Place.LISTS))
        assertEquals(listOf("d"), at(Filter.Place.DRAWINGS))
    }

    @Test fun keepNotesComeOver() {
        val o = JSONObject("""{"title":"Packing","color":"TEAL","isPinned":true,"isArchived":false,"isTrashed":false,
            "createdTimestampUsec":1700000000000000,"userEditedTimestampUsec":1700000500000000,
            "labels":[{"name":"Travel"}],
            "listContent":[{"text":"Passport","isChecked":false},{"text":"Charger","isChecked":true}]}""")
        val n = KeepImport.parse(o)
        assertNotNull(n)
        n!!
        assertEquals("Packing", n.title)
        assertTrue(n.isList)
        assertEquals(2, n.allItems.size)
        assertTrue(n.allItems[1].checked)
        assertTrue(n.pinned)
        assertEquals(listOf("Travel"), n.labels)
        assertEquals(1_700_000_500_000L, n.edited)
        assertTrue(n.color != 0)
        assertNull(KeepImport.parse(JSONObject("""{"textContent":"   ","title":""}""")))
    }

    @Test fun releaseTagsAreRead() {
        assertEquals(42L, Updater.buildOf("build-42"))
        assertEquals(0L, Updater.buildOf("v1.0"))
        assertEquals(0L, Updater.buildOf(""))
    }

    @Test fun waveformsSquashToFit() {
        val w = Voice.squash(List(400) { if (it == 200) 0.5f else 0.1f }, 40)
        assertEquals(40, w.size)
        assertEquals(1f, w.max(), 0.001f)
        assertTrue(w.all { it in 0f..1f })
        assertEquals(10, Voice.squash(emptyList(), 10).size)
    }

    @Test fun olderDrawingsBecomeOneDrawing() {
        val o = JSONObject("""{"id":"n","title":"","blocks":[{"id":"c","t":"canvas","tall":0.5,"ink":[{"c":1,"w":0.01,"k":0,"p":[1000,2000,3000,4000]}]}]}""")
        val n = Note.fromJson(o)
        val c = n.blocks[0]
        assertEquals(1, c.drawings.size)
        assertEquals(0f, c.drawings[0].x, 0f)
        assertEquals(1f, c.drawings[0].s, 0f)
        assertEquals(0.4f, c.drawings[0].strokes[0].pts[3], 0.0002f)
        assertTrue(n.drawn)
    }

    @Test fun lockedOrderAndTranscriptsSurviveJson() {
        val n = Note(title = "Secret")
        n.locked = true
        n.order = 42L
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a", ms = 3000, transcript = "hello there", words = longArrayOf(0, 900)))
        val back = Note.fromJson(JSONObject(n.toJson().toString()))
        assertTrue(back.locked)
        assertEquals(42L, back.order)
        assertEquals("hello there", back.voices[0].transcript)
        assertEquals(900L, back.voices[0].words[1])
    }

    @Test fun heldStrokesTidyIntoShapes() {
        // Nearly straight: a line from end to end.
        val line = floatArrayOf(0f, 0f, 10f, 0.4f, 20f, -0.3f, 30f, 0.2f, 40f, 0f)
        assertEquals(Shapes.LINE, Shapes.tidy(line, line.size)!!.first)
        // Round and closed: an oval.
        val round = Shapes.oval(50f, 50f, 30f, 20f, 40)
        assertEquals(Shapes.OVAL, Shapes.tidy(round, round.size)!!.first)
        // Four sides and closed: a box.
        val sq = ArrayList<Float>()
        for (i in 0..10) { sq.add(i * 4f); sq.add(0f) }
        for (i in 1..10) { sq.add(40f); sq.add(i * 4f) }
        for (i in 9 downTo 0) { sq.add(i * 4f); sq.add(40f) }
        for (i in 9 downTo 1) { sq.add(0f); sq.add(i * 4f) }
        val box = sq.toFloatArray()
        assertEquals(Shapes.BOX, Shapes.tidy(box, box.size)!!.first)
        // A scribble stays a scribble.
        val zig = floatArrayOf(0f, 0f, 10f, 10f, 20f, 0f, 30f, 10f, 40f, 0f, 50f, 10f)
        assertEquals(null, Shapes.tidy(zig, zig.size))
    }

    @Test fun fastStrokesAreThinner() {
        val pts = floatArrayOf(0f, 0f, 2f, 0f, 4f, 0f, 6f, 0f, 46f, 0f, 86f, 0f, 126f, 0f, 166f, 0f, 168f, 0f, 170f, 0f)
        val times = LongArray(10) { it * 16L }
        val w = Shapes.widths(pts, times, pts.size, 1f)
        assertTrue(w[6] < w[3])
    }

    // ---- GIFs: Notes' own reader and writer ----

    @Test fun lzwRoundTrips() {
        val rnd = java.util.Random(7)
        for ((minCode, n) in listOf(2 to 10, 2 to 5000, 4 to 1, 8 to 200_000)) {
            // Runs and noise, so the table fills and starts again more than once.
            val idx = ByteArray(n) { i -> (if ((i / 50) % 2 == 0) (i / 7) % (1 shl minCode) else rnd.nextInt(1 shl minCode)).toByte() }
            val packed = Gif.lzwPack(idx, n, minCode)
            val back = ByteArray(n)
            assertEquals(n, Gif.lzwUnpack(packed, minCode, back, n))
            assertTrue(idx.contentEquals(back))
        }
    }

    @Test fun gifRoundTripsExactly() {
        val w = 23; val h = 17
        val colors = intArrayOf(0xFFE2702F.toInt(), 0xFF3E9E94.toInt(), 0xFF101010.toInt(), 0xFFFFFFFF.toInt())
        val frames = List(4) { f -> IntArray(w * h) { i -> if ((i % w) == f * 3 || i / w == f) 0 else colors[(i + f) % colors.size] } }
        val out = java.io.ByteArrayOutputStream()
        val wr = Gif.Writer(out, w, h)
        for ((k, f) in frames.withIndex()) wr.add(f, 40 + k * 30)
        wr.finish()
        val back = Gif.decode(out.toByteArray())
        assertEquals(4, back.size)
        for (k in 0 until 4) {
            assertEquals(w, back[k].w)
            assertEquals(h, back[k].h)
            assertEquals(40 + k * 30, back[k].ms)
            // See-through pixels stay see-through; the rest keep their exact colours.
            for (i in 0 until w * h) {
                val want = frames[k][i]
                if (want == 0) assertEquals(0, back[k].px[i] ushr 24) else assertEquals(want, back[k].px[i])
            }
        }
        assertEquals(4, Gif.count(out.toByteArray()))
    }

    @Test fun gifWithManyColoursComesBackClose() {
        val w = 64; val h = 64
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; (0xFF shl 24) or ((x * 4) shl 16) or ((y * 4) shl 8) or ((x + y) * 2) }
        for (dither in listOf(false, true)) {
            val out = java.io.ByteArrayOutputStream()
            Gif.Writer(out, w, h, dither = dither).apply { add(px, 100); finish() }
            val back = Gif.decode(out.toByteArray())[0]
            var err = 0L
            for (i in px.indices) for (s in intArrayOf(0, 8, 16)) err += kotlin.math.abs(((px[i] shr s) and 0xFF) - ((back.px[i] shr s) and 0xFF))
            assertTrue("mean error ${err / (px.size * 3.0)} dither $dither", err / (px.size * 3.0) < (if (dither) 12.0 else 6.0))
        }
    }

    @Test fun gifTrimKeepsTheSpan() {
        val w = 30; val h = 10
        val out = java.io.ByteArrayOutputStream()
        val wr = Gif.Writer(out, w, h)
        // Frame k is all one colour, k*20 in red, so each one can be told apart.
        for (k in 0 until 10) wr.add(IntArray(w * h) { (0xFF shl 24) or ((k * 20) shl 16) }, 100)
        wr.finish()
        val trimmed = java.io.ByteArrayOutputStream()
        assertEquals(w to h, Gif.trim(out.toByteArray(), 3, 6, trimmed))
        val back = Gif.decode(trimmed.toByteArray())
        assertEquals(4, back.size)
        assertEquals(60, (back[0].px[0] shr 16) and 0xFF)
        assertEquals(120, (back[3].px[0] shr 16) and 0xFF)
        // Too many frames: every other one is kept, with the time of both.
        val few = java.io.ByteArrayOutputStream()
        Gif.trim(out.toByteArray(), 0, 9, few, maxFrames = 5)
        val b2 = Gif.decode(few.toByteArray())
        assertEquals(5, b2.size)
        assertEquals(200, b2[0].ms)
        // Made smaller to fit.
        val small = java.io.ByteArrayOutputStream()
        assertEquals(15 to 5, Gif.trim(out.toByteArray(), 0, 0, small, maxSide = 15))
    }

    @Test fun gifInterlacedRowsAndScaling() {
        assertTrue(intArrayOf(0, 8, 4, 2, 6, 1, 3, 5, 7, 9).contentEquals(Gif.rowOrder(10)))
        assertEquals(480 to 270, Gif.fit(1920, 1080, 480))
        assertEquals(100 to 50, Gif.fit(100, 50, 480))
        val half = Gif.scale(IntArray(16) { if (it % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, 4, 4, 2, 2)
        assertEquals(0x7F, half[0] and 0xFF)
    }

    // ---- Voice notes written out ----

    @Test fun soundIsResampledTo16k() {
        val out = Speech.Pcm()
        val rs = Speech.Resampler(44100, 16000)
        // A second of a 440 Hz tone, in uneven pieces as a decoder hands them over.
        val tone = ShortArray(44100) { (10000 * kotlin.math.sin(2 * Math.PI * 440 * it / 44100.0)).toInt().toShort() }
        var k = 0
        for (n in listOf(1000, 4096, 777, 30000)) { rs.push(tone.copyOfRange(k, k + n), n, out); k += n }
        rs.push(tone.copyOfRange(k, tone.size), tone.size - k, out)
        assertEquals(16000.0, out.size.toDouble(), 2.0)
        for (i in 100 until 15900 step 397) {
            val want = 10000 * kotlin.math.sin(2 * Math.PI * 440 * i / 16000.0)
            assertEquals(want, out.a[i].toDouble(), 400.0)
        }
    }

    @Test fun longRecordingsAreCutWhereItsQuiet() {
        val rate = 16000
        // 70 seconds of sound with a quiet half second at 41 s.
        val n = 70 * rate
        val pcm = ShortArray(n) { i -> if (i in 41 * rate until 41 * rate + rate / 2) 0 else (8000 * kotlin.math.sin(i * 0.3)).toInt().toShort() }
        val c = Speech.cuts(pcm, n, rate)
        assertEquals(3, c.size)
        assertEquals(0, c[0])
        assertEquals(n, c[2])
        assertTrue(c[1] in 41 * rate until 41 * rate + rate / 2)
        assertTrue(Speech.cuts(pcm, 10 * rate, rate).contentEquals(intArrayOf(0, 10 * rate)))
        // Sound only from 1 s to 2 s.
        val v = Speech.voiced(ShortArray(3 * rate) { i -> if (i in rate until 2 * rate) 9000 else 0 }, 0, 3 * rate, rate)
        assertEquals(1000L, v.first)
        assertEquals(2000L, v.second)
    }

    @Test fun wordTimesAndLighting() {
        val w = Speech.words("  slow verse,   chorus lifts ")
        assertEquals(listOf("slow", "verse,", "chorus", "lifts"), w)
        val t = Speech.spread(w, 1000, 3000)
        assertEquals(1000L, t[0])
        assertTrue(t.toList() == t.sorted() && t.last() < 3000)
        assertEquals(-1, Speech.wordAt(t, 500))
        assertEquals(0, Speech.wordAt(t, 1000))
        assertEquals(3, Speech.wordAt(t, 2999))
        assertTrue(Speech.sane(longArrayOf(0, 400, 900), 2000))
        assertFalse(Speech.sane(longArrayOf(0, 900, 400), 2000))
        assertFalse(Speech.sane(longArrayOf(0, 0, 0), 2000))
        assertFalse(Speech.sane(longArrayOf(0, 9000), 2000))
    }

    @Test fun searchFindsWhatVoiceNotesSay() {
        val n = Note(title = "Song idea")
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "a.m4a", ms = 3000, transcript = "the chorus lifts on the fourth bar"))
        assertTrue(Search.matches(n, "chorus fourth"))
        assertFalse(Search.matches(n, "bridge"))
    }

    @Test fun boardSortsFourWays() {
        val now = System.currentTimeMillis()
        val a = Note(title = "Banana", created = now - 3000, edited = now - 3000)
        val b = Note(title = "", body = "apple pie", created = now - 1000, edited = now - 2000)
        val c = Note(title = "Cherry", created = now - 2000, edited = now)
        val p = Note(title = "Zed", pinned = true, created = now - 9000, edited = now - 9000)
        val all = listOf(a, b, c, p)
        fun order(s: Int) = Search.board(all, Filter(), s).map { it.title.ifEmpty { "-" } }
        assertEquals(listOf("Zed", "Cherry", "-", "Banana"), order(Sort.EDITED))
        assertEquals(listOf("Zed", "-", "Cherry", "Banana"), order(Sort.CREATED))
        // A note with no title goes by its first line.
        assertEquals(listOf("Zed", "-", "Banana", "Cherry"), order(Sort.TITLE))
        a.order = 3000; b.order = 1000; c.order = 2000
        assertEquals(listOf("Zed", "Banana", "Cherry", "-"), order(Sort.HAND))
    }

    @Test fun droppingByHandMovesOnlyWhatItMust() {
        val a = Note(title = "a", order = 3000)
        val b = Note(title = "b", order = 2000)
        val c = Note(title = "c", order = 1000)
        // c dropped between a and b: only c changes, to between them.
        val ch = Order.drop(listOf(a, c, b), c, renumber = false)
        assertEquals(1, ch.size)
        assertEquals(2500L, ch[0].second)
        // To the top and the bottom.
        assertEquals(4000L, Order.drop(listOf(c, a, b), c, false)[0].second)
        val w = Note(title = "w", order = 5000)
        assertEquals(1000L, Order.drop(listOf(a, b, w), w, false)[0].second)
        // No room between them: all of them are numbered afresh, in the order they now sit.
        val x = Note(title = "x", order = 5); val y = Note(title = "y", order = 4); val z = Note(title = "z", order = 0)
        val fresh = Order.drop(listOf(x, z, y), z, false).associate { it.first.title to it.second }
        assertEquals(3000L, fresh["x"]); assertEquals(2000L, fresh["z"]); assertEquals(1000L, fresh["y"])
        // Switched to By hand: what's on the board now is kept as it is.
        val r = Order.drop(listOf(a, c, b), c, renumber = true).associate { it.first.title to it.second }
        assertEquals(2000L, r["c"]); assertEquals(1000L, r["b"]); assertFalse("a" in r)
    }

    @Test fun mergingPoursOneNoteIntoAnother() {
        val into = Note(title = "Trip", body = "Pack light", labels = mutableListOf("Travel"))
        val from = Note(title = "Packing", isList = true, labels = mutableListOf("Home", "travel"), remindAt = 1_800_000_000_000L)
        from.blocks[0].items = mutableListOf(Item(text = "Boots"), Item(text = "Hat", checked = true))
        from.attachments.add(Attachment(kind = Attachment.IMAGE, file = "p.jpg", w = 10, h = 10))
        from.tidyPics()
        val before = from.toJson().toString()
        Merge.into(into, from, 42L)
        assertEquals("Trip", into.title)
        val kinds = into.blocks.map { it.kind }
        assertEquals(listOf(Block.TEXT, Block.RULE, Block.TEXT, Block.CANVAS, Block.LIST), kinds)
        assertEquals("Packing", into.blocks[2].text)
        assertEquals(Block.H1, into.blocks[2].style)
        assertEquals(listOf("Boots", "Hat"), into.allItems.map { it.text })
        assertEquals(1, into.images.size)
        assertEquals(into.images[0].id, into.blocks[3].pics[0].id)
        // Labels joined once each, whatever their case.
        assertEquals(listOf("Travel", "Home"), into.labels)
        assertEquals(1_800_000_000_000L, into.remindAt)
        assertEquals(42L, from.trashed)
        // The dropped note itself is untouched but for going to the trash.
        from.trashed = 0L
        assertEquals(before, from.toJson().toString())
        // Into a note with nothing in it: no divider, and its title taken.
        val blank = Note()
        Merge.into(blank, Note(title = "Idea", body = "Paint the fence"), 1L)
        assertEquals("Idea", blank.title)
        assertEquals(listOf(Block.TEXT), blank.blocks.map { it.kind })
        assertEquals("Paint the fence", blank.text)
    }

    @Test fun lockedNotesAreFoundByTitleOnly() {
        val n = Note(title = "Bank", body = "PIN is under the plant", isList = false, labels = mutableListOf("Home"))
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "card.jpg"))
        n.locked = true
        assertTrue(Search.matches(n, "bank"))
        assertFalse(Search.matches(n, "plant"))
        assertFalse(Search.matches(n, "home"))
        assertTrue(Search.board(listOf(n), Filter(Filter.Place.PHOTOS)).isEmpty())
        assertTrue(Search.board(listOf(n), Filter(kinds = setOf(Filter.Kind.PHOTOS))).isEmpty())
        // Untitled, it's sorted with no name at all (its first line stays hidden).
        assertEquals("", Sort.name(Note(body = "secret").apply { locked = true }))
    }
}
