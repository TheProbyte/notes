package com.theprobyte.notes

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

/**
 * Photos in notes: copied into Notes' own storage (at most 2048 pixels on a side, as a JPEG; GIFs as they came), with
 * small copies made in the background for the board and kept in memory while they're used.
 */
object Media {
    const val AUTHORITY = "com.theprobyte.notes.media"
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newFixedThreadPool(2)
    /** Long jobs (trimming a GIF, making one from a video), one at a time, so photos keep loading meanwhile. */
    private val heavy = Executors.newSingleThreadExecutor()
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loading = HashMap<String, ArrayList<(Bitmap?) -> Unit>>()

    fun file(ctx: Context, name: String) = File(Store.media(ctx), name)

    /** Copies the photo at [uri] in; [done] gets the attachment (on the main thread), or null if it couldn't be read. */
    fun importImage(ctx: Context, uri: Uri, done: (Attachment?) -> Unit) {
        val app = ctx.applicationContext
        work.execute {
            val a = try {
                val type = app.contentResolver.getType(uri).orEmpty()
                if (type == "image/gif" || type == "image/webp") keepAsIs(app, uri, if (type == "image/gif") ".gif" else ".webp")
                else readImage(app, ImageDecoder.createSource(app.contentResolver, uri))
            } catch (e: Exception) { null }
            main.post { done(a) }
        }
    }

    /**
     * A GIF or a WebP sticker (from the photo picker or the keyboard), copied in byte for byte so it
     * keeps moving; a still WebP is turned into a JPEG like any photo. At most 25 MB.
     */
    private fun keepAsIs(ctx: Context, uri: Uri, ext: String): Attachment {
        val name = newId() + ext
        val out = file(ctx, name)
        val tmp = File(out.parentFile, "$name.part")
        var total = 0L
        ctx.contentResolver.openInputStream(uri)!!.use { inp ->
            tmp.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > 25L * 1024 * 1024) { tmp.delete(); throw java.io.IOException("too big") }
                    o.write(buf, 0, n)
                }
            }
        }
        val d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(tmp))
        if (ext == ".webp" && d !is android.graphics.drawable.AnimatedImageDrawable) {
            val a = readImage(ctx, ImageDecoder.createSource(tmp))
            tmp.delete()
            return a
        }
        if (!tmp.renameTo(out)) throw java.io.IOException("rename")
        return Attachment(kind = Attachment.IMAGE, file = name, w = d.intrinsicWidth, h = d.intrinsicHeight)
    }

    /** A GIF's frames, playing (the canvas draws it): read once per file and kept while it's used. */
    fun movie(ctx: Context, a: Attachment, got: (android.graphics.drawable.AnimatedImageDrawable?) -> Unit) {
        val app = ctx.applicationContext
        work.execute {
            val d = try { ImageDecoder.decodeDrawable(ImageDecoder.createSource(file(app, a.file))) as? android.graphics.drawable.AnimatedImageDrawable } catch (e: Exception) { null }
            main.post { got(d) }
        }
    }

    fun importImageFile(ctx: Context, f: File, done: (Attachment?) -> Unit) {
        val app = ctx.applicationContext
        work.execute {
            val a = try { readImage(app, ImageDecoder.createSource(f)) } catch (e: Exception) { null }
            f.delete()
            main.post { done(a) }
        }
    }

    /** Reads and stores a photo on this thread (the importers use it). */
    fun readImage(ctx: Context, src: ImageDecoder.Source): Attachment {
        val bmp = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val big = maxOf(info.size.width, info.size.height)
            if (big > 2048) { val k = 2048f / big; dec.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1)) }
        }
        return keepBitmap(ctx, bmp)
    }

    /** Stores [bmp] as a photo (as a JPEG, at most 2048 across) and lets it go. */
    fun keepBitmap(ctx: Context, src: Bitmap): Attachment {
        val big = maxOf(src.width, src.height)
        val bmp = if (big > 2048) Bitmap.createScaledBitmap(src, (src.width * 2048f / big).toInt().coerceAtLeast(1), (src.height * 2048f / big).toInt().coerceAtLeast(1), true).also { src.recycle() } else src
        val name = newId() + ".jpg"
        val out = file(ctx, name)
        val tmp = File(out.parentFile, "$name.part")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        tmp.renameTo(out)
        val a = Attachment(kind = Attachment.IMAGE, file = name, w = bmp.width, h = bmp.height)
        bmp.recycle()
        return a
    }

    /**
     * A cropped and turned copy of the photo [a], saved as a new file (the original is kept, so it can
     * be undone): [turns] quarter turns clockwise, then [crop] as parts of the turned photo. [done]
     * gets the new photo, with the same size in its note, on the main thread (null if it failed).
     */
    fun edit(ctx: Context, a: Attachment, turns: Int, crop: android.graphics.RectF, done: (Attachment?) -> Unit) {
        val app = ctx.applicationContext
        work.execute {
            val got = try {
                val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file(app, a.file))) { dec, _, _ -> dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                val m = android.graphics.Matrix().apply { postRotate(turns * 90f) }
                val turned = if (turns % 4 == 0) src else Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
                val x = (crop.left * turned.width).toInt().coerceIn(0, turned.width - 1)
                val y = (crop.top * turned.height).toInt().coerceIn(0, turned.height - 1)
                val w = (crop.width() * turned.width).toInt().coerceIn(1, turned.width - x)
                val h = (crop.height() * turned.height).toInt().coerceIn(1, turned.height - y)
                val out = Bitmap.createBitmap(turned, x, y, w, h)
                val name = newId() + ".jpg"
                val f = file(app, name)
                val tmp = File(f.parentFile, "$name.part")
                tmp.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                if (!tmp.renameTo(f)) throw java.io.IOException("rename")
                Attachment(kind = Attachment.IMAGE, file = name, w = out.width, h = out.height)
            } catch (e: Exception) { null }
            main.post { done(got) }
        }
    }

    /** Something long running in the background; [stop] it and it ends early, handing back nothing. */
    class Job {
        @Volatile var stopped = false
            private set
        fun stop() { stopped = true }
    }

    /**
     * A GIF's frames, small enough to keep in memory while it's trimmed: at most [Gif.MAX_FRAMES] of
     * them (a longer GIF keeps every [stride]th, its [ms] the time of those it stands for). [count] is
     * how many the file has.
     */
    class GifClip(val frames: List<Bitmap>, val ms: IntArray, val stride: Int, val count: Int) {
        /** The file's first and last frame that frame [i] of these stands for. */
        fun first(i: Int) = i * stride
        fun last(i: Int) = minOf(count - 1, i * stride + stride - 1)
        val totalMs: Int get() = ms.sum()
    }

    /** Reads [a]'s frames for trimming, in the background; [got] gets them on the main thread (null if it couldn't). */
    fun gifClip(ctx: Context, a: Attachment, got: (GifClip?) -> Unit): Job {
        val app = ctx.applicationContext
        val job = Job()
        heavy.execute {
            val clip = try {
                val bytes = file(app, a.file).readBytes()
                val count = Gif.count(bytes)
                val stride = maxOf(1, (count + Gif.MAX_FRAMES - 1) / Gif.MAX_FRAMES)
                val n = maxOf(1, (count + stride - 1) / stride)
                // All of them together use at most an eighth of what Notes may use.
                val budget = Runtime.getRuntime().maxMemory() / 8
                val frames = ArrayList<Bitmap>()
                val ms = ArrayList<Int>()
                var tw = 0; var th = 0
                Gif.read(bytes) { px, w, h, t, i ->
                    if (job.stopped) return@read false
                    if (tw == 0) {
                        var (x, y) = Gif.fit(w, h, Gif.MAX_SIDE)
                        val k = Math.sqrt(budget.toDouble() / (n.toLong() * x * y * 4)).coerceAtMost(1.0)
                        x = (x * k).toInt().coerceAtLeast(1); y = (y * k).toInt().coerceAtLeast(1)
                        tw = x; th = y
                    }
                    if (i % stride == 0) {
                        val b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                        b.setPixels(if (tw == w && th == h) px else Gif.scale(px, w, h, tw, th), 0, tw, 0, 0, tw, th)
                        frames.add(b)
                        ms.add(t)
                    } else ms[ms.size - 1] += t
                    true
                }
                if (job.stopped || frames.isEmpty()) null else GifClip(frames, ms.toIntArray(), stride, count)
            } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            main.post { if (!job.stopped) got(clip) }
        }
        return job
    }

    /**
     * Frames [from] to [to] of the GIF [a], saved as a new GIF (the original is kept, so it can be undone,
     * and swept a day after nothing uses it). [done] gets it on the main thread, or null.
     */
    fun trimGif(ctx: Context, a: Attachment, from: Int, to: Int, done: (Attachment?) -> Unit) {
        val app = ctx.applicationContext
        heavy.execute {
            val got = try {
                val bytes = file(app, a.file).readBytes()
                val name = newId() + ".gif"
                val f = file(app, name)
                val tmp = File(f.parentFile, "$name.part")
                val (w, h) = try {
                    tmp.outputStream().buffered().use { Gif.trim(bytes, from, to, it) }
                } catch (e: Throwable) { tmp.delete(); throw e }
                if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("rename") }
                Attachment(kind = Attachment.IMAGE, file = name, w = w, h = h)
            } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            main.post { done(got) }
        }
    }

    /** A video's length and shape, and [n] small frames spread along it for its strip (on the main thread; null if it can't be read). */
    class VideoInfo(val ms: Long, val w: Int, val h: Int, val thumbs: List<Bitmap>)

    fun videoInfo(ctx: Context, uri: Uri, n: Int, got: (VideoInfo?) -> Unit): Job {
        val app = ctx.applicationContext
        val job = Job()
        work.execute {
            val info = try {
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(app, uri)
                    val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    var w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    var h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val turn = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (turn % 180 != 0) { val t = w; w = h; h = t }
                    val thumbs = ArrayList<Bitmap>()
                    for (i in 0 until n) {
                        if (job.stopped || ms <= 0) break
                        val t = (ms * (2 * i + 1) / (2 * n)) * 1000L
                        r.getScaledFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)?.let { thumbs.add(it) }
                    }
                    if (ms <= 0 || w <= 0 || h <= 0) null else VideoInfo(ms, w, h, thumbs)
                } finally { r.release() }
            } catch (e: Exception) { null }
            main.post { if (!job.stopped) got(info) }
        }
        return job
    }

    /**
     * The video at [uri] from [fromMs] to [toMs] made into a GIF, 10 frames a second, at most
     * [Gif.MAX_SIDE] pixels on a side, saved in Notes' storage. [progress] hears how far it is (0 to 1)
     * and [done] gets the GIF, both on the main thread; null if it couldn't (or was stopped).
     */
    fun videoGif(ctx: Context, uri: Uri, fromMs: Long, toMs: Long, progress: (Float) -> Unit, done: (Attachment?) -> Unit): Job {
        val app = ctx.applicationContext
        val job = Job()
        heavy.execute {
            var tmp: File? = null
            val got = try {
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(app, uri)
                    val step = 100L
                    val count = ((toMs - fromMs + step - 1) / step).toInt().coerceIn(1, Gif.MAX_FRAMES)
                    val name = newId() + ".gif"
                    val f = file(app, name)
                    val part = File(f.parentFile, "$name.part").also { tmp = it }
                    var tw = 0; var th = 0
                    part.outputStream().buffered().use { out ->
                        var writer: Gif.Writer? = null
                        var held: IntArray? = null
                        var heldMs = 0
                        for (i in 0 until count) {
                            if (job.stopped) break
                            val t = (fromMs + i * step) * 1000L
                            val raw = r.getScaledFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST, Gif.MAX_SIDE, Gif.MAX_SIDE)
                            if (raw == null) { heldMs += step.toInt(); continue }
                            val b = if (raw.config == Bitmap.Config.ARGB_8888) raw else raw.copy(Bitmap.Config.ARGB_8888, false).also { raw.recycle() }
                            if (writer == null) {
                                val (x, y) = Gif.fit(b.width, b.height, Gif.MAX_SIDE)
                                tw = x; th = y
                                writer = Gif.Writer(out, tw, th)
                            }
                            val px = IntArray(b.width * b.height)
                            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                            val fitted = if (b.width == tw && b.height == th) px else Gif.scale(px, b.width, b.height, tw, th)
                            b.recycle()
                            // Frames are written one behind, so a frame the video couldn't give lengthens the one before.
                            held?.let { writer.add(it, heldMs) }
                            held = fitted
                            heldMs = step.toInt()
                            val k = (i + 1f) / count
                            main.post { if (!job.stopped) progress(k) }
                        }
                        val w = writer
                        if (job.stopped || w == null) throw java.io.IOException("none")
                        held?.let { w.add(it, heldMs) }
                        w.finish()
                    }
                    if (!part.renameTo(f)) throw java.io.IOException("rename")
                    Attachment(kind = Attachment.IMAGE, file = name, w = tw, h = th)
                } finally { r.release() }
            } catch (e: Exception) { tmp?.delete(); null } catch (e: OutOfMemoryError) { tmp?.delete(); null }
            main.post { done(if (job.stopped) null else got) }
        }
        return job
    }

    fun isVideo(ctx: Context, uri: Uri) = (ctx.contentResolver.getType(uri) ?: "").startsWith("video/")

    /** A copy of [a] about [px] wide, from memory if it's there; otherwise made in the background and handed to [got]. */
    fun thumb(ctx: Context, a: Attachment, px: Int, got: (Bitmap?) -> Unit): Bitmap? {
        val key = "${a.file}@${bucket(px)}"
        cache.get(key)?.let { return it }
        val waiting = loading[key]
        if (waiting != null) { waiting.add(got); return null }
        loading[key] = arrayListOf(got)
        val app = ctx.applicationContext
        val want = bucket(px)
        work.execute {
            val b = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file(app, a.file))) { dec, info, _ ->
                    if (info.size.width > want) {
                        val k = want.toFloat() / info.size.width
                        dec.setTargetSize(want, (info.size.height * k).toInt().coerceAtLeast(1))
                    }
                }
            } catch (e: Exception) { null }
            main.post {
                if (b != null) cache.put(key, b)
                loading.remove(key)?.forEach { it(b) }
            }
        }
        return null
    }

    private fun bucket(px: Int): Int = when {
        px <= 320 -> 320
        px <= 640 -> 640
        px <= 1080 -> 1080
        else -> 2048
    }

    /** A fresh file for the camera to write a photo into, and the address the camera app is handed. */
    fun captureTarget(ctx: Context): Pair<File, Uri> {
        val dir = File(ctx.cacheDir, "capture").also { it.mkdirs() }
        val name = newId() + ".jpg"
        return File(dir, name) to Uri.parse("content://$AUTHORITY/capture/$name")
    }

    /** The address another app is handed to read a file made to send (a note as a PDF, in the cache's "send"). */
    fun sendUri(name: String): Uri = Uri.parse("content://$AUTHORITY/send/" + Uri.encode(name))

    /** The address another app is handed to read one of a note's files (sharing a note with its photos). */
    fun shareUri(a: Attachment): Uri = Uri.parse("content://$AUTHORITY/media/${a.file}")

    fun mime(name: String) = when {
        name.endsWith(".m4a") -> "audio/mp4"
        // Sound shared in from other apps keeps its own kind.
        name.endsWith(".mp3") -> "audio/mpeg"
        name.endsWith(".ogg") || name.endsWith(".opus") -> "audio/ogg"
        name.endsWith(".wav") -> "audio/wav"
        name.endsWith(".aac") -> "audio/aac"
        name.endsWith(".amr") -> "audio/amr"
        name.endsWith(".3gp") -> "audio/3gpp"
        name.endsWith(".flac") -> "audio/flac"
        name.endsWith(".gif") -> "image/gif"
        name.endsWith(".webp") -> "image/webp"
        name.endsWith(".png") -> "image/png"
        else -> "image/jpeg"
    }

    /** A GIF (or an animated sticker): kept as it came, and played where it's shown. */
    fun animated(a: Attachment) = a.file.endsWith(".gif") || a.file.endsWith(".webp")
}

/**
 * Hands single files to other apps, only when Notes asks it to (the camera writing a photo, an app
 * you share a note with reading its photos): nothing is exported, each app gets a one-time grant.
 */
class MediaProvider : ContentProvider() {
    override fun onCreate() = true

    private fun fileFor(uri: Uri): File? {
        val ctx = context ?: return null
        val seg = uri.pathSegments
        if (seg.size != 2) return null
        val name = seg[1]
        if (name.contains('/') || name.startsWith(".")) return null
        return when (seg[0]) {
            "capture" -> File(File(ctx.cacheDir, "capture"), name)
            "send" -> File(File(ctx.cacheDir, "send"), name)
            "media" -> File(Store.media(ctx), name)
            else -> null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val f = fileFor(uri) ?: return null
        val write = mode.contains('w')
        // Only the camera's fresh file can be written; notes' own files are read only.
        if (write && uri.pathSegments[0] != "capture") return null
        return ParcelFileDescriptor.open(f, if (write) ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            else ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = (uri.lastPathSegment ?: "").let { if (it.endsWith(".pdf")) "application/pdf" else Media.mime(it) }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = fileFor(uri) ?: return null
        val c = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        c.addRow(arrayOf<Any>(f.name, f.length()))
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
