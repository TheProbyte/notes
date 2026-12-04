package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Everything about a note, pulled up from its dock: the colours along the top (tap one and the note
 * takes it), then the reminder, labels, pin and archive as glass tiles that say how they're set, a row
 * of round buttons (send, find, copy, lock, history), saving it out, and holding to move it to the trash.
 * Pull it down, tap outside or go back to close it.
 */
@SuppressLint("ViewConstructor")
class NotePanel(ctx: Context, private val note: Note, private val does: Does, onClosed: () -> Unit) : Sheet(ctx, onClosed) {
    /** What the panel's buttons do (the note page does them, after the panel has gone). */
    interface Does {
        fun colour(c: Int)
        fun reminder()
        fun labels()
        fun pin(on: Boolean)
        fun archive(on: Boolean)
        fun send()
        fun find()
        fun copy()
        fun lock(on: Boolean)
        fun history()
        fun jumpTo()
        fun saveOut(pdf: Boolean)
        fun trash()
        fun say(s: String)
    }

    init {
        val inner = Ui.vbox(ctx)
        // The colours in one row that slides sideways, the current one ringed (and scrolled into view).
        val dots = Sheets.swatches(ctx, note.color, oneRow = true) { c ->
            does.colour(c)
            postDelayed({ close() }, 220)
        }
        val strip = android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(dots)
        }
        strip.post { (dots as? android.view.ViewGroup)?.getChildAt(note.color)?.let { strip.scrollTo((it.left - strip.width / 2 + it.width / 2).coerceAtLeast(0), 0) } }
        inner.addView(strip, Ui.lp(top = (2 * d).toInt(), bottom = (18 * d).toInt()))

        // The four things most often changed, each saying how it is now.
        val remind = if (note.remindAt > 0) Reminders.describe(note) else "Not set"
        val labels = if (note.labels.isEmpty()) "None yet" else note.labels.joinToString(", ")
        val grid = Ui.vbox(ctx)
        grid.addView(pair(
            tile(Glyphs.G.BELL, Retro.MUSTARD, if (note.remindAt > 0) "Reminder" else "Remind me", remind) { does.reminder() },
            tile(Glyphs.G.LABEL, Retro.TEAL, "Labels", labels) { does.labels() },
        ), Ui.lp(bottom = (10 * d).toInt()))
        grid.addView(pair(
            tile(if (note.pinned) Glyphs.G.PIN_FILLED else Glyphs.G.PIN, Retro.ORANGE, if (note.pinned) "Unpin" else "Pin",
                if (note.pinned) "At the top of the board" else "Not pinned") { does.pin(!note.pinned) },
            tile(if (note.archived) Glyphs.G.UNARCHIVE else Glyphs.G.ARCHIVE, Retro.AVOCADO, if (note.archived) "Unarchive" else "Archive",
                if (note.archived) "In the archive" else "Off the board, kept") { does.archive(!note.archived) },
        ))
        inner.addView(grid, Ui.lp(bottom = (18 * d).toInt()))

        // Round buttons for the rest.
        val round = Ui.hbox(ctx)
        round.addView(roundTile(Glyphs.G.SHARE, "Send") { does.send() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        round.addView(roundTile(Glyphs.G.FIND, "Find") { does.find() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        round.addView(roundTile(Glyphs.G.COPY, "Copy") { does.copy() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        round.addView(roundTile(if (note.locked) Glyphs.G.LOCK_OPEN else Glyphs.G.LOCK, if (note.locked) "Unlock" else "Lock") { does.lock(!note.locked) },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        round.addView(roundTile(Glyphs.G.HISTORY, "History") { does.history() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        inner.addView(round, Ui.lp(bottom = (18 * d).toInt()))

        // Saving it out (and, for a note with headings, jumping to one).
        val out = Ui.hbox(ctx)
        val lp = { LinearLayout.LayoutParams(0, (46 * d).toInt(), 1f) }
        if (hasHeadings(note)) out.addView(Ui.button(ctx, "Jump to", glyph = Glyphs.G.HEADING) { go { does.jumpTo() } }, lp().apply { rightMargin = (8 * d).toInt() })
        out.addView(Ui.button(ctx, "PDF", glyph = Glyphs.G.DOWNLOAD) { go { does.saveOut(true) } }, lp().apply { rightMargin = (8 * d).toInt() })
        out.addView(Ui.button(ctx, "Markdown", glyph = Glyphs.G.DOWNLOAD) { go { does.saveOut(false) } }, lp())
        inner.addView(out, Ui.lp(bottom = (14 * d).toInt()))

        // Held, never tapped: into the trash (and the pill can bring it back).
        inner.addView(HoldPill(ctx, "Hold to move to the trash", Retro.BRICK, 600L, { does.say(it) }) { go { does.trash() } }
            .apply { glyph = Glyphs.G.TRASH }, LinearLayout.LayoutParams(Ui.MATCH, (52 * d).toInt()))

        // A short screen: it scrolls inside the panel rather than running off the top.
        val sv = object : ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) {
                val max = (resources.displayMetrics.heightPixels * 0.8f).toInt()
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST))
            }
        }
        sv.isVerticalScrollBarEnabled = false
        sv.overScrollMode = View.OVER_SCROLL_NEVER
        sv.addView(inner)
        body.addView(sv, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
    }

    /** The panel goes, then [f] runs (a sheet or menu of its own opens over the note, not over this). */
    private fun go(f: () -> Unit) {
        if (closing) return
        close()
        post(f)
    }

    private fun pair(a: View, b: View): View {
        val row = Ui.hbox(context)
        row.addView(a, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        row.addView(b, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        return row
    }

    /** A glass tile lit in its icon's colour: the icon, what it does, and how it's set now. */
    private fun tile(glyph: Glyphs.G, color: Int, name: String, now: String, run: () -> Unit): View {
        val t = Ui.vbox(context)
        t.background = Glass(22 * d, d).apply { glow = color; glowX = 27 * d; glowY = 27 * d }
        t.setPadding((14 * d).toInt(), (14 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        t.minimumHeight = (96 * d).toInt()
        t.addView(GlyphView(context, glyph, color), LinearLayout.LayoutParams((26 * d).toInt(), (26 * d).toInt()))
        t.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f).apply { topMargin = (10 * d).toInt() })
        t.addView(Ui.text(context, name, 15f, Fonts.bodyMedium, Retro.INK).apply { isSingleLine = true })
        t.addView(Ui.text(context, now, 12.5f, Fonts.body, Retro.DIM).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END },
            Ui.lp(top = (1 * d).toInt()))
        Ui.pressable(t, 0.96f)
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); go(run) }
        return t
    }

    /** A round glass button with its word under it. */
    private fun roundTile(glyph: Glyphs.G, word: String, run: () -> Unit): View {
        val v = Ui.vbox(context)
        v.gravity = Gravity.CENTER_HORIZONTAL
        v.addView(RoundButton(context, glyph) { go(run) }.apply { size = 48 }, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        v.addView(Ui.text(context, word, 11.5f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER; isSingleLine = true },
            LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { topMargin = (5 * d).toInt() })
        return v
    }

    companion object {
        fun hasHeadings(n: Note) = n.blocks.count { it.kind == Block.TEXT && (it.style == Block.H1 || it.style == Block.H2) && it.text.isNotBlank() } >= 2
    }
}

/**
 * The middle of a note's dock: a small grab bar over when it was last edited. Tap it, or pull it up,
 * and the note's panel ([NotePanel]) comes up.
 */
@SuppressLint("ViewConstructor")
class Grab(ctx: Context, private val edited: View, private val pull: () -> Unit) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val bar = object : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.INK, 0.28f) }
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
        }
    }
    private var downY = 0f
    private var downX = 0f
    private var fired = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        addView(bar, LayoutParams((36 * d).toInt(), (4 * d).toInt()).apply { bottomMargin = (7 * d).toInt() })
        addView(edited, LayoutParams(Ui.WRAP, Ui.WRAP))
        contentDescription = "Everything about this note"
        Ui.pressable(this, 0.96f)
        isClickable = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; fired = false }
            MotionEvent.ACTION_MOVE -> {
                val up = downY - e.rawY
                if (!fired && up > slop + 8 * d && up > kotlin.math.abs(e.rawX - downX)) {
                    fired = true
                    Buzz.buzz(this, Buzz.Kind.TICK)
                    pull()
                }
            }
            MotionEvent.ACTION_UP -> {
                val still = kotlin.math.abs(downY - e.rawY) < slop && kotlin.math.abs(downX - e.rawX) < slop
                if (!fired && still) { Buzz.buzz(this, Buzz.Kind.TICK); pull() }
                fired = false
            }
            MotionEvent.ACTION_CANCEL -> fired = false
        }
        super.onTouchEvent(e)
        return true
    }
}
