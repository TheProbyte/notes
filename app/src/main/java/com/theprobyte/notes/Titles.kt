package com.theprobyte.notes

/**
 * A title for a note that has none, made on the phone from its own words (Settings › Look › Short
 * titles). It's only shown on the card; the note keeps no title until you give it one.
 *
 * From words: the first line's first sentence, without "so", "ok", "need to" and the like in front,
 * cut to a few words ("need to call the bank about the card. then lunch" → "Call the bank about the card").
 * From a list: its first items ("Milk, eggs and 4 more"). Otherwise what's in it: a photo, a drawing,
 * a voice note's first words, a video.
 */
object Titles {
    private const val MOST = 6
    // Said in front of what the note is about, and dropped.
    private val lead = listOf(
        "note to self", "don't forget to", "dont forget to", "remember to", "need to", "i need to", "have to", "got to",
        "todo", "to do", "so", "ok", "okay", "um", "uh", "hey", "and", "also", "reminder", "note",
    )
    // Not a good last word for a cut title.
    private val weak = setOf("a", "an", "the", "and", "or", "but", "to", "of", "for", "with", "at", "in", "on", "by",
        "from", "about", "my", "your", "our", "their", "is", "are", "was", "be", "it", "this", "that", "so", "then")
    private val link = Regex("""(?i)\b(?:https?://)?(?:www\.)?([a-z0-9-]+(?:\.[a-z0-9-]+)+)(?:/\S*)?""")

    fun guess(n: Note): String {
        for (b in n.blocks + n.page.floats) when (b.kind) {
            Block.TEXT -> fromWords(b.text)?.let { return it }
            Block.LIST -> fromItems(b.items.filter { !it.checked }.map { it.text }.ifEmpty { b.items.map { it.text } })?.let { return it }
            Block.VIDEO -> return "Video"
        }
        n.voices.firstNotNullOfOrNull { fromWords(it.transcript) }?.let { return it }
        return when {
            n.images.size > 1 -> "${n.images.size} photos"
            n.images.isNotEmpty() -> "Photo"
            n.drawn -> "Drawing"
            n.voices.isNotEmpty() -> "Voice note"
            else -> ""
        }
    }

    /** A title from some words, or null if there are none worth one. */
    fun fromWords(text: String): String? {
        val line = text.lineSequence().map { clean(it) }.firstOrNull { it.isNotEmpty() } ?: return null
        // Only a web address: its site.
        link.matchEntire(line)?.let { return it.groupValues[1].lowercase() }
        var s = line
        // The first sentence (or what's before a colon: "Shopping: milk, eggs" is about shopping).
        val stop = Regex("""[.!?;:](\s|$)|\s[–—-]\s""").find(s)
        if (stop != null && stop.range.first >= 3) s = s.substring(0, stop.range.first)
        s = s.replace(link) { it.groupValues[1] }
        var words = s.split(Regex("\\s+")).filter { it.isNotEmpty() }
        // What's said in front ("so", "need to") goes, as long as something is left.
        var again = true
        while (again && words.size > 1) {
            again = false
            for (l in lead) {
                val n = l.split(' ').size
                if (words.size > n && words.take(n).joinToString(" ") { it.lowercase().trim(',') } == l) { words = words.drop(n); again = true; break }
            }
        }
        if (words.size > MOST) {
            // Cut before a small word ("to", "from", "the") so it ends on a whole phrase; otherwise after 6 words.
            val cut = (MOST downTo 3).firstOrNull { words[it].lowercase().trim(',', '.') in weak }
            words = words.take(cut ?: MOST)
            while (words.size > 2 && words.last().lowercase().trim(',', '.') in weak) words = words.dropLast(1)
        }
        val t = words.joinToString(" ").trim().trimEnd(',', '.', ';', ':', '-', '–', '—').trim()
        if (t.isEmpty()) return null
        return t.replaceFirstChar { it.uppercaseChar() }
    }

    /** A title from a list's items: "Milk, eggs and bread", or the first two "and 4 more". */
    fun fromItems(items: List<String>): String? {
        val words = items.map { clean(it) }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        fun short(s: String) = s.split(Regex("\\s+")).take(3).joinToString(" ").trimEnd(',', '.')
        val first = words.take(2).map { short(it) }
        val out = when {
            words.size == 1 -> first[0]
            words.size == 2 -> "${first[0]} and ${first[1].lowercaseFirst()}"
            words.size == 3 -> "${first[0]}, ${first[1].lowercaseFirst()} and ${short(words[2]).lowercaseFirst()}"
            else -> "${first[0]}, ${first[1].lowercaseFirst()} and ${words.size - 2} more"
        }
        return out.replaceFirstChar { it.uppercaseChar() }
    }

    /** A line without what Markdown and lists put in front of it. */
    private fun clean(s: String): String =
        s.trim().replace(Regex("""^(#{1,6}\s+|>\s*|[-*•]\s+|\[[ xX]?]\s*|\d{1,3}[.)]\s+)+"""), "").trim()

    // "Eggs" in the middle of a title reads better as "eggs", but not "NASA" or "I".
    private fun String.lowercaseFirst(): String =
        if (length > 1 && this[0].isUpperCase() && this[1].isLowerCase()) this[0].lowercaseChar() + substring(1) else this
}
