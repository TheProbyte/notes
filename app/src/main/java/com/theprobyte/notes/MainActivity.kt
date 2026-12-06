package com.theprobyte.notes

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher

/** How a screen comes in: from the right, up from the bottom over the frosted screen below, or fading in place. */
enum class Way { SLIDE, RISE, FADE }

/** A full-screen page in Notes' stack (the board, a note, settings…). */
abstract class Screen(val host: MainActivity) : FrameLayout(host) {
    init {
        // Solid, so a screen never shows the one under it through itself (while sliding, or mid back-swipe).
        background = Backdrop()
    }

    /** Rounded corners while it's being swiped back, like the system's own back gesture. */
    var corner = 0f
        set(v) {
            field = v
            if (v > 0f && !clipToOutline) {
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setRoundRect(0, 0, view.width, view.height, corner)
                }
                clipToOutline = true
            }
            if (v <= 0f) clipToOutline = false else invalidateOutline()
        }

    // ---- Frosted, while a glass screen is open over it ----
    // The blur is made once at two strengths and kept; frosting fades from the sharp screen through
    // the soft blur to the deep one, so no frame of an opening has to blur the whole screen afresh.
    private var frostK = 0f
    private var sharpNode: android.graphics.RenderNode? = null
    private var plainNode: android.graphics.RenderNode? = null
    private var softNode: android.graphics.RenderNode? = null
    private var deepNode: android.graphics.RenderNode? = null
    private var dimNode: android.graphics.RenderNode? = null
    private val dimPaint = android.graphics.Paint()

    /** How frosted it is, 0 (sharp) to 1, dimmed with it. The step back that goes with it is [Motion.frost]'s. */
    var frost: Float
        get() = frostK
        set(v) {
            val k = v.coerceIn(0f, 1f)
            if (k == frostK) return
            val was = frostK
            frostK = k
            if ((was == 0f) != (k == 0f)) {
                if (k == 0f) for (n in listOfNotNull(plainNode, softNode, deepNode, dimNode, sharpNode)) n.discardDisplayList()
                invalidate()
            } else {
                mixFrost()
                // Only the fade changed: the frame is put together again, nothing redrawn or blurred.
                (parent as? View)?.invalidate()
            }
        }

    private fun mixFrost() {
        val k = frostK
        plainNode?.alpha = if (k <= 0.5f) 1f else 0f
        softNode?.alpha = if (k >= 1f) 0f else (k * 2f).coerceAtMost(1f)
        deepNode?.alpha = ((k - 0.5f) * 2f).coerceIn(0f, 1f)
        // Dimmed toward the background, as if seen through smoked glass.
        dimNode?.alpha = 0.42f * k
    }

    private fun blurNode(name: String, r: Float) = android.graphics.RenderNode(name).apply {
        if (r > 0f) setRenderEffect(android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP))
    }

    override fun draw(c: android.graphics.Canvas) {
        if (frostK == 0f || !c.isHardwareAccelerated || width == 0 || height == 0) { super.draw(c); return }
        val d = resources.displayMetrics.density
        val sharp = sharpNode ?: android.graphics.RenderNode("sharp").also { sharpNode = it }
        sharp.setPosition(0, 0, width, height)
        val rc = sharp.beginRecording()
        super.draw(rc)
        sharp.endRecording()
        val plain = plainNode ?: blurNode("plain", 0f).also { plainNode = it }
        val soft = softNode ?: blurNode("soft", 9 * d).also { softNode = it }
        val deep = deepNode ?: blurNode("deep", 24 * d).also { deepNode = it }
        for (n in arrayOf(plain, soft, deep)) {
            n.setPosition(0, 0, width, height)
            n.beginRecording().drawRenderNode(sharp)
            n.endRecording()
            c.drawRenderNode(n)
        }
        val dim = dimNode ?: android.graphics.RenderNode("dim").also { dimNode = it; it.setHasOverlappingRendering(false) }
        dim.setPosition(0, 0, width, height)
        dimPaint.color = Retro.BG
        dim.beginRecording().drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        dim.endRecording()
        c.drawRenderNode(dim)
        mixFrost()
    }

    /** True if the screen handled back itself (closing a sheet, say). */
    open fun onBack(): Boolean = false

    /** Its page, pulled down to sit lower (nearer the thumb), if it is. */
    fun lowered(): SpringScroll? {
        for (i in 0 until childCount) (getChildAt(i) as? Page)?.let { p -> return p.scroll.takeIf { it.rest > 0f } }
        return null
    }

    /** Back raises a lowered page first. True if it was lowered. */
    fun raise(): Boolean = lowered()?.let { it.unrest(); true } ?: false

    /** Back closes a sheet or menu open over this screen first. True if there was one. */
    fun closeOverlay(): Boolean {
        for (i in childCount - 1 downTo 0) {
            when (val v = getChildAt(i)) {
                is MenuPop -> if (!v.closing) { v.close(); return true }
                is Sheet -> if (!v.closing) { v.close(); return true }
            }
        }
        return false
    }
    /** How tall this screen's dock is (its [Page]'s), so the undo pill floats above it. */
    open fun dockHeight(): Int {
        for (i in 0 until childCount) (getChildAt(i) as? Page)?.let { return if (it.dock.isShown) it.dock.height - it.barBottom else 0 }
        return 0
    }

    /**
     * The system bars (and the keyboard, in [b]). A screen with a [Page] reaches under them, so its colour
     * and light run to the screen's edges; any other keeps clear of them.
     */
    open fun bars(l: Int, t: Int, r: Int, b: Int) {
        var page: Page? = null
        for (i in 0 until childCount) (getChildAt(i) as? Page)?.let { page = it }
        val p = page
        if (p == null) { setPadding(l, t, r, b); return }
        if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) setPadding(0, 0, 0, 0)
        p.bars(l, t, r, b)
        for (i in 0 until childCount) (getChildAt(i) as? Sheet)?.bars(b)
    }

    /** The screen is on top again, maybe after something changed underneath. */
    open fun onShown() {}
    /** The screen is leaving the stack (back, Cancel, or a jump back to the list). */
    open fun onLeaving() {}

    /** How it comes in when nothing else says: from the side, or (the editor) up from the bottom. */
    open val way: Way get() = Way.SLIDE
    /** How it actually came in, so it goes back out the same way. */
    var cameIn = Way.SLIDE

    /** Opens as glass over the screen below (the item page, from its row): that one blurs and stays in view. */
    open val glass: Boolean get() = false
    /** The screen a glass screen opened over. */
    var under: Screen? = null
    /** A glass screen's way out, back to where it came from; [done] once it has gone. */
    open fun leave(done: () -> Unit) = done()
    /** A back gesture pulling a glass screen ([p] 0 to 1), from the left edge or the right. */
    open fun backPull(p: Float, fromLeft: Boolean) {}
    /** The back gesture let go without going back: a glass screen settles into place again. */
    open fun backSettle() {}
}

/**
 * One activity owns everything, as in Bloom and Vault: screens stacked in a FrameLayout, moving on
 * the house springs. It also takes what other apps hand Notes (shared text and photos), the
 * notes-app role's "new note", the launcher shortcuts and reminder notifications.
 */
open class MainActivity : Activity() {

    companion object {
        const val ACTION_OPEN = "com.theprobyte.notes.OPEN"
        const val ACTION_NEW = "com.theprobyte.notes.NEW"
        const val EXTRA_KIND = "kind"
        /** The Settings page to show again once Notes has redrawn itself in new colours. */
        private var reopenSettings: SettingsPage? = null
    }

    /** Opened from the lock screen or the notes-app shortcut: just a new note, nothing else (see [QuickNoteActivity]). */
    open val quick: Boolean get() = false

    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    lateinit var undo: UndoPill
        private set
    private val stack = ArrayList<Screen>()
    private val pickers = HashMap<Int, (Uri?) -> Unit>()
    private val asks = HashMap<Int, (Boolean) -> Unit>()
    private var nextRequest = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Colours are set again on every start (a redraw after picking new ones included).
        val prefs = NotesApp.prefs(this)
        Retro.pureBlack(prefs.pureBlack)
        Retro.applyRing(if (prefs.wallColors) WallPalette.read(this) else null)
        Fonts.init(this)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Retro.BG))
        window.setDecorFitsSystemWindows(false)
        // No dark band of Android's own behind the status bar or the navigation buttons: the screen shows through.
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
        root = FrameLayout(this)
        root.background = Backdrop()
        stage = FrameLayout(this)
        root.addView(stage, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        undo = UndoPill(this)
        undo.lift = { stack.lastOrNull()?.dockHeight() ?: 0 }
        root.addView(undo, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        Smoothness.attach(this, root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            // While the keyboard slides, the frames below move everything with it instead.
            if (!imeMoving) applyInsets(insets)
            insets
        }
        // The dock rides up and down with the keyboard, frame by frame, instead of jumping ahead of it.
        root.setWindowInsetsAnimationCallback(object : android.view.WindowInsetsAnimation.Callback(DISPATCH_MODE_STOP) {
            override fun onPrepare(a: android.view.WindowInsetsAnimation) {
                if (a.typeMask and WindowInsets.Type.ime() != 0) imeMoving = true
            }
            override fun onProgress(insets: WindowInsets, running: MutableList<android.view.WindowInsetsAnimation>): WindowInsets {
                if (imeMoving) applyInsets(insets)
                return insets
            }
            override fun onEnd(a: android.view.WindowInsetsAnimation) {
                if (a.typeMask and WindowInsets.Type.ime() != 0) {
                    imeMoving = false
                    root.rootWindowInsets?.let { applyInsets(it) }
                }
            }
        })
        setContentView(root)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        Store.onWriteFailed = { note("Couldn't save to the phone's storage. Your next change tries again") }
        // A note this version couldn't read stays in the file as it was; say so rather than leave it silently missing.
        Store.whenLoaded {
            val k = Store.unreadable.size
            if (k > 0) undo.note(if (k == 1) "1 note couldn't be read by this version. It's kept as it was, for the next" else "$k notes couldn't be read by this version. They're kept as they were, for the next", 6000L)
        }
        if (quick) {
            Store.whenLoaded { replaceAll(NoteScreen.fresh(this, kind = "text")) }
        } else {
            replaceAll(BoardScreen(this))
            reopenSettings?.let { p ->
                reopenSettings = null
                push(SettingsScreen(this), slide = false)
                push(SettingsPageScreen(this, p), slide = false)
            }
            shortcuts()
            takeIntent(intent)
        }
        DebugHooks.handle(this, intent)
    }

    private var imeMoving = false
    /** The system bars and keyboard as they are now (bottom: whichever is taller). */
    val barsNow = android.graphics.Rect()

    private fun fit(s: Screen) = s.bars(barsNow.left, barsNow.top, barsNow.right, barsNow.bottom)

    private fun applyInsets(insets: WindowInsets) {
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val ime = insets.getInsets(WindowInsets.Type.ime())
        val bottom = maxOf(bars.bottom, ime.bottom)
        barsNow.set(bars.left, bars.top, bars.right, bottom)
        for (i in 0 until stage.childCount) (stage.getChildAt(i) as? Screen)?.let { fit(it) }
        undo.bottomInset = bottom
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!quick) takeIntent(intent)
        DebugHooks.handle(this, intent)
    }

    override fun onResume() {
        super.onResume()
        if (quick) return
        // Every few hours, a quiet look for a newer version: if there is one, the pill offers it.
        Updater.check(this, force = false, onFound = { f ->
            undo.show("Version 0.1.${f.build} is ready", "Update", forMs = 9000L) { push(SettingsPageScreen(this, SettingsPage.UPDATES)) }
        })
        // Backups that stopped (a folder gone, a full drive) say so, at most once a day.
        Backup.nag(this)
    }

    override fun onStop() {
        super.onStop()
        Voice.stopPlaying()
        (top() as? NoteScreen)?.saveNow()
        // Leaving Notes closes a locked note, so opening it again asks again (not while its PIN is being
        // typed, or a photo picked or taken for it).
        if (!quick && !Locks.asking && pickers.isEmpty() && multi.isEmpty() && stack.any { (it as? NoteScreen)?.note?.locked == true }) {
            popTo { it is BoardScreen }
            board()?.uncovered()
        }
        if (!isChangingConfigurations) Backup.auto(this)
    }

    /** What another app or Android asked for: open a note, a new note, or something shared to Notes. */
    private fun takeIntent(i: Intent?) {
        i ?: return
        when (i.action) {
            ACTION_OPEN -> i.getStringExtra(Reminders.EXTRA_NOTE)?.let { id -> Store.whenLoaded { openNote(id) } }
            ACTION_NEW -> Store.whenLoaded { newNote(i.getStringExtra(EXTRA_KIND) ?: "text") }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> Store.whenLoaded { shared(i) }
            "android.intent.action.CREATE_NOTE" -> Store.whenLoaded { newNote("text") }
        }
        // Taken once: a later return to Notes (or a rotation) doesn't do it again.
        i.action = Intent.ACTION_MAIN
    }

    private fun board(): BoardScreen? = stack.firstOrNull() as? BoardScreen

    fun openNote(id: String) {
        // Already open (its recording's notification tapped): it stays as it is.
        if ((top() as? NoteScreen)?.note?.id == id) return
        val n = Store.get(id) ?: return
        popTo { it is BoardScreen }
        board()?.open(n) ?: push(NoteScreen(this, n))
    }

    fun newNote(kind: String) {
        popTo { it is BoardScreen }
        val b = board()
        if (b != null) b.newNote(kind) else push(NoteScreen.fresh(this, kind))
    }

    /** What's shared from another app becomes a new note, opened so you can add to it (see [Shared]). */
    private fun shared(i: Intent) = Shared.take(this, i)

    // ---- Launcher shortcuts (hold Notes' icon): new note, new list, voice note ----

    private fun shortcuts() {
        try {
            val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            fun sc(id: String, label: String, icon: Int, kind: String) = android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(label)
                .setIcon(android.graphics.drawable.Icon.createWithResource(this, icon))
                .setIntent(Intent(this, MainActivity::class.java).setAction(ACTION_NEW).putExtra(EXTRA_KIND, kind))
                .build()
            sm.dynamicShortcuts = listOf(
                sc("new", "New note", R.drawable.ic_sc_note, "text"),
                sc("list", "New list", R.drawable.ic_sc_list, "list"),
                sc("voice", "Voice note", R.drawable.ic_sc_mic, "voice"),
            )
        } catch (e: Exception) {
        }
    }

    // ---- The stack ----

    fun replaceAll(s: Screen) {
        stage.removeAllViews()
        stack.clear()
        stack.add(s)
        stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH)); fit(s)
        s.alpha = 0f
        s.animate().alpha(1f).setDuration(220).setStartDelay(0).withLayer().start()
        s.onShown()
    }

    private val w get() = resources.displayMetrics.widthPixels.toFloat()

    // ---- Screens moving: every one on a house spring, from wherever it is now ----

    /** Where a screen sits and how it looks: moved between two of these on a spring. [f] is how frosted it is. */
    private class Pose(val x: Float = 0f, val y: Float = 0f, val a: Float = 1f, val s: Float = 1f,
                       val r: Float = 0f, val f: Float = 0f, val py: Float = 0.5f)

    private val moving = java.util.WeakHashMap<Screen, Motion.Runner>()

    private fun poseOf(v: Screen): Pose {
        val f = Motion.frostOf(v)
        return Pose(v.translationX, v.translationY, v.alpha, v.scaleX / (1f - 0.04f * f), v.corner, f,
            if (v.height > 0) v.pivotY / v.height else 0.5f)
    }

    private fun put(v: Screen, p: Pose) {
        v.translationX = p.x
        v.translationY = p.y
        v.corner = p.r
        if (v.height > 0) { v.pivotX = v.width / 2f; v.pivotY = v.height * p.py }
        Motion.frost(v, p.f)
        v.alpha = p.a.coerceIn(0f, 1f)
        v.scaleX *= p.s
        v.scaleY *= p.s
    }

    /** Stops whatever is moving [v], leaving it where it is. */
    private fun still(v: Screen) {
        moving.remove(v)?.cancel()
        v.animate().cancel()
    }

    /** Moves [v] from where it is now to [to] on [spring], then [done]. */
    private fun glide(v: Screen, spring: Spring, to: Pose, done: () -> Unit = {}) {
        still(v)
        val from = poseOf(v)
        fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k
        spring.snap(0f)
        spring.to(1f)
        moving[v] = Motion.run(v, spring, { k ->
            put(v, Pose(mix(from.x, to.x, k), mix(from.y, to.y, k), mix(from.a, to.a, k).coerceIn(0f, 1f),
                mix(from.s, to.s, k), mix(from.r, to.r, k).coerceAtLeast(0f), mix(from.f, to.f, k).coerceIn(0f, 1f), mix(from.py, to.py, k)))
        }, { moving.remove(v); done() })
    }

    /** Where a screen waits before it comes in [way]. */
    private fun offstage(way: Way): Pose {
        val d = resources.displayMetrics.density
        return when (way) {
            Way.SLIDE -> Pose(x = w * 0.22f, a = 0f)
            // Up from the bottom, a little smaller, its corners rounded like a sheet: it fades in as it rises.
            Way.RISE -> Pose(y = resources.displayMetrics.heightPixels * 0.14f, a = 0f, s = 0.94f, r = 28f * d, py = 1f)
            Way.FADE -> Pose(a = 0f)
        }
    }

    /** Where the screen underneath goes while one comes in [way]. */
    private fun behind(way: Way): Pose = when (way) {
        // Like glass: the screen behind frosts and steps back a little while the new one fades in over it.
        Way.SLIDE -> Pose(x = -w * 0.05f, f = 1f)
        Way.FADE -> Pose(a = 0f)
        // It stays in view, frosted, until the new one has risen over it.
        Way.RISE -> Pose(f = 1f)
    }

    /**
     * A new screen comes in its own [Screen.way] (from the side, or the editor up from the bottom).
     * [slide] false: it fades in where it is (something on it is already moving into place).
     */
    fun push(s: Screen, slide: Boolean = true) {
        // A note opened to write in starts a fresh version in its history.
        if (s is NoteScreen) Store.opened(s.note)
        val below = stack.lastOrNull()
        if (s.glass && below != null) {
            // Glass: the new screen plays its own way in, and the one below stays in view behind it.
            s.under = below
            stack.add(s)
            stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH)); fit(s)
            hideKeyboard()
            s.onShown()
            return
        }
        val way = if (slide) s.way else Way.FADE
        s.cameIn = way
        stack.add(s)
        stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH)); fit(s)
        put(s, offstage(way))
        // Quick and firm (the follow spring): in place in about a quarter of a second, with no wobble to wait out.
        glide(s, Motion.follow(), Pose())
        below?.let { b ->
            glide(b, Motion.follow(), behind(way)) {
                // Once covered, it stops being drawn.
                if (stack.contains(b) && stack.lastOrNull() !== b) b.visibility = View.INVISIBLE
            }
        }
        hideKeyboard()
        s.onShown()
    }

    /**
     * Back one screen: it goes out the way it came in, and the one below comes back from wherever it
     * is (mid back-swipe, say). It's taken out of the stack straight away and removed once it's gone,
     * or after a moment regardless, so it can never be left stuck on top.
     */
    fun pop() {
        if (stack.size <= 1) { if (quick) finish() else moveTaskToBack(true); return }
        val top = stack.removeAt(stack.size - 1)
        val below = stack.last()
        hideKeyboard()
        top.isEnabled = false
        if (top.glass) {
            // It flows back to where it came from as the screen behind sharpens; taken away once it's
            // there (or after a moment regardless, so it can never be left stuck on top).
            still(below)
            below.visibility = View.VISIBLE
            var gone = false
            val remove = { if (!gone) { gone = true; stage.removeView(top); Motion.frost(below, 0f) } }
            top.leave(remove)
            stage.postDelayed(remove, 900)
            top.onLeaving()
            below.onShown()
            return
        }
        var gone = false
        val remove = { if (!gone) { gone = true; still(top); stage.removeView(top) } }
        glide(top, Motion.leave(), offstage(top.cameIn).let { if (top.cameIn == Way.RISE) Pose(y = it.y * 0.7f, a = 0f, s = 0.96f, r = it.r, py = 1f) else it }, remove)
        stage.postDelayed(remove, 600)
        still(below)
        below.visibility = View.VISIBLE
        glide(below, Motion.follow(), Pose())
        top.onLeaving()
        below.onShown()
    }

    /** Back to the list (after saving a new login, say). */
    fun popTo(test: (Screen) -> Boolean) {
        while (stack.size > 1 && !test(stack.last())) {
            val top = stack.removeAt(stack.size - 1)
            still(top)
            stage.removeView(top)
            top.onLeaving()
        }
        stack.last().let { still(it); it.visibility = View.VISIBLE; put(it, Pose()); it.onShown() }
    }

    fun top(): Screen? = stack.lastOrNull()

    // Back that follows your finger: the top screen slides with the gesture, and lets go or settles back.
    private val backCallback = object : OnBackAnimationCallback {
        override fun onBackStarted(e: BackEvent) {}
        override fun onBackProgressed(e: BackEvent) {
            if (stack.size <= 1) return
            val top = stack.last()
            // Lowered: back only raises it, so the screen doesn't pull away.
            if (top.lowered() != null) return
            val p = e.progress
            if (top.glass) { top.backPull(p, e.swipeEdge == BackEvent.EDGE_LEFT); return }
            val d = resources.displayMetrics.density
            still(top)
            // Like Android's own back: the screen shrinks a little, rounds its corners and leans away from your thumb.
            top.pivotX = w / 2f; top.pivotY = top.height / 2f
            top.scaleX = 1f - 0.1f * p; top.scaleY = 1f - 0.1f * p
            top.translationX = (if (e.swipeEdge == BackEvent.EDGE_LEFT) 1f else -1f) * p * w * 0.06f
            top.corner = 30f * d * p
            stack[stack.size - 2].let {
                still(it)
                it.visibility = View.VISIBLE
                it.alpha = 1f
                it.translationX = 0f
                // It clears as you pull: frosted glass sharpening behind the screen you're pushing away.
                it.scaleX = 1f; it.scaleY = 1f
                Motion.frost(it, 1f - p)
            }
        }
        override fun onBackCancelled() {
            if (stack.size <= 1) return
            settleTop()
        }
        override fun onBackInvoked() {
            if (undo.showing && stack.size <= 1) undo.dismiss()
            val top = stack.lastOrNull() ?: return
            // The screen dealt with back itself (closed a sheet or a ring): it stays, so it settles back.
            if (top.closeOverlay() || top.raise() || top.onBack()) {
                if (stack.lastOrNull() === top) settleTop()
                return
            }
            if (stack.lastOrNull() === top) pop()
        }
    }

    /** The top screen slides back into place and the one below fades away again. */
    private fun settleTop() {
        val top = stack.lastOrNull() ?: return
        if (top.glass) { top.backSettle(); return }
        glide(top, Motion.settle(), Pose())
        if (stack.size >= 2) {
            val b = stack[stack.size - 2]
            glide(b, Motion.leave(), behind(top.cameIn)) {
                if (stack.contains(b) && stack.lastOrNull() !== b) b.visibility = View.INVISIBLE
            }
        }
    }

    fun hideKeyboard() {
        currentFocus?.let { v ->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
        }
    }

    fun showKeyboard(v: View) {
        v.requestFocus()
        v.post { getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(v, 0) }
    }

    /** Redraws everything in new colours (a new font or palette), coming back to Settings. */
    fun recreateToSettings(page: SettingsPage) {
        reopenSettings = page
        root.postDelayed({ recreate() }, 220)
    }

    /** A short note in the undo pill's spot. */
    fun note(msg: String) = undo.note(msg)

    // ---- Files, photos and the camera, through the system's own pickers: no storage permission needed ----

    fun openFile(type: String = "*/*", onPicked: (Uri?) -> Unit) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
        launch(i, onPicked)
    }

    /** Several files at once (Markdown or text to bring in), through the system's file picker. */
    fun openFiles(types: Array<String>, onPicked: (List<Uri>) -> Unit) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, types).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val code = nextRequest++
        multi[code] = onPicked
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            multi.remove(code)
            note("Couldn't open the file picker")
        }
    }

    /** Photos (and with [videos], videos too), through Android's photo picker (it only hands over the ones you pick). */
    fun pickPhotos(videos: Boolean = false, onPicked: (List<Uri>) -> Unit) {
        val i = Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
            .putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, 10)
        // With no type, the picker offers photos and videos both.
        if (!videos) i.type = "image/*"
        val code = nextRequest++
        multi[code] = onPicked
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            multi.remove(code)
            openFile(if (videos) "*/*" else "image/*") { u -> if (u != null) onPicked(listOf(u)) }
        }
    }
    private val multi = HashMap<Int, (List<Uri>) -> Unit>()

    /** One photo, through Android's photo picker (or the file picker, if there's no photo picker). */
    fun pickPhoto(onPicked: (Uri?) -> Unit) {
        val i = Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        val code = nextRequest++
        pickers[code] = onPicked
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            pickers.remove(code)
            openFile("image/*", onPicked)
        }
    }

    /** The camera app takes a photo straight into a file of Notes'; [onTaken] gets the file (null if cancelled). */
    fun takePhoto(onTaken: (java.io.File?) -> Unit) {
        val (file, uri) = Media.captureTarget(this)
        val i = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri("photo", uri)
        val code = nextRequest++
        pickers[code] = { got -> onTaken(if (got != null && file.length() > 0) file else { file.delete(); null }) }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            pickers.remove(code)
            note("There's no camera app to take a photo with")
        }
    }

    fun openFolder(onPicked: (Uri?) -> Unit) {
        launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION), onPicked)
    }

    fun createFile(name: String, mime: String, onPicked: (Uri?) -> Unit) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name)
        launch(i, onPicked)
    }

    fun launchOutside(i: Intent) {
        try { startActivity(i) } catch (e: Exception) { note("Couldn't open that") }
    }

    /** For things that need a result back (the notes-app role request). */
    fun launchForResult(i: Intent, cb: (Boolean) -> Unit) {
        val code = nextRequest++
        pickers[code] = { cb(it != null) }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            pickers.remove(code)
            cb(false)
        }
    }

    private fun launch(i: Intent, cb: (Uri?) -> Unit) {
        val code = nextRequest++
        pickers[code] = cb
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            pickers.remove(code)
            note("Couldn't open the file picker")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        multi.remove(requestCode)?.let { cb ->
            val out = ArrayList<Uri>()
            if (resultCode == RESULT_OK) {
                val clip = data?.clipData
                if (clip != null) for (k in 0 until clip.itemCount) out.add(clip.getItemAt(k).uri)
                else data?.data?.let { out.add(it) }
            }
            cb(out)
            return
        }
        val cb = pickers.remove(requestCode) ?: return
        cb(if (resultCode == RESULT_OK) (data?.data ?: Uri.EMPTY) else null)
    }

    /** Asks Android for a permission (the microphone, notifications); [cb] hears whether it's allowed. */
    fun ask(permission: String, cb: (Boolean) -> Unit) {
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) { cb(true); return }
        val code = nextRequest++
        asks[code] = cb
        requestPermissions(arrayOf(permission), code)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        asks.remove(requestCode)?.invoke(grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
}

/**
 * The notes-app role's "new note" (from the lock screen, or a stylus button): opens straight into a
 * fresh note, over the lock screen if the phone is locked, and shows nothing else. Back closes it.
 */
class QuickNoteActivity : MainActivity() {
    override val quick: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        val km = getSystemService(android.app.KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) { setShowWhenLocked(true); setTurnScreenOn(true) }
        super.onCreate(savedInstanceState)
    }
}
