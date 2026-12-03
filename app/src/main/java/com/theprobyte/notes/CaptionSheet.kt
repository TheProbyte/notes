package com.theprobyte.notes

import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout

/** Words to set on a canvas (a label on a drawing or a photo): what they say, and their colour. */
object CaptionSheet {
    /** Opens over [screen]; [done] gets the words (blank to take them away) and the colour (0: the page's ink). */
    fun open(host: MainActivity, screen: Screen, words: String, color: Int, done: (String, Int) -> Unit): Sheet {
        val ctx = host
        val d = ctx.resources.displayMetrics.density
        var picked = color
        var kept = false
        lateinit var field: android.widget.EditText
        val s = Sheet(ctx) { if (!kept) { kept = true; done(field.text.toString().trimEnd(), picked) }; host.hideKeyboard() }
        s.body.addView(Ui.title(ctx, if (words.isEmpty()) "Words" else "Change the words", 24f), Ui.lp(bottom = (12 * d).toInt()))
        field = Ui.input(ctx, "Say something")
        field.setText(words)
        field.setSelection(words.length)
        field.inputType = field.inputType or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        field.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_FULLSCREEN
        field.setOnEditorActionListener { _, _, _ -> s.close(); true }
        val ok = RoundButton(ctx, Glyphs.G.CHECK, filled = true) { s.close() }.apply { size = 44 }
        val pill = Ui.pill(ctx, null, field, ok)
        pill.setPadding((16 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        s.body.addView(pill, Ui.lp(bottom = (14 * d).toInt()))
        // The colours, as while drawing: the page's ink first.
        val row = Ui.hbox(ctx)
        val chips = ArrayList<PenChip>()
        val colours = Ink.colors(ctx)
        for ((i, c) in colours.withIndex()) {
            val value = if (i == 0) 0 else c
            val chip = PenChip(ctx, null, c) {
                picked = value
                for ((j, o) in chips.withIndex()) o.on = j == i
            }
            chip.on = value == picked || (i == 0 && colours.none { it == picked })
            chips.add(chip)
            row.addView(chip, android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { rightMargin = (6 * d).toInt() })
        }
        s.body.addView(row, Ui.lp(bottom = (6 * d).toInt()))
        screen.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
        s.post { host.showKeyboard(field) }
        return s
    }
}
