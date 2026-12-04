package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Links between notes: [[Shopping]] in a note's words points at the note called Shopping. Typing "[[",
 * the notes' titles show as pills over the dock, fewer as you type; picking one writes the link.
 */
object NoteLinks {
    /** The note a link's [title] points at (case and accents forgiven; one on the board before an archived one), or null. */
    fun target(title: String, except: String? = null): Note? {
        val want = Search.fold(title.trim())
        if (want.isEmpty()) return null
        return Store.all().filter { !it.inTrash && it.id != except && Search.fold(it.title.trim()) == want }
            .minWithOrNull(compareBy<Note> { it.archived }.thenByDescending { it.edited })
    }

    /** Titles to offer for what's been typed after "[[": those starting with it first, then the rest that have it, newest first. */
    fun titles(typed: String, except: String, max: Int = 8): List<String> {
        val q = Search.fold(typed.trim())
        val seen = HashSet<String>()
        return Store.all().asSequence()
            .filter { !it.inTrash && it.id != except && it.title.isNotBlank() }
            .map { it to Search.fold(it.title.trim()) }
            .filter { q.isEmpty() || it.second.contains(q) }
            .sortedWith(compareBy<Pair<Note, String>> { if (q.isNotEmpty() && it.second.startsWith(q)) 0 else 1 }.thenBy { it.first.archived }.thenByDescending { it.first.edited })
            .filter { seen.add(it.second) }
            .map { it.first.title.trim() }
            .take(max).toList()
    }
}

/** The row of titles over the dock while a link to a note is being typed; tap one to write it. */
@SuppressLint("ViewConstructor")
class TitlePills(ctx: Context, private val picked: (String) -> Unit) : HorizontalScrollView(ctx) {
    private val d = resources.displayMetrics.density
    private val row = Ui.hbox(ctx)
    private var shown = emptyList<String>()

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        row.gravity = Gravity.CENTER_VERTICAL
        addView(row)
    }

    /** Shows [titles] (made again only when they change). */
    fun show(titles: List<String>) {
        if (titles == shown) return
        shown = titles
        row.removeAllViews()
        for (t in titles) {
            val p = TextView(context)
            p.text = if (t.length > 28) t.take(27).trimEnd() + "…" else t
            p.gravity = Gravity.CENTER
            p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            p.setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
            Ui.paintPill(p, false)
            Ui.pressable(p)
            // Pressing it mustn't take the cursor away from the words.
            p.isFocusable = false
            p.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); picked(t) }
            row.addView(p, LinearLayout.LayoutParams(Ui.WRAP, (40 * d).toInt()).apply { rightMargin = (6 * d).toInt() })
        }
        scrollTo(0, 0)
    }
}
