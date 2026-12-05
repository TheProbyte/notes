package com.theprobyte.notes

import android.content.Context
import android.content.SharedPreferences

/** Notes' settings: how it looks and feels, where backups go, how it updates. No notes live here. */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("notes_settings", Context.MODE_PRIVATE)

    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun bool(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun long(k: String, d: Long) = sp.getLong(k, d)
    private fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    private fun put(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    private fun put(k: String, v: Long) = sp.edit().putLong(k, v).apply()

    /** 0 = off, 1 = one buzz, 2 = stronger. */
    var haptics: Int
        get() = int("haptics", 1)
        set(v) = put("haptics", v)

    /** Pure black behind everything instead of Bloom's warm near-black. */
    var pureBlack: Boolean
        get() = bool("pureBlack", false)
        set(v) = put("pureBlack", v)

    /** The titles' font: one of [Fonts.NAMES]. */
    var appFont: Int
        get() = int("appFont", 0)
        set(v) = put("appFont", v)

    /** Every new note gets a colour of its own, picked at random (Settings › Look › Colourful notes). */
    var colourful: Boolean
        get() = bool("colourful", false)
        set(v) = put("colourful", v)

    /** Colours from a photo you picked (Settings › Look), instead of Bloom's. */
    var wallColors: Boolean
        get() = bool("wallColors", false)
        set(v) = put("wallColors", v)

    var wallPhotoColors: IntArray?
        get() = sp.getString("wallPhoto", null)?.split(',')?.mapNotNull { it.toLongOrNull(16)?.toInt() }
            ?.takeIf { it.size >= 4 }?.toIntArray()
        set(v) = sp.edit().putString("wallPhoto", v?.joinToString(",") { Integer.toHexString(it) }).apply()

    /** Things scroll under a frosted dock (on), or a plain one (off, a little lighter to draw). */
    var frostedDock: Boolean
        get() = bool("frostedDock", true)
        set(v) = put("frostedDock", v)

    /** The board in 2 columns of cards, or 1 (a list). */
    var columns: Int
        get() = int("columns", 2)
        set(v) = put("columns", v)

    /** How the board is ordered: one of [Sort]'s (by last edit unless you choose otherwise). */
    var boardSort: Int
        get() = int("boardSort", Sort.EDITED).coerceIn(0, Sort.NAMES.size - 1)
        set(v) = put("boardSort", v)

    /** The board as a list of single lines (many notes at a glance) instead of cards. */
    var compact: Boolean
        get() = bool("compact", false)
        set(v) = put("compact", v)

    /** How much of a note its card shows: all it has room for, a few lines, or only its title ([Preview]). */
    var cardPreview: Int
        get() = int("cardPreview", Preview.FULL).coerceIn(0, 2)
        set(v) = put("cardPreview", v)

    /** A note with no title gets one on its card, made from its words (the note itself isn't changed). */
    var madeTitles: Boolean
        get() = bool("madeTitles", false)
        set(v) = put("madeTitles", v)

    /** Ticked items move to the bottom of a list (as in Keep). */
    var tickedToBottom: Boolean
        get() = bool("tickedToBottom", true)
        set(v) = put("tickedToBottom", v)

    /** The folder backups go to (a tree Uri from the system picker), or null for none. */
    var backupFolder: String?
        get() = sp.getString("backupFolder", null)
        set(v) = sp.edit().putString("backupFolder", v).apply()

    var lastBackup: Long
        get() = long("lastBackup", 0L)
        set(v) = put("lastBackup", v)

    /** Notes kept when sorting the pile: they don't come back to it. */
    var pileKept: Set<String>
        get() = sp.getStringSet("pileKept", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("pileKept", HashSet(v)).apply()

    /** Notes pinned to the shade (their ids), each kept there as a quiet card ([Shade]). */
    var shade: Set<String>
        get() = sp.getStringSet("shade", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("shade", HashSet(v)).apply()

    /** When any note last changed in any way (pinned, labelled, deleted for good too), so a backup sees it. */
    var changedAt: Long
        get() = long("changedAt", 0L)
        set(v) = put("changedAt", v)

    /** Looks for a newer build on its own every few hours (only when Notes is open). */
    var autoCheckUpdates: Boolean
        get() = bool("autoUpdates", true)
        set(v) = put("autoUpdates", v)

    var lastUpdateCheck: Long
        get() = long("lastUpdateCheck", 0L)
        set(v) = put("lastUpdateCheck", v)

    /** A small meter at the top saying how smooth the last few seconds were (Settings › Help). */
    var showSmoothness: Boolean
        get() = bool("smoothness", false)
        set(v) = put("smoothness", v)

    /** The filter the board was last left on ("" = all notes). */
    var boardFilter: String
        get() = sp.getString("boardFilter", "") ?: ""
        set(v) = sp.edit().putString("boardFilter", v).apply()

    /** The notes you opened last, newest first (their ids; for the ring on the search circle). */
    val recentNotes: List<String>
        get() = (sp.getString("recentNotes", "") ?: "").split(',').filter { it.isNotEmpty() }

    /** [id] was opened: it goes to the front of [recentNotes] (12 are kept). */
    fun noteOpened(id: String) {
        val list = listOf(id) + recentNotes.filter { it != id }
        sp.edit().putString("recentNotes", list.take(12).joinToString(",")).apply()
    }

    /** How long a reminder's Snooze puts it off: one of [Reminders.SNOOZES] (1 hour unless you choose otherwise). */
    var snooze: Int
        get() = int("snooze", 1).coerceIn(0, Reminders.SNOOZES.size - 1)
        set(v) = put("snooze", v)

    // ---- How the automatic backups are going (Backup.auto), for the pill and Settings › Backups ----

    /** When an automatic backup was last tried. */
    var backupTried: Long
        get() = long("backupTried", 0L)
        set(v) = put("backupTried", v)

    /** What went wrong with the last one (one of [BackupStatus]'s), or "" if it worked. */
    var backupProblem: String
        get() = sp.getString("backupProblem", "") ?: ""
        set(v) = sp.edit().putString("backupProblem", v).apply()

    /** When the folder was picked, so a folder that never worked is noticed too. */
    var backupSince: Long
        get() = long("backupSince", 0L)
        set(v) = put("backupSince", v)

    /** When "Backups have stopped" was last said (at most once a day). */
    var backupNagged: Long
        get() = long("backupNagged", 0L)
        set(v) = put("backupNagged", v)

    /**
     * The backup password's key (never the password): sealed with the phone's own Keystore key, with the
     * salt and rounds it was made with. Null when no password is set.
     */
    var backupKey: String?
        get() = sp.getString("backupKey", null)
        set(v) = sp.edit().putString("backupKey", v).apply()

    var backupSalt: String?
        get() = sp.getString("backupSalt", null)
        set(v) = sp.edit().putString("backupSalt", v).apply()

    var backupIter: Int
        get() = int("backupIter", Seal.ITERATIONS)
        set(v) = put("backupIter", v)

    /** Every setting as it is now (for a backup to carry: [SettingsCarry] picks which). */
    fun all(): Map<String, *> = sp.all

    /** Puts settings from a backup in place; true if any changed. */
    fun restore(values: Map<String, Any>): Boolean {
        val now = sp.all
        val e = sp.edit()
        var changed = false
        for ((k, v) in values) {
            if (now[k] == v) continue
            changed = true
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
            }
        }
        e.apply()
        return changed
    }
}

/** How much a card shows of its note (Settings › Look, or the board's menu). */
object Preview {
    const val FULL = 0
    const val SHORT = 1
    const val TITLE = 2
    val NAMES = listOf("Full", "Short", "Titles only")
}
