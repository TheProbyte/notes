package com.theprobyte.notes

import android.annotation.SuppressLint
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * A video picked for a note becomes a GIF: it plays (quietly, round and round the part you keep), and
 * the strip of its frames below has two handles to choose up to 6 seconds. Make GIF writes it, 10
 * frames a second, with a ring filling as it goes; [done] gets the GIF (null if you left without one),
 * and it lands on the note's canvas like a photo.
 */
@SuppressLint("ViewConstructor")
class VideoGifScreen(host: MainActivity, private val uri: Uri, private val done: (Attachment?) -> Unit) : Screen(host), TextureView.SurfaceTextureListener {
    companion object {
        const val MAX_MS = 6000L
    }

    private val d = resources.displayMetrics.density
    private val frame = FrameLayout(context)
    private val video = TextureView(context)
    private val veil = View(context)
    private val ringBox = Ui.vbox(context)
    private val ring = RingView(context)
    private val ringSays = Ui.text(context, "Making your GIF…", 14f, Fonts.body, Retro.INK).apply { fontFeatureSettings = "tnum" }
    private val dock = Ui.vbox(context)
    private val strip = RangeStrip(context)
    private val says = Ui.text(context, "Reading the video…", 13.5f, Fonts.mono, Retro.DIM).apply { fontFeatureSettings = "tnum" }
    private val make = Ui.button(context, "Make GIF", filled = true) { makeGif() }
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var info: Media.VideoInfo? = null
    private var infoJob: Media.Job? = null
    private var job: Media.Job? = null
    private var fromMs = 0L
    private var toMs = 0L
    private var paused = false
    private var answered = false
    private val tick = Runnable { follow() }

    override val way: Way get() = Way.RISE

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        // The video, its corners rounded like a photo on a canvas.
        frame.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) = o.setRoundRect(0, 0, view.width, view.height, 18 * d)
        }
        frame.clipToOutline = true
        video.surfaceTextureListener = this
        frame.addView(video, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        veil.setBackgroundColor(Retro.withAlpha(Retro.BG, 0.6f))
        veil.visibility = View.GONE
        frame.addView(veil, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        frame.setOnClickListener { playPause() }
        addView(frame, LayoutParams(0, 0))

        ringBox.gravity = Gravity.CENTER_HORIZONTAL
        ringBox.addView(ring, LinearLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt()).apply { bottomMargin = (12 * d).toInt() })
        ringBox.addView(ringSays)
        ringBox.visibility = View.GONE
        addView(ringBox, LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER))

        // The dock: the strip, then back, the kept time, and Make GIF.
        dock.setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (16 * d).toInt())
        dock.addView(strip, LinearLayout.LayoutParams(Ui.MATCH, (64 * d).toInt()).apply { bottomMargin = (12 * d).toInt() })
        val row = Ui.hbox(context)
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() }.apply { size = 52 })
        says.gravity = Gravity.CENTER
        row.addView(says, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        row.addView(make)
        dock.addView(row, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        addView(dock, LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM))
        strip.isEnabled = false
        make.isEnabled = false
        make.alpha = 0.4f
        strip.onChange = { s, e, _ -> moved(s, e) }

        infoJob = Media.videoInfo(context, uri, 10) { got ->
            infoJob = null
            if (got == null) { host.note("Couldn't read that video"); host.pop(); return@videoInfo }
            info = got
            strip.thumbs = got.thumbs
            strip.maxSpan = (MAX_MS.toFloat() / got.ms).coerceAtMost(1f)
            strip.minSpan = (500f / got.ms).coerceAtMost(1f)
            strip.set(0f, strip.maxSpan)
            strip.isEnabled = true
            make.isEnabled = true
            make.alpha = 1f
            fromMs = 0L
            toMs = minOf(got.ms, MAX_MS)
            say()
            requestLayout()
            startPlayer()
        }
    }

    override fun dockHeight(): Int = dock.height

    /** The video fills the room above the dock, in its own shape. */
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        super.onMeasure(wSpec, hSpec)
        val i = info
        val roomTop = (24 * d).toInt()
        val roomW = measuredWidth - (32 * d).toInt()
        val roomH = (measuredHeight - dock.measuredHeight - (20 * d).toInt() - roomTop).coerceAtLeast(1)
        val (w, h) = if (i == null) roomW to (roomW * 9 / 16) else {
            val k = minOf(roomW.toFloat() / i.w, roomH.toFloat() / i.h)
            (i.w * k).toInt().coerceAtLeast(1) to (i.h * k).toInt().coerceAtLeast(1)
        }
        val lp = frame.layoutParams as LayoutParams
        lp.width = w; lp.height = h
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.topMargin = roomTop + (roomH - h) / 2
        frame.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    // ---- Playing ----

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        surface = Surface(st)
        startPlayer()
    }
    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { release(); return true }
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    private fun startPlayer() {
        val s = surface ?: return
        if (info == null || player != null) return
        val mp = MediaPlayer()
        try {
            mp.setDataSource(context, uri)
            mp.setSurface(s)
            // A GIF has no sound: the video plays quietly.
            mp.setVolume(0f, 0f)
            mp.setOnPreparedListener { it.seekTo(fromMs, MediaPlayer.SEEK_CLOSEST); if (!paused) it.start(); post(tick) }
            mp.setOnCompletionListener { it.seekTo(fromMs, MediaPlayer.SEEK_CLOSEST); if (!paused) it.start() }
            mp.prepareAsync()
            player = mp
        } catch (e: Exception) {
            mp.release()
        }
    }

    /** Keeps playing inside the kept part, and moves the strip's line along with it. */
    private fun follow() {
        val mp = player ?: return
        val i = info ?: return
        val at = try { mp.currentPosition.toLong() } catch (e: Exception) { return }
        if (at >= toMs || at < fromMs - 250) mp.seekTo(fromMs, MediaPlayer.SEEK_CLOSEST)
        strip.playhead = at.toFloat() / i.ms
        if (!paused) postDelayed(tick, 40)
    }

    private fun playPause() {
        val mp = player ?: return
        if (job != null) return
        paused = !paused
        try { if (paused) mp.pause() else { mp.start(); removeCallbacks(tick); post(tick) } } catch (e: Exception) { }
        Buzz.buzz(this, Buzz.Kind.TICK)
    }

    private fun moved(s: Float, e: Float) {
        val i = info ?: return
        val f = (s * i.ms).toLong()
        val t = (e * i.ms).toLong()
        val startMoved = f != fromMs
        fromMs = f; toMs = t
        say()
        // You see the frame where you're cutting.
        try { player?.seekTo(if (startMoved) f else maxOf(f, t - 300), MediaPlayer.SEEK_CLOSEST) } catch (x: Exception) { }
    }

    private fun say() {
        says.text = "%s – %s · %.1f s".format(clock(fromMs), clock(toMs), (toMs - fromMs) / 1000f)
    }

    private fun clock(ms: Long): String {
        val s = (ms / 1000).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    // ---- Making it ----

    private fun makeGif() {
        if (job != null || info == null) return
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        try { player?.pause() } catch (e: Exception) { }
        paused = true
        strip.isEnabled = false
        make.isEnabled = false
        make.alpha = 0.4f
        ring.progress = 0f
        ringSays.text = "Making your GIF…"
        veil.visibility = View.VISIBLE
        Motion.show(ringBox, true)
        job = Media.videoGif(context, uri, fromMs, toMs, { k -> ring.progress = k; ringSays.text = "Making your GIF… ${(k * 100).toInt()}%" }) { a ->
            job = null
            if (a == null) {
                host.note("Couldn't make a GIF from that video")
                veil.visibility = View.GONE
                Motion.show(ringBox, false)
                strip.isEnabled = true
                make.isEnabled = true
                make.alpha = 1f
                return@videoGif
            }
            answer(a)
            host.pop()
        }
    }

    private fun answer(a: Attachment?) {
        if (answered) return
        answered = true
        done(a)
    }

    private fun release() {
        removeCallbacks(tick)
        player?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
        player = null
        surface?.release()
        surface = null
    }

    override fun onBack(): Boolean = false

    override fun onLeaving() {
        infoJob?.stop()
        job?.stop()
        job = null
        release()
        answer(null)
    }

    /** For screenshots: the part kept pulled in a little. */
    fun demoRange() {
        postDelayed({
            if (info == null) return@postDelayed
            strip.set(0.15f, (0.15f + strip.maxSpan * 0.7f).coerceAtMost(1f))
            moved(strip.start, strip.end)
        }, 1500)
    }
}
