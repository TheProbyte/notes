package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * The note's panel, from the panel button at the right of its dock (tapped or pulled up): what's about this
 * note while you're in it. Its colours along the top (tap one and the note takes it), a reminder and labels
 * (saying how they're set only once they are), a row of round buttons (send, find, clean up, history, lock;
 * jump to, with headings), and holding to move it to the trash. Pinning, archiving, the shade and copies are
 * the board's, on the card's hold menu. Pull it down, tap outside or go back to close it.
 */
@SuppressLint("ViewConstructor")
class NotePanel(ctx: Context, private val note: Note, edited: String, private val does: Does, onClosed: () -> Unit) : Sheet(ctx, onClosed) {
    /** What the panel's buttons do (the note page does them, after the panel has gone). */
    interface Does {
        fun colour(c: Int)
        fun reminder()
        fun labels()
        /** Send it, or save it as a file. */
        fun send()
        fun find()
        /** Capitals, spaces and spelling, across the whole note. */
        fun cleanUp()
        fun lock(on: Boolean)
        /** Sealed until a day to come. */
        fun capsule()
        fun history()
        fun jumpTo()
        fun trash()
        fun say(s: String)
    }

    init {
        val inner = Ui.vbox(ctx)
        // When it was last changed, quietly at the top.
        if (edited.isNotEmpty()) inner.addView(Ui.text(ctx, edited, 12.5f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER },
            Ui.lp(bottom = (12 * d).toInt()))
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

        // A reminder and labels: just their names until they're set, then how.
        val tiles = Ui.hbox(ctx)
        tiles.addView(tile(Glyphs.G.BELL, Retro.MUSTARD, if (note.remindAt > 0) "Reminder" else "Remind me",
            if (note.remindAt > 0) Reminders.describe(note) else null) { does.reminder() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        tiles.addView(tile(Glyphs.G.LABEL, Retro.TEAL, "Labels", note.labels.takeIf { it.isNotEmpty() }?.joinToString(", ")) { does.labels() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        inner.addView(tiles, Ui.lp(bottom = (20 * d).toInt()))

        // Round buttons for the rest.
        val round = Ui.hbox(ctx)
        fun add(v: View) = round.addView(v, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        add(roundTile(Glyphs.G.SHARE, "Send") { does.send() })
        add(roundTile(Glyphs.G.FIND, "Find") { does.find() })
        if (hasHeadings(note)) add(roundTile(Glyphs.G.HEADING, "Jump to") { does.jumpTo() })
        if (note.sealed == null) add(roundTile(Glyphs.G.SPARKLE, "Clean up") { does.cleanUp() })
        add(roundTile(Glyphs.G.HISTORY, "History") { does.history() })
        add(roundTile(if (note.locked) Glyphs.G.LOCK_OPEN else Glyphs.G.LOCK, if (note.locked) "Unlock" else "Lock") { does.lock(!note.locked) })
        inner.addView(round, Ui.lp(bottom = (20 * d).toInt()))

        // Held, never tapped: into the trash (and the pill can bring it back).
        inner.addView(HoldPill(ctx, "Hold to move to the trash", Retro.BRICK, 600L, { does.say(it) }) { go { does.trash() } }
            .apply { glyph = Glyphs.G.TRASH }, LinearLayout.LayoutParams(Ui.MATCH, (52 * d).toInt()))

        // Something for later, tucked away at the very bottom.
        if (!note.isEmpty && note.sealed == null) {
            val line = Ui.hbox(ctx)
            line.gravity = Gravity.CENTER
            line.setPadding(0, (16 * d).toInt(), 0, (6 * d).toInt())
            line.addView(GlyphView(ctx, Glyphs.G.CAPSULE, Retro.DIM), LinearLayout.LayoutParams((18 * d).toInt(), (18 * d).toInt()))
            line.addView(Ui.text(ctx, "Seal it as a time capsule", 13.5f, Fonts.body, Retro.DIM), LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (8 * d).toInt() })
            line.isClickable = true
            line.contentDescription = "Seal it as a time capsule"
            Ui.pressable(line, 0.96f)
            line.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); go { does.capsule() } }
            inner.addView(line, Ui.lp())
        }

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

    /** A glass tile lit in its icon's colour: the icon, what it does, and (once it's set) how. */
    private fun tile(glyph: Glyphs.G, color: Int, name: String, now: String?, run: () -> Unit): View {
        val t = Ui.hbox(context)
        t.gravity = Gravity.CENTER_VERTICAL
        t.background = Glass(20 * d, d).apply { glow = color; glowX = 26 * d; glowY = 30 * d }
        t.setPadding((14 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        t.minimumHeight = (60 * d).toInt()
        t.addView(GlyphView(context, glyph, color), LinearLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt()))
        val words = Ui.vbox(context)
        words.addView(Ui.text(context, name, 15f, Fonts.bodyMedium, Retro.INK).apply { isSingleLine = true })
        if (now != null) words.addView(Ui.text(context, now, 12.5f, Fonts.body, Retro.DIM).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END },
            Ui.lp(top = (1 * d).toInt()))
        t.addView(words, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (12 * d).toInt() })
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
