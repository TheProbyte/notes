package com.theprobyte.notes

import android.view.View
import android.view.ViewGroup
import java.util.Calendar

/**
 * Debug builds only: screenshots of sharing into a note, the recording's notification, reminders
 * (Overdue, Today and Later; the month; weekdays) and the + ring's Today and templates. Their own
 * made-up notes are added the first time one of these is taken.
 */
object CaptureShots {
    private fun board(a: MainActivity): BoardScreen {
        a.hideKeyboard()
        a.undo.dismiss()
        val b = BoardScreen(a)
        a.replaceAll(b)
        return b
    }

    private fun note(title: String) = Store.all().first { it.title == title }

    private fun open(a: MainActivity, title: String, after: (NoteScreen) -> Unit = {}) {
        val b = board(a)
        b.postDelayed({
            b.open(note(title))
            b.postDelayed({ (a.top() as? NoteScreen)?.let(after) }, 900)
        }, 700)
    }

    private fun <T : View> find(v: View, type: Class<T>): T? {
        if (type.isInstance(v)) return type.cast(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), type)?.let { return it }
        return null
    }

    private var seeded = false

    private fun seed(a: MainActivity) {
        if (seeded || Store.all().any { it.title == "Call the plumber" }) { seeded = true; return }
        seeded = true
        val now = System.currentTimeMillis()
        val h = 3600_000L
        fun add(n: Note, ago: Long) { n.created = now - ago - h; n.edited = now - ago; Store.put(a, n, touch = false) }
        // Overdue (gone off two hours ago), later today, and a weekday one.
        add(Note(title = "Call the plumber", remindAt = now - 2 * h, body = "The tap in the kitchen"), 40 * h)
        val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 30); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        add(Note(title = "Pick up the parcel", remindAt = maxOf(today, now + 10 * 60_000L), body = "Post office, before it closes"), 60 * h)
        val mon = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, ((Calendar.MONDAY - get(Calendar.DAY_OF_WEEK) + 7) % 7).let { if (it == 0) 7 else it })
            set(Calendar.HOUR_OF_DAY, 7); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        add(Note(title = "Gym", isList = true, remindAt = mon, repeat = Repeat.WEEKLY).apply {
            repeatDays = 1 or 4 or 16
            untick = true
            blocks = arrayListOf(Block.list(listOf(Item(text = "Water bottle", checked = true), Item(text = "Towel"), Item(text = "Shoes"))))
        }, 80 * h)
        // Two templates.
        add(Note(title = "Packing list", isList = true, labels = mutableListOf(Templates.LABEL)).apply {
            blocks = arrayListOf(Block.list(listOf(Item(text = "Passport", checked = true), Item(text = "Chargers"), Item(text = "Toothbrush"))))
        }, 300 * h)
        add(Note(title = "Meeting notes", labels = mutableListOf(Templates.LABEL, "Work")).apply {
            blocks = arrayListOf(Block.styled(Block.H2, "Who"), Block.text(""), Block.styled(Block.H2, "Decided"), Block.list(listOf(Item(text = ""))))
        }, 320 * h)
    }

    /** Reminders in 40 minutes, 5 hours and 13 hours, for the day's arc behind Reminders. */
    private fun seedArc(a: MainActivity) {
        val now = System.currentTimeMillis()
        val h = 3600_000L
        val want = listOf("Water the plants" to 40 * 60_000L, "Call mum" to 5 * h, "Bins out" to 13 * h)
        for ((title, ahead) in want) {
            val n = Store.all().firstOrNull { it.title == title } ?: Note(title = title).also { it.isReminder = true; it.created = now - 30 * h }
            n.remindAt = now + ahead
            n.edited = now - 20 * h
            Store.put(a, n, touch = false)
        }
    }

    /** True if [shot] is one of these. */
    fun go(a: MainActivity, shot: String): Boolean {
        when (shot) {
            // The light behind the board with no coloured notes on it: the hour's own, here late evening.
            "board_plain" -> { val b = board(a); b.postDelayed({ b.demoLight(22f, true) }, 700); return true }
            // The day's arc behind Reminders: the sun at now, what's due along it, one under an hour away; and at night.
            "reminders_arc", "reminders_arc_night" -> {
                seed(a); seedArc(a)
                val b = board(a)
                b.postDelayed({ b.demoPlace("reminders"); b.demoLight(if (shot == "reminders_arc") 10.5f else 22.5f, false) }, 500)
                return true
            }
            // Rings behind a note from the stop button while it records, and from a voice note while it plays.
            "voice_rings" -> { open(a, "Song idea") { it.demoRecord(); it.postDelayed({ it.demoRings(0.75f, false) }, 400) }; return true }
            "voice_playing" -> { open(a, "Song idea") { it.demoRings(0.6f, true) }; return true }
        }
        when (shot) {
            "put_in", "recording_notify", "reminders_due", "overdue_note", "month_grid", "repeat_days", "plus_today", "plus_templates", "templates" -> seed(a)
            else -> return false
        }
        when (shot) {
            // A link shared in as a new note, and the sheet to put it into one you have.
            "put_in" -> {
                val b = board(a)
                val n = Note(title = "A good long read", body = "https://example.com/the-slow-garden")
                Store.put(a, n)
                b.postDelayed({
                    b.open(n)
                    b.postDelayed({ PutIn.open(a, n.id) }, 900)
                }, 700)
            }
            // The shade's recording notification, 42 seconds in (the script pulls the shade down); it goes by itself after 15 seconds.
            "recording_notify" -> {
                board(a)
                try {
                    a.getSystemService(android.app.NotificationManager::class.java)
                        ?.notify(RecordService.ID, android.app.Notification.Builder.recoverBuilder(a, RecordService.build(a, note("Song idea"), 42_000L, false))
                            .setTimeoutAfter(15_000L).build())
                } catch (e: SecurityException) { }
            }
            "reminders_due" -> { val b = board(a); b.postDelayed({ b.demoPlace("reminders") }, 500) }
            "overdue_note" -> open(a, "Call the plumber")
            // The reminder sheet turned to next month, a day in its third week chosen.
            "month_grid" -> open(a, "Dentist") { n ->
                n.demoReminder()
                n.postDelayed({ find(a.window.decorView, Sheets.MonthGrid::class.java)?.demoNext() }, 700)
            }
            // A list that repeats on Mon, Wed and Fri, its sheet open (weekdays, and Untick the list each time).
            "repeat_days" -> open(a, "Gym") { n ->
                n.demoReminder()
                n.postDelayed({ find(a.window.decorView, android.widget.ScrollView::class.java)?.let { s -> s.scrollTo(0, s.getChildAt(0).height) } }, 700)
            }
            "plus_today" -> { val b = board(a); b.postDelayed({ b.demoPlus(5) }, 700) }
            "plus_templates" -> { val b = board(a); b.postDelayed({ b.demoPlus(6) }, 700) }
            "templates" -> { val b = board(a); b.postDelayed({ b.demoTemplates() }, 700) }
        }
        return true
    }
}
