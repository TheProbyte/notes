package com.theprobyte.notes

import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings' rounded groups of rows, with hairlines between (as in Bloom and Vault). */
object SettingsUi {
    fun group(ctx: Context, rows: List<View>): LinearLayout {
        val d = ctx.resources.displayMetrics.density
        val g = Ui.vbox(ctx)
        g.background = Glass(22 * d, d)
        g.setPadding((18 * d).toInt(), (2 * d).toInt(), (14 * d).toInt(), (2 * d).toInt())
        for ((i, r) in rows.withIndex()) {
            if (i > 0) g.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.08f)) }, Ui.lp(h = d.toInt().coerceAtLeast(1)))
            if (r is LinearLayout && r.minimumHeight == 0) r.minimumHeight = (58 * d).toInt()
            g.addView(r, Ui.lp())
        }
        return g
    }

    /** A row that opens something: a "›" on the right. */
    fun link(ctx: Context, title: String, sub: String?, onClick: (View) -> Unit): LinearLayout =
        Ui.row(ctx, title, sub, Ui.text(ctx, "›", 22f, Fonts.body, Retro.DIM), onClick)
}

/**
 * Settings, one page of groups: updates, the default notes app, how it looks and feels, labels,
 * backups, bringing notes over from Keep, and the crash log. Back is in the dock.
 */
@SuppressLint("ViewConstructor")
class SettingsScreen(host: MainActivity, private val scrollTo: String? = null) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = false)
    private val list = Ui.vbox(context)
    private val prefs = NotesApp.prefs(context)
    private val main = Handler(Looper.getMainLooper())
    private val anchors = HashMap<String, View>()

    // Updates: what it says, and the button (Check → Update → its progress).
    private val updateWords = Ui.text(context, "", 13.5f, Fonts.body, Retro.DIM)
    private val updateButton = Ui.button(context, "Check for updates", filled = true, glyph = Glyphs.G.DOWNLOAD) { updateTapped() }

    init {
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
        val col = page.content
        col.setPadding((16 * d).toInt(), (30 * d).toInt(), (16 * d).toInt(), (24 * d).toInt())
        val head = Ui.vbox(context)
        head.setPadding((6 * d).toInt(), 0, 0, (18 * d).toInt())
        head.addView(Ui.title(context, "Settings", 36f))
        head.addView(Ui.text(context, "Notes ${BuildInfo.version(context)}", 13.5f, Fonts.body, Retro.DIM), Ui.lp(top = (2 * d).toInt()))
        col.addView(head, Ui.lp())
        col.addView(list, Ui.lp())
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        page.dock.addView(bar, Ui.lp())
        build()
    }

    override fun onShown() {
        // Back from Android's settings (installs allowed, the notes role): show how things are now.
        build()
        scrollTo?.let { k -> anchors[k]?.let { v -> post { page.scroll.smoothScrollTo(0, (v.top - 20 * d).toInt().coerceAtLeast(0)) } } }
        if (scrollTo == "updates" && Updater.found == null && !Updater.busy) updateTapped()
    }

    private fun section(key: String, name: String, rows: List<View>, foot: String? = null) {
        val cap = Ui.label(context, name)
        cap.setPadding((8 * d).toInt(), (14 * d).toInt(), 0, (8 * d).toInt())
        list.addView(cap, Ui.lp())
        anchors[key] = cap
        list.addView(SettingsUi.group(context, rows), Ui.lp())
        if (foot != null) {
            val t = Ui.text(context, foot, 12.5f, Fonts.body, Retro.FAINT)
            t.setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), 0)
            list.addView(t, Ui.lp())
        }
    }

    private fun build() {
        list.removeAllViews()
        anchors.clear()
        Ui.detach(updateWords)
        Ui.detach(updateButton)

        // ---- Updates ----
        val upd = Ui.vbox(context)
        upd.setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt())
        upd.addView(Ui.text(context, "Version ${BuildInfo.version(context)}", 16f, Fonts.bodyMedium), Ui.lp())
        upd.addView(updateWords, Ui.lp(top = (2 * d).toInt(), bottom = (12 * d).toInt()))
        upd.addView(updateButton, Ui.lp(h = (52 * d).toInt()))
        sayUpdate()
        section("updates", "Updates", listOf(
            upd,
            Ui.row(context, "Look for updates by itself", "Every few hours, while Notes is open", Toggle(context, prefs.autoCheckUpdates) { prefs.autoCheckUpdates = it }),
            SettingsUi.link(context, "Every version", "On GitHub, with what changed") { openWeb(Updater.PAGE) },
        ), "Updates come from Notes' own GitHub releases and must carry Notes' signature, so only your builds install.")

        // ---- Default notes app ----
        val rm = context.getSystemService(RoleManager::class.java)
        val role = "android.app.role.NOTES"
        val available = try { rm?.isRoleAvailable(role) == true } catch (e: Exception) { false }
        val held = available && try { rm?.isRoleHeld(role) == true } catch (e: Exception) { false }
        val roleRow = when {
            held -> Ui.row(context, "Notes is your notes app", "Android's \"new note\" (from the lock screen, a stylus button or a shortcut) opens here")
            available -> SettingsUi.link(context, "Make Notes your notes app", "Android's \"new note\" then opens here") {
                val i = rm?.createRequestRoleIntent(role) ?: return@link
                host.launchForResult(i) { ok -> if (ok) host.note("Notes is your notes app") ; build() }
            }
            else -> Ui.row(context, "Default notes app", "This phone doesn't offer a choice of notes app yet. Notes still takes shared text and photos, and its shortcuts work")
        }
        section("role", "Default app", listOf(roleRow))

        // ---- Look and feel ----
        val look = ArrayList<View>()
        look.add(Ui.pillsRow(context, "Board", listOf("2 columns", "1 column"), if (prefs.columns == 1) 1 else 0) { i ->
            prefs.columns = if (i == 1) 1 else 2
        })
        look.add(Ui.pillsRow(context, "Title font", Fonts.NAMES, prefs.appFont, { Fonts.face(it) }) { i ->
            if (i != prefs.appFont) { prefs.appFont = i; host.recreateToSettings() }
        })
        look.add(Ui.row(context, "Colours from a photo", if (prefs.wallColors) "Tap to pick another" else "Notes takes its colours from a photo you pick (your wallpaper, say)",
            Toggle(context, prefs.wallColors) { on ->
                if (!on) { prefs.wallColors = false; host.recreateToSettings(); return@Toggle }
                pickPalette()
            }) { if (prefs.wallColors) pickPalette() })
        look.add(Ui.row(context, "Pure black", "Black behind everything instead of warm near-black", Toggle(context, prefs.pureBlack) { v ->
            prefs.pureBlack = v; Retro.pureBlack(v); host.recreateToSettings()
        }))
        look.add(Ui.row(context, "Frosted dock", "Notes scroll under frosted glass at the bottom", Toggle(context, prefs.frostedDock) { v ->
            prefs.frostedDock = v; Page.frosted = v; Page.refreshAll(host.window.decorView)
        }))
        look.add(Ui.row(context, "Ticked items to the bottom", "In lists, as in Keep", Toggle(context, prefs.tickedToBottom) { v -> prefs.tickedToBottom = v }))
        look.add(Ui.pillsRow(context, "Haptics", listOf("Off", "Light", "Strong"), prefs.haptics.coerceIn(0, 2)) { i ->
            prefs.haptics = i
            Buzz.buzz(list, Buzz.Kind.CONFIRM)
        })
        section("look", "Look and feel", look.map { v -> (v as? LinearLayout)?.apply { if (v.childCount > 0 && v.orientation == LinearLayout.VERTICAL) setPadding(0, paddingTop, 0, (14 * d).toInt()) } ?: v })

        // ---- Labels ----
        val labelRows = ArrayList<View>()
        for (l in Store.labels) {
            val n = Store.all().count { !it.inTrash && it.labels.any { x -> x.equals(l, true) } }
            labelRows.add(SettingsUi.link(context, l, if (n == 1) "1 note" else "$n notes") { editLabel(l) })
        }
        labelRows.add(SettingsUi.link(context, "New label", null) { newLabel() })
        section("labels", "Labels", labelRows)

        // ---- Backups ----
        val folder = Backup.folderName(context)
        val last = prefs.lastBackup
        val rows = ArrayList<View>()
        rows.add(SettingsUi.link(context, "Back up every day to", folder ?: "Pick a folder (Syncthing's, or one on a USB stick)") { pickFolder() })
        if (folder != null) {
            rows.add(SettingsUi.link(context, "Back up now", if (last > 0) "Last: " + SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(last)) else "Not yet") { v ->
                host.note("Backing up…")
                Backup.auto(context, force = true) { ok -> host.note(if (ok == true) "Backed up" else "Couldn't write to that folder. Pick it again"); build() }
            })
        }
        rows.add(SettingsUi.link(context, "Save a backup somewhere", "One file with every note and photo") { saveCopy() })
        rows.add(SettingsUi.link(context, "Restore from a backup", "Adds what's missing; a note in both keeps the newer copy") { restore() })
        section("backups", "Backups", rows, "The last 7 days of backups are kept in the folder. Notes never sends them anywhere.")

        // ---- Bring notes over ----
        section("import", "From Google Keep", listOf(
            SettingsUi.link(context, "Import from Google Takeout", "Pick the Takeout zip with Keep in it") { importKeep() },
        ), "At takeout.google.com choose only Keep, then pick the zip here. Labels, colours, lists, photos and voice notes come too.")

        // ---- Crash log ----
        val crash = CrashLog.read(context)
        if (crash.isNotBlank()) {
            section("crash", "Crash log", listOf(
                SettingsUi.link(context, "Copy the crash log", crash.lineSequence().firstOrNull()?.take(60)) {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("Notes crash log", crash))
                    host.note("Copied")
                },
                SettingsUi.link(context, "Clear it", null) { CrashLog.clear(context); build() },
            ))
        }
        list.addView(View(context), Ui.lp(h = (20 * d).toInt()))
    }

    // ---- Updates ----

    private fun sayUpdate() {
        val f = Updater.found
        when {
            Updater.busy -> {}
            f != null -> {
                updateWords.text = "Version 0.1.${f.build} is ready." + (whatsNew(f.notes)?.let { " $it" } ?: "")
                updateButton.swap("Update to 0.1.${f.build}", Glyphs.G.DOWNLOAD)
            }
            else -> {
                val t = prefs.lastUpdateCheck
                updateWords.text = if (t > 0) "Last looked " + SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(t)).lowercase() else "Not looked yet"
            }
        }
    }

    private fun whatsNew(body: String): String? {
        val lines = body.lineSequence().map { it.trim().removePrefix("- ").removePrefix("* ") }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("What") }.take(3).toList()
        return if (lines.isEmpty()) null else "New: " + lines.joinToString("; ")
    }

    private fun updateTapped() {
        val f = Updater.found
        if (f == null) {
            Updater.check(context, force = true, said = { s -> updateWords.text = s }) { sayUpdate() }
            return
        }
        Updater.update(context, f, said = { s -> updateWords.text = s }) { k ->
            updateButton.text = if (k >= 1f) "Installing…" else "Downloading ${(k * 100).toInt()}%"
        }
    }

    private fun openWeb(url: String) {
        host.launchOutside(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    // ---- Look ----

    private fun pickPalette() {
        host.openFile("image/*") { uri ->
            if (uri == null) { build(); return@openFile }
            Thread {
                val c = WallPalette.fromPhoto(context, uri)
                main.post {
                    if (c == null) { host.note("Couldn't find colours in that photo"); build(); return@post }
                    prefs.wallPhotoColors = c
                    prefs.wallColors = true
                    host.recreateToSettings()
                }
            }.start()
        }
    }

    // ---- Labels ----

    private fun newLabel() {
        val s = Sheet(context)
        s.body.addView(Ui.title(context, "New label", 24f), Ui.lp(bottom = (12 * d).toInt()))
        val name = Ui.input(context, "Name")
        s.body.addView(Ui.pill(context, null, name).apply { setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt()) }, Ui.lp(bottom = (14 * d).toInt()))
        s.body.addView(Ui.button(context, "Make it", filled = true, glyph = Glyphs.G.LABEL) {
            val t = name.text.toString().trim()
            if (t.isEmpty()) { Ui.shake(name); return@button }
            if (Store.addLabel(t) == null) { host.note("There's already a label called $t"); return@button }
            s.close(); host.hideKeyboard(); build()
        }, Ui.lp(h = (52 * d).toInt()))
        addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
        host.showKeyboard(name)
    }

    private fun editLabel(label: String) {
        val s = Sheet(context)
        s.body.addView(Ui.title(context, label, 24f), Ui.lp(bottom = (12 * d).toInt()))
        val name = Ui.input(context, "Name")
        name.setText(label)
        s.body.addView(Ui.pill(context, "Name", name), Ui.lp(bottom = (14 * d).toInt()))
        val row = Ui.hbox(context)
        row.addView(HoldPill(context, "Hold to delete", Retro.BRICK, 600L, { host.note(it) }) {
            val at = Store.labels.indexOf(label)
            val had = Store.all().filter { n -> n.labels.any { it.equals(label, true) } }.map { it.id }
            Store.deleteLabel(context, label)
            s.close(); host.hideKeyboard(); build()
            host.undo.show("Deleted $label") { Store.restoreLabel(context, label, at, had); build() }
        }.apply { glyph = Glyphs.G.TRASH }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f).apply { rightMargin = (10 * d).toInt() })
        row.addView(Ui.button(context, "Rename", filled = true) {
            val t = name.text.toString().trim()
            if (t.isEmpty() || t == label) { s.close(); return@button }
            Store.renameLabel(context, label, t)
            s.close(); host.hideKeyboard(); build()
        }, LinearLayout.LayoutParams(0, (52 * d).toInt(), 1f))
        s.body.addView(row, Ui.lp())
        addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
    }

    // ---- Backups ----

    private fun pickFolder() {
        host.openFolder { uri ->
            if (uri == null) return@openFolder
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (e: Exception) { }
            prefs.backupFolder = uri.toString()
            build()
            host.note("Backing up…")
            Backup.auto(context, force = true) { ok -> host.note(if (ok == true) "Backed up. It happens every day from now on" else "Couldn't write to that folder"); build() }
        }
    }

    private fun saveCopy() {
        host.createFile(Backup.fileName(), "application/zip") { uri ->
            if (uri == null) return@createFile
            Store.drain()
            val notes = Store.all().map { it.copy() }
            val labels = ArrayList(Store.labels)
            host.note("Saving…")
            Thread {
                val ok = try {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { Backup.write(context, notes, labels, it) } != null
                } catch (e: Exception) { false }
                main.post { host.note(if (ok) "Saved ${notes.size} notes" else "Couldn't save there") }
            }.start()
        }
    }

    private fun restore() {
        host.openFile("application/zip") { uri ->
            if (uri == null) return@openFile
            host.note("Reading the backup…")
            Thread {
                val got = try { Backup.read(context, uri) } catch (e: Exception) { null }
                main.post {
                    if (got == null || got.first.isEmpty()) { host.note("That isn't a Notes backup"); return@post }
                    val r = Backup.merge(context, got.first, got.second)
                    Reminders.scheduleAll(context)
                    host.note(when {
                        r.added == 0 && r.updated == 0 -> "Everything in it is here already"
                        else -> "Added ${r.added}, brought ${r.updated} up to date"
                    })
                    build()
                }
            }.start()
        }
    }

    private fun importKeep() {
        host.openFile("application/zip") { uri ->
            if (uri == null) return@openFile
            host.note("Reading Takeout…")
            Thread {
                val r = try { KeepImport.read(context, uri) } catch (e: Exception) { null }
                main.post {
                    if (r == null) { host.note("Couldn't read that zip"); return@post }
                    if (r.notes.isEmpty()) { host.note(if (r.skipped > 0) "All ${r.skipped} are here already" else "No Keep notes in that zip"); return@post }
                    Store.putAll(context, r.notes)
                    Reminders.scheduleAll(context)
                    host.undo.show("Brought over ${r.notes.size} notes" + if (r.skipped > 0) " (${r.skipped} were here already)" else "", forMs = 7000L) {
                        for (n in r.notes) Store.deleteForever(context, n)
                    }
                    build()
                }
            }.start()
        }
    }
}
