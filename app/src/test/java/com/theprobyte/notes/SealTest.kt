package com.theprobyte.notes

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

/** Locked notes sealed on the disk and in backups: the format, the password's key, and the round trips. */
class SealTest {
    private fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun locked(): Note {
        val n = Note(title = "Bank", body = "PIN is 4821", color = 3, labels = mutableListOf("Home"), pinned = true, remindAt = 1_900_000_000_000L,
            repeat = Repeat.MONTHLY, locked = true)
        n.attachments.add(Attachment(kind = Attachment.AUDIO, file = "v.m4a", ms = 2000, transcript = "the code is 4821"))
        n.attachments.add(Attachment(kind = Attachment.IMAGE, file = "card.jpg", w = 40, h = 30))
        n.tidyPics()
        return n
    }

    @Test fun aBlobIsVersionedAndOpensOnlyWithItsKeyAndPlace() {
        val k = key()
        val blob = Seal.encrypt(k, "hello".toByteArray(), "a".toByteArray())
        assertEquals(1, blob[0].toInt())
        assertEquals(12, blob[1].toInt())
        assertEquals("hello", String(Seal.decrypt(k, blob, "a".toByteArray())))
        // Another place, another key, a changed byte, another version: none open.
        assertFails { Seal.decrypt(k, blob, "b".toByteArray()) }
        assertFails { Seal.decrypt(key(), blob, "a".toByteArray()) }
        assertFails { Seal.decrypt(k, blob.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }, "a".toByteArray()) }
        assertFails { Seal.decrypt(k, blob.copyOf().also { it[0] = 2 }, "a".toByteArray()) }
        // A fresh IV each time.
        assertFalse(blob.contentEquals(Seal.encrypt(k, "hello".toByteArray(), "a".toByteArray())))
    }

    @Test fun aLockedNoteKeepsOnlyWhatTheBoardNeedsInTheOpen() {
        val n = locked()
        val sealed = Seal.close(n.toJson(), key(), Seal.DEVICE)
        val text = sealed.toString()
        assertFalse(text, text.contains("4821"))
        assertFalse(text.contains("blocks"))
        assertTrue(Seal.isSealed(sealed))
        val outside = Note.fromJson(sealed)
        assertEquals(n.id, outside.id)
        assertEquals("Bank", outside.title)
        assertEquals(3, outside.color)
        assertTrue(outside.pinned && outside.locked)
        assertEquals(listOf("Home"), outside.labels)
        assertEquals(1_900_000_000_000L, outside.remindAt)
        assertEquals(Repeat.MONTHLY, outside.repeat)
        assertEquals(n.created, outside.created)
        assertEquals(n.edited, outside.edited)
        assertTrue(outside.attachments.isEmpty())
        // Its files' names stay readable so they're kept; what's in them doesn't.
        assertEquals(listOf("v.m4a", "card.jpg"), Seal.names(outside.sealed))
        assertFalse(outside.isEmpty)
    }

    @Test fun whatsOnTheLockedPageIsSealedToo() {
        val n = locked()
        n.page.captions.add(Caption(x = 0.1f, y = 0.2f, text = "safe is behind the clock"))
        n.page.floats.add(Block.video("https://youtu.be/dQw4w9WgXcQ"))
        val k = key()
        val o = n.toJson()
        assertTrue(o.has("page"))
        val shut = Seal.close(o, k, Seal.DEVICE)
        val open = shut.toString()
        assertFalse(open.contains("behind the clock"))
        assertFalse(open.contains("dQw4w9WgXcQ"))
        assertFalse(shut.has("page"))
        val back = Note.fromJson(Seal.open(shut, k)!!)
        assertEquals("safe is behind the clock", back.page.captions.single().text)
        assertEquals(1, back.page.floats.size)
    }

    @Test fun aSealedNoteOpensBackAsItWas() {
        val n = locked()
        val k = key()
        val plain = n.toJson()
        val back = Seal.open(Seal.close(plain, k, Seal.DEVICE), k)
        assertNotNull(back)
        assertEquals(canon(JSONObject(plain.toString())), canon(back))
        val note = Note.fromJson(back!!)
        assertEquals("PIN is 4821", note.text)
        assertEquals("the code is 4821", note.voices[0].transcript)
        assertNull(note.sealed)
        // Not sealed: as it is.
        assertEquals(canon(plain), canon(Seal.open(plain, k)))
    }

    @Test fun aSealedPartMovedOntoAnotherNoteDoesNotOpen() {
        val k = key()
        val a = Seal.close(locked().toJson(), k, Seal.DEVICE)
        val b = Seal.close(locked().toJson(), k, Seal.DEVICE)
        b.put("sealed", a.getJSONObject("sealed"))
        assertNull(Seal.open(b, k))
        assertNull(Seal.open(a, key()))
    }

    @Test fun thePasswordMakesTheSameKeyOnlyWithTheSameSalt() {
        assertTrue(Seal.ITERATIONS >= 310_000)
        val salt = Seal.salt()
        assertEquals(16, salt.size)
        val a = Seal.passwordKey("correct horse".toCharArray(), salt)
        val b = Seal.passwordKey("correct horse".toCharArray(), salt)
        assertArrayEquals(a.encoded, b.encoded)
        assertEquals(32, a.encoded.size)
        assertFalse(a.encoded.contentEquals(Seal.passwordKey("correct horse".toCharArray(), Seal.salt()).encoded))
        assertFalse(a.encoded.contentEquals(Seal.passwordKey("wrong horse".toCharArray(), salt).encoded))
        // Fewer rounds than the floor are refused (a backup can't ask for a weak key).
        assertFails { Seal.passwordKey("x".toCharArray(), salt, 1000) }
    }

    @Test fun aBackupWithAPasswordOpensOnANewPhoneWithIt() {
        val salt = Seal.salt()
        val pw = PasswordKey(Seal.passwordKey("my backup words".toCharArray(), salt), salt, Seal.ITERATIONS)
        val n = locked()
        val open = Note(title = "Groceries", body = "Milk")
        val root = BackupFormat.root(listOf(n, open), emptyList(), emptyMap(), BackupFormat.MEDIA_IN_FOLDER, pw)
        val text = root.toString()
        assertFalse(text.contains("4821"))
        assertTrue(text.contains("Milk"))
        val back = BackupFormat.parse(JSONObject(text))
        val sealed = back.notes.first { it.id == n.id }
        assertTrue(BackupFormat.waitingForPassword(sealed))
        assertEquals("Bank", sealed.title)
        // A new phone: the key is made again from the password and the salt kept in the backup.
        val s = JSONObject(sealed.sealed!!)
        val again = Seal.passwordKey("my backup words".toCharArray(), Seal.salt(s)!!, Seal.iterations(s))
        val opened = Note.fromJson(Seal.open(sealed.toJson(), again)!!)
        assertEquals("PIN is 4821", opened.text)
        assertTrue(opened.locked)
        // The wrong password opens nothing, and the note is still there, sealed.
        assertNull(Seal.open(sealed.toJson(), Seal.passwordKey("nope".toCharArray(), Seal.salt(s)!!)))
        assertEquals("Bank", Note.fromJson(sealed.toJson()).title)
    }

    @Test fun withoutAPasswordLockedNotesGoInReadable() {
        val root = BackupFormat.root(listOf(locked()), emptyList(), emptyMap(), BackupFormat.MEDIA_IN_ZIP, null)
        assertTrue(root.toString().contains("4821"))
    }

    @Test fun historyOfALockedNoteIsSealedToo() {
        val salt = Seal.salt()
        val pw = PasswordKey(Seal.passwordKey("words".toCharArray(), salt), salt, Seal.ITERATIONS)
        val n = locked()
        val v = JSONObject().put("note", n.id).put("at", 1L).put("born", 1L).put("json", n.toJson())
        val h = BackupFormat.history(listOf(v), listOf(n), pw).toString()
        assertFalse(h.contains("4821"))
        val back = BackupFormat.readHistory(JSONObject(h))[0].getJSONObject("json")
        assertEquals("PIN is 4821", Note.fromJson(Seal.open(back, pw.key)!!).text)
    }

    @Test fun aLockedNotesFilesAreSealedWithAPasswordAndKeptApart() {
        val n = locked()
        val open = Note(title = "Trip").also { it.attachments.add(Attachment(kind = Attachment.IMAGE, file = "beach.jpg")); it.tidyPics() }
        val with = BackupFormat.plan(listOf(n, open), emptyList(), true)
        assertEquals(setOf("beach.jpg"), with.plain)
        assertEquals(setOf("v.m4a", "card.jpg"), with.sealed)
        val without = BackupFormat.plan(listOf(n, open), emptyList(), false)
        assertEquals(setOf("v.m4a", "card.jpg", "beach.jpg"), without.plain)
        assertTrue(without.sealed.isEmpty())
    }

    @Test fun aSealedFileOpensWithItsOwnSalt() {
        val salt = Seal.salt()
        val pw = PasswordKey(Seal.passwordKey("words".toCharArray(), salt), salt, Seal.ITERATIONS)
        val bytes = ByteArray(5000) { (it % 251).toByte() }
        val sealed = Seal.sealFile(pw.key, salt, pw.iterations, "card.jpg", bytes)
        val (s, iter) = Seal.fileSalt(sealed)!!
        assertArrayEquals(salt, s)
        assertEquals(Seal.ITERATIONS, iter)
        assertArrayEquals(bytes, Seal.openFile(Seal.passwordKey("words".toCharArray(), s, iter), "card.jpg", sealed))
        // Under another name it doesn't open.
        assertNull(Seal.openFile(pw.key, "other.jpg", sealed))
        assertEquals("card.jpg", Seal.plainName(pw.fileName("card.jpg")))
        assertNull(Seal.plainName("card.jpg"))
    }

    /** JSON with its keys in order, to compare two notes' JSON. */
    private fun canon(v: Any?): String = when (v) {
        is JSONObject -> v.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { "$it:" + canon(v.get(it)) }
        is org.json.JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canon(v.get(it)) }
        else -> v.toString()
    }

    private fun assertFails(f: () -> Unit) {
        try { f() } catch (e: Exception) { return }
        throw AssertionError("expected it to fail")
    }
}
