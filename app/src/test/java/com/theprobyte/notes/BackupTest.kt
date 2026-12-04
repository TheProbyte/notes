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
}
