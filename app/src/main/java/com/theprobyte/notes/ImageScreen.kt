package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.LinearLayout

/**
 * A photo, filling the screen: pinch or double-tap to look closer. Crop and turn it, send it, or hold to
 * take it out of the note. A GIF plays here, and can be trimmed: drag the ends of its strip of frames.
 * (Its size and place in the note are set on the note's canvas.)
 *
 * Opened from a canvas, it grows out of the photo itself, from exactly where it sits ([spot] says
 * where that is on screen, in window coordinates), its corners squaring as it opens and the note
 * frosting behind; leaving, it shrinks back into its place.
 */
@SuppressLint("ViewConstructor")
class ImageScreen(host: MainActivity, private val note: Note, private var a: Attachment, private val readOnly: Boolean,
                  private val spot: ((Attachment) -> RectF?)? = null,
                  /** Opened by Crop on the note: straight to cropping, and back to the note once it's done or let be. */
                  private val straight: Boolean = false,
                  /** The note's photos changed after this closed (a crop undone from the pill): it shows them again. */
                  private val changed: () -> Unit = {}) : Screen(host) {
    private val d = resources.displayMetrics.density
    // Cropping straight away waits for the photo and for it to finish growing open (declared above init, which loads it).
    private var cropAsked = straight
    private var grown = false
    // Where it grows from (declared above init, which reads it).
    private val fromWin: RectF? = spot?.invoke(a)
    private val bg = android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK)
    private val view = Zoom(context)
    private val cropper = Cropper(context)
    private val dock = Ui.hbox(context)
    private val editDock = Ui.hbox(context)
    private val trimDock = Ui.vbox(context)
    private val strip = RangeStrip(context)
    private val trimSays = Ui.text(context, "Reading its frames…", 13.5f, Fonts.mono, Retro.DIM).apply { fontFeatureSettings = "tnum" }
    private var clip: Media.GifClip? = null
    private var clipJob: Media.Job? = null
    private var trimFrom = 0
    private var trimTo = 0
    private var playAt = 0
    private val play = Runnable { playStep() }
    private var full: Bitmap? = null
    private var saving = false

    override val way: Way get() = Way.RISE
    override val glass: Boolean get() = fromWin != null

    init {
        background = bg
        addView(view, LayoutParams(Ui.MATCH, Ui.MATCH))
        addView(cropper, LayoutParams(Ui.MATCH, Ui.MATCH))
        cropper.visibility = View.GONE
        dock.setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (16 * d).toInt())
        dock.gravity = android.view.Gravity.CENTER_VERTICAL
        dock.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() }.apply { size = 52 })
        dock.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        fun gap() = LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (10 * d).toInt() }
        // A GIF keeps its frames as they are: it isn't cropped.
        if (!readOnly && !Media.animated(a)) dock.addView(RoundButton(context, Glyphs.G.CROP) { startEdit() }.apply { size = 52 }, gap())
        // A GIF can be trimmed instead (an animated sticker can't: Android can't write those).
        if (!readOnly && a.file.endsWith(".gif")) dock.addView(RoundButton(context, Glyphs.G.TRIM) { startTrim() }.apply { size = 52 }, gap())
        dock.addView(RoundButton(context, Glyphs.G.SHARE) { send() }.apply { size = 52 }, gap())
        if (!readOnly) {
            dock.addView(HoldRound(context, Glyphs.G.TRASH, Retro.BRICK, 600L, { host.note("Hold to take this photo out") }) { remove() }
                .apply { size = 52 }, gap())
        }
        addView(dock, LayoutParams(Ui.MATCH, Ui.WRAP, android.view.Gravity.BOTTOM))

        // Editing: cancel on the left, turn and done on the right.
        editDock.setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (16 * d).toInt())
        editDock.gravity = android.view.Gravity.CENTER_VERTICAL
        editDock.addView(RoundButton(context, Glyphs.G.CLOSE) { endEdit() }.apply { size = 52 })
        editDock.addView(Ui.text(context, "Drag the corners to crop", 13.5f, Fonts.body, Retro.DIM).apply { gravity = android.view.Gravity.CENTER },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        editDock.addView(RoundButton(context, Glyphs.G.ROTATE) { cropper.turn() }.apply { size = 52 })
        editDock.addView(RoundButton(context, Glyphs.G.CHECK, filled = true) { saveEdit() }.apply { size = 60 }, gap())
        addView(editDock, LayoutParams(Ui.MATCH, Ui.WRAP, android.view.Gravity.BOTTOM))
        editDock.visibility = View.GONE

        // Trimming a GIF: its frames in a strip, the kept part between two handles; cancel, how long, keep.
        trimDock.setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (16 * d).toInt())
        trimDock.addView(strip, LinearLayout.LayoutParams(Ui.MATCH, (64 * d).toInt()).apply { bottomMargin = (12 * d).toInt() })
        val trimRow = Ui.hbox(context)
        trimRow.gravity = android.view.Gravity.CENTER_VERTICAL
        trimRow.addView(RoundButton(context, Glyphs.G.CLOSE) { endTrim() }.apply { size = 52 })
        trimSays.gravity = android.view.Gravity.CENTER
        trimRow.addView(trimSays, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        trimRow.addView(Ui.button(context, "Keep", filled = true) { saveTrim() })
        trimDock.addView(trimRow, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        addView(trimDock, LayoutParams(Ui.MATCH, Ui.WRAP, android.view.Gravity.BOTTOM))
        trimDock.visibility = View.GONE
        strip.onChange = { st, en, _ -> trimMoved(st, en) }
        load()
    }

    override fun dockHeight(): Int = (if (editDock.isShown) editDock else if (trimDock.isShown) trimDock else dock).height

    /** The full photo, read in the background, at up to 1.5 times the screen's size. */
    private fun load() {
        val px = (maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 1.5f).toInt()
        full = null
        Media.thumb(context, a, px) { b -> if (b != null) { full = b; view.set(b); cropSoon() } }?.let { full = it; view.set(it) }
        // Until then, the copy the note's canvas shows (most likely already in memory), so there's something to grow.
        if (full == null) {
            val want = a.file
            Media.thumb(context, a, resources.displayMetrics.widthPixels - (44 * d).toInt()) { b -> if (b != null && full == null && a.file == want) view.set(b) }
                ?.let { view.set(it) }
        }
        // A GIF (or a sticker) plays.
        view.movie = null
        if (Media.animated(a)) {
            val want = a.file
            Media.movie(context, a) { m -> if (m != null && a.file == want) view.movie = m }
        }
    }

    // ---- Coming and going: out of the photo on the canvas, and back into it ----

    private val grow = Motion.sheet(0f)
    private var growing: Motion.Runner? = null
    private var opened = false
    private val fitBox = RectF()
    private val morph = RectF()
    private val startBox = RectF()

    /** [r] (window coordinates) in this screen's own. */
    private fun local(r: RectF): RectF {
        val p = IntArray(2)
        (parent as? View)?.getLocationInWindow(p)
        return RectF(r).apply { offset(-(p[0] + left).toFloat(), -(p[1] + top).toFloat()) }
    }

    /** Where the whole photo sits once it's open: fitted to the screen. */
    private fun fitted(out: RectF) {
        val w = (view.shownW().takeIf { it > 0 } ?: a.w.takeIf { it > 0 } ?: 4).toFloat()
        val h = (view.shownH().takeIf { it > 0 } ?: a.h.takeIf { it > 0 } ?: 3).toFloat()
        val k = minOf(width / w, height / h)
        out.set((width - w * k) / 2f, (height - h * k) / 2f, (width + w * k) / 2f, (height + h * k) / 2f)
    }

    /** [k] 0 is the photo on its canvas ([r]), 1 the photo open; [to] is where 1 is. */
    private fun frame(k: Float, r: RectF, to: RectF) {
        val q = k.coerceIn(0f, 1f)
        morph.set(r.left + (to.left - r.left) * k, r.top + (to.top - r.top) * k, r.right + (to.right - r.right) * k, r.bottom + (to.bottom - r.bottom) * k)
        view.morph(morph, 12 * d * (1f - q))
        bg.alpha = (255 * q).toInt()
        dock.alpha = q
        editDock.alpha = q
        trimDock.alpha = q
        cropper.alpha = q
        under?.let { Motion.frost(it, q) }
    }

    override fun onShown() {
        if (opened) return
        opened = true
        val w = fromWin ?: run { grown = true; cropSoon(); return }
        bg.alpha = 0
        dock.alpha = 0f
        whenLaidOut {
            val r = local(w)
            fitted(fitBox)
            frame(0f, r, fitBox)
            grow.snap(0f)
            grow.to(1f)
            growing = Motion.run(this, grow, { k -> fitted(fitBox); frame(k, r, fitBox) }, { view.morph(null, 0f); bg.alpha = 255; dock.alpha = 1f; grown = true; cropSoon() })
        }
    }

    /** Asked for cropping straight away: once the photo is here and open, the crop frame. */
    private fun cropSoon() {
        if (!cropAsked || !grown || full == null) return
        cropAsked = false
        startEdit()
    }

    override fun leave(done: () -> Unit) {
        growing?.cancel()
        removeCallbacks(play)
        val w = spot?.invoke(a)
        // From wherever it shows now (zoomed in, or still opening).
        view.shownBox(startBox)
        val s0 = scaleX
        val x0 = translationX
        val c0 = corner
        if (w == null) {
            // Its place isn't on screen any more (taken out, say): it fades away instead.
            val s = Motion.leave(0f)
            s.to(1f)
            growing = Motion.run(this, s, { k ->
                alpha = 1f - k
                under?.let { Motion.frost(it, 1f - k) }
            }, done)
            return
        }
        val r = local(w)
        val back = Motion.sheet(1f)
        back.to(0f)
        growing = Motion.run(this, back, { k ->
            // After a back swipe it's still pulled aside a little: it straightens up on the way.
            val t = 1f - k.coerceIn(0f, 1f)
            val sc = s0 + (1f - s0) * t
            scaleX = sc; scaleY = sc
            translationX = x0 * (1f - t)
            corner = c0 * (1f - t)
            frame(k, r, startBox)
        }, done)
    }

    override fun backPull(p: Float, fromLeft: Boolean) {
        if (fromWin == null) return
        growing?.cancel()
        if (view.morphing) { view.morph(null, 0f); bg.alpha = 255; dock.alpha = 1f }
        val s = 1f - 0.09f * p
        pivotX = width / 2f
        pivotY = height * 0.6f
        scaleX = s; scaleY = s
        translationX = (if (fromLeft) 1f else -1f) * p * 18 * d
        corner = 30 * d * p
        under?.let { Motion.frost(it, 1f - 0.4f * p) }
    }

    override fun backSettle() {
        val s = Motion.settle(0f)
        s.to(1f)
        val s0 = scaleX
        val x0 = translationX
        val r0 = corner
        growing = Motion.run(this, s, { k ->
            val sc = s0 + (1f - s0) * k
            scaleX = sc; scaleY = sc
            translationX = x0 * (1f - k)
            corner = r0 * (1f - k)
            under?.let { Motion.frost(it, 0.6f + 0.4f * k) }
        })
    }

    // ---- Crop and turn ----

    private fun startEdit() {
        val b = full ?: return
        cropper.start(b)
        cropper.visibility = View.VISIBLE
        cropper.alpha = 0f
        Motion.show(cropper, true, 0f)
        view.visibility = View.INVISIBLE
        dock.visibility = View.GONE
        Motion.show(editDock, true)
    }

    private fun endEdit() {
        // Came only to crop: back to the note.
        if (straight) { host.pop(); return }
        Motion.show(cropper, false, 0f)
        view.visibility = View.VISIBLE
        editDock.visibility = View.GONE
        Motion.show(dock, true)
    }

    private fun saveEdit() {
        if (saving) return
        val turns = cropper.turns
        val crop = android.graphics.RectF(cropper.crop)
        if (turns == 0 && crop.width() > 0.995f && crop.height() > 0.995f) { endEdit(); return }
        saving = true
        host.note("Saving…")
        val old = a
        Media.edit(context, old, turns, crop) { got ->
            if (got == null) { saving = false; host.note("Couldn't save that photo"); return@edit }
            swap(old, got, "Photo cropped")
            endEdit()
        }
    }

    /** [old] becomes [got] in the note, where it was on its canvas; the old file is kept, so [said] can be undone. */
    private fun swap(old: Attachment, got: Attachment, said: String) {
        saving = false
        val at = note.attachments.indexOf(old)
        if (at < 0) return
        note.attachments[at] = got
        repoint(old.id, got.id)
        Store.put(context, note)
        a = got
        load()
        host.undo.show(said) {
            val i = note.attachments.indexOf(got)
            if (i >= 0) { note.attachments[i] = old; repoint(got.id, old.id); Store.put(context, note) }
            a = old
            if (isAttachedToWindow) load() else changed()
        }
    }

    // ---- Trimming a GIF ----

    private fun startTrim() {
        if (clipJob != null || trimDock.visibility == View.VISIBLE) return
        trimSays.text = "Reading its frames…"
        strip.thumbs = emptyList()
        strip.set(0f, 1f)
        strip.isEnabled = false
        dock.visibility = View.GONE
        Motion.show(trimDock, true)
        val want = a
        clipJob = Media.gifClip(context, want) { c ->
            clipJob = null
            if (c == null || a !== want || trimDock.visibility != View.VISIBLE) {
                if (c == null) { host.note("Couldn't read this GIF's frames"); endTrim() }
                return@gifClip
            }
            clip = c
            val n = c.frames.size
            // About a dozen frames along the strip, evenly spread.
            val show = minOf(n, 12)
            strip.thumbs = List(show) { c.frames[(it * n + n / 2) / show] }
            strip.minSpan = 1f / n
            strip.maxSpan = 1f
            strip.set(0f, 1f)
            strip.isEnabled = true
            trimFrom = 0; trimTo = n - 1; playAt = 0
            sayTrim()
            removeCallbacks(play)
            post(play)
        }
    }

    /** The handles moved: the kept frames change, and the preview loops only those (from the end you're moving). */
    private fun trimMoved(st: Float, en: Float) {
        val c = clip ?: return
        val n = c.frames.size
        val f = (st * n).toInt().coerceIn(0, n - 1)
        val t = (Math.ceil((en * n).toDouble()).toInt() - 1).coerceIn(f, n - 1)
        if (f == trimFrom && t == trimTo) return
        val movedEnd = t != trimTo && f == trimFrom
        trimFrom = f; trimTo = t
        playAt = if (movedEnd) t else f
        Buzz.buzz(this, Buzz.Kind.TICK)
        sayTrim()
        removeCallbacks(play)
        playStep()
    }

    private fun sayTrim() {
        val c = clip ?: return
        var kept = 0
        for (i in trimFrom..trimTo) kept += c.ms[i]
        trimSays.text = "%.1f s of %.1f s".format(kept / 1000f, c.totalMs / 1000f)
    }

    /** Shows the next kept frame, for as long as it lasts, round and round while trimming. */
    private fun playStep() {
        val c = clip ?: return
        if (trimDock.visibility != View.VISIBLE) return
        if (playAt < trimFrom || playAt > trimTo) playAt = trimFrom
        view.override = c.frames[playAt]
        strip.playhead = (playAt + 0.5f) / c.frames.size
        val ms = c.ms[playAt]
        playAt = if (playAt >= trimTo) trimFrom else playAt + 1
        postDelayed(play, ms.coerceAtLeast(20).toLong())
    }

    private fun endTrim() {
        removeCallbacks(play)
        clipJob?.stop()
        clipJob = null
        clip = null
        strip.thumbs = emptyList()
        strip.playhead = -1f
        view.override = null
        Motion.show(trimDock, false, 0f)
        trimDock.visibility = View.GONE
        Motion.show(dock, true)
    }

    private fun saveTrim() {
        val c = clip ?: return
        if (saving) return
        if (trimFrom == 0 && trimTo == c.frames.size - 1) { endTrim(); return }
        saving = true
        host.note("Trimming…")
        val old = a
        Media.trimGif(context, old, c.first(trimFrom), c.last(trimTo)) { got ->
            if (got == null) { saving = false; host.note("Couldn't trim that GIF"); return@trimGif }
            endTrim()
            swap(old, got, "GIF trimmed")
        }
    }

    /** For screenshots: trimming, its ends pulled in a little. */
    fun demoTrim() {
        startTrim()
        postDelayed({
            strip.set(0.18f, 0.74f)
            trimMoved(0.18f, 0.74f)
        }, 1200)
    }

    /** The photo on its canvas becomes [to] (cropped, or back as it was), in the same place and width. */
    private fun repoint(from: String, to: String) {
        for (b in note.canvases) for (p in b.pics) if (p.id == from) b.pics[b.pics.indexOf(p)] = Pic(to, p.x, p.y, p.w, p.r)
    }

    /** For screenshots: cropping, the frame pulled in a little and turned once. */
    fun demoEdit() {
        startEdit()
        postDelayed({ cropper.demo() }, 400)
    }

    override fun onLeaving() {
        removeCallbacks(play)
        clipJob?.stop()
        clipJob = null
    }

    override fun onBack(): Boolean {
        if (editDock.visibility == View.VISIBLE) { endEdit(); return true }
        if (trimDock.visibility == View.VISIBLE) { endTrim(); return true }
        return false
    }

    private fun send() {
        val u = Media.shareUri(a)
        val i = Intent(Intent.ACTION_SEND).setType(Media.mime(a.file)).putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri("", u)
        host.launchOutside(Intent.createChooser(i, null))
    }

    private fun remove() {
        val at = note.attachments.indexOf(a)
        val gone = a
        val block = note.canvases.firstOrNull { b -> b.pics.any { it.id == gone.id } }
        val pic = block?.pics?.firstOrNull { it.id == gone.id }
        val picAt = block?.pics?.indexOf(pic) ?: -1
        note.attachments.remove(gone)
        block?.pics?.remove(pic)
        Store.put(context, note)
        host.pop()
        host.undo.show("Photo taken out") {
            note.attachments.add(at.coerceIn(0, note.attachments.size), gone)
            if (block != null && pic != null) block.pics.add(picAt.coerceIn(0, block.pics.size), pic)
            note.tidyPics()
            Store.put(context, note)
            (host.top() as? NoteScreen)?.reload()
        }
    }

    /**
     * The photo to crop and turn: a frame with corners to drag (or drag inside it to move it), the rest
     * dimmed, thirds lines to line things up. Turning goes a quarter at a time, on a spring.
     */
    private class Cropper(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private var bmp: Bitmap? = null
        var turns = 0
            private set
        /** The crop, as parts of the turned photo (0 to 1 across and down). */
        val crop = android.graphics.RectF(0f, 0f, 1f, 1f)
        private val angle = Motion.follow(0f)
        private var turning: Motion.Runner? = null
        private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val dim = Paint()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val img = android.graphics.RectF()
        private val box = android.graphics.RectF()

        fun start(b: Bitmap) {
            bmp = b
            turns = 0
            crop.set(0f, 0f, 1f, 1f)
            angle.snap(0f)
            invalidate()
        }

        fun demo() { crop.set(0.08f, 0.1f, 0.86f, 0.78f); invalidate() }

        /** A quarter turn clockwise; the crop turns with the photo. */
        fun turn() {
            turns = (turns + 1) % 4
            val l = crop.left; val t = crop.top; val r = crop.right; val b = crop.bottom
            crop.set(1f - b, l, 1f - t, r)
            Buzz.buzz(this, Buzz.Kind.TICK)
            angle.to(angle.target + 90f)
            turning?.cancel()
            turning = Motion.run(this, angle, { invalidate() })
        }

        /** Where the turned photo sits on screen at [deg] degrees: fitted inside the room above the dock. */
        private fun fitFor(deg: Float, out: android.graphics.RectF): Float {
            val b = bmp ?: return 1f
            val side = Math.round(deg / 90f) % 2 != 0
            val w = if (side) b.height else b.width
            val h = if (side) b.width else b.height
            val padX = 24 * d
            val top = 90 * d
            val bottom = 130 * d
            val k = minOf((width - 2 * padX) / w, (height - top - bottom) / h)
            val cx = width / 2f
            val cy = top + (height - top - bottom) / 2f
            out.set(cx - w * k / 2f, cy - h * k / 2f, cx + w * k / 2f, cy + h * k / 2f)
            return k
        }

        override fun onDraw(c: Canvas) {
            val b = bmp ?: return
            val deg = angle.value
            // Between quarter turns the size eases from one fit to the next.
            val lo = (Math.floor(deg / 90.0) * 90).toFloat()
            val f = (deg - lo) / 90f
            val k0 = fitFor(lo, img)
            val k1 = fitFor(lo + 90f, box)
            val k = if (f < 0.001f) k0 else k0 + (k1 - k0) * f
            fitFor(Math.round(deg / 90f) * 90f, img)
            c.save()
            c.translate(img.centerX(), img.centerY())
            c.rotate(deg)
            c.scale(k, k)
            c.drawBitmap(b, -b.width / 2f, -b.height / 2f, p)
            c.restore()
            if (turning != null && kotlin.math.abs(angle.value - angle.target) > 0.5f) { postInvalidateOnAnimation(); return }
            // The frame, over the settled photo.
            box.set(img.left + crop.left * img.width(), img.top + crop.top * img.height(), img.left + crop.right * img.width(), img.top + crop.bottom * img.height())
            dim.color = Retro.withAlpha(android.graphics.Color.BLACK, 0.62f)
            c.drawRect(0f, 0f, width.toFloat(), box.top, dim)
            c.drawRect(0f, box.bottom, width.toFloat(), height.toFloat(), dim)
            c.drawRect(0f, box.top, box.left, box.bottom, dim)
            c.drawRect(box.right, box.top, width.toFloat(), box.bottom, dim)
            line.color = Retro.withAlpha(Retro.INK, 0.28f)
            line.strokeWidth = 1 * d
            for (i in 1..2) {
                val x = box.left + box.width() * i / 3f
                val y = box.top + box.height() * i / 3f
                c.drawLine(x, box.top, x, box.bottom, line)
                c.drawLine(box.left, y, box.right, y, line)
            }
            line.color = Retro.withAlpha(Retro.INK, 0.85f)
            line.strokeWidth = 1.4f * d
            c.drawRect(box, line)
            // Corners to hold: thick, in the accent.
            line.color = Retro.MUSTARD
            line.strokeWidth = 4 * d
            line.strokeCap = Paint.Cap.ROUND
            val L = 18 * d
            for ((x, y, sx, sy) in listOf(Quad(box.left, box.top, 1f, 1f), Quad(box.right, box.top, -1f, 1f), Quad(box.left, box.bottom, 1f, -1f), Quad(box.right, box.bottom, -1f, -1f))) {
                c.drawLine(x, y, x + sx * L, y, line)
                c.drawLine(x, y, x, y + sy * L, line)
            }
        }

        private data class Quad(val a: Float, val b: Float, val c: Float, val d: Float)

        // Which corner (0 to 3), or 4 for the middle (moving the frame), or -1.
        private var grab = -1
        private var lastX = 0f
        private var lastY = 0f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (img.width() <= 0f) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val reach = 34 * d
                    val corners = listOf(box.left to box.top, box.right to box.top, box.left to box.bottom, box.right to box.bottom)
                    grab = corners.indices.minByOrNull { kotlin.math.hypot(corners[it].first - e.x, corners[it].second - e.y) }
                        ?.takeIf { kotlin.math.hypot(corners[it].first - e.x, corners[it].second - e.y) < reach }
                        ?: if (box.contains(e.x, e.y)) 4 else -1
                    lastX = e.x; lastY = e.y
                    if (grab >= 0) { parent?.requestDisallowInterceptTouchEvent(true); Buzz.buzz(this, Buzz.Kind.SOFT) }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (grab < 0) return true
                    val dx = (e.x - lastX) / img.width()
                    val dy = (e.y - lastY) / img.height()
                    lastX = e.x; lastY = e.y
                    val min = 0.08f
                    when (grab) {
                        0 -> { crop.left = (crop.left + dx).coerceIn(0f, crop.right - min); crop.top = (crop.top + dy).coerceIn(0f, crop.bottom - min) }
                        1 -> { crop.right = (crop.right + dx).coerceIn(crop.left + min, 1f); crop.top = (crop.top + dy).coerceIn(0f, crop.bottom - min) }
                        2 -> { crop.left = (crop.left + dx).coerceIn(0f, crop.right - min); crop.bottom = (crop.bottom + dy).coerceIn(crop.top + min, 1f) }
                        3 -> { crop.right = (crop.right + dx).coerceIn(crop.left + min, 1f); crop.bottom = (crop.bottom + dy).coerceIn(crop.top + min, 1f) }
                        4 -> {
                            val mx = dx.coerceIn(-crop.left, 1f - crop.right)
                            val my = dy.coerceIn(-crop.top, 1f - crop.bottom)
                            crop.offset(mx, my)
                        }
                    }
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> grab = -1
            }
            return true
        }
    }

    /** The photo, fitted to the screen, then zoomed and moved by your fingers (springing back inside its edges). */
    private class Zoom(ctx: Context) : View(ctx) {
        private var bmp: Bitmap? = null
        /** A GIF playing in the photo's place. */
        var movie: android.graphics.drawable.AnimatedImageDrawable? = null
            set(v) {
                field?.let { it.stop(); it.callback = null }
                field = v
                v?.let { it.callback = this; it.start() }
                invalidate()
            }
        /** One frame shown in its place instead (trimming). */
        var override: Bitmap? = null
            set(v) { field = v; invalidate() }
        private val box = android.graphics.RectF()
        // Growing out of (or back into) its place on the canvas: drawn in [morphBox], corners rounded.
        private val morphBox = android.graphics.RectF()
        private var morphR = 0f
        var morphing = false
            private set
        private val round = android.graphics.Path()

        fun morph(r: android.graphics.RectF?, radius: Float) {
            morphing = r != null
            if (r != null) { morphBox.set(r); morphR = radius }
            invalidate()
        }

        /** The size of what it shows (0 before there's anything). */
        fun shownW() = bmp?.width ?: 0
        fun shownH() = bmp?.height ?: 0

        /** Where the photo shows on screen right now. */
        fun shownBox(out: android.graphics.RectF) {
            val b = bmp
            if (morphing) { out.set(morphBox); return }
            if (b == null || width == 0) { out.set(0f, 0f, width.toFloat(), height.toFloat()); return }
            val s = fit * scale
            out.set(0f, 0f, b.width * s, b.height * s)
            out.offset((width - b.width * s) / 2f + tx, (height - b.height * s) / 2f + ty)
        }
        private val m = Matrix()
        private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private var scale = 1f
        private var fit = 1f
        private var tx = 0f
        private var ty = 0f

        fun set(b: Bitmap) { bmp = b; reset(); invalidate() }

        private fun reset() {
            val b = bmp ?: return
            if (width == 0) return
            fit = minOf(width.toFloat() / b.width, height.toFloat() / b.height)
            scale = 1f
            tx = 0f; ty = 0f
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = reset()

        private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(det: ScaleGestureDetector): Boolean {
                val ns = (scale * det.scaleFactor).coerceIn(1f, 6f)
                val k = ns / scale
                // Zoom about the fingers.
                tx = (tx - (det.focusX - width / 2f)) * k + (det.focusX - width / 2f)
                ty = (ty - (det.focusY - height / 2f)) * k + (det.focusY - height / 2f)
                scale = ns
                clamp()
                invalidate()
                return true
            }
        })

        private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val to = if (scale > 1.5f) 1f else 2.5f
                val fx = e.x - width / 2f
                val fy = e.y - height / 2f
                val s0 = scale; val x0 = tx; val y0 = ty
                val tx1 = if (to == 1f) 0f else (x0 - fx) * (to / s0) + fx
                val ty1 = if (to == 1f) 0f else (y0 - fy) * (to / s0) + fy
                val sp = Motion.sheet(0f)
                sp.to(1f)
                Motion.run(this@Zoom, sp, { k ->
                    scale = s0 + (to - s0) * k
                    tx = x0 + (tx1 - x0) * k
                    ty = y0 + (ty1 - y0) * k
                    invalidate()
                }, { clamp(); invalidate() })
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (scale <= 1f) return false
                tx -= dx; ty -= dy
                clamp()
                invalidate()
                return true
            }
        })

        private fun clamp() {
            val b = bmp ?: return
            val w = b.width * fit * scale
            val h = b.height * fit * scale
            val mx = maxOf(0f, (w - width) / 2f)
            val my = maxOf(0f, (h - height) / 2f)
            tx = tx.coerceIn(-mx, mx)
            ty = ty.coerceIn(-my, my)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            scaler.onTouchEvent(e)
            taps.onTouchEvent(e)
            if (scale > 1f) parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun verifyDrawable(who: android.graphics.drawable.Drawable): Boolean = who === movie || super.verifyDrawable(who)

        override fun onAttachedToWindow() { super.onAttachedToWindow(); movie?.start() }
        override fun onDetachedFromWindow() { movie?.stop(); super.onDetachedFromWindow() }

        override fun onDraw(c: Canvas) {
            val b = bmp ?: return
            shownBox(box)
            if (morphing) {
                c.save()
                round.reset()
                round.addRoundRect(box, morphR, morphR, android.graphics.Path.Direction.CW)
                c.clipPath(round)
            }
            val o = override
            val mv = movie
            when {
                o != null -> c.drawBitmap(o, null, box, p)
                mv != null -> { mv.setBounds(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt()); mv.draw(c) }
                else -> {
                    m.reset()
                    m.postScale(box.width() / b.width, box.height() / b.height)
                    m.postTranslate(box.left, box.top)
                    c.drawBitmap(b, m, p)
                }
            }
            if (morphing) c.restore()
        }
    }
}
