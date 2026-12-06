package com.theprobyte.notes

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.ImageDecoder
import java.io.File

/**
 * Debug builds only (never in what's installed from Releases): CI opens each screen over a set of
 * made-up notes with `am start ... --es shot <name>` and takes a screenshot, so every build can be
 * looked at before it reaches the phone.
 */
object DebugHooks {
    fun handle(a: MainActivity, i: Intent?) {
        val shot = i?.getStringExtra("shot") ?: return
        i.removeExtra("shot")
        // The CI emulator's software graphics stop dead on the eased many-step fade: a plain one for screenshots.
        Ease.simple = true
        Store.whenLoaded { seed(a); go(a, shot) }
    }

    private fun board(a: MainActivity): BoardScreen {
        a.hideKeyboard()
        a.undo.dismiss()
        val b = BoardScreen(a)
        a.replaceAll(b)
        return b
    }

    private fun note(title: String) = Store.all().first { it.title == title }

    /** Reads the PDF [make] gives as Settings › Import would, keeps it, and opens it. */
    private fun pdfIn(a: MainActivity, make: () -> File) {
        board(a)
        Thread {
            val r = PdfImport.read(a, listOf(android.net.Uri.fromFile(make())))
            a.runOnUiThread {
                Store.putAll(a, r.notes)
                val n = r.notes.firstOrNull()
                if (n != null) a.openNote(n.id) else a.note("Read nothing (${r.unreadable} unreadable, ${r.skipped} here already)")
            }
        }.start()
    }

    /** A made-up PDF written by Android's PdfDocument: a bold title, a long paragraph, bullets and a picture. */
    private fun androidPdf(a: MainActivity): File {
        val doc = android.graphics.pdf.PdfDocument()
        val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, 1).create())
        val c = page.canvas
        val p = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f; color = 0xFF222222.toInt() }
        val bold = android.text.TextPaint(p).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD; textSize = 22f }
        c.drawText("Garden jobs", 48f, 80f, bold)
        val words = "The beds by the fence need weeding before the end of the month, and the tomatoes want tying in as soon as they reach the second cane. Water in the evening when it is dry."
        val layout = android.text.StaticLayout.Builder.obtain(words, 0, words.length, p, 499).build()
        c.save(); c.translate(48f, 110f); layout.draw(c); c.restore()
        var y = 110f + layout.height + 36f
        for (t in listOf("Weed the beds", "Tie in the tomatoes", "Sharpen the shears")) { c.drawText("\u2022 $t", 48f, y, p); y += 22f }
        val bmp = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 240f, 160f, 0xFF6FB36F.toInt(), 0xFF2E6B8F.toInt(), Shader.TileMode.CLAMP) })
        c.drawBitmap(bmp, 48f, y + 10f, null)
        c.drawText("Last year's beans.", 48f, y + 200f, p)
        doc.finishPage(page)
        val f = File(a.cacheDir, "Garden jobs.pdf")
        f.outputStream().use { doc.writeTo(it) }
        doc.close()
        return f
    }

    private fun open(a: MainActivity, title: String, after: (NoteScreen) -> Unit = {}) {
        val b = board(a)
        b.postDelayed({
            b.open(note(title))
            b.postDelayed({ (a.top() as? NoteScreen)?.let(after) }, 900)
        }, 700)
    }

    private fun go(a: MainActivity, shot: String) {
        val p = NotesApp.prefs(a)
        p.columns = if (shot == "board_one") 1 else 2
        p.boardFilter = ""
        p.boardSort = Sort.EDITED
        p.compact = shot == "board_compact"
        // Colours from a made-up wallpaper (a blue sea) for "wall" only; Bloom's for the rest.
        val wall = shot == "wall" || shot == "wall_look"
        p.wallColors = wall
        if (wall) p.wallPhotoColors = intArrayOf(0xFF4F8FD6.toInt(), 0xFF5CC8B4.toInt(), 0xFFE9A35B.toInt(), 0xFFB9C96A.toInt(), 0xFFD9584A.toInt())
        Retro.applyRing(if (wall) p.wallPhotoColors else null)
        // The smoothness meter only for its own shot.
        Smoothness.set(a, shot == "smoothness")
        // Backups on, to a made-up folder, the last one failed: for the backup shots only.
        val backupShot = shot.startsWith("backup_")
        Backup.demoFolder = if (backupShot) "Syncthing" else null
        if (backupShot) {
            p.backupFolder = "content://com.android.externalstorage.documents/tree/primary%3ASyncthing"
            p.backupProblem = BackupStatus.WRITE
            p.backupTried = System.currentTimeMillis() - 3 * 3600_000L
            p.lastBackup = System.currentTimeMillis() - 4 * 86_400_000L
            p.backupNagged = 0L
        } else if (p.backupFolder?.contains("Syncthing") == true) { p.backupFolder = null; p.backupProblem = "" }
        // One note locked, for "locked" only.
        for (n in Store.all()) {
            val lock = shot == "locked" && n.title == "Q3 review"
            if (n.locked != lock) { n.locked = lock; Store.put(a, n, touch = false) }
        }
        // Sharing, recording, reminders and the + ring's new bubbles (see CaptureShots).
        if (CaptureShots.go(a, shot)) return
        when (shot) {
            "board", "board_one", "board_compact", "locked" -> board(a)
            "select" -> { val b = board(a); b.postDelayed({ b.demoSelect(2) }, 700) }
            "search" -> { val b = board(a); b.postDelayed({ b.demoSearch("tomato") }, 700) }
            // The line each note was found on, the words lit; then one opened on them, Find in note ready.
            "search_lit" -> { val b = board(a); b.postDelayed({ b.demoSearch("river walk") }, 700) }
            "pile", "pile_swipe" -> {
                board(a)
                // A few loose notes made old, so the pile has something in it.
                val old = System.currentTimeMillis() - 60L * 24 * 3600_000L
                for (n in Store.all().filter { it.labels.isEmpty() && !it.pinned && !it.archived && !it.inTrash && !it.locked && it.remindAt == 0L }.take(5)) {
                    n.edited = old; Store.put(a, n, touch = false)
                }
                val p = PileScreen(a)
                a.push(p)
                if (shot == "pile_swipe") p.postDelayed({ p.demoDrag() }, 900)
            }
            "capsule" -> {
                val b = board(a)
                val n = note("Weekend away")
                Capsule.seal(a, n, Capsule.choices()[2].second)
                b.postDelayed({ b.open(n) }, 900)
            }
            "capsule_pick" -> open(a, "Sunday plan") { it.demoCapsule() }
            "shade_pin" -> { board(a); Shade.pin(a, note("Groceries"), true); Shade.pin(a, note("Sunday plan"), true) }
            "answer_sum" -> { val b = board(a); b.postDelayed({ b.demoSearch("18% tip on 54.30") }, 700) }
            "answer_convert" -> { val b = board(a); b.postDelayed({ b.demoSearch("100 f to c") }, 700) }
            "answer_date" -> { val b = board(a); b.postDelayed({ b.demoSearch("days until christmas") }, 700) }
            "answer_clock" -> { val b = board(a); b.postDelayed({ b.demoSearch("time in tokyo") }, 700) }
            "answer_web" -> { val b = board(a); b.postDelayed({ b.demoSearch("pottery classes") }, 700) }
            "search_pills" -> { val b = board(a); b.postDelayed({ b.demoPills() }, 700) }
            "ring_recent" -> {
                val p2 = NotesApp.prefs(a)
                for (t in listOf("Book list", "Weekend away", "Groceries", "Q3 review", "Sunday plan")) p2.noteOpened(note(t).id)
                val b = board(a); b.postDelayed({ b.demoRecentRing() }, 700)
            }
            "links_place" -> { linkNotes(a); val b = board(a); b.postDelayed({ b.demoPlace("links") }, 500) }
            "note_link_typing" -> open(a, "Sunday plan") { it.demoLinkTyping() }
            // The cursor on a link to a note: the pill offers to open it.
            "note_link" -> open(a, "Sunday plan") { it.demoLinkTyping("\nShopping first: [[Groceries]]") }
            "list_smart" -> open(a, "Groceries") { it.demoItemLink() }
            "note_formats" -> open(a, "Sunday plan") { it.demoFormats() }
            "note_sizes" -> open(a, "Sunday plan") { it.demoSizes() }
            // A long note with headings (a copy, never kept), and the list of them to jump to.
            "jump_to" -> {
                val b = board(a)
                val n = note("Weekend away").copy(newId = true).apply {
                    blocks.add(0, Block.styled(Block.H1, "Getting there"))
                    blocks.add(2, Block.styled(Block.H2, "What to pack"))
                    blocks.add(Block.styled(Block.H1, "At the cabin"))
                    blocks.add(Block.text("Dinner at 7, then a film by the fire."))
                }
                b.postDelayed({ val s = NoteScreen(a, n); a.push(s); s.postDelayed({ s.demoJump() }, 900) }, 700)
            }
            "search_open_note" -> { val b = board(a); b.postDelayed({ b.demoSearch("river"); b.postDelayed({ b.firstCard()?.let { b.open(it.note) } }, 600) }, 700) }
            "plus" -> { val b = board(a); b.postDelayed({ b.demoPlus() }, 700) }
            "places" -> { val b = board(a); b.postDelayed({ b.demoPlaces() }, 700) }
            "labels_colour" -> { val b = board(a); b.postDelayed({ b.demoLabels() }, 700) }
            "merge" -> { val b = board(a); b.postDelayed({ b.demoMerge() }, 700) }
            "card_menu" -> { val b = board(a); b.postDelayed({ b.demoCardMenu() }, 700) }
            "drag_card" -> { val b = board(a); b.postDelayed({ b.demoDrag() }, 700) }
            "board_sort" -> { val b = board(a); b.postDelayed({ b.demoSort() }, 700) }
            "ring_places" -> { val b = board(a); b.postDelayed({ b.demoPlaceRing() }, 700) }
            "archive" -> { val b = board(a); b.postDelayed({ b.demoPlace("archive") }, 500) }
            "trash" -> { val b = board(a); b.postDelayed({ b.demoPlace("trash") }, 500) }
            "reminders" -> { val b = board(a); b.postDelayed({ b.demoPlace("reminders") }, 500) }
            "quick_reminder" -> { val b = board(a); b.postDelayed({ b.newReminder() }, 600) }
            "reminder_edit" -> { val b = board(a); b.postDelayed({ Store.all().firstOrNull { it.title == "Take vitamins" }?.let { b.editReminder(it) } }, 600) }
            "places_smart" -> { val b = board(a); b.postDelayed({ b.demoPlace("photos") }, 500) }
            "label" -> { val b = board(a); b.postDelayed({ b.demoPlace("label:Home") }, 500) }
            "note" -> open(a, "Sunday plan")
            "note_format" -> open(a, "Sunday plan") { it.demoSelect() }
            "list_rows" -> open(a, "Groceries") { it.demoRows() }
            "clean_words" -> open(a, "Sunday plan") { it.demoCleanWords(false) }
            "clean_words_done" -> open(a, "Sunday plan") { it.demoCleanWords(true) }
            "list" -> open(a, "Groceries")
            "photo" -> open(a, "Coast walk")
            "voice" -> open(a, "Song idea")
            "recording" -> open(a, "Song idea") { it.demoRecord() }
            "reminder" -> open(a, "Dentist") { it.demoReminder() }
            "colour" -> open(a, "Sunday plan") { it.demoColour() }
            "more" -> open(a, "Sunday plan") { it.demoMore() }
            "add" -> open(a, "Sunday plan")
            // A note's Send: as words, as a PDF, with its voice notes.
            "send" -> open(a, "Song idea") { it.demoSend() }
            "new" -> { val b = board(a); b.postDelayed({ b.newNote("text") }, 700) }
            "new_colour" -> { Prefs(a).colourful = true; val b = board(a); b.postDelayed({ b.newNote("text") }, 700) }
            "image" -> open(a, "Coast walk") { n -> a.push(ImageScreen(a, n.note, n.note.images.first(), false)) }
            "settings" -> { board(a); a.push(SettingsScreen(a)) }
            "settings_updates" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.UPDATES)) }
            "settings_look" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.LOOK)) }
            "settings_backup" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.BACKUP)) }
            "settings_search" -> { board(a); val s = SettingsScreen(a); a.push(s); s.postDelayed({ s.demoSearch("colour") }, 600) }
            "search_open" -> { val b = board(a); b.postDelayed({ b.demoSearchOpen() }, 700) }
            "wall" -> board(a)
            "wall_look" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.LOOK)) }
            "typing" -> open(a, "Sunday plan") { it.demoType() }
            "smart" -> open(a, "Sunday plan") { it.demoSmart() }
            "note_answer" -> open(a, "Sunday plan") { it.demoAnswer() }
            "suggest" -> open(a, "Groceries") { it.demoSuggest() }
            "sum" -> open(a, "Weekend away") { it.demoSum() }
            "find" -> open(a, "Sunday plan") { it.demoFind("the") }
            "mixed" -> open(a, "Weekend away")
            "pick" -> open(a, "Coast walk") { it.demoPick() }
            // The page: a photo on the right with the words beside it; a video framed beside words; Crop straight to cropping; a line far down.
            "page_side" -> open(a, "Coast walk") { it.demoSide() }
            "page_video" -> open(a, "Sunday plan") { it.demoVideo() }
            "crop_straight" -> open(a, "Coast walk") { it.demoCropStraight() }
            "tap_below" -> open(a, "Sunday plan") { it.demoTapBelow() }
            "photo_add" -> open(a, "Coast walk") { it.demoAddPhoto() }
            "list_first" -> open(a, "Sunday plan") { it.demoListFirst() }
            "tap_off" -> open(a, "Coast walk") { it.demoTapOff() }
            "photo_top" -> open(a, "Sunday plan") { it.demoAddPhotoTop() }
            "draw" -> open(a, "Weekend away") { it.demoDraw() }
            "pick_drawing" -> open(a, "Weekend away") { it.demoPickDrawing() }
            "gif_trim" -> open(a, "Little wave") { n -> val i = ImageScreen(a, n.note, n.note.images.first(), false); a.push(i); i.postDelayed({ i.demoTrim() }, 900) }
            "video_gif" -> open(a, "Coast walk") {
                // A short made-up clip (debug builds only), copied out of the app's assets.
                val f = File(a.cacheDir, "demo-video.mp4")
                if (!f.exists()) a.assets.open("demo-video.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
                val v = VideoGifScreen(a, android.net.Uri.fromFile(f)) {}
                a.push(v)
                v.demoRange()
            }
            // A photo opened from its canvas (grown out of its place there, as glass over the note).
            "photo_zoom" -> open(a, "Coast walk") { n -> n.open(n.note.images.first()) }
            // A voice note written out, one word lit as if it were playing.
            "transcript" -> open(a, "Song idea") { n -> lit(n) }
            "crop" -> open(a, "Coast walk") { n -> val i = ImageScreen(a, n.note, n.note.images.first(), false); a.push(i); i.postDelayed({ i.demoEdit() }, 900) }
            // Opening Notes after the backups stopped: the pill says so.
            "backup_stopped" -> { val b = board(a); b.postDelayed({ p.backupNagged = 0L; Backup.nag(a) }, 700) }
            // Settings › Backups: how the last one went (and, below, the backup password).
            "backup_page" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.BACKUP)) }
            // Settings › Import: Google Keep, and Markdown or text files.
            "import_page" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.IMPORT, "markdown")) }
            "import_pdf" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.IMPORT, "pdf")) }
            // A PDF made the way Samsung Notes makes them (a made-up note), and one drawn by Android's own PDF writer.
            "pdf_samsung" -> pdfIn(a) {
                val f = File(a.cacheDir, "Weekend_in_the_hills_240823_221716.pdf")
                a.assets.open(f.name).use { i -> f.outputStream().use { i.copyTo(it) } }
                f
            }
            "pdf_android" -> pdfIn(a) { androidPdf(a) }
            "pdf_progress" -> board(a).postDelayed({ a.undo.progress("Reading 12 of 50…", 0.24f) }, 600)
            "clean_up" -> board(a).let { b -> b.postDelayed({ b.demoCleanUp() }, 600) }
            // Settings › Storage: room taken, the biggest notes, clearing old history.
            "storage" -> { board(a); a.push(SettingsScreen(a)); a.push(SettingsPageScreen(a, SettingsPage.STORAGE)) }
            "pill" -> { val b = board(a); b.postDelayed({ a.undo.show("Archived") {} }, 700) }
            "quick" -> a.push(NoteScreen.fresh(a, "text"))
            "export_pdf" -> {
                board(a)
                // Weekend away's words, list and drawing, with Coast walk's photos above them.
                val n = note("Weekend away").copy()
                val coast = note("Coast walk")
                n.attachments.addAll(coast.attachments)
                coast.blocks.firstOrNull { it.kind == Block.CANVAS }?.let { n.blocks.add(1, it.copy()) }
                n.blocks.add(0, Block.styled(Block.H1, "Getting there"))
                n.blocks.add(4, Block.styled(Block.QUOTE, "Leave the laptop at home."))
                n.blocks.add(5, Block.rule())
                pdfPage(a, n)
            }
            // The shade, opened by the script: a list to tick, a plain note and a locked one.
            "notify" -> {
                board(a)
                Reminders.notify(a, note("Dentist"))
                Reminders.notify(a, Note(title = "Bank details", body = "Never shown", locked = true))
                Reminders.notify(a, note("Groceries"))
            }
            "smoothness" -> {
                val b = board(a)
                b.postDelayed({ b.open(note("Sunday plan")) }, 600)
                b.postDelayed({ if (a.top() is NoteScreen) a.pop() }, 1600)
            }
            "history" -> { seedHistory(); open(a, "Sunday plan") { n -> HistorySheet(a, n.note) { }.show(n).demoBack(2) } }
            // For measuring smoothness: a note grown out of its card and shrunk back, 3 times.
            "motion_open" -> {
                val b = board(a)
                for (k in 0 until 3) {
                    b.postDelayed({ b.open(note("Sunday plan")) }, 900L + k * 2400L)
                    b.postDelayed({ if (a.top() is NoteScreen) a.pop() }, 2100L + k * 2400L)
                }
            }
        }
    }

    /** Two archived notes with web addresses in them, for Links (added only for the shots that need them). */
    private fun linkNotes(a: MainActivity) {
        if (Store.all().any { it.title == "Cabin booking" }) return
        val now = System.currentTimeMillis()
        Store.put(a, Note(title = "Cabin booking", archived = true, body = "Booked through pinecabins.com/stay/42, check in from 3pm.\nMap: maps.example.org/cabin").also { it.edited = now - 3600_000L }, touch = false)
        Store.put(a, Note(title = "Reading", archived = true, isList = true).also {
            it.blocks = arrayListOf(Block.list(listOf(Item(text = "https://www.theatlantic.com/long-read"), Item(text = "Slow food at slowfood.org"))))
            it.edited = now - 7200_000L
        }, touch = false)
    }

    /** The first voice note's words, the 7th lit. */
    private fun lit(v: android.view.View) {
        if (v is SaidView) { v.demoLit = 6; return }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) lit(v.getChildAt(i))
    }

    // ---- Made-up notes ----

    /** A note's PDF, its first page drawn on the screen as it would print. */
    private fun pdfPage(a: MainActivity, n: Note) {
        val copy = n.copy()
        Thread {
            val f = File(a.cacheDir, "export.pdf")
            val bmp = try {
                f.outputStream().use { Export.pdf(a, copy, it) }
                android.graphics.pdf.PdfRenderer(android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
                    r.openPage(0).use { pg ->
                        val w = a.resources.displayMetrics.widthPixels
                        val b = Bitmap.createBitmap(w, w * pg.height / pg.width, Bitmap.Config.ARGB_8888)
                        b.eraseColor(android.graphics.Color.WHITE)
                        pg.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        b
                    }
                }
            } catch (e: Exception) { null }
            a.runOnUiThread {
                val s = object : Screen(a) {}
                val v = android.widget.ImageView(a)
                v.setImageBitmap(bmp)
                v.scaleType = android.widget.ImageView.ScaleType.FIT_START
                s.addView(v, android.widget.FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
                a.push(s)
            }
        }.start()
    }

    private var historySeeded = false

    /** "Sunday plan" as it was yesterday morning and earlier today, for its history. */
    private fun seedHistory() {
        if (historySeeded) return
        historySeeded = true
        val n = note("Sunday plan")
        val now = System.currentTimeMillis()
        val day = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -1); set(java.util.Calendar.HOUR_OF_DAY, 9); set(java.util.Calendar.MINUTE, 12) }.timeInMillis
        Store.rememberVersion(n.copy().apply { title = "Sunday"; blocks = arrayListOf(Block.text("Farmers market at 9")) }, day)
        Store.rememberVersion(n.copy().apply {
            blocks = arrayListOf(Block.text("Farmers market at 9, then the long walk along the river."),
                Block.list(listOf(Item(text = "Call Mum"), Item(text = "Book the table", checked = true))))
        }, now - 3 * 3600_000L)
        Store.rememberVersion(n.copy().apply { blocks[0].text = blocks[0].text.replace("7 people", "6 people") }, now - 40 * 60_000L)
    }

    private var seeded = false

    private fun seed(a: MainActivity) {
        if (seeded || Store.all().any { it.title == "Groceries" }) { seeded = true; return }
        seeded = true
        val now = System.currentTimeMillis()
        val h = 3600_000L
        for (l in listOf("Home", "Work", "Ideas", "Travel")) Store.addLabel(l)
        Store.setLabelColor("Home", 3)
        Store.setLabelColor("Travel", 5)
        Store.setLabelColor("Ideas", 7)
        fun add(n: Note, ago: Long) { n.tidyPics(); n.created = now - ago - h; n.edited = now - ago; Store.put(a, n, touch = false) }

        add(Note(title = "Groceries", isList = true, color = 4, pinned = true, labels = mutableListOf("Home")).apply {
            blocks = arrayListOf(Block.list(listOf(Item(text = "Tomatoes"), Item(text = "Sourdough"), Item(text = "Oat milk"), Item(text = "Basil", indent = 1),
                Item(text = "Coffee beans"), Item(text = "Lemons", checked = true), Item(text = "Eggs", checked = true))))
        }, 2 * h)
        add(Note(title = "Sunday plan", color = 2, pinned = true, body = "Farmers market at 9, then the long walk along the river.\n\nCall Mum about the birthday dinner. Book the table for 7 people.").apply {
            blocks[0].spans = mutableListOf(Span(0, 14, Span.BOLD), Span(77, 92, Span.UNDERLINE))
        }, 5 * h)
        add(Note(title = "Coast walk", labels = mutableListOf("Travel"), body = "Start at the lighthouse, 14 km, bring water.").apply {
            attachments.add(picture(a, 0))
            attachments.add(picture(a, 1))
        }, 26 * h)
        add(Note(title = "Song idea", color = 1, labels = mutableListOf("Ideas"), body = "Slow verse, chorus lifts on the 4th bar").apply {
            val said = "Slow verse, then the chorus lifts on the 4th bar. Keep the guitar quiet until the second line comes in."
            attachments.add(Attachment(kind = Attachment.AUDIO, file = "demo.m4a", ms = 14_000, wave = FloatArray(40) { k -> (0.25f + 0.7f * kotlin.math.abs(kotlin.math.sin(k * 0.45f))) },
                transcript = said, words = Speech.spread(Speech.words(said), 600, 13_200)))
        }, 30 * h)
        add(Note(title = "Dentist", remindAt = now + 26 * h, body = "Bring the insurance card"), 50 * h)
        // Reminders made as reminders: every morning, the bins every week, and one that has gone off.
        add(Note(title = "Take vitamins").apply { isReminder = true; QuickReminder.put(this, QuickReminder.DAILY, QuickReminder.firstRepeat(QuickReminder.DAILY, 8 * 60, now)) }, 52 * h)
        add(Note(title = "Bins out").apply { isReminder = true; QuickReminder.put(this, QuickReminder.WEEKLY, QuickReminder.firstRepeat(QuickReminder.WEEKLY, 21 * 60, now)) }, 54 * h)
        add(Note(title = "Water the plants", remindAt = now - h).apply { isReminder = true }, 56 * h)
        add(Note(title = "", body = "The best ideas arrive while walking. Keep a pen."), 70 * h)
        add(Note(title = "Tomato sauce", color = 9, labels = mutableListOf("Home"), body = "Olive oil, 2 cloves garlic, a tin of tomatoes, salt. 25 minutes, low heat. Basil at the end."), 90 * h)
        add(Note(title = "Book list", isList = true, color = 6, labels = mutableListOf("Ideas")).apply {
            blocks = arrayListOf(Block.list(listOf(Item(text = "The Overstory"), Item(text = "Piranesi", checked = true), Item(text = "A Psalm for the Wild-Built"))))
        }, 120 * h)
        // Words, a list and more words in one note, and a little drawing.
        add(Note(title = "Weekend away", color = 5, labels = mutableListOf("Travel")).apply {
            blocks = arrayListOf(
                Block.text("Train at 8:40 from platform 3. Pack light."),
                Block.list(listOf(Item(text = "Boots"), Item(text = "Rain jacket"), Item(text = "Charger", checked = true))),
                Block.text("Cabin key is under the blue pot."),
                Block.canvas(0.4f).apply {
                    val pts = FloatArray(60) { i -> if (i % 2 == 0) 0.1f + (i / 2) * 0.028f else 0.2f + 0.08f * kotlin.math.sin((i / 2) * 0.4f) }
                    drawings.add(Drawing(strokes = mutableListOf(
                        Stroke(0xFF5FA8D3.toInt(), Ink.PENS[2].width, Stroke.MARKER, pts),
                        Stroke(Retro.INK, Ink.PENS[1].width, Stroke.PEN, floatArrayOf(0.7f, 0.1f, 0.75f, 0.05f, 0.82f, 0.08f, 0.86f, 0.16f, 0.8f, 0.24f, 0.72f, 0.2f, 0.7f, 0.1f)))))
                    drawings.add(Drawing(x = 0.08f, y = 0.27f, strokes = mutableListOf(Stroke(Retro.MUSTARD, Ink.PENS[1].width, Stroke.PEN, Shapes.oval(0.1f, 0.05f, 0.09f, 0.04f)))))
                    captions.add(Caption(x = 0.25f, y = 0.29f, color = Retro.MUSTARD, text = "The cabin"))
                },
            )
        }, 10 * h)
        add(Note(title = "Little wave", labels = mutableListOf("Travel")).apply { attachments.add(gif(a)) }, 180 * h)
        add(Note(title = "Q3 review", color = 12, labels = mutableListOf("Work"), body = "Launch went well. Next: fewer meetings, more shipping."), 150 * h)
        add(Note(title = "Wifi at the cabin", archived = true, body = "Network: pine-cabin"), 400 * h)
        add(Note(title = "Old shopping list", trashed = now - 30 * h, body = "Batteries, tape"), 500 * h)
    }

    /** A made-up GIF, written by Notes' own writer: a sun bobbing over the sea, 16 frames. */
    private fun gif(a: MainActivity): Attachment {
        val w = 240; val hh = 160
        val b = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val px = IntArray(w * hh)
        val name = "demo-wave.gif"
        Media.file(a, name).outputStream().buffered().use { out ->
            val g = Gif.Writer(out, w, hh)
            for (k in 0 until 16) {
                p.shader = LinearGradient(0f, 0f, 0f, hh * 0.6f, 0xFF2B3A55.toInt(), 0xFFE2702F.toInt(), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w.toFloat(), hh * 0.6f, p)
                p.shader = null
                p.color = 0xFFF3D27A.toInt()
                c.drawCircle(w * (0.2f + 0.04f * k), hh * (0.45f - 0.1f * kotlin.math.sin(k * 0.4f)), 16f, p)
                p.color = 0xFF1A2E3A.toInt()
                c.drawRect(0f, hh * 0.6f, w.toFloat(), hh.toFloat(), p)
                p.color = 0xFF3E9E94.toInt()
                for (x in 0 until w step 24) c.drawCircle(x + (k * 3f) % 24f, hh * 0.62f, 7f, p)
                b.getPixels(px, 0, w, 0, 0, w, hh)
                g.add(px, 90)
            }
            g.finish()
        }
        return Attachment(kind = Attachment.IMAGE, file = name, w = w, h = hh)
    }

    /** A made-up photo: warm bands of sky and sea. */
    private fun picture(a: MainActivity, k: Int): Attachment {
        val w = 1200; val hh = if (k == 0) 900 else 1200
        val b = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val sky = if (k == 0) intArrayOf(0xFF2B3A55.toInt(), 0xFFE2702F.toInt(), 0xFFE8B53A.toInt()) else intArrayOf(0xFF1E3B3A.toInt(), 0xFF3E9E94.toInt(), 0xFFE0C9A6.toInt())
        p.shader = LinearGradient(0f, 0f, 0f, hh * 0.62f, sky, null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), hh * 0.62f, p)
        p.shader = null
        p.color = 0xFFF3D27A.toInt()
        c.drawCircle(w * 0.68f, hh * 0.5f, hh * 0.09f, p)
        p.shader = LinearGradient(0f, hh * 0.62f, 0f, hh.toFloat(), 0xFF1A2E3A.toInt(), 0xFF0D1418.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, hh * 0.62f, w.toFloat(), hh.toFloat(), p)
        val f = File(a.cacheDir, "demo$k.png")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Media.readImage(a, ImageDecoder.createSource(f))
    }
}
