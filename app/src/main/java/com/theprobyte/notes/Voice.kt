package com.theprobyte.notes

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File

/**
 * Voice notes: recorded on the phone as AAC (.m4a) straight into Notes' storage, with the loudness
 * sampled as it goes for the waveform. Played back one at a time.
 */
object Voice {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    // ---- Recording ----

    private var rec: MediaRecorder? = null
    private var recFile: File? = null
    private var recName = ""
    private var started = 0L
    private val levels = ArrayList<Float>()
    /** Hears the loudness (0 to 1) and how long it's been, every 60ms while recording. */
    var onLevel: ((Float, Long) -> Unit)? = null
    val recording get() = rec != null

    private val sample = object : Runnable {
        override fun run() {
            val r = rec ?: return
            val amp = try { r.maxAmplitude } catch (e: Exception) { 0 }
            // A soft curve, so quiet speech still shows as more than a flat line.
            val v = Math.sqrt((amp / 32767.0).coerceIn(0.0, 1.0)).toFloat()
            levels.add(v)
            onLevel?.invoke(v, SystemClock.elapsedRealtime() - started)
            main.postDelayed(this, 60)
        }
    }

    /** Starts recording; false if the microphone couldn't be opened. */
    fun start(ctx: Context): Boolean {
        stopPlaying()
        if (rec != null) return true
        val name = newId() + ".m4a"
        val f = Media.file(ctx, name)
        val r = MediaRecorder(ctx)
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(96000)
            r.setOutputFile(f)
            r.prepare()
            r.start()
            rec = r
            recFile = f
            recName = name
            levels.clear()
            started = SystemClock.elapsedRealtime()
            main.post(sample)
            true
        } catch (e: Exception) {
            try { r.release() } catch (x: Exception) { }
            f.delete()
            false
        }
    }

    /** Stops and keeps it: the attachment, or null if nothing usable was recorded. */
    fun stop(): Attachment? {
        val r = rec ?: return null
        rec = null
        main.removeCallbacks(sample)
        val ms = SystemClock.elapsedRealtime() - started
        val ok = try { r.stop(); true } catch (e: Exception) { false }
        r.release()
        val f = recFile
        if (!ok || ms < 600 || f == null || !f.exists()) { f?.delete(); return null }
        return Attachment(kind = Attachment.AUDIO, file = recName, ms = ms, wave = squash(levels, 48))
    }

    /** Stops and throws it away. */
    fun cancel() {
        val r = rec ?: return
        rec = null
        main.removeCallbacks(sample)
        try { r.stop() } catch (e: Exception) { }
        r.release()
        recFile?.delete()
    }

    /** [v] boiled down to [n] bars (the loudest in each stretch). */
    fun squash(v: List<Float>, n: Int): FloatArray {
        if (v.isEmpty()) return FloatArray(n) { 0.05f }
        val out = FloatArray(n)
        for (i in 0 until n) {
            val a = i * v.size / n
            val b = maxOf(a + 1, (i + 1) * v.size / n)
            var m = 0f
            for (j in a until minOf(b, v.size)) m = maxOf(m, v[j])
            out[i] = m
        }
        val top = out.maxOrNull()?.takeIf { it > 0.01f } ?: 1f
        for (i in out.indices) out[i] = (out[i] / top).coerceIn(0.06f, 1f)
        return out
    }

    // ---- Playing ----

    private var player: MediaPlayer? = null
    /** Which voice note is playing (its file), or null. */
    var playing: String? = null
        private set
    private val listeners = ArrayList<() -> Unit>()
    fun listen(f: () -> Unit) { listeners.add(f) }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }
    private fun tell() { for (f in ArrayList(listeners)) f() }

    /** How far through the playing one is (0 to 1). */
    fun progress(): Float {
        val p = player ?: return 0f
        return try { p.currentPosition.toFloat() / p.duration.coerceAtLeast(1) } catch (e: Exception) { 0f }
    }

    private val ticking = object : Runnable {
        override fun run() {
            if (player == null) return
            tell()
            main.postDelayed(this, 50)
        }
    }

    /** How far into the playing one it is, in ms (0 if none is playing). */
    fun positionMs(): Long {
        val p = player ?: return 0L
        return try { p.currentPosition.toLong() } catch (e: Exception) { 0L }
    }

    /** Plays [a] from [ms] in (a word tapped in what it says): starts it if it isn't playing. */
    fun seek(ctx: Context, a: Attachment, ms: Long) {
        if (playing != a.file) toggle(ctx, a)
        val p = player ?: return
        if (playing != a.file) return
        try { p.seekTo(ms.coerceAtLeast(0L), MediaPlayer.SEEK_CLOSEST) } catch (e: Exception) { }
        tell()
    }

    /** Plays [a], or pauses it if it's the one playing. */
    fun toggle(ctx: Context, a: Attachment) {
        if (playing == a.file) { stopPlaying(); return }
        stopPlaying()
        val mp = MediaPlayer()
        try {
            mp.setDataSource(Media.file(ctx, a.file).absolutePath)
            mp.setOnCompletionListener { stopPlaying() }
            mp.prepare()
            mp.start()
            player = mp
            playing = a.file
            main.post(ticking)
        } catch (e: Exception) {
            mp.release()
        }
        tell()
    }

    fun stopPlaying() {
        val p = player ?: return
        player = null
        playing = null
        main.removeCallbacks(ticking)
        try { p.stop() } catch (e: Exception) { }
        p.release()
        tell()
    }

    fun duration(ms: Long): String {
        val s = (ms / 1000).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }
}
