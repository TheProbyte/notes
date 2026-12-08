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
 * sampled as it goes for the waveform; paused and carried on; kept going with the screen off or in
 * another app ([RecordService]). Played back one at a time.
 */
object Voice {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    // ---- Recording ----

    private var rec: MediaRecorder? = null
    private var recFile: File? = null
    private var recName = ""
    private var started = 0L
    private var pausedAt = 0L
    private var pausedFor = 0L
    private val levels = ArrayList<Float>()
    private var app: Context? = null
    /** Hears the loudness (0 to 1) and how long it's been, every 60ms while recording. */
    var onLevel: ((Float, Long) -> Unit)? = null
    /** How loud it is right now (0 to 1) while recording; 0 while paused or not recording. */
    var level = 0f
        private set
    val recording get() = rec != null
    /** Paused (the time stands still until you carry on). */
    var paused = false
        private set
    /** The note being recorded into: a recording stopped from its notification is kept there. */
    var target: Note? = null
        private set
    private val recListeners = ArrayList<() -> Unit>()
    /** Hears when recording starts, pauses, carries on or ends. */
    fun listenRecording(f: () -> Unit) { recListeners.add(f) }
    fun unlistenRecording(f: () -> Unit) { recListeners.remove(f) }
    private fun told() { for (f in ArrayList(recListeners)) f() }
    private val keptListeners = ArrayList<(Note, Attachment) -> Unit>()
    /** Hears when a recording stopped outside the note (its notification) has been kept in its note. */
    fun listenKept(f: (Note, Attachment) -> Unit) { keptListeners.add(f) }
    fun unlistenKept(f: (Note, Attachment) -> Unit) { keptListeners.remove(f) }

    /** How long it's been recording, not counting pauses. */
    fun elapsed(): Long {
        if (rec == null) return 0L
        val now = SystemClock.elapsedRealtime()
        return now - started - pausedFor - (if (paused) now - pausedAt else 0L)
    }

    private val sample = object : Runnable {
        override fun run() {
            val r = rec ?: return
            if (!paused) {
                val amp = try { r.maxAmplitude } catch (e: Exception) { 0 }
                // A soft curve, so quiet speech still shows as more than a flat line.
                val v = Math.sqrt((amp / 32767.0).coerceIn(0.0, 1.0)).toFloat()
                levels.add(v)
                level = v
                onLevel?.invoke(v, elapsed())
            } else level = 0f
            main.postDelayed(this, 60)
        }
    }

    /**
     * Starts recording into [into]; false if the microphone couldn't be opened. It carries on with the
     * screen off or in another app (see [RecordService]), so start it only while Notes is on screen.
     */
    fun start(ctx: Context, into: Note): Boolean {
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
            paused = false
            pausedFor = 0L
            target = into
            app = ctx.applicationContext
            main.post(sample)
            RecordService.begin(ctx)
            told()
            true
        } catch (e: Exception) {
            try { r.release() } catch (x: Exception) { }
            f.delete()
            false
        }
    }

    /** Pauses (the recording keeps what it has; [resume] carries on in the same file). */
    fun pause() {
        val r = rec ?: return
        if (paused) return
        try { r.pause() } catch (e: Exception) { return }
        paused = true
        pausedAt = SystemClock.elapsedRealtime()
        told()
    }

    fun resume() {
        val r = rec ?: return
        if (!paused) return
        try { r.resume() } catch (e: Exception) { return }
        pausedFor += SystemClock.elapsedRealtime() - pausedAt
        paused = false
        told()
    }

    /** Stops and keeps it: the attachment, or null if nothing usable was recorded. */
    fun stop(): Attachment? {
        val r = rec ?: return null
        val ms = elapsed()
        rec = null
        paused = false
        target = null
        main.removeCallbacks(sample)
        val ok = try { r.stop(); true } catch (e: Exception) { false }
        r.release()
        ended()
        val f = recFile
        if (!ok || ms < 600 || f == null || !f.exists()) { f?.delete(); return null }
        return Attachment(kind = Attachment.AUDIO, file = recName, ms = ms, wave = squash(levels, 48))
    }

    /**
     * Stopped from outside the note (its notification, with Notes perhaps not on screen): kept in the note
     * it was for, written out, and the note, if it's open, shows it. False if it was too short to keep.
     */
    fun stopAndKeep(ctx: Context): Boolean {
        val n = target ?: return false
        val a = stop() ?: return false
        val app = ctx.applicationContext
        n.attachments.add(a)
        Store.put(app, n)
        for (f in ArrayList(keptListeners)) f(n, a)
        if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            Transcribe.start(app, a, false, { }) { if (n.attachments.any { it === a }) Store.put(app, n, touch = false) }
        return true
    }

    /** Stops and throws it away. */
    fun cancel() {
        val r = rec ?: return
        rec = null
        paused = false
        target = null
        main.removeCallbacks(sample)
        try { r.stop() } catch (e: Exception) { }
        r.release()
        recFile?.delete()
        ended()
    }

    private fun ended() {
        level = 0f
        app?.let { RecordService.end(it) }
        told()
    }

    // ---- Sound shared from another app ----

    private val work by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

    /** The file ending for a kind of sound (or the name it came with). */
    fun ending(mime: String, name: String): String = when (mime.lowercase()) {
        "audio/mpeg", "audio/mp3" -> ".mp3"
        "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/aac-adts" -> ".m4a"
        "audio/aac" -> ".aac"
        "audio/ogg", "audio/opus", "application/ogg" -> ".ogg"
        "audio/wav", "audio/x-wav", "audio/wave" -> ".wav"
        "audio/amr" -> ".amr"
        "audio/3gpp" -> ".3gp"
        "audio/flac", "audio/x-flac" -> ".flac"
        else -> name.substringAfterLast('.', "").lowercase().takeIf { it in setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "amr", "3gp", "flac") }?.let { ".$it" } ?: ".m4a"
    }

    /**
     * Sound shared in (a voice message, a recording from another app), copied into Notes' storage as a
     * voice note, with its length and its loudness for the waveform; [done] gets it (on the main thread),
     * or null if it couldn't be copied. If it can't be read back for its waveform it's kept anyway, flat.
     */
    fun importAudio(ctx: Context, uri: android.net.Uri, mime: String, name: String, done: (Attachment?) -> Unit) {
        val app = ctx.applicationContext
        work.execute {
            val a = try {
                val file = newId() + ending(mime, name)
                val out = Media.file(app, file)
                val tmp = File(out.parentFile, "$file.part")
                var total = 0L
                app.contentResolver.openInputStream(uri)!!.use { inp ->
                    tmp.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val k = inp.read(buf)
                            if (k < 0) break
                            total += k
                            // At most 300 MB: more than a few hours of speech.
                            if (total > 300L * 1024 * 1024) throw java.io.IOException("too big")
                            o.write(buf, 0, k)
                        }
                    }
                }
                if (total == 0L || !tmp.renameTo(out)) { tmp.delete(); throw java.io.IOException("empty") }
                val ms = try {
                    android.media.MediaMetadataRetriever().use { r -> r.setDataSource(out.absolutePath); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L }
                } catch (e: Exception) { 0L }
                val wave = try { waveOf(Transcribe.decode(out.absolutePath)) } catch (e: Exception) { squash(emptyList(), 48) } catch (e: OutOfMemoryError) { squash(emptyList(), 48) }
                Attachment(kind = Attachment.AUDIO, file = file, ms = ms, wave = wave)
            } catch (e: Exception) { null }
            main.post { done(a) }
        }
    }

    /** 48 bars of loudness from decoded sound (the loudest in each stretch, on the same soft curve as recording). */
    fun waveOf(pcm: Speech.Pcm): FloatArray {
        val n = pcm.size
        if (n == 0) return squash(emptyList(), 48)
        val step = maxOf(1, n / 480)
        val v = ArrayList<Float>(n / step + 1)
        var i = 0
        while (i < n) {
            var m = 0
            val end = minOf(n, i + step)
            for (j in i until end) { val x = kotlin.math.abs(pcm.a[j].toInt()); if (x > m) m = x }
            v.add(Math.sqrt(m / 32767.0).toFloat())
            i = end
        }
        return squash(v, 48)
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
    private var playWave: FloatArray? = null

    /** How loud the playing voice note is where it's got to (0 to 1, from its kept waveform); 0 if none is playing. */
    fun playLevel(): Float {
        val w = playWave ?: return 0f
        if (player == null) return 0f
        if (w.isEmpty()) return 0.4f
        return w[(progress() * w.size).toInt().coerceIn(0, w.size - 1)]
    }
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
            playWave = a.wave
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

/**
 * Keeps a recording going with the screen off or in another app: a foreground service for the
 * microphone, started while Notes is on screen. Its notification shows the running time, Pause (or
 * Carry on) and Stop; tapping it opens the note. Stopped there, the voice note is kept in its note.
 * A locked note's recording says nothing of the note.
 */
class RecordService : android.app.Service() {
    companion object {
        private const val CHANNEL = "recording"
        const val ID = 0x5EC0
        const val ACTION_PAUSE = "com.theprobyte.notes.REC_PAUSE"
        const val ACTION_RESUME = "com.theprobyte.notes.REC_RESUME"
        const val ACTION_STOP = "com.theprobyte.notes.REC_STOP"

        fun begin(ctx: Context) {
            try { ctx.startForegroundService(android.content.Intent(ctx, RecordService::class.java)) } catch (e: Exception) { }
        }

        /** Set once the service is in the foreground; until then it stops itself when it starts (Android insists it starts first). */
        @Volatile private var up = false

        fun end(ctx: Context) {
            if (!up) return
            try { ctx.stopService(android.content.Intent(ctx, RecordService::class.java)) } catch (e: Exception) { }
        }

        private fun channel(ctx: Context) {
            val nm = ctx.getSystemService(android.app.NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) != null) return
            val ch = android.app.NotificationChannel(CHANNEL, "Recording", android.app.NotificationManager.IMPORTANCE_LOW)
            ch.description = "While a voice note is being recorded"
            ch.setSound(null, null)
            nm.createNotificationChannel(ch)
        }

        /** The notification for a recording into [n], [ms] in, running or [paused]. */
        fun build(ctx: Context, n: Note?, ms: Long, paused: Boolean): android.app.Notification {
            channel(ctx)
            fun act(action: String, code: Int) = android.app.PendingIntent.getService(ctx, code,
                android.content.Intent(ctx, RecordService::class.java).setAction(action),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            val open = android.app.PendingIntent.getActivity(ctx, ID,
                android.content.Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN)
                    .putExtra(Reminders.EXTRA_NOTE, n?.id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            // A locked note's name stays out of the shade.
            val name = if (n == null || n.locked) "" else Sort.name(n).take(60)
            val b = android.app.Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(Retro.BRICK)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(android.app.Notification.CATEGORY_PROGRESS)
                .setContentIntent(open)
                .setContentTitle(if (paused) "Recording paused at ${Voice.duration(ms)}" else "Recording a voice note")
                .setContentText(name.ifEmpty { if (paused) "Carry on when you're ready" else null })
                .addAction(android.app.Notification.Action.Builder(null, if (paused) "Carry on" else "Pause",
                    act(if (paused) ACTION_RESUME else ACTION_PAUSE, ID + 1)).build())
                .addAction(android.app.Notification.Action.Builder(null, "Stop", act(ACTION_STOP, ID + 2)).build())
                .setForegroundServiceBehavior(android.app.Notification.FOREGROUND_SERVICE_IMMEDIATE)
            // The time counts up on its own while it runs; paused, it stands still in the title.
            if (!paused) b.setUsesChronometer(true).setWhen(System.currentTimeMillis() - ms).setShowWhen(true)
            else b.setShowWhen(false)
            return b.build()
        }
    }

    private val update: () -> Unit = { refresh() }

    override fun onCreate() {
        super.onCreate()
        Voice.listenRecording(update)
    }

    override fun onDestroy() {
        up = false
        Voice.unlistenRecording(update)
        super.onDestroy()
    }

    override fun onBind(i: android.content.Intent?): android.os.IBinder? = null

    override fun onStartCommand(i: android.content.Intent?, flags: Int, startId: Int): Int {
        // In the foreground first, every time (Android asks that of a service started this way), then what was asked.
        if (!up) try {
            startForeground(ID, build(this, Voice.target, Voice.elapsed(), Voice.paused), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            up = true
        } catch (e: Exception) {
            // Not allowed now (Notes wasn't on screen): it records while Notes is open, as before.
            stopSelf()
            return START_NOT_STICKY
        }
        when (i?.action) {
            ACTION_PAUSE -> Voice.pause()
            ACTION_RESUME -> Voice.resume()
            ACTION_STOP -> {
                // Kept in its note, even with Notes in the background.
                if (Voice.recording && !Voice.stopAndKeep(this)) Voice.cancel()
            }
        }
        if (!Voice.recording) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun refresh() {
        if (!Voice.recording) return
        try { getSystemService(android.app.NotificationManager::class.java)?.notify(ID, build(this, Voice.target, Voice.elapsed(), Voice.paused)) } catch (e: SecurityException) { }
    }
}
