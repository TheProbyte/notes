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
    enum class Place { ALL, LABEL, REMINDERS, ARCHIVE, TRASH, PHOTOS, DRAWINGS, VOICE, LISTS }
    enum class Kind { LISTS, PHOTOS, VOICE, REMINDERS }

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
    }

    /** One of the places that gathers notes by what's in them (photos, drawings, voice notes, lists). */
    val smart get() = place in SMART

    companion object {
        val SMART = listOf(Place.PHOTOS, Place.DRAWINGS, Place.VOICE, Place.LISTS)

        fun fromKey(k: String, labels: List<String>): Filter = when {
            k == "reminders" -> Filter(Place.REMINDERS)
            k == "photos" -> Filter(Place.PHOTOS)
            k == "drawings" -> Filter(Place.DRAWINGS)
            k == "voice" -> Filter(Place.VOICE)
            k == "lists" -> Filter(Place.LISTS)
            k == "archive" -> Filter(Place.ARCHIVE)
            k == "trash" -> Filter(Place.TRASH)
            k.startsWith("label:") && k.removePrefix("label:") in labels -> Filter(Place.LABEL, k.removePrefix("label:"))
            else -> Filter()
        }
    }
}

object Search {
    /** Lower case with accents taken off, so "cafe" finds "Café". */
    fun fold(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        val sb = StringBuilder(n.length)
        for (c in n) if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) sb.append(c)
        return sb.toString()
    }

    /**
     * Every word of [query] appears somewhere in the note (title, text, list items, labels or what its voice
     * notes say), in any order. A locked note is found by its title only: what's in it stays out of search.
     */
    fun matches(n: Note, query: String): Boolean {
        val words = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = fold(if (n.locked) n.title else buildString {
            append(n.title).append('\n').append(n.text).append('\n')
            for (it in n.allItems) append(it.text).append('\n')
            for (l in n.labels) append(l).append('\n')
            // What its voice notes say.
            for (a in n.attachments) if (a.transcript.isNotEmpty()) append(a.transcript).append('\n')
        })
        return words.all { hay.contains(it) }
    }

    /** Is [n] in [f]'s place, of its kinds, and does it match its words? */
    fun shows(n: Note, f: Filter): Boolean {
        val placeOk = when (f.place) {
            Filter.Place.TRASH -> n.inTrash
            Filter.Place.ARCHIVE -> !n.inTrash && n.archived
            // Searching from All looks through the archive too, as Keep does.
            Filter.Place.ALL -> !n.inTrash && (!n.archived || f.searching)
            Filter.Place.LABEL -> !n.inTrash && f.label in n.labels
            Filter.Place.REMINDERS -> !n.inTrash && n.remindAt > 0
            // What's in a locked note isn't told, so it isn't gathered by kind either.
            else -> !n.inTrash && (!n.archived || f.searching) && !n.locked && has(n, f.place)
        }
        if (!placeOk) return false
        if (f.kinds.isNotEmpty() && n.locked) return false
        for (k in f.kinds) {
            val ok = when (k) {
                Filter.Kind.LISTS -> n.hasList
                Filter.Kind.PHOTOS -> n.images.isNotEmpty() || n.drawn
                Filter.Kind.VOICE -> n.voices.isNotEmpty()
                Filter.Kind.REMINDERS -> n.remindAt > 0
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
        else -> true
    }

    /**
     * The notes [f] shows, in board order: pinned first, then by [sort] (most recently edited, newest,
     * by title, or where you put them); reminders soonest first, the trash newest first.
     */
    fun board(all: Collection<Note>, f: Filter, sort: Int = Sort.EDITED): List<Note> {
        val list = all.filter { shows(it, f) }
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
