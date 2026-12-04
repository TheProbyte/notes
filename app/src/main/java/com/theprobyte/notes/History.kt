package com.theprobyte.notes

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * A note as it was at some moment, kept in its history: [at] is when it looked like this, [born] when
 * this version was started (it soaks up the edits of the next couple of minutes), [sealed] once
 * nothing more may join it (the note was opened again). [key] tells whether two versions read the same.
 */
class Version(val row: Long, val note: String, val at: Long, val born: Long, val sealed: Boolean, val key: String, val json: String) {
    /** The note as it was (null if it can't be read any more). */
    fun read(): Note? = try { Note.fromJson(JSONObject(json)) } catch (e: Exception) { null }
}

/**
 * The rules for a note's history: earlier versions of each note are kept for 7 days. While you write,
 * one version soaks up about 2 minutes of edits, then the next begins; opening a note starts a fresh
 * one; a version that reads the same as the one before is never kept twice. Plain Kotlin, so the
 * rules can be tested off the phone; Store keeps the versions themselves.
 */
object History {
    /** How long one version takes in edits before the next one starts. */
    const val GAP = 2 * 60_000L
    const val KEEP_DAYS = 7L
    const val KEEP = KEEP_DAYS * 24 * 3600_000L

    enum class Step { SKIP, ADD, REPLACE, SEAL }

    /** A note was kept with content [key]: what happens to its history, given its [newest] version. */
    fun onSave(newest: Version?, key: String, now: Long): Step = when {
        newest == null -> Step.ADD
        newest.key == key -> Step.SKIP
        !newest.sealed && now - newest.born < GAP -> Step.REPLACE
        else -> Step.ADD
    }

    /** A note was opened for writing: its newest version (or the note as it is now, as a new one) is closed off. */
    fun onOpen(newest: Version?, key: String): Step = when {
        newest == null -> Step.ADD
        newest.key == key -> if (newest.sealed) Step.SKIP else Step.SEAL
        else -> Step.ADD
    }

    /** Started more than 7 days ago: it goes. */
    fun expired(born: Long, now: Long): Boolean = born < now - KEEP

    /**
     * What counts as a change: the title, the blocks and the files. Pins, colours, labels and
     * reminders aren't part of a note's history.
     */
    fun key(o: JSONObject): String {
        val k = JSONObject().put("t", o.optString("title"))
            .put("b", o.optJSONArray("blocks") ?: JSONArray())
            .put("f", o.optJSONArray("files") ?: JSONArray())
        // What's on the page too (left out when there's nothing on it, so older versions read the same).
        o.optJSONObject("page")?.let { k.put("p", it) }
        val md = MessageDigest.getInstance("SHA-256").digest(k.toString().toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    /**
     * A locked note's [key]: keyed with [secret] (HMAC-SHA256), so the history doesn't keep a plain hash
     * of words that are sealed. Marked "h:" so a plain one is told apart (and changed over once).
     */
    fun lockedKey(plain: String, secret: ByteArray): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"))
        return "h:" + mac.doFinal(plain.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun isLockedKey(k: String) = k.startsWith("h:")

    /** The names of the files (photos, voice notes) a version uses, so they're kept while it is. */
    fun files(o: JSONObject): List<String> {
        val a = o.optJSONArray("files") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("file")?.takeIf { f -> f.isNotEmpty() } }
    }

    /**
     * What a list of versions (oldest first) shows against the note as it is now ([nowKey]): the
     * earlier ones only (one that reads like the note now is the note now).
     */
    fun earlier(versions: List<Version>, nowKey: String): List<Version> {
        val out = ArrayList<Version>()
        for (v in versions) if (out.lastOrNull()?.key != v.key) out.add(v)
        while (out.isNotEmpty() && out.last().key == nowKey) out.removeAt(out.size - 1)
        return out
    }
}
