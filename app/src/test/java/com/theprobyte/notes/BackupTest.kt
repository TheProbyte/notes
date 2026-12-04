package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Backups: noticing when they stop, and what's written and read back. */
class BackupTest {
    private val day = 24 * 3600_000L
    private val now = 1_800_000_000_000L

    @Test fun aFailedBackupIsAStoppedOne() {
        assertTrue(BackupStatus.stopped(true, now - day, 0L, BackupStatus.WRITE, now, now))
        assertFalse(BackupStatus.stopped(false, 0L, 0L, BackupStatus.WRITE, now, now))
    }

    @Test fun threeDaysWithoutABackupIsStoppedOnlyIfNotesChanged() {
        assertTrue(BackupStatus.stopped(true, now - 4 * day, 0L, "", now - day, now))
        // Nothing changed since the last one: there was nothing to back up.
        assertFalse(BackupStatus.stopped(true, now - 4 * day, 0L, "", now - 5 * day, now))
        assertFalse(BackupStatus.stopped(true, now - 2 * day, 0L, "", now, now))
        // Never worked, the folder picked 4 days ago.
        assertTrue(BackupStatus.stopped(true, 0L, now - 4 * day, "", now, now))
        assertFalse(BackupStatus.stopped(true, 0L, now - day, "", now, now))
    }

    @Test fun thePillComesAtMostOnceADay() {
        assertTrue(BackupStatus.nagDue(0L, now))
        assertFalse(BackupStatus.nagDue(now - 3600_000L, now))
        assertTrue(BackupStatus.nagDue(now - day, now))
    }

    @Test fun problemsAreSaidPlainly() {
        assertEquals(BackupStatus.FOLDER, BackupStatus.of(SecurityException("no permission")))
        assertEquals(BackupStatus.FOLDER, BackupStatus.of(java.io.FileNotFoundException("gone")))
        assertEquals(BackupStatus.FULL, BackupStatus.of(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals(BackupStatus.WRITE, BackupStatus.of(java.io.IOException("broken pipe")))
        assertEquals("Couldn't write to the folder. Pick it again", BackupStatus.words(BackupStatus.WRITE))
    }

    @Test fun mediaNoBackupNeedsFor30DaysIsSwept() {
        val seen = mapOf("old.jpg" to now - 31 * day, "recent.jpg" to now - 10 * day, "used.jpg" to now - 40 * day)
        val (keep, gone) = MediaSweep.plan(seen, listOf("old.jpg", "recent.jpg", "used.jpg", "new.jpg", "half.jpg.part"), setOf("used.jpg"), now)
        assertEquals(setOf("old.jpg", "half.jpg.part"), gone)
        assertEquals(now, keep["used.jpg"])
        assertEquals(now - 10 * day, keep["recent.jpg"])
        // First seen today: counted from today.
        assertEquals(now, keep["new.jpg"])
    }

    @Test fun aDailyBackupHoldsTheWordsAndSaysWhereThePhotosAre() {
        val n = Note(title = "Coast", body = "Bring water", labels = mutableListOf("Travel"))
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "a.jpg", w = 10, h = 10))
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "b.m4a", ms = 1000))
        n.tidyPics()
        val root = BackupFormat.root(listOf(n), listOf("Travel"), mapOf("Travel" to 5), BackupFormat.MEDIA_IN_FOLDER)
        val back = BackupFormat.parse(org.json.JSONObject(root.toString()))
        assertEquals(BackupFormat.MEDIA_IN_FOLDER, back.media)
        assertEquals("Bring water", back.notes[0].text)
        assertEquals(5, back.colors["Travel"])
        assertEquals(listOf("a.jpg", "b.m4a"), BackupFormat.files(back.notes).toList())
    }

    @Test fun anOldAllInOneBackupStillReads() {
        val old = """{"app":"notes","version":1,"labels":["Home"],"labelColors":{"Home":3},
            "notes":[{"id":"n1","title":"Old","body":"plain words","created":1,"edited":2}, {"broken":true}]}"""
        val back = BackupFormat.parse(org.json.JSONObject(old))
        assertEquals(BackupFormat.MEDIA_IN_ZIP, back.media)
        assertEquals(1, back.notes.size)
        assertEquals("plain words", back.notes[0].text)
        assertEquals(listOf("Home"), back.labels)
    }

    @Test fun onlyPlainFileNamesAreWritten() {
        assertTrue(BackupFormat.safeName("a1b2.jpg"))
        assertFalse(BackupFormat.safeName("../x.jpg"))
        assertFalse(BackupFormat.safeName(".hidden"))
        assertFalse(BackupFormat.safeName("a/b.jpg"))
    }

    @Test fun settingsTravelButThisPhonesBackupFolderStays() {
        val all = mapOf("pureBlack" to true, "appFont" to 2, "boardSort" to 1, "compact" to true, "snoozeMinutes" to 30L, "scale" to 1.5f,
            "wallPhoto" to "ff4f8fd6,ff5cc8b4", "backupFolder" to "content://x", "lastBackup" to 5L, "backupProblem" to "write",
            "lastUpdateCheck" to 9L, "boardFilter" to "label:Home")
        val packed = org.json.JSONObject(SettingsCarry.pack(all).toString())
        val back = SettingsCarry.unpack(packed)
        assertEquals(true, back["pureBlack"])
        assertEquals(2, back["appFont"])
        assertEquals(30L, back["snoozeMinutes"])
        assertEquals(1.5f, back["scale"] as Float, 0.001f)
        assertEquals("ff4f8fd6,ff5cc8b4", back["wallPhoto"])
        for (k in listOf("backupFolder", "lastBackup", "backupProblem", "lastUpdateCheck", "boardFilter")) assertFalse(k, back.containsKey(k))
        // A backup that tries to set this phone's folder anyway is ignored.
        val sneaky = org.json.JSONObject().put("backupFolder", org.json.JSONObject().put("t", "s").put("v", "content://y"))
        assertTrue(SettingsCarry.unpack(sneaky).isEmpty())
    }

    @Test fun historyTravelsWithItsFiles() {
        val was = Note(title = "Trip", body = "first try")
        was.attachments.add(Attachment(kind = Attachment.IMAGE, file = "old.jpg", w = 4, h = 3))
        was.tidyPics()
        val v = org.json.JSONObject().put("note", was.id).put("at", 10L).put("born", 9L).put("json", was.toJson())
        val back = BackupFormat.readHistory(org.json.JSONObject(BackupFormat.history(listOf(v, org.json.JSONObject().put("bad", 1))).toString()))
        assertEquals(1, back.size)
        assertEquals(was.id, back[0].getString("note"))
        assertEquals("first try", Note.fromJson(back[0].getJSONObject("json")).text)
        assertEquals(setOf("old.jpg"), BackupFormat.historyFiles(back))
    }
}
