package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Small builders for Notes' views, so every screen reads like a list of what's on it. */
object Ui {
    private val walkM = android.graphics.Matrix()

    /**
     * Where [v] shows inside [ancestor], as drawn: its own scale and every parent's scale and offset on
     * the way up count (a card pressed small is as small as it looks), but not [ancestor]'s own.
     */
    fun rectIn(v: View, ancestor: View): android.graphics.RectF {
        val r = android.graphics.RectF(0f, 0f, v.width.toFloat(), v.height.toFloat())
        var x: View = v
        while (x !== ancestor) {
            walkM.set(x.matrix)
            walkM.mapRect(r)
            r.offset(x.left.toFloat(), x.top.toFloat())
            val p = x.parent as? View ?: break
            r.offset(-p.scrollX.toFloat(), -p.scrollY.toFloat())
            x = p
        }
        return r
    }

    const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    fun dp(ctx: Context, v: Float) = (v * ctx.resources.displayMetrics.density).roundToInt()
    fun View.dp(v: Float) = Ui.dp(context, v)

    fun text(ctx: Context, s: CharSequence, sp: Float = 15f, face: android.graphics.Typeface = Fonts.body, color: Int = Retro.INK) =
        TextView(ctx).apply {
            text = s
            typeface = face
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            setLineSpacing(0f, 1.15f)
        }

    fun title(ctx: Context, s: CharSequence, sp: Float = 30f) = text(ctx, s, sp, Fonts.display).apply {
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    /** A small spaced-out caption in capitals, like Bloom's section labels. */
    fun label(ctx: Context, s: String) = text(ctx, s.uppercase(), 11f, Fonts.bodyMedium, Retro.DIM).apply {
        letterSpacing = 0.16f
    }

    fun vbox(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun hbox(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(w: Int = MATCH, h: Int = WRAP, top: Int = 0, bottom: Int = 0, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = top; bottomMargin = bottom }

    /** Taps press to about 0.92× and bounce back, as everywhere in Bloom. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, scale: Float = 0.93f) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> Press.down(view, e.x, e.y, scale)
                MotionEvent.ACTION_MOVE -> Press.follow(view, e.x, e.y)
                MotionEvent.ACTION_UP -> Press.up(view, e.x, e.y, true)
                MotionEvent.ACTION_CANCEL -> Press.up(view, e.x, e.y, false)
            }
            false
        }
    }

    /**
     * A pill button of the search bar's glass. [filled] is a main action: its edge and words take the
     * accent (mustard, or the wallpaper's strongest colour), with only a breath of it in the glass.
     * With a [glyph], the line drawing takes the accent and the words stay plain.
     */
    fun button(ctx: Context, s: String, filled: Boolean = false, accent: Int = Retro.MUSTARD, glyph: Glyphs.G? = null,
               onClick: (View) -> Unit): LensButton {
        val t = LensButton(ctx)
        t.text = s
        t.typeface = Fonts.bodyMedium
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        t.setTextColor(if (filled && glyph == null) Lens.on(accent) else Retro.INK)
        t.gravity = Gravity.CENTER
        t.isSingleLine = true
        t.glyphColor = if (filled) Lens.on(accent) else Retro.INK
        t.glyph = glyph
        t.background = Lens(ctx.resources.displayMetrics.density, if (filled) accent else null).apply { tint = 0.32f }
        pressable(t)
        t.setOnClickListener {
            Buzz.buzz(it, Buzz.Kind.TICK)
            onClick(it)
        }
        return t
    }

    /** A plain word that acts as a button ("Edit", "Cancel"). */
    fun link(ctx: Context, s: String, color: Int = Retro.INK, onClick: (View) -> Unit): TextView {
        val t = text(ctx, s, 15f, Fonts.bodyMedium, color)
        t.setPadding(dp(ctx, 12f), dp(ctx, 10f), dp(ctx, 12f), dp(ctx, 10f))
        pressable(t)
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick(it) }
        return t
    }

    /**
     * A real EditText (so the keyboard works) with no background, laid in a glass pill by [pill].
     * Gboard is told never to learn what's typed, and nothing typed in Notes is offered to other apps' autofill.
     */
    fun input(ctx: Context, hint: String, secret: Boolean = false, mono: Boolean = false, multiline: Boolean = false): EditText {
        val e = EditText(ctx)
        e.background = null
        e.hint = hint
        e.setHintTextColor(Retro.FAINT)
        e.setTextColor(Retro.INK)
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (mono) 15.5f else 16.5f)
        e.setPadding(0, dp(ctx, 4f), 0, dp(ctx, 4f))
        e.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            (if (multiline) 0 else EditorInfo.IME_ACTION_NEXT)
        // Single line first: set after a password type, it swaps the dots for plain text.
        if (!multiline) e.isSingleLine = true
        e.inputType = when {
            secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        // After the input type: setting a password type swaps in a monospace font of its own.
        e.typeface = if (mono) Fonts.mono else Fonts.body
        e.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        e.highlightColor = Retro.withAlpha(Retro.MUSTARD, 0.4f)
        return e
    }

    /** Shows or hides what's typed in a secret field, keeping the cursor where it was. */
    fun reveal(e: EditText, show: Boolean) {
        val sel = e.selectionEnd
        e.inputType = InputType.TYPE_CLASS_TEXT or
            if (show) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
        e.typeface = Fonts.mono
        if (sel >= 0) e.setSelection(sel.coerceAtMost(e.text.length))
    }

    /** A glass pill holding a caption, then [content], then optional small buttons on the right. */
    fun pill(ctx: Context, caption: String?, content: View, vararg trailing: View): LinearLayout {
        detach(content)
        val row = hbox(ctx)
        // Sunk into the surface: it's somewhere to type (or a value to read and copy).
        row.background = Glass(dp(ctx, 22f).toFloat(), ctx.resources.displayMetrics.density, null, Glass.Depth.WELL)
        row.setPadding(dp(ctx, 18f), dp(ctx, 10f), dp(ctx, 8f), dp(ctx, 10f))
        val col = vbox(ctx)
        if (caption != null) col.addView(label(ctx, caption))
        col.addView(content, lp())
        row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
        for (t in trailing) row.addView(t)
        return row
    }

    /** A captioned row for Settings: a title, a quieter line under it, and an optional control on the right. */
    fun row(ctx: Context, title: String, sub: String? = null, right: View? = null, onClick: ((View) -> Unit)? = null): LinearLayout {
        val r = hbox(ctx)
        r.setPadding(0, dp(ctx, 12f), 0, dp(ctx, 12f))
        val col = vbox(ctx)
        col.addView(text(ctx, title, 16f))
        if (sub != null) col.addView(text(ctx, sub, 13f, Fonts.body, Retro.DIM), lp(top = dp(ctx, 2f)))
        // Room between the words and what's on the right (a chevron, a switch), so they never touch.
        r.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (right != null) rightMargin = dp(ctx, 16f) })
        if (right != null) { detach(right); r.addView(right) }
        if (onClick != null) {
            r.isClickable = true
            r.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick(it) }
        }
        return r
    }

    /** A pill-shaped choice: plain glass when it's not chosen, glass tinted mustard when [on]. */
    fun paintPill(t: TextView, on: Boolean, accent: Int = Retro.MUSTARD) {
        val d = t.resources.displayMetrics.density
        t.typeface = if (on) Fonts.bodyMedium else Fonts.body
        t.setTextColor(if (on) Lens.on(accent) else Retro.withAlpha(Retro.INK, 0.86f))
        val lens = t.background as? Lens ?: Lens(d).also { t.background = it }
        lens.accent = if (on) accent else null
    }

    /** Redraws [v] and everything in it (after a change to how things look, like icon colours). */
    fun redrawAll(v: View) {
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) redrawAll(v.getChildAt(i))
    }

    /** Takes a view out of wherever it was, so a rebuilt form can reuse it. */
    fun detach(v: View) { (v.parent as? ViewGroup)?.removeView(v) }

    /** A row of pills, one chosen; scrolls sideways when it doesn't fit. */
    fun pills(ctx: Context, options: List<String>, current: Int, faces: ((Int) -> android.graphics.Typeface)? = null,
              onPick: (Int) -> Unit): HorizontalScrollView {
        val hs = HorizontalScrollView(ctx)
        hs.isHorizontalScrollBarEnabled = false
        hs.overScrollMode = View.OVER_SCROLL_NEVER
        // Choices that run past the edge fade out there, so it reads as "more this way".
        hs.isHorizontalFadingEdgeEnabled = true
        hs.setFadingEdgeLength(dp(ctx, 28f))
        val row = PillRow(ctx)
        options.forEachIndexed { i, o ->
            val t = TextView(ctx)
            t.text = o
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            t.setPadding(dp(ctx, 14f), dp(ctx, 7f), dp(ctx, 14f), dp(ctx, 7f))
            // With [faces], each choice is written in its own typeface (Settings › Look › Font).
            t.typeface = faces?.invoke(i) ?: Fonts.body
            row.pill(t)
            pressable(t)
            t.setOnClickListener {
                if (row.chosen == i) return@setOnClickListener
                Buzz.buzz(it, Buzz.Kind.SOFT)
                row.choose(i)
                onPick(i)
            }
            row.addView(t, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(ctx, 8f) })
        }
        row.choose(current, animate = false)
        hs.addView(row)
        return hs
    }

    /** Captioned pills. */
    fun pillsRow(ctx: Context, name: String, options: List<String>, current: Int, faces: ((Int) -> android.graphics.Typeface)? = null,
                 onPick: (Int) -> Unit): View {
        val box = vbox(ctx)
        box.setPadding(0, dp(ctx, 12f), 0, dp(ctx, 4f))
        box.addView(label(ctx, name))
        box.addView(pills(ctx, options, current, faces, onPick), lp(top = dp(ctx, 8f)))
        return box
    }

    /** Captioned slider with its value on the right. */
    fun sliderRow(ctx: Context, name: String, min: Int, max: Int, current: Int, format: (Int) -> String, onChange: (Int, Boolean) -> Unit): View {
        val box = vbox(ctx)
        box.setPadding(0, dp(ctx, 12f), 0, 0)
        val head = hbox(ctx)
        head.addView(label(ctx, name), LinearLayout.LayoutParams(0, WRAP, 1f))
        val value = text(ctx, format(current), 13f, Fonts.bodyMedium)
        head.addView(value)
        box.addView(head)
        box.addView(GlassSlider(ctx, min, max, current) { v, final ->
            value.text = format(v)
            onChange(v, final)
        }, lp(h = dp(ctx, 36f)))
        return box
    }

    /** A scrolling column with room at the bottom. */
    fun scroller(ctx: Context, content: View): ScrollView = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        isFillViewport = true
        addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    /** The left-right shake for "that's not it", with one buzz. */
    fun shake(v: View) {
        Buzz.buzz(v, Buzz.Kind.REJECT)
        val d = v.resources.displayMetrics.density
        v.animate().cancel()
        val a = android.animation.ObjectAnimator.ofFloat(v, View.TRANSLATION_X, 0f, -14 * d, 12 * d, -9 * d, 6 * d, -3 * d, 0f)
        a.duration = 420
        a.start()
    }
}

/**
 * A row of pills, one chosen. Its tinted glass slides to the one you pick: the edge in front goes
 * first and the one behind catches up, so it stretches a little on the way, and each pill's words take
 * the tint's colour as it passes under them.
 */
@SuppressLint("ViewConstructor")
open class PillRow(ctx: Context, accent: Int = Retro.MUSTARD) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val glass = Lens(d, accent)
    private val plain = Retro.withAlpha(Retro.INK, 0.86f)
    private val lit = Lens.on(accent)
    private var p = Motion.pop(1f)
    private var run: Motion.Runner? = null
    private var fromL = 0f; private var fromR = 0f
    private var toL = 0f; private var toR = 0f
    private var curL = 0f; private var curR = 0f
    private var rightward = true
    private var placed = false
    private val mix = HashMap<View, Float>()
    var chosen = -1
        private set

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
    }

    /** Makes [t] one of the pills: its own clear glass, the words plain until the tint reaches them. */
    fun pill(t: TextView) {
        t.background = Lens(d)
        t.setTextColor(plain)
    }

    /** Picks [i]: the tint slides over to it ([animate]), or is simply there. */
    fun choose(i: Int, animate: Boolean = true) {
        chosen = i
        val t = getChildAt(i)
        if (t == null || t.width == 0 || !placed || !animate) { place(); return }
        fromL = curL; fromR = curR
        toL = t.left.toFloat(); toR = t.right.toFloat()
        rightward = toL + toR > fromL + fromR
        run?.cancel()
        p = Motion.pop(0f)
        p.to(1f)
        run = Motion.run(this, p, { frame() }, { run = null })
    }

    private fun place() {
        val t = getChildAt(chosen) ?: return
        placed = t.width > 0
        curL = t.left.toFloat(); curR = t.right.toFloat()
        toL = curL; toR = curR
        recolor()
        invalidate()
    }

    private fun frame() {
        val k = p.value
        // Behind starts late and catches up; past 1 (the overshoot) both edges go together.
        val behind = if (k >= 1f) k else ((k - 0.18f) / 0.82f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        val kl = if (rightward) behind else k
        val kr = if (rightward) k else behind
        curL = fromL + (toL - fromL) * kl
        curR = fromR + (toR - fromR) * kr
        recolor()
        invalidate()
    }

    private fun recolor() {
        for (i in 0 until childCount) {
            val t = getChildAt(i) as? TextView ?: continue
            val w = t.width.toFloat()
            val k = if (w <= 0f) (if (i == chosen) 1f else 0f) else ((minOf(curR, t.right.toFloat()) - maxOf(curL, t.left.toFloat())) / w).coerceIn(0f, 1f)
            val was = mix[t]
            if (was != null && kotlin.math.abs(was - k) < 0.02f && k != 0f && k != 1f) continue
            if (was == k) continue
            mix[t] = k
            t.setTextColor(Retro.blend(plain, lit, k))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (run == null) place()
    }

    // A pressed pill shrinks a little; the tint under it is redrawn to shrink with it.
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (child === getChildAt(chosen)) invalidate()
    }

    override fun dispatchDraw(c: Canvas) {
        val t = getChildAt(chosen)
        if (t != null && placed && curR > curL) {
            val s = t.scaleX
            c.save()
            c.scale(s, s, (curL + curR) / 2f, (t.top + t.bottom) / 2f)
            glass.setBounds(curL.toInt(), t.top, curR.toInt(), t.bottom)
            glass.draw(c)
            c.restore()
        }
        super.dispatchDraw(c)
    }
}

/** On/off, drawn: a small track and a knob that springs across. Mustard when on. */
@SuppressLint("ViewConstructor")
class Toggle(ctx: Context, on: Boolean, private val onChange: (Boolean) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val spring = Spring(if (on) 1f else 0f)
    // The phone's animation speed counts here too: with animations off, the knob is simply across.
    private val clock = Motion.Clock()
    var on = on
        private set

    init {
        isClickable = true
        setOnClickListener { set(!this.on, true) }
    }

    fun set(v: Boolean, fromUser: Boolean = false) {
        if (v == on) return
        on = v
        spring.to(if (v) 1f else 0f)
        clock.rest()
        if (fromUser) {
            Buzz.buzz(this, Buzz.Kind.SOFT)
            onChange(v)
        }
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((52 * d).toInt(), (32 * d).toInt())

    override fun onDraw(c: Canvas) {
        val moving = spring.step(clock.dt(), clock.nowMs)
        val f = spring.value.coerceIn(-0.1f, 1.1f)
        val h = 26 * d
        r.set(3 * d, (height - h) / 2f, width - 3 * d, (height + h) / 2f)
        p.style = Paint.Style.FILL
        p.color = Retro.blend(Retro.withAlpha(Retro.INK, 0.14f), Retro.MUSTARD, f.coerceIn(0f, 1f))
        c.drawRoundRect(r, h / 2, h / 2, p)
        val kr = h / 2 - 3 * d
        val x = r.left + h / 2 + (r.width() - h) * f
        p.color = if (f > 0.5f) Retro.BG else Retro.INK
        c.drawCircle(x, r.centerY(), kr, p)
        if (moving) postInvalidateOnAnimation() else clock.rest()
    }
}

/** A plain slider: cream knob on a thin track, mustard fill. Ticks lightly every tenth of the way. */
@SuppressLint("ViewConstructor")
class GlassSlider(
    ctx: Context,
    private val min: Int,
    private val max: Int,
    start: Int,
    private val onChange: (Int, Boolean) -> Unit,
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var v = start.coerceIn(min, max)
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = 4f * d }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastTick = v
    private var pressed = 0f
    private val pad get() = 12f * d
    private fun frac() = (v - min) / (max - min).toFloat()

    fun set(value: Int) {
        v = value.coerceIn(min, max)
        lastTick = v
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        val x0 = pad
        val x1 = width - pad
        val xv = x0 + (x1 - x0) * frac()
        track.color = Retro.withAlpha(Retro.INK, 0.18f)
        c.drawLine(x0, cy, x1, cy, track)
        track.color = Retro.MUSTARD
        c.drawLine(x0, cy, xv, cy, track)
        knob.color = Retro.INK
        c.drawCircle(xv, cy, (10f + 2f * pressed) * d, knob)
    }

    private fun press(on: Boolean) {
        val a = android.animation.ValueAnimator.ofFloat(pressed, if (on) 1f else 0f)
        a.duration = 160L
        a.addUpdateListener { pressed = it.animatedValue as Float; invalidate() }
        a.start()
    }

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    private fun inScroller(): Boolean {
        var p = parent
        while (p is View) {
            if (p is ScrollView && (p.canScrollVertically(1) || p.canScrollVertically(-1))) return true
            p = p.parent
        }
        return false
    }

    private fun startDrag(x: Float) {
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        press(true)
        move(x, false)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                dragging = false
                // In a scrolling list it waits to see which way you're going; otherwise it's yours at once.
                if (!inScroller()) startDrag(e.x)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    val dx = abs(e.x - downX)
                    val dy = abs(e.y - downY)
                    if (dx > slop && dx > dy) startDrag(e.x) else return true
                }
                move(e.x, false)
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) startDrag(e.x)
                move(e.x, true)
                press(false)
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) { move(e.x, true); press(false) }
                dragging = false
            }
        }
        return true
    }

    private fun move(x: Float, final: Boolean) {
        val f = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        val nv = (min + f * (max - min)).roundToInt()
        if (nv != v || final) {
            v = nv
            val step = maxOf(1, (max - min) / 10)
            if (nv / step != lastTick / step) { Buzz.buzz(this, Buzz.Kind.SOFT); lastTick = nv }
            invalidate()
            onChange(v, final)
        }
    }
}

/** A thin ring: fills to [progress] (0..1), or spins when [spinning], in [color]. */
class RingView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()
    var stroke = 3f
    var color = Retro.MUSTARD
    var track = Retro.withAlpha(Retro.INK, 0.12f)
    var progress = 0f
        set(v) { field = v; invalidate() }
    var spinning = false
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val s = stroke * d
        r.set(s, s, width - s, height - s)
        p.strokeWidth = s
        p.color = track
        c.drawOval(r, p)
        p.color = color
        if (spinning) {
            val t = (System.nanoTime() / 1_000_000L % 1100L) / 1100f
            c.drawArc(r, t * 360f - 90f, 100f, false, p)
            postInvalidateOnAnimation()
        } else {
            c.drawArc(r, -90f, 360f * progress.coerceIn(0f, 1f), false, p)
        }
    }
}

/** A glass button, with a line drawing before its words when it has a [glyph] (Copy password's two sheets). */
class LensButton(ctx: Context) : TextView(ctx) {
    private val d = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    var glyph: Glyphs.G? = null
        set(v) { field = v; pad(); invalidate() }
    var glyphColor = Retro.INK
        set(v) { field = v; invalidate() }

    // Changing what it says: the old words lift away as the new ones rise in (and a check draws itself).
    private var oldText: CharSequence? = null
    private var oldGlyph: Glyphs.G? = null
    private var oldGlyphColor = 0
    private var oldTextColor = 0
    private var morph = 1f
    private var morphRun: Motion.Runner? = null

    init { pad() }

    private fun pad() {
        val g = if (glyph != null) 26 * d else 0f
        setPadding((20 * d + g).toInt(), (12 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
    }

    /** Says [words] (with [g] in [gColor]) instead, the old words lifting away as these rise in. */
    fun swap(words: String, g: Glyphs.G?, gColor: Int = glyphColor) {
        if (text.toString() == words && glyph == g) return
        oldText = text
        oldGlyph = glyph
        oldGlyphColor = glyphColor
        oldTextColor = currentTextColor
        text = words
        glyph = g
        glyphColor = gColor
        val s = Motion.text(0f)
        s.to(1f)
        morphRun?.cancel()
        morph = 0f
        morphRun = Motion.run(this, s, { v -> morph = v; invalidate() }, { morph = 1f; oldText = null; invalidate() })
    }

    override fun onDraw(c: Canvas) {
        val old = oldText
        if (old == null || morph >= 1f) { content(c, 1f); return }
        val out = (morph / 0.55f).coerceIn(0f, 1f)
        val inn = ((morph - 0.25f) / 0.75f).coerceIn(0f, 1f)
        val rise = 9 * d
        val l = scrollX.toFloat(); val t = scrollY.toFloat()
        if (out < 1f) {
            c.saveLayerAlpha(l, t, l + width, t + height, (255 * (1f - out)).toInt())
            c.translate(0f, -rise * out)
            // The old words where they sat (with the old glyph's room on the left, if it had one).
            val padL = 20 * d + (if (oldGlyph != null) 26 * d else 0f)
            val tw = paint.measureText(old, 0, old.length)
            val x = l + padL + (width - padL - 20 * d - tw) / 2f
            oldGlyph?.let { g ->
                ink.color = oldGlyphColor
                ink.strokeWidth = 1.9f * d
                Glyphs.draw(c, g, x - 15 * d, t + height / 2f, 18 * d, ink)
            }
            val was = paint.color
            paint.color = oldTextColor
            c.drawText(old, 0, old.length, x, t + baseline.toFloat(), paint)
            paint.color = was
            c.restore()
        }
        if (inn > 0f) {
            c.saveLayerAlpha(l, t, l + width, t + height, (255 * inn).toInt())
            c.translate(0f, rise * (1f - inn))
            content(c, inn)
            c.restore()
        }
    }

    /** The glyph and words as they are now ([k]: how far a new check has drawn itself). */
    private fun content(c: Canvas, k: Float) {
        glyph?.let { g ->
            val tw = paint.measureText(text, 0, text.length)
            // A single line scrolls its canvas sideways to centre the words: follow it.
            val left = scrollX + paddingLeft + (width - paddingLeft - paddingRight - tw) / 2f
            ink.color = glyphColor
            ink.strokeWidth = 1.9f * d
            if (g == Glyphs.G.CHECK && k < 1f) Glyphs.drawCheck(c, left - 15 * d, scrollY + height / 2f, 18 * d, ink, k)
            else Glyphs.draw(c, g, left - 15 * d, scrollY + height / 2f, 18 * d, ink)
        }
        super.onDraw(c)
    }
}

/** Light gathering under your thumb on glass you press (a button, a Settings tile), and leaving as you let go. */
object Press {
    private val springs = java.util.WeakHashMap<View, Spring>()
    private val runs = java.util.WeakHashMap<View, Motion.Runner>()

    private val waiting = java.util.WeakHashMap<View, Runnable>()
    /** How long a finger rests before the press shows: a scroll passing over is gone by then and lights nothing. */
    private const val WAIT_MS = 90L

    /**
     * A finger down on [v]: after a moment it presses in to [scale] and the light gathers under it. A scroll
     * that starts on it cancels it first, so nothing it passes lights up (as in Chime).
     */
    fun down(v: View, x: Float, y: Float, scale: Float) {
        waiting.remove(v)?.let { v.removeCallbacks(it) }
        val r = Runnable { waiting.remove(v); Motion.squeeze(v, scale); light(v, x, y, true) }
        waiting[v] = r
        v.postDelayed(r, WAIT_MS)
    }

    /** The finger up: a tap too quick to have shown the press gets a short one; a scroll ([tapped] false) none. */
    fun up(v: View, x: Float, y: Float, tapped: Boolean) {
        val r = waiting.remove(v)
        if (r != null) {
            v.removeCallbacks(r)
            if (!tapped) return
            light(v, x, y, true)
        }
        Motion.squeeze(v, 1f)
        light(v, x, y, false)
    }

    private fun lightOf(v: View): TouchLight? = (v as? Lit)?.touch ?: (v.background as? Lit)?.touch

    fun light(v: View, x: Float, y: Float, down: Boolean) {
        val l = lightOf(v) ?: return
        if (down) { l.x = x; l.y = y }
        val s = springs.getOrPut(v) { Motion.follow(l.k) }
        s.to(if (down) 1f else 0f)
        if (runs[v] == null) runs[v] = Motion.run(v, s, { k -> l.k = k.coerceAtLeast(0f); v.invalidate() }) { runs.remove(v) }
    }

    /** The light gone at once (a card about to be carried off, so it isn't drawn still glowing). */
    fun rest(v: View) {
        runs.remove(v)?.cancel()
        springs[v]?.snap(0f)
        lightOf(v)?.let { it.k = 0f; v.invalidate() }
    }

    /** The light follows the thumb while it stays down. */
    fun follow(v: View, x: Float, y: Float) {
        val l = lightOf(v) ?: return
        if (l.k <= 0f || (l.x == x && l.y == y)) return
        l.x = x
        l.y = y
        v.invalidate()
    }
}

/** Dates in words, as Vault says them: "just now", "today, 3:06 PM", "3 days ago", "Mar 4". */
object Ago {
    private const val DAY = 86_400_000L

    // Date formats are slow to make (each reads the language's rules): made once per thread, kind, language and
    // time zone, and kept. A list's first rows would each make two or three.
    private val kept = ThreadLocal.withInitial { HashMap<String, java.text.DateFormat>() }
    private val calendars = ThreadLocal.withInitial { HashMap<String, java.util.Calendar>() }
    private fun format(kind: String, zone: java.util.TimeZone, locale: java.util.Locale, make: () -> java.text.DateFormat): java.text.DateFormat =
        kept.get()!!.getOrPut("$kind|${zone.id}|$locale") { make().apply { timeZone = zone } }
    private fun time(zone: java.util.TimeZone, locale: java.util.Locale) = format("time", zone, locale) { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, locale) }
    private fun pattern(p: String, zone: java.util.TimeZone, locale: java.util.Locale) = format(p, zone, locale) { java.text.SimpleDateFormat(p, locale) }
    private fun calendar(zone: java.util.TimeZone): java.util.Calendar = calendars.get()!!.getOrPut(zone.id) { java.util.Calendar.getInstance(zone) }

    fun say(at: Long, now: Long = System.currentTimeMillis(), zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
            locale: java.util.Locale = java.util.Locale.getDefault()): String {
        val ms = now - at
        if (ms in 0 until 60_000L) return "just now"
        if (ms in 0 until 3_600_000L) return (ms / 60_000L).let { if (it == 1L) "1 minute ago" else "$it minutes ago" }
        val days = if (ms < 0) -1L else Math.round((midnight(now, zone) - midnight(at, zone)) / DAY.toDouble())
        val time = { time(zone, locale).format(java.util.Date(at)) }
        return when {
            days == 0L -> "today, " + time()
            days == 1L -> "yesterday, " + time()
            days in 2L..6L -> "$days days ago"
            year(at, zone) == year(now, zone) -> pattern("MMM d", zone, locale).format(java.util.Date(at))
            else -> format("date", zone, locale) { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale) }.format(java.util.Date(at))
        }
    }

    /** A date as short as it can be, for the side of a line: "3:06 PM" today, "Nov 9" this year, "Nov 2024" before. */
    fun short(at: Long, now: Long = System.currentTimeMillis(), zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
              locale: java.util.Locale = java.util.Locale.getDefault()): String = when {
        at in (midnight(now, zone))..(now + 60_000L) -> time(zone, locale).format(java.util.Date(at))
        year(at, zone) == year(now, zone) -> pattern("MMM d", zone, locale).format(java.util.Date(at))
        else -> pattern("MMM yyyy", zone, locale).format(java.util.Date(at))
    }

    private fun midnight(t: Long, zone: java.util.TimeZone): Long = calendar(zone).run {
        timeInMillis = t
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        timeInMillis
    }

    private fun year(t: Long, zone: java.util.TimeZone) = calendar(zone).run { timeInMillis = t; get(java.util.Calendar.YEAR) }
}
