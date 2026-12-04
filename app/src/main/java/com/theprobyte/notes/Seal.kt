package com.theprobyte.notes

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A key to seal locked notes with: the phone's own (from the Keystore), or a plain one in tests. Null if there isn't one now. */
fun interface KeySource {
    fun key(): SecretKey?
}

/**
 * How a locked note's words are kept unreadable outside Notes: on the phone (notes.db and its history)
 * under a key that never leaves Android's Keystore, and in backups under a key made from your backup
 * password. Only standard pieces: AES-256-GCM, PBKDF2 with HMAC-SHA256, SecureRandom. Plain Kotlin and
 * javax.crypto, so the format is tested off the phone.
 *
 * A sealed blob is: version (1 byte, 1), the IV's length (1 byte, 12), the IV, then the ciphertext with
 * GCM's 16-byte tag. What it belongs to (which note, which kind of key) is bound in as associated data,
 * so a blob moved onto another note doesn't open.
 *
 * A note sealed this way keeps in the open what the board, search, reminders and the widget need
 * (its id, title, dates, pinned, archived, trash, colour, labels, reminder, lock, order) and moves
 * everything else (its blocks, its files and their transcripts) into "sealed":
 * `{"v":1, "k":"device"|"pw", "data":base64, "names":[file names], "salt":base64, "iter":n}`
 * (salt and iter only for a password). The files' names stay readable so their files are kept.
 */
object Seal {
    const val VERSION = 1
    /** The fewest PBKDF2 rounds a backup password gets (OWASP's figure for HMAC-SHA256). */
    const val ITERATIONS = 310_000
    /** Sealed under the phone's own Keystore key. */
    const val DEVICE = "device"
    /** Sealed under a key from the backup password. */
    const val PASSWORD = "pw"
    private const val IV = 12
    private const val TAG_BITS = 128
    private const val MAX_ITERATIONS = 20_000_000
    private val random = SecureRandom()

    /** What's sealed of a note: the rest stays in the open. */
    private val CONTENT = listOf("blocks", "page", "files", "body", "list", "items", "spans")

    // ---- Blobs ----

    fun encrypt(key: SecretKey, plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        val iv: ByteArray
        if (key.encoded != null) {
            // A plain key (from a password, or a test's): a fresh random IV.
            iv = ByteArray(IV).also { random.nextBytes(it) }
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        } else {
            // A Keystore key picks its own random IV (it won't take one).
            c.init(Cipher.ENCRYPT_MODE, key)
            iv = c.iv
        }
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return ByteBuffer.allocate(2 + iv.size + ct.size).put(VERSION.toByte()).put(iv.size.toByte()).put(iv).put(ct).array()
    }

    /** The plain bytes, or an exception if the key is wrong, the blob was changed, or it isn't one. */
    fun decrypt(key: SecretKey, blob: ByteArray, aad: ByteArray): ByteArray {
        require(blob.size > 2 + IV + TAG_BITS / 8) { "too short" }
        require(blob[0].toInt() == VERSION) { "unknown version" }
        val n = blob[1].toInt()
        require(n in 12..16 && blob.size > 2 + n + TAG_BITS / 8) { "bad iv" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, 2, n))
        c.updateAAD(aad)
        return c.doFinal(blob, 2 + n, blob.size - 2 - n)
    }

    // ---- The backup password ----

    fun salt(): ByteArray = ByteArray(16).also { random.nextBytes(it) }

    /** The AES-256 key a password makes, with [salt], over [iterations] rounds of PBKDF2WithHmacSHA256. */
    fun passwordKey(password: CharArray, salt: ByteArray, iterations: Int = ITERATIONS): SecretKey {
        require(iterations in ITERATIONS..MAX_ITERATIONS) { "iterations" }
        require(salt.size >= 16) { "salt" }
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    // ---- A note's contents ----

    private fun aad(noteId: String, kind: String) = "com.theprobyte.notes/lock/v1/$kind/$noteId".toByteArray()

    fun isSealed(o: JSONObject) = o.optJSONObject("sealed") != null
    fun kind(o: JSONObject): String? = o.optJSONObject("sealed")?.optString("k")

    /**
     * [o] (a note's JSON) with its contents sealed under [key] as [kind]; [salt] and [iterations] say how
     * a password key was made (they're kept beside it, so the right password opens it on any phone).
     */
    fun close(o: JSONObject, key: SecretKey, kind: String, salt: ByteArray? = null, iterations: Int = 0): JSONObject {
        val out = JSONObject(o.toString())
        val inner = JSONObject()
        for (k in CONTENT) if (out.has(k)) { inner.put(k, out.get(k)); out.remove(k) }
        val s = JSONObject().put("v", VERSION).put("k", kind)
            .put("data", b64(encrypt(key, inner.toString().toByteArray(), aad(o.getString("id"), kind))))
            .put("names", JSONArray(History.files(o)))
        if (salt != null) s.put("salt", b64(salt)).put("iter", iterations)
        out.put("sealed", s)
        return out
    }

    /** [o] opened with [key] (the same JSON if it wasn't sealed), or null if [key] doesn't open it. */
    fun open(o: JSONObject, key: SecretKey): JSONObject? {
        val s = o.optJSONObject("sealed") ?: return o
        return try {
            if (s.optInt("v") != VERSION) return null
            val inner = JSONObject(String(decrypt(key, unb64(s.getString("data")), aad(o.getString("id"), s.getString("k"))), Charsets.UTF_8))
            val out = JSONObject(o.toString())
            out.remove("sealed")
            for (k in inner.keys()) if (k in CONTENT) out.put(k, inner.get(k))
            out
        } catch (e: Exception) { null }
    }

    /** A password-sealed note's salt and rounds (null if it isn't one). */
    fun salt(sealed: JSONObject): ByteArray? = try { unb64(sealed.getString("salt")) } catch (e: Exception) { null }
    fun iterations(sealed: JSONObject): Int = sealed.optInt("iter", ITERATIONS)

    /** The names of the files a sealed note uses (kept in the open, so they aren't swept). */
    fun names(sealed: String?): List<String> {
        if (sealed == null) return emptyList()
        val a = try { JSONObject(sealed).optJSONArray("names") } catch (e: Exception) { null } ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotEmpty() } }
    }

    // ---- Files (a locked note's photos and voice notes, in a backup with a password) ----

    private val FILE_MAGIC = "NSF1".toByteArray()

    /** [bytes] of the file [name], sealed under a password key: "NSF1", the salt's length and salt, the rounds, then the blob. */
    fun sealFile(key: SecretKey, salt: ByteArray, iterations: Int, name: String, bytes: ByteArray): ByteArray {
        val blob = encrypt(key, bytes, "com.theprobyte.notes/file/v1/$name".toByteArray())
        return ByteBuffer.allocate(4 + 1 + salt.size + 4 + blob.size).put(FILE_MAGIC).put(salt.size.toByte()).put(salt).putInt(iterations).put(blob).array()
    }

    /** A sealed file's salt and rounds (to make its key), or null if it isn't one. */
    fun fileSalt(sealed: ByteArray): Pair<ByteArray, Int>? {
        if (sealed.size < 9 || !sealed.copyOfRange(0, 4).contentEquals(FILE_MAGIC)) return null
        val n = sealed[4].toInt()
        if (n < 16 || sealed.size < 5 + n + 4) return null
        return sealed.copyOfRange(5, 5 + n) to ByteBuffer.wrap(sealed, 5 + n, 4).int
    }

    /** The file [name] opened with [key], or null. */
    fun openFile(key: SecretKey, name: String, sealed: ByteArray): ByteArray? = try {
        val n = sealed[4].toInt()
        decrypt(key, sealed.copyOfRange(5 + n + 4, sealed.size), "com.theprobyte.notes/file/v1/$name".toByteArray())
    } catch (e: Exception) { null }

    /** The plain name a sealed file in a backup stands for ("a.jpg.1f2e3d4c.sealed" → "a.jpg"), or null. */
    fun plainName(sealedName: String): String? {
        if (!sealedName.endsWith(".sealed")) return null
        val base = sealedName.removeSuffix(".sealed")
        val dot = base.lastIndexOf('.')
        if (dot <= 0 || base.length - dot - 1 != 8) return null
        return base.substring(0, dot)
    }

    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)
}

/** A key made from the backup password, with the salt and rounds it was made with. */
class PasswordKey(val key: SecretKey, val salt: ByteArray, val iterations: Int) {
    /** A short tag for the salt, in the names of the files sealed with it (so a new password never mixes them up). */
    val tag: String get() = salt.take(4).joinToString("") { "%02x".format(it) }

    /** What a sealed file of [name] is called in a backup. */
    fun fileName(name: String) = "$name.$tag.sealed"
}

/**
 * The phone's own key for locked notes: AES-256, made once inside Android's Keystore and never leaving
 * it. It needs no fingerprint (the fingerprint prompt in [Locks] is the door), so it lasts through new
 * fingerprints and through the screen lock being taken off. Only Notes can use it.
 */
object DeviceKey : KeySource {
    private const val ALIAS = "notes-locked-v1"
    @Volatile private var cached: SecretKey? = null

    @Synchronized override fun key(): SecretKey? {
        cached?.let { return it }
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val k = if (ks.containsAlias(ALIAS)) {
                // There already: never made again (that would leave every sealed note unreadable).
                ks.getKey(ALIAS, null) as? SecretKey
            } else {
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                    init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setUserAuthenticationRequired(false)
                        .build())
                }.generateKey()
            }
            cached = k
            k
        } catch (e: Exception) { null }
    }
}
