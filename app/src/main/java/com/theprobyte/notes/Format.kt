package com.theprobyte.notes

import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan

/** Formatting in a text note, as in Keep: bold, italic, underline, struck through, highlighted, code, and two sizes of heading. */
interface NoteStyle { val kind: Int }

class BoldStyle : MetricAffectingSpan(), NoteStyle {
    override val kind = Span.BOLD
    override fun updateDrawState(tp: TextPaint) = apply(tp)
    override fun updateMeasureState(tp: TextPaint) = apply(tp)
    private fun apply(tp: TextPaint) {
        // Outfit's own heavier weight, not a smeared fake bold (headings keep their face, made heavier).
        if (tp.typeface == Fonts.body || tp.typeface == null) tp.typeface = Fonts.bodyBold else tp.isFakeBoldText = true
    }
}

class ItalicStyle : StyleSpan(Typeface.ITALIC), NoteStyle { override val kind = Span.ITALIC }
class UnderStyle : UnderlineSpan(), NoteStyle { override val kind = Span.UNDERLINE }
class StrikeStyle : StrikethroughSpan(), NoteStyle { override val kind = Span.STRIKE }

/** Highlighted: a soft mustard wash behind the words. */
class HighStyle : android.text.style.CharacterStyle(), android.text.style.UpdateAppearance, NoteStyle {
    override val kind = Span.HIGHLIGHT
    override fun updateDrawState(tp: TextPaint) { tp.bgColor = Retro.withAlpha(Retro.MUSTARD, 0.3f) }
}

/** Code: Space Mono, a little smaller, on a faint wash. */
class CodeStyle : MetricAffectingSpan(), NoteStyle {
    override val kind = Span.CODE
    override fun updateDrawState(tp: TextPaint) { apply(tp); tp.bgColor = Retro.withAlpha(Retro.INK, 0.09f) }
    override fun updateMeasureState(tp: TextPaint) = apply(tp)
    private fun apply(tp: TextPaint) {
        tp.typeface = Fonts.mono
        tp.textSize *= 0.9f
    }
}

class HeadStyle(override val kind: Int) : MetricAffectingSpan(), NoteStyle {
    override fun updateDrawState(tp: TextPaint) = apply(tp)
    override fun updateMeasureState(tp: TextPaint) = apply(tp)
    private fun apply(tp: TextPaint) {
        tp.typeface = Fonts.display
        tp.textSize *= if (kind == Span.H1) 1.42f else 1.18f
    }
}

object Format {
    /** The kinds that go over words (not whole lines). */
    val INLINE = listOf(Span.BOLD, Span.ITALIC, Span.UNDERLINE, Span.STRIKE, Span.HIGHLIGHT, Span.CODE)

    fun span(kind: Int): Any = when (kind) {
        Span.BOLD -> BoldStyle()
        Span.ITALIC -> ItalicStyle()
        Span.UNDERLINE -> UnderStyle()
        Span.STRIKE -> StrikeStyle()
        Span.HIGHLIGHT -> HighStyle()
        Span.CODE -> CodeStyle()
        else -> HeadStyle(kind)
    }

    /** A block's words with their formatting on, for the board's cards. */
    fun styled(n: Block): CharSequence {
        if (n.spans.isEmpty()) return n.text.trim()
        val s = SpannableStringBuilder(n.text)
        for (sp in n.spans) if (sp.end <= s.length && sp.start < sp.end) s.setSpan(span(sp.kind), sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        return s
    }

    /** As [styled], with a heading block set large and a quote slanted, for the board's cards. */
    fun styledBlock(n: Block): CharSequence {
        val t = styled(n)
        if (n.style == Block.PLAIN || t.isEmpty()) return t
        val kind = when (n.style) { Block.H1 -> Span.H1; Block.H2 -> Span.H2; else -> Span.ITALIC }
        return SpannableStringBuilder(t).also { it.setSpan(span(kind), 0, it.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }

    /** Puts [n]'s formatting on the editor's text. */
    fun apply(e: Editable, spans: List<Span>) {
        for (sp in spans) if (sp.end <= e.length && sp.start < sp.end) e.setSpan(span(sp.kind), sp.start, sp.end, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
    }

    /** The formatting as it is in the editor now, to keep with the note. */
    fun read(e: Spanned): MutableList<Span> {
        val out = ArrayList<Span>()
        for (s in e.getSpans(0, e.length, NoteStyle::class.java)) {
            val a = e.getSpanStart(s)
            val b = e.getSpanEnd(s)
            if (a in 0 until b) out.add(Span(a, b, s.kind))
        }
        return out
    }

    /** Is all of [start]..[end] already in [kind]? */
    fun has(e: Spanned, start: Int, end: Int, kind: Int): Boolean {
        if (start >= end) return false
        val spans = e.getSpans(start, end, NoteStyle::class.java).filter { it.kind == kind }
        var at = start
        // Covered end to end, possibly by several pieces.
        for (s in spans.sortedBy { e.getSpanStart(it) }) {
            if (e.getSpanStart(s) > at) return false
            at = maxOf(at, e.getSpanEnd(s))
            if (at >= end) return true
        }
        return at >= end
    }

    /** Bold, italic, underline, struck through, highlighted or code on [start]..[end] if it isn't all that already, off if it is. */
    fun toggle(e: Editable, start: Int, end: Int, kind: Int) {
        if (start >= end) return
        val on = has(e, start, end, kind)
        // Take it off the selection (keeping it either side), then put one span over it if it was off.
        for (s in e.getSpans(start, end, NoteStyle::class.java).filter { it.kind == kind }) {
            val a = e.getSpanStart(s)
            val b = e.getSpanEnd(s)
            e.removeSpan(s)
            if (a < start) e.setSpan(span(kind), a, start, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            if (b > end) e.setSpan(span(kind), end, b, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        }
        if (!on) {
            e.setSpan(span(kind), start, end, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            merge(e, kind)
        }
    }

    /** A heading over the whole lines [start]..[end] touch ([kind] H1 or H2; the same again takes it off). */
    fun heading(e: Editable, start: Int, end: Int, kind: Int) {
        val a = e.lastIndexOf('\n', (start - 1).coerceAtLeast(0)).let { if (start == 0 || it < 0) 0 else it + 1 }
        var b = e.indexOf('\n', end.coerceAtMost(e.length)).let { if (it < 0) e.length else it }
        if (b < a) b = a
        val had = has(e, a, b, kind)
        for (s in e.getSpans(a, b, HeadStyle::class.java)) {
            val sa = e.getSpanStart(s)
            val sb = e.getSpanEnd(s)
            e.removeSpan(s)
            if (sa < a) e.setSpan(HeadStyle(s.kind), sa, a, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            if (sb > b) e.setSpan(HeadStyle(s.kind), b, sb, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        }
        if (!had && b > a) e.setSpan(HeadStyle(kind), a, b, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
    }

    /** Takes every kind of formatting off [start]..[end]. */
    fun clear(e: Editable, start: Int, end: Int) {
        for (k in INLINE) if (e.getSpans(start, end, NoteStyle::class.java).any { it.kind == k }) {
            if (has(e, start, end, k)) toggle(e, start, end, k) else { toggle(e, start, end, k); toggle(e, start, end, k) }
        }
        for (s in e.getSpans(start, end, HeadStyle::class.java)) e.removeSpan(s)
    }

    /** Neighbouring or overlapping pieces of the same kind become one. */
    private fun merge(e: Editable, kind: Int) {
        val list = e.getSpans(0, e.length, NoteStyle::class.java).filter { it.kind == kind }.sortedBy { e.getSpanStart(it) }
        var cur: Any? = null
        var cs = 0
        var ce = 0
        for (s in list) {
            val a = e.getSpanStart(s)
            val b = e.getSpanEnd(s)
            if (cur != null && a <= ce) {
                ce = maxOf(ce, b)
                e.removeSpan(s)
                e.removeSpan(cur)
                cur = span(kind)
                e.setSpan(cur, cs, ce, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            } else { cur = s; cs = a; ce = b }
        }
    }

    /** Which of the kinds the selection [start]..[end] is wholly in, to light those buttons. */
    fun active(e: Spanned, start: Int, end: Int): Set<Int> {
        val out = HashSet<Int>()
        if (start >= end) return out
        for (k in INLINE + listOf(Span.H1, Span.H2)) if (has(e, start, end, k)) out.add(k)
        return out
    }
}
