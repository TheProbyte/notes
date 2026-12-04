package com.theprobyte.notes

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/**
 * YouTube links: which video, and from where. A link written or pasted into a note's words becomes a
 * video of its own there ([Block.VIDEO], keeping the link as it was written).
 */
object YouTube {
    /** A video: its 11-letter id, where to start (seconds), and where its link sits in the words. */
    data class Clip(val id: String, val startSec: Int, val range: IntRange)

    // youtube.com/watch?v=, /shorts/, /embed/, /live/ (www., m., music.), youtube-nocookie.com/embed/, youtu.be/.
    private val LINK = Regex(
        """(?i)\b(?:https?://)?(?:(?:www|m|music)\.)?(?:youtube(?:-nocookie)?\.com/(?:watch/?\?(?:[^\s#]*?&)?v=|shorts/|embed/|live/|v/)|youtu\.be/)""" +
            """([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])[^\s<>"'\]]*"""
    )
    private val START = Regex("""[?&#](?:t|start)=([0-9hmsHMS]+)""")
    private val HMS = Regex("""(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s?)?""", RegexOption.IGNORE_CASE)
    private const val TRAILING = ".,;:!?)"

    /** Every YouTube video linked in [text], in order, each once (or every link, with [once] false). */
    fun find(text: CharSequence, once: Boolean = true): List<Clip> {
        if (!text.contains("youtu", ignoreCase = true)) return emptyList()
        val out = ArrayList<Clip>()
        for (m in LINK.findAll(text)) {
            val id = m.groupValues[1]
            if (once && out.any { it.id == id }) continue
            // A link at the end of a sentence doesn't take the full stop with it.
            var end = m.range.last + 1
            while (end > m.groups[1]!!.range.last + 1 && text[end - 1] in TRAILING) end--
            val link = text.subSequence(m.range.first, end).toString()
            out.add(Clip(id, START.find(link)?.let { seconds(it.groupValues[1]) } ?: 0, m.range.first until end))
        }
        return out
    }

    /** Whether a note has a video (or words that link to one, not yet made into one). */
    fun any(n: Note): Boolean = n.sealed == null && (n.page.floats.any { it.kind == Block.VIDEO } || n.blocks.any { it.kind == Block.VIDEO || (it.kind == Block.TEXT && find(it.text).isNotEmpty()) })

    /** Where [text] is cut for its videos: the words between links, and each link ([Link]) on its own. */
    sealed class Piece {
        class Words(val start: Int, val end: Int) : Piece()
        class Link(val clip: Clip) : Piece()
    }

    /**
     * [text] cut at its YouTube links (those [take] agrees to): the words before a link stay before it, what
     * follows goes after it, and the spaces and one line break on each side go with the link. Empty if
     * there's no link to take.
     */
    fun pieces(text: String, take: (Clip) -> Boolean = { true }): List<Piece> {
        val out = ArrayList<Piece>()
        var pos = 0
        for (c in find(text, once = false)) {
            if (c.range.first < pos || !take(c)) continue
            var a = c.range.first
            while (a > pos && (text[a - 1] == ' ' || text[a - 1] == '\t')) a--
            if (a > pos && text[a - 1] == '\n') a--
            if (a > pos) out.add(Piece.Words(pos, a))
            out.add(Piece.Link(c))
            var z = c.range.last + 1
            while (z < text.length && (text[z] == ' ' || text[z] == '\t')) z++
            if (z < text.length && text[z] == '\n') z++
            pos = z
        }
        if (out.isNotEmpty() && pos < text.length) out.add(Piece.Words(pos, text.length))
        return out
    }

    /** The video a [Block.VIDEO] shows. */
    fun clipOf(b: Block): Clip = find(b.text).firstOrNull() ?: Clip("", 0, 0 until 0)

    /** "90", "90s", "1m30s", "1h2m3s" as seconds (0 if it isn't a time). */
    fun seconds(s: String): Int {
        s.toIntOrNull()?.let { return it.coerceAtLeast(0) }
        val m = HMS.matchEntire(s) ?: return 0
        val (h, mi, se) = m.destructured
        if (h.isEmpty() && mi.isEmpty() && se.isEmpty()) return 0
        return (h.toIntOrNull() ?: 0) * 3600 + (mi.toIntOrNull() ?: 0) * 60 + (se.toIntOrNull() ?: 0)
    }

    /** "1:30", "1:02:03". */
    fun clock(sec: Int): String =
        if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60) else "%d:%02d".format(sec / 60, sec % 60)

    /** The player, from youtube-nocookie: only the video's id (and where to start) goes to YouTube. */
    fun embed(c: Clip): String =
        "https://www.youtube-nocookie.com/embed/${c.id}?autoplay=1&playsinline=1&rel=0&enablejsapi=1" + (if (c.startSec > 0) "&start=${c.startSec}" else "")

    /** The video on YouTube itself (the app, if it's there). */
    fun watch(c: Clip): String = "https://www.youtube.com/watch?v=${c.id}" + (if (c.startSec > 0) "&t=${c.startSec}s" else "")
}

/**
 * A video in a note: a dark glass card, 16:9, with a big play button and "YouTube" and the short link
 * under it. Nothing is loaded from the internet until play is pressed; then YouTube's player (from
 * youtube-nocookie, given only the video's id) opens in the card and starts. Full screen from the
 * player; Back leaves it. The corner button opens the video in the YouTube app. Leaving the note stops it.
 */
@SuppressLint("ViewConstructor")
class VideoCard(ctx: Context, private val host: MainActivity, clip: YouTube.Clip) : FrameLayout(ctx) {
    var clip: YouTube.Clip = clip
        set(v) { if (v != field) { field = v; invalidate() } }

    private val d = resources.displayMetrics.density
    private val radius = 18 * d
    private val glass = Glass(radius, d, Retro.withAlpha(Color.BLACK, 0.42f), Glass.Depth.PANEL).apply { glow = Retro.BRICK }
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 15 * d; color = Retro.INK; textAlign = Paint.Align.CENTER }
    private val link = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono; textSize = 11.5f * d; color = Retro.DIM; textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum" }
    private val play = RoundButton(ctx, Glyphs.G.PLAY, filled = true, accent = Retro.BRICK) { start() }.apply { size = 64; contentDescription = "Play video" }
    private val open = Chip(ctx, "Open", Glyphs.G.OPEN) { host.launchOutside(Intent(Intent.ACTION_VIEW, Uri.parse(YouTube.watch(this.clip)))) }
        .apply { contentDescription = "Open in YouTube" }
    private var web: WebView? = null
    private var full: FrameLayout? = null
    private var fullDone: WebChromeClient.CustomViewCallback? = null
    private var wasTurned = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private val main = Handler(Looper.getMainLooper())
    // Taken off the screen and not put back by the next frame (the note closed): the video stops.
    private val gone = Runnable { if (!isAttachedToWindow) stop() }

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
        }
        addView(play, LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER).apply { bottomMargin = (30 * d).toInt() })
        addView(open, LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.END).apply { topMargin = (10 * d).toInt(); rightMargin = (10 * d).toInt() })
        contentDescription = "YouTube video"
        // Anywhere on the card plays it, not only the button.
        setOnClickListener { if (web == null) { Buzz.buzz(it, Buzz.Kind.TICK); start() } }
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(w * 9 / 16, MeasureSpec.EXACTLY))
    }

    private val small get() = height < 150 * d

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val tiny = h < 150 * d
        post {
            open.visibility = if (tiny) View.GONE else View.VISIBLE
            (play.layoutParams as LayoutParams).bottomMargin = if (tiny) 0 else (30 * d).toInt()
            play.requestLayout()
        }
    }

    override fun onDraw(c: Canvas) {
        glass.setBounds(0, 0, width, height)
        glass.glowX = width / 2f
        glass.glowY = height / 2f - 30 * d
        glass.draw(c)
        // Made small: only the play button.
        if (web != null || small) return
        val cy = height / 2f - 15 * d
        c.drawText("YouTube", width / 2f, cy + 32 * d + 26 * d, name)
        val at = if (clip.startSec > 0) " · from ${YouTube.clock(clip.startSec)}" else ""
        c.drawText("youtu.be/${clip.id}$at", width / 2f, cy + 32 * d + 46 * d, link)
    }

    /** Play: the player opens in the card and starts. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun start() {
        if (web != null) return
        playing?.takeIf { it !== this }?.pause()
        playing = this
        Voice.stopPlaying()
        val w = try { WebView(context) } catch (e: Exception) { host.note("Couldn't start the player"); return }
        web = w
        w.setBackgroundColor(Color.BLACK)
        w.alpha = 0f
        w.isVerticalScrollBarEnabled = false
        w.isHorizontalScrollBarEnabled = false
        w.settings.apply {
            // YouTube's player needs its script; nothing of Notes is handed to it.
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            setSupportZoom(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest): Boolean {
                val u = r.url
                val site = u.scheme == "https" || u.scheme == "http"
                // The player itself may move about inside its frame; anything leaving the card (the YouTube
                // logo, a title) opens in the YouTube app or the browser instead.
                if (!r.isForMainFrame) return !site
                if (site) host.launchOutside(Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE))
                return true
            }
            override fun onPageFinished(view: WebView, url: String?) {
                if (view === web) view.animate().setStartDelay(0).alpha(1f).setDuration(180).start()
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The player gave out: back to the card, and the rest of Notes carries on.
                if (view === web) stop()
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, done: CustomViewCallback) = enterFull(view, done)
            override fun onHideCustomView() = leaveFull()
            // No grey poster flashing before the video's first frame.
            override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        addView(w, 0, LayoutParams(Ui.MATCH, Ui.MATCH))
        play.visibility = GONE
        open.visibility = GONE
        // In a frame of its own, from an https address of Notes' own, so YouTube knows where it's shown (it won't play without).
        w.loadDataWithBaseURL(BASE, page(clip), "text/html", "utf-8", null)
        invalidate()
    }

    private fun page(c: YouTube.Clip): String {
        val src = YouTube.embed(c).replace("&", "&amp;")
        return """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">""" +
            """<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}iframe{position:fixed;inset:0;width:100%;height:100%;border:0}</style>""" +
            """<script>function pause(){var f=document.getElementById('p');if(f&&f.contentWindow)f.contentWindow.postMessage('{"event":"command","func":"pauseVideo","args":""}','https://www.youtube-nocookie.com');}</script>""" +
            """</head><body><iframe id="p" src="$src" referrerpolicy="strict-origin-when-cross-origin" """ +
            """allow="autoplay; encrypted-media; picture-in-picture; fullscreen" allowfullscreen></iframe></body></html>"""
    }

    /** Paused where it is (another video started, or Notes went to the background). */
    fun pause() { web?.evaluateJavascript("pause()", null) }

    /** The player taken away and the card as it was: the sound stops. */
    private fun stop() {
        main.removeCallbacks(gone)
        fullDone?.onCustomViewHidden()
        leaveFull()
        val w = web ?: return
        web = null
        if (playing === this) playing = null
        w.animate().cancel()
        w.stopLoading()
        removeView(w)
        w.destroy()
        play.visibility = VISIBLE
        open.visibility = VISIBLE
        invalidate()
    }

    fun release() = stop()

    // ---- Full screen ----

    private val back = OnBackInvokedCallback { fullDone?.onCustomViewHidden(); leaveFull() }

    /** The player's full screen: over everything, on black, with the system bars away (a swipe brings them back). */
    private fun enterFull(view: View, done: WebChromeClient.CustomViewCallback) {
        if (full != null) { done.onCustomViewHidden(); return }
        val decor = host.window.decorView as ViewGroup
        val layer = FrameLayout(host).apply { setBackgroundColor(Color.BLACK) }
        Ui.detach(view)
        layer.addView(view, LayoutParams(Ui.MATCH, Ui.MATCH))
        decor.addView(layer, ViewGroup.LayoutParams(Ui.MATCH, Ui.MATCH))
        full = layer
        fullDone = done
        host.window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsets.Type.systemBars())
        }
        // Sideways, for a video made sideways (Shorts stay upright).
        wasTurned = host.requestedOrientation
        if (!upright) host.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        host.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, back)
    }

    private fun leaveFull() {
        val layer = full ?: return
        full = null
        fullDone = null
        host.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        (layer.parent as? ViewGroup)?.removeView(layer)
        layer.removeAllViews()
        host.window.insetsController?.show(WindowInsets.Type.systemBars())
        host.requestedOrientation = wasTurned
    }

    /** Linked as a Short (an upright video): full screen stays upright. */
    var upright = false

    // ---- Coming and going ----

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.removeCallbacks(gone)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        main.post(gone)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val w = web ?: return
        // Notes out of sight: the video pauses (it doesn't start again by itself).
        if (visibility != VISIBLE) { pause(); w.onPause() } else w.onResume()
    }

    companion object {
        private const val BASE = "https://com.theprobyte.notes/"
        /** The video playing now, paused when another one starts. */
        private var playing: VideoCard? = null
    }
}
