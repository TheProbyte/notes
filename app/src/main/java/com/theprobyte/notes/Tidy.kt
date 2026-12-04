package com.theprobyte.notes

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager

/**
 * Clean up (on the board, for what's selected): a capital at the start of each sentence, line, title and
 * list item, a lone "i" as "I", one space between words, no space before a comma or full stop, a space
 * after a comma, and spelling the phone's own spell checker is sure of. Links, emails, `[[` links, code
 * and words with numbers in them are left as they are. Formatting stays on the same words.
 */
object Tidy {
    /** [start] to [end] of the words becomes [to]. */
    class Fix(val start: Int, val end: Int, val to: String)

    private val link = Regex("""(?:https?://|www\.)\S+|\b[\w.+-]+@[\w-]+(?:\.[\w-]+)+|\[\[[^\[\]\n]*]]|\b[a-z0-9][a-z0-9-]*(?:\.[a-z0-9-]+)*\.(?:com|org|net|io|dev|app|co|uk|au|nz|ca|de|fr|nl|edu|gov|me|info|xyz)\b(?:/\S*)?""", RegexOption.IGNORE_CASE)
    /** A word ending in a full stop that doesn't end a sentence. */
    private val shortened = setOf("e.g", "eg", "i.e", "ie", "etc", "vs", "approx", "mr", "mrs", "ms", "dr", "st", "no", "p", "pp", "cf", "al", "min", "max", "incl", "ft", "lb", "lbs", "oz", "tsp", "tbsp")
    private val iWords = setOf("i", "i'm", "i'll", "i've", "i'd", "i’m", "i’ll", "i’ve", "i’d")

    /** Where [t] mustn't be touched: links, emails, `[[` links, and words in [code] spans. */
    fun kept(t: String, code: List<Span> = emptyList()): BooleanArray {
        val k = BooleanArray(t.length)
        for (m in link.findAll(t)) for (i in m.range) k[i] = true
        for (s in code) if (s.kind == Span.CODE) for (i in s.start.coerceIn(0, t.length) until s.end.coerceIn(0, t.length)) k[i] = true
        return k
    }

    /** The fixes for [t] that need no dictionary. [lead]: its first word starts a sentence (a title, an item, a paragraph). */
    fun rules(t: String, kept: BooleanArray = kept(t), lead: Boolean = true): List<Fix> {
        val out = ArrayList<Fix>()
        val n = t.length
        fun free(a: Int, b: Int) = (a until b).none { it in 0 until n && kept[it] }
        var i = 0
        // Spaces: one between words, none at a line's end, none before a comma or full stop; one after a comma.
        while (i < n) {
            val c = t[i]
            if (c == ' ' && i > 0 && t[i - 1] != '\n') {
                var j = i
                while (j < n && t[j] == ' ') j++
                val next = if (j < n) t[j] else '\n'
                if (free(i, j)) {
                    if (next == '\n') out.add(Fix(i, j, ""))
                    // "june .i think": the full stop back against its word, a space after it.
                    else if (next == '.' && t[i - 1].isLetter() && t.getOrNull(j + 1)?.isLetter() == true && t.getOrNull(j + 2) != '.' && free(j, j + 2)) { out.add(Fix(i, j + 1, ". ")); i = j + 1; continue }
                    // "two ,three": the comma back against its word, a space after it.
                    else if (next == ',' && t[i - 1].isLetter() && t.getOrNull(j + 1)?.isLetter() == true && free(j, j + 2)) { out.add(Fix(i, j + 1, ", ")); i = j + 1; continue }
                    else if ((next == ',' || next == '!' || next == '?' || (next == '.' && t.getOrNull(j + 1) != '.')) && t[i - 1].isLetterOrDigit() &&
                        (j + 1 >= n || t[j + 1] == ' ' || t[j + 1] == '\n') && free(j, j + 1)) out.add(Fix(i, j, ""))
                    else if (j - i > 1) out.add(Fix(i, j, " "))
                }
                i = j
                continue
            }
            if (c == ',' && i > 0 && t[i - 1].isLetter() && i + 1 < n && t[i + 1].isLetter() && free(i, i + 2)) out.add(Fix(i + 1, i + 1, " "))
            i++
        }
        // Words: "i" on its own, and a capital where a sentence starts.
        var w = 0
        while (w < n) {
            if (!t[w].isLetter() || (w > 0 && (t[w - 1].isLetterOrDigit() || t[w - 1] == '\'' || t[w - 1] == '’' || t[w - 1] == '-' || t[w - 1] == '_' || t[w - 1] == '@' || t[w - 1] == '#' || t[w - 1] == '/'))) { w++; continue }
            var e = w
            while (e < n && (t[e].isLetterOrDigit() || ((t[e] == '\'' || t[e] == '’') && e + 1 < n && t[e + 1].isLetter()))) e++
            val word = t.substring(w, e)
            val nextC = t.getOrNull(e)
            // "e.g", "i.e", "file.txt": dotted together, left alone.
            val dotted = (nextC == '.' && t.getOrNull(e + 1)?.isLetter() == true) || (w > 1 && t[w - 1] == '.' && t[w - 2].isLetter())
            if (!dotted && free(w, e) && word.none { it.isDigit() } && nextC != '-' && nextC != '_' && nextC != '@') {
                if (word.lowercase() in iWords && word[0] == 'i') out.add(Fix(w, w + 1, "I"))
                else if (word[0].isLowerCase() && word.drop(1).none { it.isUpperCase() } && starts(t, w, lead)) out.add(Fix(w, w + 1, word[0].uppercase()))
            }
            w = e
        }
        return out.sortedBy { it.start }
    }

    /** Whether the word at [w] starts a sentence: the very start, a new line, or after ". ", "! " or "? ". */
    private fun starts(t: String, w: Int, lead: Boolean): Boolean {
        var p = w - 1
        while (p >= 0 && (t[p] == '"' || t[p] == '“' || t[p] == '(' || t[p] == '\'' || t[p] == '‘')) p--
        if (p < 0) return lead
        if (t[p] == '\n') return true
        if (t[p] != ' ') return false
        while (p >= 0 && t[p] == ' ') p--
        if (p < 0) return lead
        if (t[p] == '\n') return true
        while (p >= 0 && (t[p] == '"' || t[p] == '”' || t[p] == ')' || t[p] == '\'' || t[p] == '’')) p--
        if (p < 0) return false
        val c = t[p]
        if (c == '!' || c == '?') return true
        if (c != '.') return false
        if (p > 0 && t[p - 1] == '.') return false
        var s = p - 1
        while (s >= 0 && t[s] == ' ') s--
        val end = s + 1
        while (s >= 0 && (t[s].isLetterOrDigit() || t[s] == '.')) s--
        val before = t.substring(s + 1, end).lowercase()
        if (before.isEmpty() || before.length == 1 || before in shortened || before.any { it.isDigit() }) return false
        return true
    }

    /** [t] with [fixes] made (sorted, not overlapping), and [spans] moved to stay on the same words. */
    fun apply(t: String, fixes: List<Fix>, spans: List<Span> = emptyList()): String {
        if (fixes.isEmpty()) return t
        val sb = StringBuilder()
        var at = 0
        val used = ArrayList<Fix>()
        for (f in fixes.sortedBy { it.start }) {
            if (f.start < at || f.end > t.length) continue
            sb.append(t, at, f.start).append(f.to)
            at = f.end
            used.add(f)
        }
        sb.append(t, at, t.length)
        fun move(p: Int): Int {
            var d = 0
            for (f in used) {
                if (f.end <= p && !(f.start == f.end && f.start == p)) d += f.to.length - (f.end - f.start)
                else if (f.start < p) return f.start + d + minOf(p - f.start, f.to.length)
                else break
            }
            return p + d
        }
        for (s in spans) { s.start = move(s.start); s.end = move(s.end) }
        return sb.toString()
    }

    /** [t] tidied by the rules until nothing more changes (a space put in can start a sentence), [spans] kept on their words. */
    fun tidy(t: String, spans: List<Span> = emptyList(), code: List<Span> = spans): String {
        var now = t
        repeat(3) {
            val next = apply(now, rules(now, kept(now, code)), spans)
            if (next == now) return now
            now = next
        }
        return now
    }

    /** [n]'s words tidied by the rules (no spelling). True if anything changed. */
    fun note(n: Note): Boolean {
        var changed = false
        val nt = tidy(n.title)
        if (nt != n.title) { n.title = nt; changed = true }
        for (b in n.blocks) when (b.kind) {
            Block.TEXT -> {
                val t = tidy(b.text, b.spans)
                if (t != b.text) { b.text = t; b.spans.removeAll { it.end <= it.start }; changed = true }
            }
            Block.LIST -> for (it in b.items) {
                val t = tidy(it.text)
                if (t != it.text) { it.text = t; changed = true }
            }
        }
        return changed
    }

    /** Every piece of [n]'s words a spell checker can look at, with how to put it back. */
    class Piece(val get: () -> String, val set: (String, List<Fix>) -> Unit, val kept: () -> BooleanArray)

    fun pieces(n: Note): List<Piece> {
        val out = ArrayList<Piece>()
        out.add(Piece({ n.title }, { t, f -> n.title = apply(t, f) }, { kept(n.title) }))
        for (b in n.blocks) when (b.kind) {
            Block.TEXT -> out.add(Piece({ b.text }, { t, f -> b.text = apply(t, f, b.spans); b.spans.removeAll { it.end <= it.start } }, { kept(b.text, b.spans) }))
            Block.LIST -> for (it in b.items) out.add(Piece({ it.text }, { t, f -> it.text = apply(t, f) }, { kept(it.text) }))
        }
        return out
    }

    /**
     * Whether the spell checker's first guess [to] for [word] should replace it: only a word that looks like a
     * typo, with no capitals inside it, no numbers, 3 letters or more, and either a guess the checker
     * recommends or one a single slip away ("teh", "recieve"). A capitalised word (a name, perhaps) needs the
     * checker's recommendation.
     */
    fun takes(word: String, to: String, typo: Boolean, recommended: Boolean): Boolean {
        if (!typo || to.isBlank() || word.length < 3 || to == word) return false
        if (word.any { !it.isLetter() && it != '\'' && it != '’' }) return false
        if (word.drop(1).any { it.isUpperCase() }) return false
        if (word[0].isUpperCase() && !recommended) return false
        if (recommended) return true
        return word.length >= 4 && !to.contains(' ') && slips(word.lowercase(), to.lowercase()) == 1
    }

    /** [to] in [word]'s case (a capital first letter kept). */
    fun cased(word: String, to: String) = if (word[0].isUpperCase()) to.replaceFirstChar { it.uppercase() } else to

    /** How many slips (a letter added, dropped, changed, or two swapped) turn [a] into [b]. */
    fun slips(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }

    /**
     * The phone's own spell checker (the one the keyboard uses, on the phone), asked about one piece of
     * words at a time. [done] gets the fixes for each text, in order; texts it couldn't check get none.
     */
    class Speller(ctx: Context) : SpellCheckerSession.SpellCheckerSessionListener {
        private val main = Handler(Looper.getMainLooper())
        private val session: SpellCheckerSession? = try {
            (ctx.getSystemService(Context.TEXT_SERVICES_MANAGER_SERVICE) as? TextServicesManager)?.newSpellCheckerSession(null, null, this, true)
        } catch (_: Exception) { null }
        private var waiting: ((Array<SentenceSuggestionsInfo>?) -> Unit)? = null
        private var asked = 0
        val there get() = session != null

        /** Checks [texts] one after another; [step] after each (how many are done), [done] at the end. */
        fun check(texts: List<Pair<String, BooleanArray>>, step: (Int) -> Unit, done: (List<List<Fix>>) -> Unit) {
            val out = ArrayList<List<Fix>>()
            fun next() {
                if (out.size == texts.size || session == null) {
                    while (out.size < texts.size) out.add(emptyList())
                    close(); done(out); return
                }
                val (t, kept) = texts[out.size]
                if (t.none { it.isLetter() }) { out.add(emptyList()); step(out.size); next(); return }
                ask(t.take(4000)) { r -> out.add(fixes(t, kept, r)); step(out.size); next() }
            }
            next()
        }

        private fun ask(t: String, then: (Array<SentenceSuggestionsInfo>?) -> Unit) {
            val me = ++asked
            val timeout = Runnable { if (asked == me && waiting != null) { waiting = null; then(null) } }
            waiting = { r -> main.removeCallbacks(timeout); then(r) }
            main.postDelayed(timeout, 3000L)
            try { session?.getSentenceSuggestions(arrayOf(TextInfo(t, 0, me)), 1) } catch (_: Exception) { main.removeCallbacks(timeout); waiting = null; then(null) }
        }

        private fun fixes(t: String, kept: BooleanArray, r: Array<SentenceSuggestionsInfo>?): List<Fix> {
            val out = ArrayList<Fix>()
            for (s in r ?: return out) for (i in 0 until s.suggestionsCount) {
                val info = s.getSuggestionsInfoAt(i) ?: continue
                val a = s.getOffsetAt(i)
                val b = a + s.getLengthAt(i)
                if (a < 0 || b > t.length || a >= b || info.suggestionsCount < 1) continue
                if ((a until b).any { kept[it] }) continue
                val word = t.substring(a, b)
                val typo = info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0
                val sure = info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS != 0
                val to = info.getSuggestionAt(0) ?: continue
                if (takes(word, to, typo, sure) && out.none { it.end > a }) out.add(Fix(a, b, cased(word, to)))
            }
            return out
        }

        override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {}

        override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
            @Suppress("UNCHECKED_CAST")
            val r = results as Array<SentenceSuggestionsInfo>?
            main.post { val w = waiting; waiting = null; w?.invoke(r) }
        }

        fun close() { try { session?.close() } catch (_: Exception) {} }
    }
}
