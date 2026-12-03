package com.theprobyte.notes

import java.text.Normalizer

/** Which notes the board shows: a place (all, a label, reminders, archive, trash), words to find, and kinds. */
class Filter(
    val place: Place = Place.ALL,
    val label: String? = null,
    val query: String = "",
    val kinds: Set<Kind> = emptySet(),
    val color: Int = 0,
) {
    enum class Place { ALL, LABEL, REMINDERS, ARCHIVE, TRASH }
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
    }

    companion object {
        fun fromKey(k: String, labels: List<String>): Filter = when {
            k == "reminders" -> Filter(Place.REMINDERS)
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

    /** Every word of [query] appears somewhere in the note (title, text, list items, labels or what its voice notes say), in any order. */
    fun matches(n: Note, query: String): Boolean {
        val words = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = fold(buildString {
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
        }
        if (!placeOk) return false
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

    /** The notes [f] shows, in board order: pinned first, then the most recently edited (reminders soonest first, trash newest first). */
    fun board(all: Collection<Note>, f: Filter): List<Note> {
        val list = all.filter { shows(it, f) }
        return when (f.place) {
            Filter.Place.REMINDERS -> list.sortedBy { it.remindAt }
            Filter.Place.TRASH -> list.sortedByDescending { it.trashed }
            Filter.Place.ARCHIVE -> list.sortedByDescending { it.edited }
            else -> list.sortedWith(compareByDescending<Note> { it.pinned && !it.archived }.thenByDescending { it.edited })
        }
    }
}
