package com.theprobyte.notes

import java.text.Normalizer

/**
 * Which notes the board shows: a place (all, a label, reminders, archive, trash, or every note with
 * photos, drawings, voice notes or lists), words to find, and kinds.
 */
class Filter(
    val place: Place = Place.ALL,
    val label: String? = null,
    val query: String = "",
    val kinds: Set<Kind> = emptySet(),
    val color: Int = 0,
) {
    enum class Place { ALL, LABEL, REMINDERS, ARCHIVE, TRASH, PHOTOS, DRAWINGS, VOICE, LISTS, LINKS }
    enum class Kind { LISTS, PHOTOS, DRAWINGS, VOICE, REMINDERS, LINKS, WEEK }

    val searching get() = query.isNotBlank() || kinds.isNotEmpty() || color != 0

    fun copy(place: Place = this.place, label: String? = this.label, query: String = this.query,
             kinds: Set<Kind> = this.kinds, color: Int = this.color) = Filter(place, label, query, kinds, color)

    /** The key it's remembered by between visits. */
    fun key(): String = when (place) {
        Place.ALL -> ""
        Place.LABEL -> "label:$label"
        Place.REMINDERS -> "reminders"
        Place.ARCHIVE -> "archive"
        Place.TRASH -> "trash"
        Place.PHOTOS -> "photos"
        Place.DRAWINGS -> "drawings"
        Place.VOICE -> "voice"
        Place.LISTS -> "lists"
        Place.LINKS -> "links"
    }

    /** One of the places that gathers notes by what's in them (photos, drawings, voice notes, lists). */
    val smart get() = place in SMART

    companion object {
        val SMART = listOf(Place.PHOTOS, Place.DRAWINGS, Place.VOICE, Place.LISTS, Place.LINKS)

        fun fromKey(k: String, labels: List<String>): Filter = when {
            k == "reminders" -> Filter(Place.REMINDERS)
            k == "photos" -> Filter(Place.PHOTOS)
            k == "drawings" -> Filter(Place.DRAWINGS)
            k == "voice" -> Filter(Place.VOICE)
            k == "lists" -> Filter(Place.LISTS)
            k == "links" -> Filter(Place.LINKS)
            k == "archive" -> Filter(Place.ARCHIVE)
            k == "trash" -> Filter(Place.TRASH)
            k.startsWith("label:") && k.removePrefix("label:") in labels -> Filter(Place.LABEL, k.removePrefix("label:"))
            else -> Filter()
        }
    }
}

object Search {
    /** Where in a note words were found. */
    const val TITLE = 0
    const val WORDS = 1
    const val ITEM = 2
    const val CAPTION = 3
    const val VOICE = 4
    const val LABEL = 5

    /** Lower case with accents taken off, so "cafe" finds "Café". */
    fun fold(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        val sb = StringBuilder(n.length)
        for (c in n) if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) sb.append(c)
        return sb.toString()
    }

    /**
     * One piece of a note's words (its title, a run of words, a list item, words on a canvas, a label, what a
     * voice note says): [text] as written, folded for finding, with each folded letter's place in [text].
     */
    class Field(val where: Int, val block: String?, val item: String?, val text: String, val checked: Boolean = false) {
        val folded: String
        val map: IntArray

        init {
            val sb = StringBuilder(text.length)
            var at = IntArray(text.length + 4)
            var n = 0
            var i = 0
            while (i < text.length) {
                val c = text[i]
                val w = if (Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) 2 else 1
                val f = if (c.code < 128) c.lowercaseChar().toString() else fold(text.substring(i, i + w))
                for (x in f) {
                    if (n == at.size) at = at.copyOf(at.size * 2)
                    sb.append(x); at[n++] = i
                }
                i += w
            }
            folded = sb.toString()
            map = at.copyOf(n)
        }

        /** Where folded [a] until [b] is in [text]. */
        fun start(a: Int) = if (a < map.size) map[a] else text.length
        fun end(b: Int): Int {
            if (b <= 0) return 0
            if (b > map.size) return text.length
            // To the end of the letter the last folded one came from (an accented letter, a pair of surrogates).
            var e = map[b - 1] + 1
            while (e < text.length && (Character.isLowSurrogate(text[e]) || Character.getType(text[e]) == Character.NON_SPACING_MARK.toInt())) e++
            return e
        }
    }

    /** The words found: from [start] to [end] of [field]'s text. */
    class Hit(val field: Field, val start: Int, val end: Int)

    /**
     * How a note matched: every place each word was found ([hits], in the note's order), how many words were
     * found only with a letter forgiven ([fuzzy]), and how many were in the title ([titled]).
     */
    class Match(val fields: List<Field>, val hits: List<Hit>, val fuzzy: Int, val titled: Int) {
        /** The first place in the note's words (not its title or labels) the words were found. */
        val first: Hit? get() = hits.firstOrNull { it.field.where != TITLE && it.field.where != LABEL }
        val inTitle: List<Hit> get() = hits.filter { it.field.where == TITLE }
    }

    /** The line a card shows for a match: [text], with [lit] (pairs of start and end) lit. */
    class Snippet(val where: Int, val text: String, val lit: List<IntArray>, val checked: Boolean)

    /** The words of a query, folded, in order. */
    fun words(query: String): List<String> = fold(query).split(Regex("[\\s,]+")).filter { it.isNotEmpty() }

    /** Every piece of [n]'s words, in the order they come (a locked note only its title). */
    fun fields(n: Note): List<Field> {
        val out = ArrayList<Field>()
        out.add(Field(TITLE, null, null, n.title))
        if (n.locked) return out
        for (b in n.blocks + n.page + n.page.floats) when (b.kind) {
            Block.TEXT -> if (b.text.isNotBlank()) out.add(Field(WORDS, b.id, null, b.text))
            // A video's link (its address can be searched for).
            Block.VIDEO -> out.add(Field(WORDS, b.id, null, b.text))
            Block.LIST -> for (it in b.items) if (it.text.isNotBlank()) out.add(Field(ITEM, b.id, it.id, it.text, it.checked))
            // Words placed on a canvas.
            Block.CANVAS -> for (c in b.captions) if (c.text.isNotBlank()) out.add(Field(CAPTION, b.id, c.id, c.text))
        }
        for (l in n.labels) out.add(Field(LABEL, null, null, l))
        // What its voice notes say.
        for (a in n.attachments) if (a.transcript.isNotEmpty()) out.add(Field(VOICE, null, a.id, a.transcript))
        return out
    }

    /** Where [w] (folded) is in [f], start and end in the folded words. */
    private fun spots(f: Field, w: String, out: MutableList<IntArray>) {
        var i = f.folded.indexOf(w)
        while (i >= 0) { out.add(intArrayOf(i, i + w.length)); i = f.folded.indexOf(w, i + w.length) }
    }

    /** A note's words, folded once and kept until the note changes; and the last search's answer for it. */
    private class Folded(val note: Note, val rev: Int, val locked: Boolean, val fields: List<Field>) {
        var query: String? = null
        var match: Match? = null
        var links: List<Link>? = null
    }

    /** A web address in a note: [url] to open, [field] and [start] to [end] where it's written. */
    class Link(val note: Note, val field: Field, val start: Int, val end: Int, val url: String) {
        /** How it's shown: without "https://" or "www.". */
        val shown: String get() = url.substringAfter("://").removePrefix("www.").trimEnd('/')
    }

    /** The web addresses in [n]'s words, items and canvases, in order (none for a locked note). */
    fun links(n: Note): List<Link> {
        if (n.locked) return emptyList()
        val kept = folded(n)
        kept.links?.let { return it }
        val out = ArrayList<Link>()
        for (f in kept.fields) if (f.where == WORDS || f.where == ITEM || f.where == CAPTION)
            for (l in Smart.links(f.text)) out.add(Link(n, f, l.start, l.end, l.value))
        kept.links = out
        return out
    }
    private val folded = HashMap<String, Folded>()

    /** [n]'s pieces of words, from what was kept for it unless it has changed since. */
    @Synchronized private fun folded(n: Note): Folded {
        val f = folded[n.id]
        if (f != null && f.note === n && f.rev == n.rev && f.locked == n.locked) return f
        return Folded(n, n.rev, n.locked, fields(n)).also { folded[n.id] = it }
    }

    /** Forgets what was kept for notes no longer here. */
    @Synchronized fun forget(keep: Collection<Note>) {
        if (folded.size <= keep.size + 50) return
        val ids = keep.map { it.id }.toHashSet()
        folded.keys.retainAll(ids)
    }

    /** Only words this long are found with a letter wrong, missing or extra. */
    const val FORGIVE = 5

    /**
     * Where [w] is in [t] with exactly one letter wrong, missing or extra (start and end pairs, in [t],
     * none overlapping). Found by the usual way of matching inside longer text, one column at a time.
     */
    fun near(t: String, w: String, out: MutableList<IntArray>) {
        val m = w.length
        if (m < FORGIVE || t.length < m - 1) return
        // One change leaves one half of the word as it was: no use looking where neither half is.
        if (!t.contains(w.substring(0, m / 2)) && !t.contains(w.substring(m / 2))) return
        var cost = IntArray(m + 1) { it }
        var from = IntArray(m + 1)
        var nc = IntArray(m + 1)
        var nf = IntArray(m + 1)
        var best = -1
        var bestCost = 9
        var bestStart = 0
        for (j in 1..t.length) {
            nc[0] = 0; nf[0] = j
            val c = t[j - 1]
            for (i in 1..m) {
                val sub = cost[i - 1] + if (w[i - 1] == c) 0 else 1
                val del = cost[i] + 1
                val ins = nc[i - 1] + 1
                if (sub <= del && sub <= ins) { nc[i] = sub; nf[i] = from[i - 1] }
                else if (ins <= del) { nc[i] = ins; nf[i] = nf[i - 1] }
                else { nc[i] = del; nf[i] = from[i] }
            }
            val k = nc[m]
            // A run of ends next to each other is one place: keep its best.
            if (k <= 1) {
                if (best >= 0 && nf[m] < best) {
                    if (k < bestCost || (k == bestCost && j - nf[m] == m)) { best = j; bestCost = k; bestStart = nf[m] }
                } else {
                    if (best >= 0 && bestCost == 1) out.add(intArrayOf(bestStart, best))
                    best = j; bestCost = k; bestStart = nf[m]
                }
            }
            var x = cost; cost = nc; nc = x
            x = from; from = nf; nf = x
        }
        if (best >= 0 && bestCost == 1) out.add(intArrayOf(bestStart, best))
        // A word found with a letter forgiven is lit whole.
        for (p in out) {
            while (p[0] > 0 && t[p[0] - 1].isLetterOrDigit()) p[0]--
            while (p[1] < t.length && t[p[1]].isLetterOrDigit()) p[1]++
        }
    }

    /**
     * Every word of [query] appears somewhere in the note (title, words, list items, words on a canvas, labels
     * or what its voice notes say), in any order; null if not. A word of 5 letters or more is also found with
     * one letter wrong, missing or extra, if it isn't there as typed. A locked note is found by its title
     * only: what's in it stays out of search.
     */
    fun match(n: Note, query: String): Match? {
        val kept = folded(n)
        if (kept.query == query) return kept.match
        val m = find(kept.fields, words(query))
        kept.query = query
        kept.match = m
        return m
    }

    private fun find(fields: List<Field>, words: List<String>): Match? {
        if (words.isEmpty()) return Match(fields, emptyList(), 0, 0)
        val hits = ArrayList<Hit>()
        var titled = 0
        var fuzzy = 0
        val tmp = ArrayList<IntArray>()
        for (w in words) {
            var found = false
            for (pass in 0..1) {
                if (pass == 1 && (found || w.length < FORGIVE)) break
                for (f in fields) {
                    tmp.clear()
                    if (pass == 0) spots(f, w, tmp) else near(f.folded, w, tmp)
                    if (tmp.isEmpty()) continue
                    if (!found && f.where == TITLE) titled++
                    found = true
                    for (s in tmp) hits.add(Hit(f, f.start(s[0]), f.end(s[1])))
                }
                if (pass == 1 && found) fuzzy++
            }
            if (!found) return null
        }
        val order = fields.withIndex().associate { it.value to it.index }
        hits.sortWith(compareBy<Hit> { order[it.field] }.thenBy { it.start })
        return Match(fields, hits, fuzzy, titled)
    }

    fun matches(n: Note, query: String): Boolean = words(query).isEmpty() || match(n, query) != null

    /**
     * The line [m] was first found on in the note's words, cut to start a little before the words found
     * ("…" where it's cut), with every word found on it lit. Null if it was found only in the title or labels.
     */
    fun snippet(m: Match, before: Int = 26): Snippet? {
        val h = m.first ?: return null
        val t = h.field.text
        val ls = if (h.start == 0) 0 else t.lastIndexOf('\n', h.start - 1) + 1
        val le = t.indexOf('\n', h.end).let { if (it < 0) t.length else it }
        var from = ls
        if (h.start - ls > before) {
            // Start at a word, a little before the first one found.
            from = h.start - before
            while (from < h.start && !t[from - 1].isWhitespace()) from++
            if (from >= h.start) from = h.start
        }
        val lead = if (from > ls) "…" else ""
        val text = lead + t.substring(from, le).trimEnd()
        val lit = m.hits.filter { it.field === h.field && it.start >= from && it.end <= le }
            .map { intArrayOf(it.start - from + lead.length, (it.end - from + lead.length).coerceAtMost(text.length)) }
            .filter { it[0] < it[1] }
        return Snippet(h.field.where, text, lit, h.field.checked)
    }

    /**
     * Where [query] is in [text] (start and end pairs, in order): the whole of it if it's there as typed
     * (accents and case forgiven), otherwise each of its words.
     */
    fun spots(text: String, query: String): List<IntArray> {
        val f = Field(WORDS, null, null, text)
        val words = words(query)
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<IntArray>()
        val phrase = fold(query.trim()).replace(Regex("\\s+"), " ")
        spots(f, phrase, out)
        if (out.isEmpty() && words.size > 1) for (w in words) spots(f, w, out)
        if (out.isEmpty()) for (w in words) near(f.folded, w, out)
        return out.map { intArrayOf(f.start(it[0]), f.end(it[1])) }.sortedBy { it[0] }
            .fold(ArrayList<IntArray>()) { acc, s -> if (acc.isNotEmpty() && s[0] < acc.last()[1]) acc.last()[1] = maxOf(acc.last()[1], s[1]) else acc.add(s); acc }
    }

    /** Is [n] in [f]'s place, of its kinds, and does it match its words? */
    fun shows(n: Note, f: Filter, now: Long = System.currentTimeMillis()): Boolean {
        val placeOk = when (f.place) {
            Filter.Place.TRASH -> n.inTrash
            Filter.Place.ARCHIVE -> !n.inTrash && n.archived
            // Searching from All looks through the archive too, as Keep does.
            // Reminders made as reminders live in Reminders, not on the board (search finds them).
            Filter.Place.ALL -> !n.inTrash && (!n.archived || f.searching) && (!n.isReminder || f.searching || n.remindAt == 0L)
            Filter.Place.LABEL -> !n.inTrash && f.label in n.labels
            Filter.Place.REMINDERS -> !n.inTrash && n.remindAt > 0
            // Every web address in every note, archived ones too (never a locked note's).
            Filter.Place.LINKS -> !n.inTrash && has(n, f.place)
            // What's in a locked note isn't told, so it isn't gathered by kind either.
            else -> !n.inTrash && (!n.archived || f.searching) && !n.locked && has(n, f.place)
        }
        if (!placeOk) return false
        if (f.kinds.isNotEmpty() && n.locked) return false
        for (k in f.kinds) {
            val ok = when (k) {
                Filter.Kind.LISTS -> n.hasList
                Filter.Kind.PHOTOS -> n.images.isNotEmpty()
                Filter.Kind.DRAWINGS -> n.drawn
                Filter.Kind.VOICE -> n.voices.isNotEmpty()
                Filter.Kind.REMINDERS -> n.remindAt > 0
                Filter.Kind.LINKS -> links(n).isNotEmpty()
                // Edited in the last 7 days.
                Filter.Kind.WEEK -> n.edited >= now - 7 * 24 * 3600_000L
            }
            if (!ok) return false
        }
        if (f.color != 0 && n.color != f.color) return false
        return matches(n, f.query)
    }

    /** Does [n] hold what a smart place gathers? */
    fun has(n: Note, p: Filter.Place): Boolean = when (p) {
        Filter.Place.PHOTOS -> n.images.isNotEmpty()
        Filter.Place.DRAWINGS -> n.drawn
        Filter.Place.VOICE -> n.voices.isNotEmpty()
        Filter.Place.LISTS -> n.hasList
        Filter.Place.LINKS -> links(n).isNotEmpty()
        else -> true
    }

    /**
     * The notes [f] shows, in board order: pinned first, then by [sort] (most recently edited, newest,
     * by title, or where you put them); reminders soonest first, the trash newest first.
     */
    fun board(all: Collection<Note>, f: Filter, sort: Int = Sort.EDITED): List<Note> {
        val list = all.filter { shows(it, f) }
        // Searching for words: notes with every word as typed first, then those with words in their titles.
        if (words(f.query).isNotEmpty()) forget(all)
        if (words(f.query).isNotEmpty()) return list.sortedWith(compareBy<Note> { match(it, f.query)?.fuzzy ?: 9 }
            .thenByDescending { match(it, f.query)?.titled ?: 0 }
            .thenByDescending { it.pinned && !it.archived }.then(Sort.by(sort)))
        return when (f.place) {
            Filter.Place.REMINDERS -> list.sortedBy { it.remindAt }
            Filter.Place.TRASH -> list.sortedByDescending { it.trashed }
            Filter.Place.ARCHIVE -> list.sortedWith(Sort.by(sort))
            else -> list.sortedWith(compareByDescending<Note> { it.pinned && !it.archived }.then(Sort.by(sort)))
        }
    }
}

/** How the board is ordered (chosen at the foot of the places list): by last edit, by when made, by title, or by hand. */
object Sort {
    const val EDITED = 0
    const val CREATED = 1
    const val TITLE = 2
    const val HAND = 3
    val NAMES = listOf("Edited", "Created", "Title", "By hand")

    /** What a note is called on the board: its title, or its first line (a locked note only its title). */
    fun name(n: Note): String = n.title.trim().ifEmpty { if (n.locked) "" else n.plainBody().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty() }

    fun by(sort: Int): Comparator<Note> = when (sort) {
        CREATED -> compareByDescending<Note> { it.created }
        // A to Z (accents and case forgiven); notes with no words at all at the end.
        TITLE -> compareBy<Note> { name(it).isEmpty() }.thenBy { Search.fold(name(it)) }.thenByDescending { it.edited }
        HAND -> compareByDescending<Note> { it.order }.thenByDescending { it.edited }
        else -> compareByDescending<Note> { it.edited }
    }
}

/**
 * Putting a note where you dropped it on the board by hand: bigger [Note.order] is higher. Numbers
 * are left far apart (1000s), so a move usually changes only the note moved.
 */
object Order {
    const val STEP = 1000L

    /**
     * [section] is the notes in one part of the board (pinned, or the rest) as they now sit, with
     * [moved] already where it was dropped. [renumber]: give every one a fresh number in this order
     * (the board has just been switched to By hand). Returns each note that changes and its new number.
     */
    fun drop(section: List<Note>, moved: Note, renumber: Boolean): List<Pair<Note, Long>> {
        val i = section.indexOf(moved)
        if (i < 0) return emptyList()
        if (!renumber) {
            val above = section.getOrNull(i - 1)?.order
            val below = section.getOrNull(i + 1)?.order
            val want: Long? = when {
                above == null && below == null -> null
                above == null -> below!! + STEP
                below == null -> above - STEP
                above - below >= 2 -> below + (above - below) / 2
                else -> null
            }
            // Still in order with the ones around it: only the moved note changes.
            if (want != null && want != 0L && (above == null || want < above) && (below == null || want > below)) return listOf(moved to want)
            if (above == null && below == null) return emptyList()
        }
        val n = section.size
        return section.mapIndexedNotNull { k, x -> val o = (n - k) * STEP; if (x.order != o) x to o else null }
    }

    /** Where a new note goes when the board is By hand: above everything. */
    fun top(all: Collection<Note>): Long = (all.maxOfOrNull { it.order } ?: 0L).coerceAtLeast(0L) + STEP
}
