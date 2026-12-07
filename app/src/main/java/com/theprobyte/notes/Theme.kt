package com.theprobyte.notes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import kotlin.random.Random

/** Bloom's retro 70s palette, exactly, so Notes feels like a room in the same house. */
object Retro {
    /** The background: Bloom's warm near-black (or the wallpaper's hue), or pure black (Settings › Look). */
    var BG = Color.parseColor("#0D0B09")
        private set
    var INK = Color.parseColor("#F3E7D3")
        private set
    var DIM = Color.parseColor("#9A8B76")
        private set
    var FAINT = Color.parseColor("#7D705F")
        private set
    var SHEET = Color.parseColor("#1A1511")
        private set
    var CHIP = Color.parseColor("#241D17")
        private set

    private var black = false
    /** The wallpaper's main hue, which the background and the text lean toward; null for the default. */
    private var backHue: Float? = null

    /** Pure black: the darkest, most vault-like look (and the panels a touch deeper to match). */
    fun pureBlack(on: Boolean) { black = on; paintBack() }

    /**
     * The background, panels and text: Bloom's warm near-black and cream, or the same depths in the
     * wallpaper's hue (a deep navy for a blue sea, say), so the whole page is in its colours.
     */
    private fun paintBack() {
        val h = backHue
        if (h == null) {
            BG = Color.parseColor(if (black) "#000000" else "#0D0B09")
            SHEET = Color.parseColor(if (black) "#141110" else "#1A1511")
            CHIP = Color.parseColor(if (black) "#1D1814" else "#241D17")
            INK = Color.parseColor("#F3E7D3")
            DIM = Color.parseColor("#9A8B76")
            FAINT = Color.parseColor("#7D705F")
            return
        }
        BG = if (black) Color.BLACK else hsv(h, 0.5f, 0.072f)
        SHEET = if (black) hsv(h, 0.3f, 0.085f) else hsv(h, 0.42f, 0.118f)
        CHIP = if (black) hsv(h, 0.32f, 0.122f) else hsv(h, 0.38f, 0.158f)
        INK = hsv(h, 0.06f, 0.95f)
        DIM = hsv(h, 0.16f, 0.63f)
        FAINT = hsv(h, 0.16f, 0.51f)
    }

    private fun hsv(h: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf(h, s, v))

    val RING = intArrayOf(
        Color.parseColor("#E2702F"), // burnt orange
        Color.parseColor("#E8B53A"), // mustard (primary actions)
        Color.parseColor("#3E9E94"), // teal (good)
        Color.parseColor("#C9553F"), // brick (danger)
        Color.parseColor("#9AA04A"), // avocado
    )
    /** The default colours, before the wallpaper's. */
    val RETRO_RING = RING.copyOf()
    /** Whether the colours come from the wallpaper right now (Settings › Look). */
    var fromWall = false
        private set

    /**
     * Swaps in colours from the wallpaper ([WallPalette], strongest first), or back to the default with
     * null. In Bloom's order: what you press takes the strongest, what's good the next, and so on down
     * Bloom's stripe; brick stays red (it means danger) but in the wallpaper's softness. The background
     * takes the strongest colour's hue.
     */
    fun applyRing(colors: IntArray?) {
        fromWall = colors != null
        if (colors == null) {
            RETRO_RING.copyInto(RING)
            backHue = null
        } else {
            RING[1] = colors[0]
            RING[2] = colors[1]
            RING[0] = colors[2]
            RING[4] = colors[3]
            RING[3] = WallPalette.danger(colors)
            val hsv = FloatArray(3)
            Color.colorToHSV(colors[0], hsv)
            backHue = hsv[0]
        }
        paintBack()
    }

    val ORANGE get() = RING[0]
    val MUSTARD get() = RING[1]
    val TEAL get() = RING[2]
    val BRICK get() = RING[3]
    val AVOCADO get() = RING[4]

    fun withAlpha(color: Int, alpha: Float): Int {
        val a = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    fun blend(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * k).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * k).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * k).toInt()
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * k).toInt()
        return Color.argb(a, r, g, b)
    }

    /** A steady accent for a name or site, so the same login always gets the same tile color. */
    fun accentFor(key: String): Int {
        var h = 0
        for (c in key.lowercase()) h = h * 31 + c.code
        return RING[Math.floorMod(h, RING.size)]
    }

    /** The strength arc's color: brick when weak, mustard, then teal when strong. */
    fun strengthColor(f: Float): Int = when {
        f < 0.4f -> BRICK
        f < 0.6f -> ORANGE
        f < 0.8f -> MUSTARD
        else -> TEAL
    }
}

/**
 * The wallpaper's colours, found the way Bloom finds them in its photo ([extract] is Bloom's
 * PhotoPalette): you pick the photo once with Android's photo picker (no permission), Notes looks at
 * a small copy in memory, and keeps only the colours.
 */
object WallPalette {
    fun read(ctx: Context): IntArray? = NotesApp.prefs(ctx).wallPhotoColors

    /** The colours in the photo at [uri], or null when it can't be read or is all greys. */
    fun fromPhoto(ctx: Context, uri: android.net.Uri): IntArray? = try {
        val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
        val photo = android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            var sample = 1
            while (minOf(info.size.width, info.size.height) / (sample * 2) >= 160) sample *= 2
            dec.setTargetSampleSize(sample)
        }
        extract(photo).also { photo.recycle() }
    } catch (e: Exception) {
        null
    }

    /** Bloom's PhotoPalette: up to [count] lively colours from the photo, strongest first, tamed for dark glass. */
    fun extract(photo: android.graphics.Bitmap, count: Int = 5): IntArray? {
        val w = 64
        val h = kotlin.math.max(1, (64f * photo.height / photo.width).toInt())
        val small = android.graphics.Bitmap.createScaledBitmap(photo, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== photo) small.recycle()
        val buckets = 24
        val weight = FloatArray(buckets)
        val rs = FloatArray(buckets)
        val gs = FloatArray(buckets)
        val bs = FloatArray(buckets)
        val hsv = FloatArray(3)
        for (p in px) {
            Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.18f || hsv[2] < 0.16f) continue
            // Lively, mid-bright colours count most; near-white and near-black count least.
            val wgt = hsv[1] * (1f - kotlin.math.abs(hsv[2] - 0.62f))
            val b = ((hsv[0] / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
            weight[b] += wgt
            rs[b] += Color.red(p) * wgt
            gs[b] += Color.green(p) * wgt
            bs[b] += Color.blue(p) * wgt
        }
        val total = weight.sum()
        if (total < 4f) return null
        val order = (0 until buckets).sortedByDescending { weight[it] }
        val picked = ArrayList<Int>()
        val hues = ArrayList<Float>()
        for (b in order) {
            if (weight[b] < total * 0.015f) break
            val c = Color.rgb((rs[b] / weight[b]).toInt(), (gs[b] / weight[b]).toInt(), (bs[b] / weight[b]).toInt())
            Color.colorToHSV(c, hsv)
            if (hues.any { hueDist(it, hsv[0]) < 28f }) continue
            hues.add(hsv[0])
            picked.add(tame(c))
            if (picked.size == count) break
        }
        if (picked.size < 2) return null
        // Not enough distinct colours in the photo: neighbours of the strongest ones.
        var k = 0
        while (picked.size < count) {
            Color.colorToHSV(picked[k % hues.size], hsv)
            hsv[0] = (hsv[0] + 38f * (1 + k / hues.size) * (if (k % 2 == 0) 1 else -1) + 360f) % 360f
            picked.add(tame(Color.HSVToColor(hsv)))
            k++
        }
        return picked.toIntArray()
    }

    /** Red for danger, as soft as the wallpaper's colours. */
    fun danger(colors: IntArray): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(colors[0], hsv)
        return Color.HSVToColor(floatArrayOf(9f, hsv[1].coerceIn(0.55f, 0.7f), hsv[2].coerceIn(0.78f, 0.86f)))
    }

    private fun hueDist(a: Float, b: Float): Float {
        val d = kotlin.math.abs(a - b) % 360f
        return kotlin.math.min(d, 360f - d)
    }

    private fun tame(c: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = hsv[1].coerceIn(0.42f, 0.74f)
        hsv[2] = hsv[2].coerceIn(0.74f, 0.9f)
        return Color.HSVToColor(hsv)
    }
}

/**
 * Fraunces for titles, Outfit for text, Space Mono for passwords (every character easy to tell apart).
 * Titles can take any of Bloom's app fonts instead (Settings › Look › Font), the same five as Bloom.
 */
object Fonts {
    lateinit var display: Typeface
        private set
    lateinit var body: Typeface
        private set
    lateinit var bodyMedium: Typeface
        private set
    /** Bold in a note's text: Outfit's own heavier weight. */
    lateinit var bodyBold: Typeface
        private set
    lateinit var mono: Typeface
        private set
    private var ready = false
    private var current = -1
    private var assets: android.content.res.AssetManager? = null

    /** Bloom's app fonts, in Bloom's order. */
    val NAMES = listOf("Soft serif", "Retro", "Grotesk", "Mono", "Thin")
    private val faces = arrayOfNulls<Typeface>(5)

    /**
     * One of [NAMES], as it's written in titles. Only the one in use is read when Notes opens; the
     * others the first time something shows them (Settings › Look's font choices).
     */
    fun face(i: Int): Typeface {
        val k = i.coerceIn(0, faces.size - 1)
        faces[k]?.let { return it }
        val f = when (k) {
            0 -> get("fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 500, 'opsz' 48") ?: Typeface.create(Typeface.SERIF, Typeface.NORMAL)
            1 -> get("fonts/Righteous.ttf", "") ?: Typeface.create("sans-serif-black", Typeface.NORMAL)
            2 -> get("fonts/SpaceGrotesk.ttf", "'wght' 500") ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
            3 -> mono
            else -> get("fonts/Outfit.ttf", "'wght' 300") ?: Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        faces[k] = f
        return f
    }

    private var big: Typeface? = null

    /** The big "Vault" on the lock screen: Fraunces at its largest size, or the chosen font, lighter for Thin. */
    val displayBig: Typeface
        get() = big ?: when (current) {
            0 -> get("fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 400, 'opsz' 144") ?: display
            4 -> get("fonts/Outfit.ttf", "'wght' 200") ?: display
            else -> display
        }.also { big = it }

    fun init(ctx: Context, appFont: Int = NotesApp.prefs(ctx).appFont) {
        val font = appFont.coerceIn(0, NAMES.size - 1)
        if (ready && font == current) return
        current = font
        assets = ctx.applicationContext.assets
        big = null
        body = get("fonts/Outfit.ttf", "'wght' 400") ?: Typeface.create("sans-serif", Typeface.NORMAL)
        bodyMedium = get("fonts/Outfit.ttf", "'wght' 500") ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
        bodyBold = get("fonts/Outfit.ttf", "'wght' 650") ?: Typeface.create("sans-serif", Typeface.BOLD)
        mono = get("fonts/SpaceMono.ttf", "") ?: Typeface.MONOSPACE
        display = face(font)
        ready = true
    }

    /** Each font at each setting is read once, however often it's asked for. */
    private val made = HashMap<String, Typeface?>()

    private fun get(path: String, axes: String): Typeface? = made.getOrPut("$path|$axes") {
        val a = assets ?: return@getOrPut null
        try {
            val b = Typeface.Builder(a, path)
            if (axes.isNotEmpty()) b.setFontVariationSettings(axes)
            b.build()
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Notes' glass (Vault's), at three depths, all with the same fine film grain and no hard outlines: edges come
 * from light instead.
 * - [Depth.WELL]: sunk into the surface, for fields you type in (a soft shadow inside the top edge,
 *   light catching the lower lip).
 * - [Depth.PANEL]: raised panes and sheets (a faint edge, light along the top).
 * - [Depth.FLOAT]: things that float and are pressed: buttons, the undo pill (brighter light on top).
 * [radius] in pixels; [fill] tints it (a chosen or pressed state, or an accent button).
 */
/** Glass that lights up under a thumb (see [Press]). */
interface Lit { val touch: TouchLight }

/**
 * Light gathering where a thumb presses glass: a soft round glow at [x], [y] (in the glass's own
 * pixels), as strong as [k]. Its gradient is made once and moved, never remade while it follows the thumb.
 */
class TouchLight {
    var k = 0f
    var x = 0f
    var y = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = android.graphics.Matrix()
    private var madeFor = 0
    private var shader: Shader? = null

    fun draw(c: Canvas, r: RectF, rr: Float, color: Int, reach: Float) {
        if (k <= 0.004f) return
        val sh = shader?.takeIf { madeFor == color } ?: android.graphics.RadialGradient(0f, 0f, 1f,
            intArrayOf(Retro.withAlpha(color, 0.28f), Retro.withAlpha(color, 0.1f), Color.TRANSPARENT), floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP).also { shader = it; madeFor = color; paint.shader = it }
        m.setScale(reach, reach)
        m.postTranslate(x, y)
        sh.setLocalMatrix(m)
        paint.alpha = (255 * k.coerceIn(0f, 1f)).toInt()
        c.drawRoundRect(r, rr, rr, paint)
    }
}

class Glass(var radius: Float, private val density: Float, fill: Int? = null, private val depth: Depth = Depth.PANEL) : Drawable(), Lit {
    override val touch = TouchLight()
    enum class Depth { WELL, PANEL, FLOAT }

    private val fixedFill: Int? = fill
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fill ?: when (depth) {
            Depth.WELL -> Retro.withAlpha(Color.BLACK, 0.30f)
            Depth.PANEL -> Retro.withAlpha(Retro.SHEET, 0.94f)
            Depth.FLOAT -> Retro.withAlpha(Retro.CHIP, 0.96f)
        }
    }
    // Frost's fine grain, as Pane's glass has it.
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = noise(); alpha = if (depth == Depth.WELL) 10 else 26 }
    private val veil = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * density }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val light = Paint(Paint.ANTI_ALIAS_FLAG)
    private var builtTop = Int.MIN_VALUE
    private var builtH = -1
    private var builtLeft = Int.MIN_VALUE
    private var builtW = -1
    private var fixedRim: Int? = null
    /** A soft light inside the glass in this colour (a Settings tile's, from its icon), around [glowX], [glowY]. */
    var glow: Int? = null
        set(v) { field = v; builtH = -1; invalidateSelf() }
    /** Where the light sits, in pixels from the top left. */
    var glowX = 0f
    var glowY = 0f
    private val r = RectF()
    /** For sheets along the bottom: only the top corners are round. */
    var flatBottom = false
    var fill: Int
        get() = bg.color
        set(v) { bg.color = v; invalidateSelf() }
    /** A plain edge colour of its own (an accent, or 0 for none), instead of the light. */
    var rimColor: Int
        get() = fixedRim ?: rim.color
        set(v) { fixedRim = v; rim.shader = null; rim.color = v; invalidateSelf() }

    /** Back to the light along its edge, after a plain [rimColor]. */
    fun rimReset() {
        if (fixedRim == null) return
        fixedRim = null
        builtH = -1
        invalidateSelf()
    }

    private fun build() {
        val top = bounds.top.toFloat()
        val h = bounds.height().toFloat().coerceAtLeast(1f)
        val clear = Color.TRANSPARENT
        when (depth) {
            Depth.WELL -> {
                if (fixedRim == null) rim.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
                    intArrayOf(Retro.withAlpha(Color.BLACK, 0.45f), Retro.withAlpha(Color.WHITE, 0.07f)), null, Shader.TileMode.CLAMP)
                shade.shader = android.graphics.LinearGradient(0f, top, 0f, top + minOf(12f * density, h),
                    intArrayOf(Retro.withAlpha(Color.BLACK, 0.30f), clear), null, Shader.TileMode.CLAMP)
            }
            else -> {
                val strong = depth == Depth.FLOAT
                if (fixedRim == null) rim.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
                    intArrayOf(Retro.withAlpha(Retro.INK, if (strong) 0.16f else 0.10f), Retro.withAlpha(Retro.INK, 0.04f)), null, Shader.TileMode.CLAMP)
                // Pane's glint: light catching the top edge, fading down its sides.
                glint.shader = android.graphics.LinearGradient(0f, top, 0f, top + minOf((if (strong) 70f else 90f) * density, h),
                    intArrayOf(Retro.withAlpha(Color.WHITE, if (strong) 0.40f else 0.30f), clear), null, Shader.TileMode.CLAMP)
            }
        }
        val g = glow
        light.shader = if (g == null) null else {
            val reach = maxOf(bounds.width(), bounds.height()).toFloat() * 0.95f
            android.graphics.RadialGradient(bounds.left + glowX, top + glowY, reach.coerceAtLeast(1f),
                intArrayOf(Retro.withAlpha(g, 0.22f), Retro.withAlpha(g, 0.08f), clear), floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP)
        }
        builtTop = bounds.top
        builtH = bounds.height()
        builtLeft = bounds.left
        builtW = bounds.width()
    }

    override fun draw(c: Canvas) {
        r.set(bounds)
        r.inset(density / 2f, density / 2f)
        val rr = if (flatBottom) radius else minOf(radius, r.height() / 2f)
        if (flatBottom) r.bottom += rr
        if (builtTop != bounds.top || builtH != bounds.height() || builtLeft != bounds.left || builtW != bounds.width()) build()
        // Over a sky: frost (the sky behind, blurred) under a dark veil, a breath of light over it.
        // Elsewhere: the plain glass colour.
        val frosted = depth != Depth.WELL && Frost.draw(c, callback as? android.view.View, r, rr, bg.alpha)
        val ff = fixedFill
        if (frosted && ff != null) {
            // A sheet or menu: frost under most of its own colour, to read easily over anything.
            veil.color = Retro.withAlpha(ff, 0.78f * (bg.alpha / 255f))
            c.drawRoundRect(r, rr, rr, veil)
        } else if (frosted) {
            val k = bg.alpha / 255f
            veil.color = Retro.withAlpha(Retro.BG, (if (depth == Depth.FLOAT) 0.30f else 0.40f) * k)
            c.drawRoundRect(r, rr, rr, veil)
            veil.color = Retro.withAlpha(Retro.INK, (if (depth == Depth.FLOAT) 0.075f else 0.05f) * k)
            c.drawRoundRect(r, rr, rr, veil)
        } else c.drawRoundRect(r, rr, rr, bg)
        if (glow != null) c.drawRoundRect(r, rr, rr, light)
        c.drawRoundRect(r, rr, rr, grain)
        if (depth == Depth.WELL) c.drawRoundRect(r, rr, rr, shade)
        touch.draw(c, r, rr, glow ?: Color.WHITE, maxOf(r.height() * 0.9f, r.width() * 0.6f))
        c.drawRoundRect(r, rr, rr, rim)
        if (depth != Depth.WELL) {
            // Pressed, the light on its top edge dims, as if the glass gave a little.
            glint.alpha = (255 * (1f - 0.5f * touch.k.coerceIn(0f, 1f))).toInt()
            c.drawRoundRect(r, rr, rr, glint)
        }
    }

    override fun setAlpha(alpha: Int) { bg.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private var noiseShader: BitmapShader? = null
        fun noise(): BitmapShader {
            noiseShader?.let { return it }
            val n = 160
            val g = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            g.setPixels(IntArray(n * n) { val v = Random.nextInt(256); Color.argb(255, v, v, v) }, 0, n, 0, 0, n, n)
            return BitmapShader(g, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also { noiseShader = it }
        }
    }
}

/**
 * What you press, made of the search bar's glass: see-through, dark and grained like it, but domed
 * instead of sunk (light along the top edge, a soft sheen over the top half, no outline). With an
 * [accent] it's glass tinted that colour, brightest at the top, and what's on it is drawn in [on]
 * (the accent, lightened), so a main action reads first without a flat block of paint. [lit] (0 to 1)
 * brightens it, for a press or a hold. Pill-shaped, or a circle in a square.
 */
class Lens(private val density: Float, accent: Int? = null) : Drawable(), Lit {
    override val touch = TouchLight()
    var accent: Int? = accent
        set(v) { field = v; builtH = -1; invalidateSelf() }
    var lit = 0f
        set(v) { if (v != field) { field = v; invalidateSelf() } }
    /** How strongly it's tinted (0 to 1): a hold pill rests quiet and deepens as you hold. */
    var tint = 1f
        set(v) { if (v != field) { field = v; invalidateSelf() } }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Glass.noise(); alpha = 14 }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var builtTop = Int.MIN_VALUE
    private var builtH = -1

    private fun build() {
        val top = bounds.top.toFloat()
        val h = bounds.height().toFloat().coerceAtLeast(1f)
        val clear = Color.TRANSPARENT
        val a = accent
        // A touch lighter than what's behind, as the search bar is a touch darker.
        bg.color = Retro.withAlpha(Retro.INK, 0.07f)
        if (a != null) wash.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
            intArrayOf(Retro.withAlpha(a, 0.5f), Retro.withAlpha(a, 0.27f)), null, Shader.TileMode.CLAMP)
        sheen.shader = android.graphics.LinearGradient(0f, top, 0f, top + h * 0.6f,
            intArrayOf(Retro.withAlpha(Color.WHITE, if (a != null) 0.13f else 0.08f), clear), null, Shader.TileMode.CLAMP)
        val edge = if (a != null) Retro.blend(a, Color.WHITE, 0.35f) else Retro.INK
        rim.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
            intArrayOf(Retro.withAlpha(edge, if (a != null) 0.5f else 0.2f), Retro.withAlpha(edge, 0.03f)), null, Shader.TileMode.CLAMP)
        glow.color = if (a != null) a else Retro.INK
        builtTop = bounds.top
        builtH = bounds.height()
    }

    override fun draw(c: Canvas) {
        if (builtTop != bounds.top || builtH != bounds.height()) build()
        r.set(bounds)
        r.inset(density / 2f, density / 2f)
        val rr = r.height() / 2f
        c.drawRoundRect(r, rr, rr, bg)
        if (accent != null) {
            wash.alpha = (255 * tint.coerceIn(0f, 1f)).toInt()
            c.drawRoundRect(r, rr, rr, wash)
        }
        c.drawRoundRect(r, rr, rr, grain)
        if (lit > 0.004f) {
            glow.alpha = (255 * 0.12f * lit.coerceIn(0f, 1f)).toInt()
            c.drawRoundRect(r, rr, rr, glow)
        }
        // Light gathers under the thumb, and the dome's sheen flattens as it's pressed in.
        val a = accent
        touch.draw(c, r, rr, if (a != null) on(a) else Color.WHITE, maxOf(r.height() * 1.3f, minOf(r.width() * 0.45f, r.height() * 2.4f)))
        sheen.alpha = (255 * (1f - 0.5f * touch.k.coerceIn(0f, 1f))).toInt()
        c.drawRoundRect(r, rr, rr, sheen)
        c.drawRoundRect(r, rr, rr, rim)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** What's written or drawn on glass tinted [accent]: the accent, lightened to read on it. */
        fun on(accent: Int): Int = Retro.blend(accent, Color.WHITE, 0.3f)
    }
}

/**
 * The screen behind everything: near-black with the same film grain. In the wallpaper's colours, its
 * two strongest come through as faint light, like the photo seen through smoked glass.
 */
class Backdrop : Drawable() {
    private val grain = Paint().apply { shader = Glass.noise(); alpha = 10 }
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wash2 = Paint(Paint.ANTI_ALIAS_FLAG)
    private var washW = 0
    private var washH = 0
    private var washA = 0
    private var washB = 0
    override fun draw(c: Canvas) {
        c.drawColor(Retro.BG)
        val b = bounds
        if (Retro.fromWall && Retro.BG != Color.BLACK && b.width() > 0) {
            // Remade only when the size or the colours change.
            if (washW != b.width() || washH != b.height() || washA != Retro.MUSTARD || washB != Retro.TEAL) {
                washW = b.width(); washH = b.height(); washA = Retro.MUSTARD; washB = Retro.TEAL
                val w = b.width().toFloat()
                wash.shader = android.graphics.RadialGradient(w * 0.88f, -w * 0.15f, w * 1.05f,
                    intArrayOf(Retro.withAlpha(Retro.MUSTARD, 0.2f), Retro.withAlpha(Retro.MUSTARD, 0.07f), 0),
                    floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP)
                // Kept well above the dock, so its frosted glass meets plain background.
                wash2.shader = android.graphics.RadialGradient(-w * 0.1f, b.height() * 0.42f, w * 0.8f,
                    intArrayOf(Retro.withAlpha(Retro.TEAL, 0.11f), Retro.withAlpha(Retro.TEAL, 0.035f), 0),
                    floatArrayOf(0f, 0.6f, 1f), android.graphics.Shader.TileMode.CLAMP)
            }
            c.drawRect(b, wash)
            c.drawRect(b, wash2)
        }
        c.drawRect(b, grain)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * Pane's frosted glass, as Chime has it: a sky behind a screen drawn again a quarter size, blurred, a
 * little grey and dimmed, and shown through each panel lined up with what's behind it. Where nothing has
 * registered a sky, panels are their plain glass.
 */
class Frost(private val sky: android.view.View) {
    private val node = android.graphics.RenderNode("frost")
    private var ready = false

    /** The sky drew itself into [skyNode]: the frost follows it, small. */
    fun update(skyNode: android.graphics.RenderNode) {
        val sw = (sky.width / SMALL).coerceAtLeast(1)
        val sh = (sky.height / SMALL).coerceAtLeast(1)
        node.setPosition(0, 0, sw, sh)
        if (!ready) { node.setRenderEffect(effect); ready = true }
        val c = node.beginRecording()
        c.drawColor(Retro.BG)
        c.scale(1f / SMALL, 1f / SMALL)
        c.drawRenderNode(skyNode)
        node.endRecording()
    }

    companion object {
        private const val SMALL = 4
        private val skies = ArrayList<Frost>(2)
        private val a = IntArray(2)
        private val clip = android.graphics.Path()

        fun add(f: Frost) { if (f !in skies) skies.add(f) }
        fun remove(f: Frost) { skies.remove(f) }

        /** Made once: the blur and the frosted colour (Pane's: less colour, a little darker). */
        private val effect: android.graphics.RenderEffect by lazy {
            val blur = android.graphics.RenderEffect.createBlurEffect(7f, 7f, Shader.TileMode.CLAMP)
            val tone = android.graphics.ColorMatrix().apply {
                setSaturation(0.6f)
                postConcat(android.graphics.ColorMatrix(floatArrayOf(
                    0.78f, 0f, 0f, 0f, 10f,
                    0f, 0.78f, 0f, 0f, 9f,
                    0f, 0f, 0.78f, 0f, 8f,
                    0f, 0f, 0f, 1f, 0f,
                )))
            }
            android.graphics.RenderEffect.createColorFilterEffect(android.graphics.ColorMatrixColorFilter(tone), blur)
        }

        /** Draws the frost behind [host] into its rounded shape [r]; false where there's no sky behind it. */
        fun draw(c: Canvas, host: android.view.View?, r: RectF, radius: Float, alpha: Int): Boolean {
            if (host == null || !c.isHardwareAccelerated || alpha < 4 || skies.isEmpty()) return false
            // The sky of the screen the panel is on (home's, or the alarm editor's), and where the panel
            // sits on it as laid out (not where a slide or an entrance has it for now: the frost is
            // recorded once, so it lines up once everything is at rest).
            var x = 0
            var y = 0
            var v: android.view.View = host
            var found: Frost? = null
            while (true) {
                val p = v.parent as? android.view.View ?: break
                x += v.left; y += v.top
                x -= p.scrollX; y -= p.scrollY
                v = p
                found = skies.firstOrNull { it.sky.parent === p }
                if (found != null) break
            }
            val f = found ?: return false
            a[0] = x - f.sky.left; a[1] = y - f.sky.top
            val n = c.save()
            clip.reset()
            clip.addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW)
            c.clipPath(clip)
            if (alpha < 255) c.saveLayerAlpha(r, alpha)
            c.translate(-a[0].toFloat(), -a[1].toFloat())
            c.scale(SMALL.toFloat(), SMALL.toFloat())
            c.drawRenderNode(f.node)
            c.restoreToCount(n)
            return true
        }
    }
}
