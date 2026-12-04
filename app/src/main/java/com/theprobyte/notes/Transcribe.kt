package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.Executors

/**
 * Voice notes written out, on the phone only: the recording is read back as plain sound and handed to
 * Android's offline speech recognition (never anything online), a minute or so at a time. Each word
 * keeps when it was said, so the voice row can light it while it plays and jump there when tapped.
 * If the phone has no offline speech set up, it says so quietly and leaves the note as it is.
 */
object Transcribe {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val work = Executors.newSingleThreadExecutor()
    private val running = HashSet<String>()
    private val listeners = ArrayList<() -> Unit>()
    /** Said once a visit, after a recording: not after every one. */
    private var toldMissing = false

    const val RATE = 16000
    /** Longer recordings are written out as far as 20 minutes in. */
    private const val MAX_MS = 20 * 60_000L

    fun listen(f: () -> Unit) { listeners.add(f) }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }
    private fun tell() { for (f in ArrayList(listeners)) f() }

    /** Is [a] being written out right now? */
    fun busy(a: Attachment) = a.file in running

    /** Can this phone write speech out without the internet? */
    fun available(ctx: Context): Boolean = try { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) } catch (e: Exception) { false }

    /**
     * Writes [a] out into its [Attachment.transcript] and [Attachment.words], then [done] (on the main
     * thread) so the note can be kept. [asked]: you asked for it (rather than it following a recording),
     * so anything that goes wrong is always said, through [say].
     */
    fun start(ctx: Context, a: Attachment, asked: Boolean, say: (String) -> Unit, done: () -> Unit) {
        if (busy(a)) return
        val app = ctx.applicationContext
        if (!available(app)) {
            if (asked || !toldMissing) say("Writing out needs the phone's offline speech; it isn't set up")
            toldMissing = true
            return
        }
        running.add(a.file)
        tell()
        if (asked) say("Writing it out…")
        val f = Media.file(app, a.file)
        work.execute {
            val pcm = try { decode(f.absolutePath) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            main.post {
                if (pcm == null || pcm.size == 0) { finish(a); say("Couldn't read that voice note"); return@post }
                Session(app, a, pcm) { text, words, err ->
                    when {
                        err != null -> say(err)
                        text.isBlank() -> if (asked) say("No words found in that one")
                        else -> { a.transcript = text; a.words = words; done() }
                    }
                    finish(a)
                }.next()
            }
        }
    }

    private fun finish(a: Attachment) {
        running.remove(a.file)
        tell()
    }

    // ---- Reading the recording back as 16 kHz mono sound ----

    /** [path] read back as 16 kHz mono sound (at most 20 minutes of it); throws if it can't be. */
    fun decode(path: String): Speech.Pcm {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(path)
            var track = -1
            for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
            if (track < 0) throw java.io.IOException("no sound")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floats = false
            val out = Speech.Pcm()
            var rs = Speech.Resampler(rate, RATE)
            val info = MediaCodec.BufferInfo()
            val limit = MAX_MS * RATE / 1000
            var mono = ShortArray(4096)
            var inDone = false
            while (true) {
                if (!inDone) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    floats = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    if (out.size == 0) rs = Speech.Resampler(rate, RATE)
                } else if (o >= 0) {
                    val b = c.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder())
                    b.position(info.offset)
                    b.limit(info.offset + info.size)
                    // Every channel mixed into one.
                    val frames = info.size / ((if (floats) 4 else 2) * channels)
                    if (mono.size < frames) mono = ShortArray(frames)
                    if (floats) {
                        val fb = b.asFloatBuffer()
                        for (k in 0 until frames) { var sum = 0f; for (ch in 0 until channels) sum += fb.get(); mono[k] = (sum / channels * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
                    } else {
                        val sb = b.asShortBuffer()
                        for (k in 0 until frames) { var sum = 0; for (ch in 0 until channels) sum += sb.get(); mono[k] = (sum / channels).toShort() }
                    }
                    rs.push(mono, frames, out)
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || out.size >= limit) break
                }
            }
            return out
        } finally {
            try { codec?.stop() } catch (e: Exception) { }
            codec?.release()
            ex.release()
        }
    }

    // ---- Writing it out, a stretch at a time ----

    /**
     * One recording through the recognizer: cut where it's quiet into stretches of under a minute,
     * each fed in turn through a pipe as 16-bit mono sound. [done] gets the words and their times
     * (or why not).
     */
    private class Session(val ctx: Context, val a: Attachment, val pcm: Speech.Pcm, val done: (String, LongArray, String?) -> Unit) {
        private val cuts = Speech.cuts(pcm.a, pcm.size, RATE)
        private var at = 0
        private val text = ArrayList<String>()
        private val times = ArrayList<Long>()
        private var rec: SpeechRecognizer? = null
        private var pipe: Array<ParcelFileDescriptor>? = null
        // What this stretch said: each result's words, and their times if the recognizer gave them.
        private val heard = ArrayList<Pair<List<String>, LongArray?>>()
        private var stretchDone = false
        private val guard = Runnable { endStretch(null) }

        fun next() {
            if (at >= cuts.size - 1) { done(text.joinToString(" "), times.toLongArray(), null); return }
            val from = cuts[at]
            val to = cuts[at + 1]
            heard.clear()
            stretchDone = false
            val r = try { SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) } catch (e: Exception) { null }
            if (r == null) { done("", LongArray(0), "Writing out needs the phone's offline speech; it isn't set up"); return }
            rec = r
            val p = ParcelFileDescriptor.createPipe()
            pipe = p
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onSegmentResults(b: Bundle) { take(b) }
                override fun onEndOfSegmentedSession() { endStretch(null) }
                override fun onResults(b: Bundle?) { if (b != null) take(b); endStretch(null) }
                override fun onError(error: Int) {
                    endStretch(when (error) {
                        // Nothing said in this stretch: carry on with the next.
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "Writing out needs the phone's offline speech for your language; it isn't set up"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Writing out needs the microphone allowed for Notes"
                        else -> "Couldn't write that voice note out"
                    })
                }
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, p[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                // The whole stretch, however many pauses it has, in pieces as they're ready.
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            if (Build.VERSION.SDK_INT >= 34) i.putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
            try { r.startListening(i) } catch (e: Exception) { endStretch("Couldn't write that voice note out"); return }
            // The sound goes in from the background; the end of the pipe tells it the stretch is over.
            val out = p[1]
            // Its own thread: writing waits while the recognizer reads.
            Thread {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(out).use { o ->
                        val buf = ByteArray(8192)
                        var k = from
                        while (k < to) {
                            val n = minOf(buf.size / 2, to - k)
                            for (j in 0 until n) { val v = pcm.a[k + j].toInt(); buf[2 * j] = v.toByte(); buf[2 * j + 1] = (v shr 8).toByte() }
                            o.write(buf, 0, 2 * n)
                            k += n
                        }
                    }
                } catch (e: Exception) { }
            }.start()
            // A stretch that never finishes is given up on (twice its length, and half a minute more).
            main.postDelayed(guard, (to - from) * 2000L / RATE + 30_000L)
        }

        private fun take(b: Bundle) {
            val words = ArrayList<String>()
            var stamps: LongArray? = null
            if (Build.VERSION.SDK_INT >= 34) {
                val parts = b.getParcelableArrayList(SpeechRecognizer.RECOGNITION_PARTS, android.speech.RecognitionPart::class.java)
                if (!parts.isNullOrEmpty()) {
                    val t = ArrayList<Long>()
                    for (part in parts) {
                        val w = Speech.words(part.formattedText ?: part.rawText)
                        for (x in w) { words.add(x); t.add(part.timestampMillis) }
                    }
                    stamps = t.toLongArray()
                }
            }
            if (words.isEmpty()) {
                val s = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                words.addAll(Speech.words(s))
            }
            if (words.isNotEmpty()) heard.add(words to stamps)
        }

        private fun endStretch(err: String?) {
            if (stretchDone) return
            stretchDone = true
            main.removeCallbacks(guard)
            try { rec?.destroy() } catch (e: Exception) { }
            rec = null
            pipe?.let { for (x in it) try { x.close() } catch (e: Exception) { } }
            pipe = null
            if (err != null) { done("", LongArray(0), err); return }
            val from = cuts[at]
            val to = cuts[at + 1]
            val startMs = from * 1000L / RATE
            val endMs = to * 1000L / RATE
            val all = heard.flatMap { it.first }
            val stamps = if (heard.all { it.second != null }) heard.flatMap { it.second!!.toList() }.toLongArray() else null
            // The recognizer's own times if they make sense; otherwise spread over where there was sound.
            val ok = stamps != null && Speech.sane(stamps, endMs - startMs)
            val t = if (ok) LongArray(stamps!!.size) { startMs + stamps[it] } else {
                val (vs, ve) = Speech.voiced(pcm.a, from, to, RATE)
                Speech.spread(all, vs, ve)
            }
            text.addAll(all)
            for (x in t) times.add(x)
            at++
            main.post { next() }
        }
    }
}

/** The parts of writing out that are plain arithmetic (tested off the phone). */
object Speech {
    /** Sound as 16-bit samples, growing as it's added to. */
    class Pcm {
        var a = ShortArray(16000 * 20)
            private set
        var size = 0
            private set
        fun add(v: Int) {
            if (size == a.size) a = a.copyOf(a.size * 2)
            a[size++] = v.coerceIn(-32768, 32767).toShort()
        }
    }

    /** Changes the sample rate from [from] to [to] as sound streams through, a straight line between samples. */
    class Resampler(from: Int, to: Int) {
        private val step = from.toDouble() / to
        private var pos = 0.0
        private var last = 0
        private var started = false

        fun push(x: ShortArray, n: Int, out: Pcm) {
            if (n <= 0) return
            // The very first sample stands at x[0] itself.
            if (!started) { started = true; last = x[0].toInt(); pos = 1.0 }
            // The samples are last, then x[0] to x[n - 1]: pos counts from last.
            while (pos + 1 <= n) {
                val i = pos.toInt()
                val f = pos - i
                val a = if (i == 0) last else x[i - 1].toInt()
                val b = x[i].toInt()
                out.add((a + (b - a) * f).toInt())
                pos += step
            }
            pos -= n
            last = x[n - 1].toInt()
        }
    }

    /** [s]'s words: split on spaces, none empty. */
    fun words(s: String?): List<String> = s.orEmpty().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    /**
     * Where to cut [n] samples of [pcm] (at [rate]) into stretches of at most [maxMs]: in the quietest
     * fifth of a second of the last [lookMs] before each limit. Starts with 0 and ends with [n].
     */
    fun cuts(pcm: ShortArray, n: Int, rate: Int, maxMs: Int = 50_000, lookMs: Int = 15_000): IntArray {
        val out = arrayListOf(0)
        val max = (maxMs.toLong() * rate / 1000).toInt()
        val look = (lookMs.toLong() * rate / 1000).toInt().coerceAtMost(max / 2)
        val win = rate / 5
        val hop = rate / 50
        var start = 0
        while (n - start > max) {
            var best = start + max
            var bestE = Long.MAX_VALUE
            var w = start + max - look
            while (w + win <= start + max) {
                var e = 0L
                var k = w
                while (k < w + win) { val v = pcm[k].toLong(); e += v * v; k += 4 }
                if (e < bestE) { bestE = e; best = w + win / 2 }
                w += hop
            }
            out.add(best)
            start = best
        }
        out.add(n)
        return out.toIntArray()
    }

    /** Where there's sound between samples [from] and [to]: its first and last 20ms with any, in ms from the very start. */
    fun voiced(pcm: ShortArray, from: Int, to: Int, rate: Int): Pair<Long, Long> {
        val win = (rate / 50).coerceAtLeast(1)
        val n = ((to - from) / win).coerceAtLeast(0)
        if (n == 0) return from * 1000L / rate to to * 1000L / rate
        val rms = DoubleArray(n) { i ->
            var e = 0.0
            for (k in from + i * win until from + (i + 1) * win) { val v = pcm[k].toDouble(); e += v * v }
            Math.sqrt(e / win)
        }
        val top = rms.maxOrNull() ?: 0.0
        val gate = maxOf(300.0, top * 0.1)
        val first = rms.indexOfFirst { it >= gate }
        val last = rms.indexOfLast { it >= gate }
        if (first < 0) return from * 1000L / rate to to * 1000L / rate
        return (from + first * win) * 1000L / rate to (from + (last + 1) * win) * 1000L / rate
    }

    /** When each of [words] starts, if they're said evenly from [startMs] to [endMs], longer words taking longer. */
    fun spread(words: List<String>, startMs: Long, endMs: Long): LongArray {
        val weights = words.map { it.length + 2 }
        val total = weights.sum().coerceAtLeast(1)
        var run = 0
        return LongArray(words.size) { i ->
            val t = startMs + (endMs - startMs) * run / total
            run += weights[i]
            t
        }
    }

    /** Word times from the recognizer that can be trusted: never going back, and inside the stretch (a second's grace). */
    fun sane(t: LongArray, lengthMs: Long): Boolean {
        if (t.isEmpty()) return false
        var prev = -1L
        for (x in t) { if (x < prev || x < 0 || x > lengthMs + 1000) return false; prev = x }
        // All at the very start isn't timing at all.
        return t.size == 1 || t.last() > t.first()
    }

    /** The word being said at [ms]: the last to start at or before it (-1 before the first). */
    fun wordAt(times: LongArray, ms: Long): Int {
        var lo = 0
        var hi = times.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (times[mid] <= ms) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }
}

/**
 * What a voice note says, in small words under its waveform: while it plays the word being said
 * lights up, and tapping a word plays from there.
 */
@SuppressLint("ViewConstructor")
class SaidView(ctx: Context, private val a: Attachment) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f, resources.displayMetrics) }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var words: List<String> = emptyList()
    private var times = LongArray(0)
    // Where each word sits: x, baseline y, width.
    private var xs = FloatArray(0)
    private var ys = FloatArray(0)
    private var ws = FloatArray(0)
    private var laidFor = -1
    private var lit = -1
    /** For screenshots: this word lit, as if playing. */
    var demoLit = -1
        set(v) { field = v; lit = v; invalidate() }
    private val listen: () -> Unit = { sync() }

    fun bind() {
        words = Speech.words(a.transcript)
        times = if (a.words.size == words.size) a.words else Speech.spread(words, 0, a.ms)
        laidFor = -1
        requestLayout()
        invalidate()
    }

    init { bind() }

    private val line get() = ink.fontSpacing * 1.12f

    private fun lay(width: Int) {
        if (laidFor == width) return
        laidFor = width
        xs = FloatArray(words.size); ys = FloatArray(words.size); ws = FloatArray(words.size)
        val space = ink.measureText(" ")
        var x = 0f
        var y = -ink.ascent()
        for ((i, w) in words.withIndex()) {
            val ww = ink.measureText(w)
            if (x > 0f && x + ww > width) { x = 0f; y += line }
            xs[i] = x; ys[i] = y; ws[i] = ww
            x += ww + space
        }
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        lay(w)
        val h = if (words.isEmpty()) 0 else (ys.last() + ink.descent() + 4 * d).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(c: Canvas) {
        lay(width)
        for (i in words.indices) {
            if (i == lit) {
                // The word being said: lit in the accent, a soft glow behind it.
                r.set(xs[i] - 3 * d, ys[i] + ink.ascent() - 1 * d, xs[i] + ws[i] + 3 * d, ys[i] + ink.descent() + 1 * d)
                glow.color = Retro.withAlpha(Retro.MUSTARD, 0.22f)
                c.drawRoundRect(r, 6 * d, 6 * d, glow)
                ink.color = Retro.INK
            } else ink.color = if (lit >= 0 && i < lit) Retro.withAlpha(Retro.INK, 0.78f) else Retro.DIM
            c.drawText(words[i], xs[i], ys[i], ink)
        }
    }

    /** Lights the word being said now; redraws only when that changes. */
    private fun sync() {
        if (demoLit >= 0) return
        val now = if (Voice.playing == a.file) Speech.wordAt(times, Voice.positionMs()) else -1
        if (now != lit) { lit = now; invalidate() }
    }

    private var downX = 0f
    private var downY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; return words.isNotEmpty() }
            MotionEvent.ACTION_UP -> {
                if (kotlin.math.hypot(e.x - downX, e.y - downY) > 12 * d) return true
                val i = hit(e.x, e.y)
                if (i >= 0) {
                    Buzz.buzz(this, Buzz.Kind.TICK)
                    Voice.seek(context, a, times[i])
                }
            }
        }
        return true
    }

    /** The word under a finger at [x], [y] (a little generous), or -1. */
    private fun hit(x: Float, y: Float): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in words.indices) {
            val cy = ys[i] + (ink.ascent() + ink.descent()) / 2f
            if (kotlin.math.abs(y - cy) > line * 0.7f) continue
            val dx = if (x < xs[i]) xs[i] - x else if (x > xs[i] + ws[i]) x - xs[i] - ws[i] else 0f
            if (dx < bestD) { bestD = dx; best = i }
        }
        return if (bestD < 24 * d) best else -1
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Voice.listen(listen); sync() }
    override fun onDetachedFromWindow() { Voice.unlisten(listen); super.onDetachedFromWindow() }
}

/**
 * A voice note in a note: its row (play, waveform, length), then what it says, or a quiet
 * "Write it out" for one that hasn't been ([onWrite]; none in the trash).
 */
@SuppressLint("ViewConstructor")
class VoiceNote(ctx: Context, val a: Attachment, onRemove: ((Attachment) -> Unit)?, private val onWrite: ((Attachment) -> Unit)?) : android.widget.LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    val row = VoiceRow(ctx, a, onRemove)
    val said = SaidView(ctx, a)
    private val write = Ui.text(ctx, "Write it out", 13f, Fonts.bodyMedium, Retro.DIM)
    private val listen: () -> Unit = { sync() }

    init {
        orientation = VERTICAL
        addView(row, LayoutParams(Ui.MATCH, Ui.WRAP))
        addView(said, LayoutParams(Ui.MATCH, Ui.WRAP).apply { topMargin = (8 * d).toInt(); leftMargin = (14 * d).toInt(); rightMargin = (14 * d).toInt() })
        write.setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (4 * d).toInt())
        Ui.pressable(write)
        write.setOnClickListener { if (!Transcribe.busy(a)) { Buzz.buzz(it, Buzz.Kind.TICK); onWrite?.invoke(a) } }
        addView(write, LayoutParams(Ui.WRAP, Ui.WRAP))
        sync()
    }

    private fun sync() {
        val has = a.transcript.isNotBlank()
        said.visibility = if (has) View.VISIBLE else View.GONE
        if (has) said.bind()
        val busy = Transcribe.busy(a)
        write.text = if (busy) "Writing it out…" else "Write it out"
        write.alpha = if (busy) 0.6f else 1f
        write.visibility = if ((!has || busy) && (onWrite != null || busy)) View.VISIBLE else View.GONE
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Transcribe.listen(listen); sync() }
    override fun onDetachedFromWindow() { Transcribe.unlisten(listen); super.onDetachedFromWindow() }
}
