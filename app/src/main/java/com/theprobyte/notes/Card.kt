package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * A note on the board: a pane of glass lit from inside in the note's colour (none: plain glass),
 * with its first canvas (photos and drawing) across the top, its title, its words and list items in
 * the order they come, a voice note's waveform, and its reminder and labels. Drawn on Canvas; everything is laid out once per change.
 *
 * A locked note shows only its title (or "Locked note") and a lock.
 *
 * [compact]: one line instead (its title or first line, small marks for what's in it, its labels),
 * for seeing many notes at once.
 *
 * Tap opens it. Hold selects it; keep holding and move, and it lifts off the board to be put somewhere
 * else. Slide it sideways to archive it (or, in the archive, bring it back).
 */
@SuppressLint("ViewConstructor")
class NoteCard(ctx: Context, var note: Note, private val events: Events) : View(ctx), Lit {
    interface Events {
        fun tap(c: NoteCard)
        fun hold(c: NoteCard)
        fun swiped(c: NoteCard)
        /** While something is selected, a tap selects instead of opening. */
        val selecting: Boolean
        /** Can it be picked up and moved here (not in the trash, reminders or search)? */
        fun canDrag(c: NoteCard): Boolean
        /** Held, then moved: it's picked up, the finger at [x], [y] on the screen. */
        fun lift(c: NoteCard, x: Float, y: Float)
        fun dragTo(c: NoteCard, x: Float, y: Float)
        /** Let go (or the touch was taken away). */
        fun drop(c: NoteCard)
        /** A reminder's circle tapped: it's done. */
        fun done(c: NoteCard) {}
    }

    private val d = resources.displayMetrics.density
    private val glass = Glass(22 * d, d)
    private val slim = Glass(18 * d, d)
    override val touch get() = (if (compact) slim else glass).touch
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 17.5f * d; color = Retro.INK }
    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 14f * d; color = Retro.blend(Retro.INK, Retro.DIM, 0.3f) }
    // Counts and times keep their width as they change ("4 of 9", "9:05").
    private val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 12.5f * d; color = Retro.DIM; fontFeatureSettings = "tnum" }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val img = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val rf = RectF()
    private val m = Matrix()
    private val pad = 14 * d

    private var title: StaticLayout? = null
    /** The words and list items, in order: [checked] null is a run of words, [more] a "+ 3 more" line. */
    private class Row(val layout: StaticLayout?, val checked: Boolean?, val indent: Int, val more: String? = null, val gap: Float = 0f)
    private val rows = ArrayList<Row>()
    private var photoH = 0
    private var art: Block? = null
    // A note with photos shows its first one across the top of the card, edge to edge (never taller than about square); how many more there are.
    private var cover: Attachment? = null
    private var morePhotos = 0
    private val painter = CanvasArt(ctx) { invalidate() }
    /**
     * A chip in the card's footer: a line drawing or a ring ([ring] of the way round, for a list's
     * ticks), and words; a label's chip is lit in the label's colour ([tint]) with a dot of it.
     */
    private class Meta(val glyph: Glyphs.G?, val text: String, val ring: Float = -1f, val tint: Int = 0)
    private val meta = ArrayList<Meta>()
    private val arc = RectF()
    /** How many of the list items are ticked, and how many there are (0 of 0: no list). */
    private var ticks = 0
    private var items = 0
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var laidFor = -1

    /** Chosen while selecting. */
    var chosen = false
        set(v) { if (v != field) { field = v; paintGlass(); invalidate() } }

    /** How many lines of text a card shows (fewer in one column, where cards are wider; none for titles only). */
    var maxBodyLines = 9
    /** Its first photo or drawing across the top (off for titles only). */
    var photos = true
    /** A note with no title shows one made from its words ([Titles]), a shade softer than a real one. */
    var madeTitles = false
    private val madePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 17.5f * d; color = Retro.blend(Retro.INK, Retro.DIM, 0.35f) }

    /** A card carried over this one long enough to be dropped into it: it glows, and says so. */
    var merging = false
        set(v) {
            if (v == field) return
            field = v
            mergeK.to(if (v) 1f else 0f)
            mergeRun?.cancel()
            mergeRun = Motion.run(this, mergeK, { invalidate() })
        }
    private val mergeK = Motion.pop(0f)
    private var mergeRun: Motion.Runner? = null
    private val mergeRect = RectF()
    private val mergeText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 13.5f * d; textAlign = Paint.Align.CENTER }

    /** One line, in the compact list. */
    var compact = false
        set(v) { if (v != field) { field = v; laidFor = -1; requestLayout(); invalidate() } }
    private var line = ""
    private var lineTitled = false
    private val marks = ArrayList<Glyphs.G>()
    private val chipPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 11.5f * d; color = Retro.DIM; fontFeatureSettings = "tnum" }
    /** While searching: what was found, lit in the title, and the line it was found on in place of the note's words. */
    private var found: Search.Match? = null
    private var foundKey = ""

    init {
        paintGlass()
        isClickable = true
        // Its shape, for the shadow it casts while it's lifted.
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                o.setRoundRect(0, 0, v.width, v.height, (if (compact) 18 else 22) * d)
                o.alpha = 0.9f
            }
        }
        contentDescription = if (note.locked) Locks.name(note) else note.title.ifBlank { "Note" }
    }

    fun bind(n: Note) {
        note = n
        laidFor = -1
        painter.forget()
        paintGlass()
        contentDescription = if (n.locked) Locks.name(n) else n.title.ifBlank { n.plainBody().take(40).ifBlank { "Note" } }
        requestLayout()
        invalidate()
    }

    /**
     * What a search found in this note ([key] says which search of which version, so the same one isn't laid
     * out again); null when not searching.
     */
    fun light(key: String, m: () -> Search.Match?) {
        if (key == foundKey) return
        foundKey = key
        found = m()
        laidFor = -1
        requestLayout()
        invalidate()
    }

    /** Words found, in mustard on a soft mustard wash. */
    private class LitWords : android.text.style.CharacterStyle(), android.text.style.UpdateAppearance {
        override fun updateDrawState(tp: TextPaint) {
            tp.color = Retro.MUSTARD
            tp.bgColor = Retro.withAlpha(Retro.MUSTARD, 0.17f)
        }
    }

    private fun lit(s: CharSequence, spots: List<IntArray>): CharSequence {
        if (spots.isEmpty()) return s
        val b = android.text.SpannableStringBuilder(s)
        for (p in spots) if (p[0] < p[1] && p[1] <= b.length) b.setSpan(LitWords(), p[0], p[1], android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return b
    }

    /** The title, with the words found in it lit. */
    private fun titleText(t: String): CharSequence {
        val m = found ?: return t
        val lead = t.length - t.trimStart().length
        val s = t.trim()
        return lit(s, m.inTitle.map { intArrayOf(it.start - lead, it.end - lead) }.filter { it[0] >= 0 && it[1] <= s.length })
    }

    /** The whole card in the note's colour; with none of its own, faintly tinted in its first coloured label's. */
    private fun paintGlass() {
        val col = NoteColor.ALL[note.color]
        val label = if (col != 0) 0 else note.labels.firstNotNullOfOrNull { l -> Store.labelTint(l).takeIf { it != 0 } } ?: 0
        for (g in listOf(glass, slim)) {
            g.glow = null
            if (chosen) g.rimColor = Retro.MUSTARD else g.rimReset()
            g.fill = when {
                col != 0 -> Retro.withAlpha(Retro.blend(Retro.SHEET, col, 0.34f), 0.96f)
                label != 0 -> Retro.withAlpha(Retro.blend(Retro.SHEET, label, 0.1f), 0.94f)
                else -> Retro.withAlpha(Retro.SHEET, 0.94f)
            }
        }
    }

    /** Words as a card shows them: blank lines closed up, none at the start or end. */
    private fun tight(t: CharSequence): CharSequence {
        val sb = android.text.SpannableStringBuilder(t)
        var i = sb.length - 1
        while (i > 0) {
            if (sb[i] == '\n' && sb[i - 1].let { it == '\n' || it == ' ' || it == '\t' }) {
                // Spaces left on an empty line go with it.
                var j = i - 1
                while (j >= 0 && (sb[j] == ' ' || sb[j] == '\t')) j--
                if (j >= 0 && sb[j] == '\n') { sb.delete(j + 1, i + 1); i = j; continue }
            }
            i--
        }
        while (sb.isNotEmpty() && sb[0].isWhitespace()) sb.delete(0, 1)
        while (sb.isNotEmpty() && sb[sb.length - 1].isWhitespace()) sb.delete(sb.length - 1, sb.length)
        return sb
    }

    private fun sl(s: CharSequence, p: TextPaint, w: Int, lines: Int, spacing: Float = 1.12f): StaticLayout =
        StaticLayout.Builder.obtain(s, 0, s.length, p, w.coerceAtLeast(1))
            .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0f, spacing)
            .setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()

    private fun lay(w: Int) {
        laidFor = w
        if (compact) { layLine(); return }
        val inner = (w - 2 * pad).toInt()
        val n = note
        if (n.locked) { layLocked(inner); return }
        if (asReminder) { layReminder(inner); return }
        art = n.pageBlocks().firstOrNull { it.kind == Block.CANVAS } ?: n.blocks.firstOrNull { it.kind == Block.CANVAS && !it.isBlank }
        val pics = n.canvases.flatMap { b -> b.pics.sortedWith(compareBy({ it.y }, { it.x })) }
        cover = pics.firstNotNullOfOrNull { n.attachment(it.id) }
        morePhotos = (pics.size - 1).coerceAtLeast(0)
        if (!photos) { art = null; cover = null; morePhotos = 0 }
        photoH = cover?.let { a -> (w * Arrange.aspect(a)).coerceIn(w * 0.62f, w * 0.95f).toInt() }
            ?: art?.let { b -> (w * Arrange.bottom(b, n).coerceIn(0.3f, 1.3f)).toInt() } ?: 0
        // A card with a photo stays about square: a shorter title and fewer lines under the photo.
        val photo = cover != null
        title = n.title.takeIf { it.isNotBlank() }?.let { sl(titleText(it), titlePaint, inner, if (photo) 2 else 3, 1.05f) }
            ?: Titles.guess(n).takeIf { madeTitles && it.isNotEmpty() }?.let { sl(it, madePaint, inner, 2, 1.05f) }
        rows.clear()
        // Searching: the line the words were found on, lit, instead of the note's words.
        val snip = found?.let { Search.snippet(it) }
        if (snip != null) {
            val lead = when (snip.where) { Search.VOICE -> "Voice note · "; Search.CAPTION -> "On a canvas · "; else -> "" }
            val spots = snip.lit.map { intArrayOf(it[0] + lead.length, it[1] + lead.length) }
            val words = android.text.SpannableStringBuilder(lead).append(snip.text)
            if (lead.isNotEmpty()) words.setSpan(android.text.style.ForegroundColorSpan(Retro.DIM), 0, lead.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val text = lit(words, spots)
            if (snip.where == Search.ITEM) rows.add(Row(sl(text, bodyPaint, (inner - 24 * d).toInt(), 4), snip.checked, 0))
            else rows.add(Row(sl(text, bodyPaint, inner, 4, 1.18f), null, 0))
        }
        // Words and lists in the order they come, until the card is full.
        val ticked = NotesApp.prefs(context).tickedToBottom
        var lines = if (photo) minOf(maxBodyLines, 2) else maxBodyLines
        var shownItems = 0
        for (b in n.blocks) {
            if (lines <= 0 || snip != null) break
            val gap = if (rows.isEmpty()) 0f else 8 * d
            when (b.kind) {
                Block.TEXT -> if (b.text.isNotBlank()) {
                    val l = sl(tight(Format.styledBlock(b)), bodyPaint, inner, lines, 1.18f)
                    rows.add(Row(l, null, 0, gap = gap))
                    lines -= l.lineCount
                }
                Block.LIST -> if (b.items.isNotEmpty()) {
                    val open = if (ticked) b.items.filter { !it.checked } else b.items
                    val room = minOf(7 - shownItems, lines).coerceAtLeast(0)
                    val show = open.take(room)
                    for ((i, it) in show.withIndex()) {
                        // A numbered list shows its numbers where the circles would be.
                        val words = if (b.numbered) b.numberOf(b.items.indexOf(it)) + "  " + it.text else it.text.ifBlank { " " }
                        rows.add(Row(sl(words, bodyPaint, (inner - 24 * d - it.indent * 14 * d).toInt(), 2), if (b.numbered) null else it.checked, it.indent,
                            gap = if (i == 0) gap else 6 * d))
                    }
                    shownItems += show.size
                    lines -= show.size
                    // How many are ticked is told by the ring in the footer.
                    val left = open.size - show.size
                    if (left > 0) rows.add(Row(null, null, 0, more = "+ $left more", gap = 4 * d))
                }
            }
        }
        meta.clear()
        countTicks()
        if (items > 0) meta.add(Meta(null, "$ticks of $items", ticks.toFloat() / items))
        // Gone off and not dealt with: in brick, like everything past.
        if (n.remindAt > 0) meta.add(Meta(Glyphs.G.BELL, Reminders.describe(n).substringBefore(" ·"), tint = if (Reminders.overdue(n)) Reminders.PAST else 0))
        // A YouTube link in it: says so (nothing is loaded on the board).
        if (YouTube.any(n)) meta.add(Meta(Glyphs.G.PLAY, "Video"))
        for (l in n.labels.take(2)) meta.add(Meta(null, l, tint = Store.labelTint(l)))
        if (n.labels.size > 2) meta.add(Meta(null, "+${n.labels.size - 2}"))
    }

    /** A reminder: a circle to tick it off, what to remember, and when (in brick once it's gone off). */
    private fun layReminder(inner: Int) {
        art = null
        cover = null
        photoH = 0
        rows.clear()
        meta.clear()
        items = 0; ticks = 0
        title = sl(titleText(note.title.ifBlank { "Reminder" }), titlePaint, (inner - REMIND_INSET).toInt(), 3, 1.05f)
        val words = if (note.repeat == Repeat.NONE) Reminders.describe(note)
            else Reminders.repeating(note.remindAt, note.repeat, note.repeatEvery, note.repeatDays)
        meta.add(Meta(if (note.repeat == Repeat.NONE) Glyphs.G.BELL else Glyphs.G.CLOCK, words, tint = if (Reminders.overdue(note)) Reminders.PAST else 0))
        for (l in note.labels.take(2)) meta.add(Meta(null, l, tint = Store.labelTint(l)))
    }

    /** Shown as a reminder: made as one, with a time still to come (or gone by), not locked or in the trash. */
    private val asReminder get() = note.isReminder && note.remindAt > 0 && !note.locked && !note.inTrash
    private val REMIND_INSET get() = 32 * d
    /** Where a reminder's circle is, for a tap to find it. */
    private val tickRect = RectF()

    /** Locked: its title (or "Locked note") and a lock; nothing of what's in it, not even its labels. */
    private fun layLocked(inner: Int) {
        art = null
        cover = null
        photoH = 0
        rows.clear()
        meta.clear()
        items = 0; ticks = 0
        title = sl(if (note.title.isBlank()) Locks.name(note) else titleText(note.title), titlePaint, inner, 3, 1.05f)
        // A time capsule says when it opens instead.
        meta.add(if (note.opensAt > 0) Meta(Glyphs.G.CAPSULE, Capsule.describe(note)) else Meta(Glyphs.G.LOCK, "Locked"))
    }

    private fun countTicks() {
        val all = note.allItems.filter { it.text.isNotBlank() }
        items = all.size
        ticks = all.count { it.checked }
    }

    // The list's ring glides to its new place when you come back from ticking things off.
    private val ringSpring = Motion.settle(-1f)
    private var ringRun: Motion.Runner? = null

    private fun shownRing(k: Float): Float {
        if (ringSpring.value < 0f || !isAttachedToWindow || !Motion.on) { ringSpring.snap(k); return k }
        if (ringSpring.target != k) {
            ringSpring.to(k)
            ringRun?.cancel()
            ringRun = Motion.run(this, ringSpring, { invalidate() })
        }
        return ringSpring.value.coerceIn(0f, 1f)
    }

    /** A small ring, [k] of the way round in teal from the top (all the way: every item ticked). */
    private fun ring(c: Canvas, cx: Float, cy: Float, r: Float, kTo: Float) {
        val k = shownRing(kTo)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 2f * d
        ink.strokeCap = Paint.Cap.ROUND
        ink.color = Retro.withAlpha(Retro.INK, 0.16f)
        c.drawCircle(cx, cy, r, ink)
        if (k <= 0f) return
        ink.color = Retro.TEAL
        arc.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(arc, -90f, 360f * k.coerceAtMost(1f), false, ink)
    }

    /** The compact line: what it's called, and small marks for a list, photos, a drawing, a voice note, a video and a reminder. */
    private fun layLine() {
        val n = note
        lineTitled = n.title.isNotBlank()
        marks.clear()
        if (n.locked) { line = Locks.name(n); lineTitled = true; items = 0; ticks = 0; marks.add(if (n.opensAt > 0) Glyphs.G.CAPSULE else Glyphs.G.LOCK); return }
        val made = if (madeTitles && !lineTitled) Titles.guess(n) else ""
        if (made.isNotEmpty()) lineTitled = true
        line = made.ifEmpty { Sort.name(n) }.ifEmpty { if (n.images.isNotEmpty()) "Photo" else if (n.drawn) "Drawing" else if (n.voices.isNotEmpty()) "Voice note" else "Empty note" }
        countTicks()
        // A list with items says how far along it is instead (its ring).
        if (n.hasList && items == 0) marks.add(Glyphs.G.CHECKLIST)
        if (n.images.isNotEmpty()) marks.add(Glyphs.G.IMAGE)
        if (n.drawn) marks.add(Glyphs.G.BRUSH)
        if (n.voices.isNotEmpty()) marks.add(Glyphs.G.MIC)
        if (YouTube.any(n)) marks.add(Glyphs.G.PLAY)
        if (n.remindAt > 0) marks.add(Glyphs.G.BELL)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        if (laidFor != w) lay(w)
        if (compact) { setMeasuredDimension(w, (54 * d).toInt()); return }
        var h = 0f
        val bodyish = title != null || rows.isNotEmpty() || voiced() || meta.isNotEmpty()
        if (bodyish) h += pad - (if (photoH > 0) 2 * d else 0f)
        title?.let { h += it.height + (if (rows.isNotEmpty()) 7 * d else 0f) }
        for (r in rows) h += r.gap + rowHeight(r)
        if (voiced()) h += 10 * d + 30 * d
        if (meta.isNotEmpty()) h += 10 * d + 26 * d
        if (bodyish) h += pad
        // A photo card is square: the photo takes what the words leave (and all of it with no words).
        if (cover != null) photoH = if (bodyish) maxOf(w - h, w * 0.42f).toInt() else w
        h += photoH
        if (photoH > 0 && !bodyish) h = photoH.toFloat()
        // A note that's empty but for colour still shows as a small card.
        setMeasuredDimension(w, if (heightOverride > 0) heightOverride else maxOf(h.toInt(), (54 * d).toInt()))
    }

    /** A voice note's waveform shows (never a locked note's). */
    private fun voiced() = !note.locked && note.voices.isNotEmpty()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        rf.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.round(rf, (if (compact) 18 else 22) * d)
    }

    private fun rowHeight(r: Row): Float = when {
        r.more != null -> 18 * d
        r.checked == null -> r.layout!!.height.toFloat()
        else -> maxOf(r.layout!!.height.toFloat(), 18 * d)
    }

    /**
     * One line: the name on the left (a title in the display face, a first line in the body face),
     * the labels as small chips and the marks on the right, the name giving way to them.
     */
    private fun drawLine(c: Canvas) {
        slim.setBounds(0, 0, width, height)
        slim.draw(c)
        val cy = height / 2f
        var right = width - pad
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1.5f * d
        ink.color = Retro.DIM
        for (g in marks.asReversed()) {
            ink.color = if (g == Glyphs.G.BELL && Reminders.overdue(note)) Reminders.PAST else Retro.DIM
            Glyphs.draw(c, g, right - 8 * d, cy, 15 * d, ink)
            right -= 22 * d
        }
        if (marks.isNotEmpty()) right -= 4 * d
        if (items > 0) {
            val t = "$ticks/$items"
            val tw = chipPaint.measureText(t)
            c.drawText(t, right - tw, cy + 4 * d, chipPaint)
            ring(c, right - tw - 11 * d, cy, 5.5f * d, ticks.toFloat() / items)
            right -= tw + 24 * d
        }
        // Labels, as many as fit while the name keeps at least half the row.
        val keep = pad + (width - 2 * pad) * 0.5f
        for (l in (if (note.locked) emptyList() else note.labels).asReversed()) {
            val tint = Store.labelTint(l)
            val w = chipPaint.measureText(l) + 16 * d + (if (tint != 0) 9 * d else 0f)
            if (right - w < keep) break
            rf.set(right - w, cy - 11 * d, right, cy + 11 * d)
            ink.style = Paint.Style.FILL
            ink.color = if (tint != 0) Retro.withAlpha(tint, 0.17f) else Retro.withAlpha(Retro.INK, 0.07f)
            c.drawRoundRect(rf, 11 * d, 11 * d, ink)
            var tx = rf.left + 8 * d
            if (tint != 0) { ink.color = tint; c.drawCircle(tx + 2.5f * d, cy, 2.5f * d, ink); tx += 9 * d }
            c.drawText(l, tx, cy + 4 * d, chipPaint)
            right -= w + 5 * d
        }
        val p = if (lineTitled) titlePaint else bodyPaint
        val was = p.textSize
        if (lineTitled) p.textSize = 16 * d
        val shown = TextUtils.ellipsize(line, p, (right - pad - 6 * d).coerceAtLeast(0f), TextUtils.TruncateAt.END)
        c.drawText(shown, 0, shown.length, pad + 2 * d, cy + p.textSize * 0.35f, p)
        p.textSize = was
    }

    override fun onDraw(c: Canvas) {
        if (compact) drawLine(c) else drawCard(c)
        drawMerge(c)
    }

    /** Lit in mustard from inside, ringed, with "Drop to merge" in a small dark pill in the middle. */
    private fun drawMerge(c: Canvas) {
        val k = mergeK.value.coerceIn(0f, 1f)
        if (k < 0.01f) return
        val r = (if (compact) 18 else 22) * d
        mergeRect.set(0f, 0f, width.toFloat(), height.toFloat())
        ink.style = Paint.Style.FILL
        ink.color = Retro.withAlpha(Retro.MUSTARD, 0.16f * k)
        c.drawRoundRect(mergeRect, r, r, ink)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 2.2f * d
        ink.color = Retro.withAlpha(Retro.MUSTARD, k)
        mergeRect.inset(1.1f * d, 1.1f * d)
        c.drawRoundRect(mergeRect, r, r, ink)
        val words = "Drop to merge"
        val w = mergeText.measureText(words) + 28 * d
        val h = (if (compact) 26 else 32) * d
        mergeRect.set(width / 2f - w / 2f, height / 2f - h / 2f, width / 2f + w / 2f, height / 2f + h / 2f)
        ink.style = Paint.Style.FILL
        ink.color = Retro.withAlpha(Retro.BG, 0.86f * k)
        c.drawRoundRect(mergeRect, h / 2f, h / 2f, ink)
        mergeText.color = Retro.withAlpha(Retro.MUSTARD, k)
        c.drawText(words, width / 2f, height / 2f + 4.7f * d, mergeText)
    }

    /** Only its glass and colour, nothing on it (a card further back in a stack, as in Sort the pile). */
    var blank = false
        set(v) { if (v != field) { field = v; invalidate() } }
    /** A height it takes whatever it holds (so a stack's cards line up), or 0 for its own. */
    var heightOverride = 0
        set(v) { if (v != field) { field = v; requestLayout() } }

    private fun drawCard(c: Canvas) {
        glass.setBounds(0, 0, width, height)
        glass.draw(c)
        if (blank) return
        var y = 0f
        val b = art
        val a = cover
        if (photoH > 0 && (a != null || b != null)) {
            c.save()
            c.clipPath(clip)
            c.clipRect(0f, 0f, width.toFloat(), photoH.toFloat())
            if (a != null) painter.cover(c, a, width.toFloat(), photoH.toFloat()) else if (b != null) painter.draw(c, note, b, width.toFloat())
            c.restore()
            // More photos than the one shown: "+2" in a small dark pill on its corner.
            if (a != null && morePhotos > 0) {
                val t = "+$morePhotos"
                val tw = chipPaint.measureText(t)
                val right = width - 8 * d
                val bottom = photoH - 8 * d
                rf.set(right - tw - 16 * d, bottom - 22 * d, right, bottom)
                ink.style = Paint.Style.FILL
                ink.color = Retro.withAlpha(Retro.BG, 0.62f)
                c.drawRoundRect(rf, 11 * d, 11 * d, ink)
                val was = chipPaint.color
                chipPaint.color = Retro.INK
                c.drawText(t, rf.left + 8 * d, rf.bottom - 7 * d, chipPaint)
                chipPaint.color = was
            }
            y = photoH.toFloat() - 2 * d
        }
        val bodyish = title != null || rows.isNotEmpty() || voiced() || meta.isNotEmpty()
        if (!bodyish) return
        y += pad
        title?.let {
            val reminder = asReminder
            if (reminder) {
                // The circle to tick it off, by the first line.
                val cy = y + it.getLineBottom(0) / 2f
                val cx = pad + 11 * d
                tickRect.set(0f, cy - 26 * d, pad + REMIND_INSET, cy + 26 * d)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.8f * d
                ink.color = if (Reminders.overdue(note)) Reminders.PAST else Retro.withAlpha(Retro.INK, 0.5f)
                c.drawCircle(cx, cy, 10 * d, ink)
            }
            val x = if (reminder) pad + REMIND_INSET else pad
            c.save(); c.translate(x, y); it.draw(c); c.restore()
            y += it.height + (if (rows.isNotEmpty()) 7 * d else 0f)
        }
        for (r in rows) {
            y += r.gap
            if (r.more != null) { c.drawText(r.more, pad, y + 13 * d, metaPaint); y += 18 * d; continue }
            val l = r.layout!!
            if (r.checked == null) { c.save(); c.translate(pad, y); l.draw(c); c.restore(); y += l.height; continue }
            val x0 = pad + r.indent * 14 * d
            val rh = maxOf(l.height.toFloat(), 18 * d)
            val cy = y + minOf(rh, 18 * d) / 2f + 1 * d
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = 1.5f * d
            ink.color = Retro.withAlpha(Retro.INK, 0.4f)
            if (r.checked == true) {
                ink.style = Paint.Style.FILL; ink.color = Retro.TEAL
                c.drawCircle(x0 + 7.5f * d, cy, 7.5f * d, ink)
            } else c.drawCircle(x0 + 7.5f * d, cy, 7f * d, ink)
            c.save(); c.translate(x0 + 24 * d, y + (rh - l.height) / 2f)
            if (r.checked == true) bodyPaint.color = Retro.DIM
            l.draw(c)
            bodyPaint.color = Retro.blend(Retro.INK, Retro.DIM, 0.3f)
            c.restore()
            y += rh
        }
        if (voiced()) note.voices.firstOrNull()?.let { a ->
            y += 10 * d
            val cy = y + 15 * d
            ink.style = Paint.Style.FILL
            ink.color = Retro.withAlpha(Retro.ORANGE, 0.42f)
            c.drawCircle(pad + 15 * d, cy, 15 * d, ink)
            ink.color = Lens.on(Retro.ORANGE)
            ink.strokeWidth = 1.6f * d
            Glyphs.draw(c, Glyphs.G.PLAY, pad + 15.5f * d, cy, 13 * d, ink)
            val dur = Voice.duration(a.ms)
            val tw = metaPaint.measureText(dur)
            val x0 = pad + 38 * d
            val x1 = width - pad - tw - 8 * d
            val bars = if (a.wave.isNotEmpty()) a.wave else FloatArray(24) { 0.15f }
            val n = minOf(bars.size, ((x1 - x0) / (4.5f * d)).toInt().coerceAtLeast(4))
            val step = (x1 - x0) / n
            wave.strokeWidth = minOf(step * 0.55f, 2.6f * d)
            wave.color = Retro.ORANGE
            for (i in 0 until n) {
                val v = bars[i * bars.size / n]
                val h = maxOf(wave.strokeWidth, v * 22 * d)
                val x = x0 + i * step + step / 2f
                c.drawLine(x, cy - h / 2f, x, cy + h / 2f, wave)
            }
            c.drawText(dur, width - pad - tw, cy + 4.5f * d, metaPaint)
            y += 30 * d
        }
        if (meta.isNotEmpty()) {
            y += 10 * d
            val start = pad
            var x = start
            for (m in meta) {
                val g = m.glyph
                val extra = 18 * d + (if (g != null || m.ring >= 0f) 18 * d else if (m.tint != 0) 11 * d else 0f)
                // The first chip always shows, cut short with … if it must be.
                val s = if (x == start) android.text.TextUtils.ellipsize(m.text, metaPaint, width - pad - x - extra, android.text.TextUtils.TruncateAt.END).toString() else m.text
                val tw = metaPaint.measureText(s)
                val w = tw + extra
                if (x + w > width - pad && x > start) break
                rf.set(x, y, x + w, y + 26 * d)
                ink.style = Paint.Style.FILL
                ink.color = if (m.tint != 0) Retro.withAlpha(m.tint, 0.17f) else Retro.withAlpha(Retro.INK, 0.07f)
                c.drawRoundRect(rf, 13 * d, 13 * d, ink)
                var tx = x + 9 * d
                if (m.tint != 0 && g == null && m.ring < 0f) {
                    ink.color = m.tint
                    c.drawCircle(tx + 3 * d, rf.centerY(), 3 * d, ink)
                    tx += 11 * d
                }
                if (g != null) {
                    ink.color = if (m.tint != 0) m.tint else Retro.DIM
                    ink.strokeWidth = 1.5f * d
                    Glyphs.draw(c, g, tx + 6 * d, rf.centerY(), 13 * d, ink)
                    tx += 18 * d
                } else if (m.ring >= 0f) {
                    ring(c, tx + 6 * d, rf.centerY(), 5.5f * d, m.ring)
                    tx += 18 * d
                }
                // A tinted chip with a drawing (an overdue reminder) says it in its colour too.
                if (g != null && m.tint != 0) metaPaint.color = m.tint
                c.drawText(s, tx, rf.centerY() + 4.3f * d, metaPaint)
                metaPaint.color = Retro.DIM
                x += w + 6 * d
            }
        }
    }

    // ---- Touch: tap, hold, or slide sideways ----

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var sliding = false
    private var held = false
    private var canLift = false
    private var dragging = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var vt: android.view.VelocityTracker? = null
    private val holdLater = Runnable {
        held = true
        Motion.squeeze(this, 1f)
        Press.light(this, downX, downY, false)
        events.hold(this)
        // From here a move picks it up, rather than scrolling the board.
        canLift = events.canDrag(this)
        if (canLift) parent?.requestDisallowInterceptTouchEvent(true)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // On its way off the board: it's gone, whatever the finger does.
                if (flying) return false
                // Caught while still settling back: the finger takes it from where it is.
                settleRun?.cancel(); settleRun = null
                slideFrom = translationX
                downX = e.x; downY = e.y; sliding = false; held = false; canLift = false; dragging = false
                downRawX = e.rawX; downRawY = e.rawY
                vt?.recycle(); vt = android.view.VelocityTracker.obtain(); track(e)
                Motion.squeeze(this, 0.965f)
                Press.light(this, e.x, e.y, true)
                postDelayed(holdLater, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) { events.dragTo(this, e.rawX, e.rawY); return true }
                if (held && canLift && kotlin.math.hypot(e.rawX - downRawX, e.rawY - downRawY) > slop) {
                    dragging = true
                    events.lift(this, e.rawX, e.rawY)
                    return true
                }
                track(e)
                // From where the finger went down on the screen: the card's own coordinates move with it as it slides
                // (measured from those, every other move pulled it back, and it showed in two places at once).
                val dx = e.rawX - downRawX
                val dy = e.rawY - downRawY
                if (!sliding && !held && !events.selecting && abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.6f) {
                    sliding = true
                    removeCallbacks(holdLater)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    Press.light(this, e.x, e.y, false)
                    Motion.squeeze(this, 1f)
                }
                if (sliding) {
                    translationX = slideFrom + dx
                    alpha = (1f - abs(dx) / width * 0.9f).coerceIn(0.1f, 1f)
                    // Past the point where letting go archives it: a rising tick (and a soft one coming back).
                    val past = abs(dx) > width * 0.36f
                    if (past != pastArchive) { pastArchive = past; Buzz.buzz(this, if (past) Buzz.Kind.RISE else Buzz.Kind.SOFT) }
                } else if (abs(dx) > slop || abs(dy) > slop) {
                    removeCallbacks(holdLater)
                    Press.follow(this, e.x, e.y)
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(holdLater)
                if (dragging) { dragging = false; events.drop(this); return true }
                Motion.squeeze(this, 1f)
                Press.light(this, e.x, e.y, false)
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                if (sliding) {
                    val dx = translationX
                    if (abs(dx) > width * 0.36f || (abs(vx) > 1400 * d && vx * dx > 0)) flyOff(dx) else settle()
                } else if (!held && abs(e.x - downX) < slop && abs(e.y - downY) < slop) {
                    // A reminder's circle: ticked off, rather than opened.
                    if (asReminder && !compact && !events.selecting && tickRect.contains(e.x, e.y)) { Buzz.buzz(this, Buzz.Kind.CONFIRM); events.done(this); return true }
                    Buzz.buzz(this, Buzz.Kind.TICK)
                    events.tap(this)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(holdLater)
                if (dragging) { dragging = false; events.drop(this); return true }
                Motion.squeeze(this, 1f)
                Press.light(this, e.x, e.y, false)
                if (sliding) settle()
            }
        }
        return true
    }

    private var pastArchive = false

    /** How fast the finger goes, on the screen (not in the card, which moves under it). */
    private fun track(e: MotionEvent) {
        val m = MotionEvent.obtain(e)
        m.setLocation(e.rawX, e.rawY)
        vt?.addMovement(m)
        m.recycle()
    }

    private var settleRun: Motion.Runner? = null
    private var flying = false
    private var slideFrom = 0f

    private fun settle() {
        pastArchive = false
        val s = Motion.settle(1f)
        val fromX = translationX
        val fromA = alpha
        s.snap(0f); s.to(1f)
        settleRun?.cancel()
        settleRun = Motion.run(this, s, { k -> translationX = fromX * (1f - k); alpha = fromA + (1f - fromA) * k }, { settleRun = null })
    }

    private fun flyOff(dx: Float) {
        pastArchive = false
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        val s = Motion.leave(0f)
        s.to(1f)
        val fromX = translationX
        val to = (if (dx > 0) 1f else -1f) * width * 1.3f
        val fromA = alpha
        flying = true
        Motion.run(this, s, { k -> translationX = fromX + (to - fromX) * k; alpha = fromA * (1f - k) }, { flying = false; events.swiped(this) })
    }
}
