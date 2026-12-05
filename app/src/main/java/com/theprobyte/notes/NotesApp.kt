package com.theprobyte.notes

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.View
import java.io.File
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Starts once per process: reads settings, loads your notes in the background (so the board is ready
 * by the time it's drawn), clears out week-old trash and keeps a small local crash log.
 */
class NotesApp : Application() {

    private lateinit var prefsInstance: Prefs

    override fun onCreate() {
        super.onCreate()
        prefsInstance = Prefs(this)
        Retro.pureBlack(prefsInstance.pureBlack)
        if (prefsInstance.wallColors) Retro.applyRing(WallPalette.read(this))
        Page.frosted = prefsInstance.frostedDock
        CrashLog.install(this)
        Store.load(this)
        Reminders.channel(this)
        // Notes pinned to the shade come back (after an update, or Notes being closed by the phone).
        Store.whenLoaded { Shade.showAll(this) }
    }

    companion object {
        fun debuggable(ctx: Context) = (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        fun prefs(ctx: Context): Prefs = (ctx.applicationContext as NotesApp).prefsInstance
    }
}

/** The five buzzes, as in Bloom and Vault: soft, tick, long, confirm and reject. Off, one buzz, or stronger. */
object Buzz {
    /** [RISE]: something will happen if you let go now (a card swiped far enough, a note held over another). */
    enum class Kind { SOFT, TICK, LONG, CONFIRM, REJECT, RISE }

    fun buzz(v: View, k: Kind) {
        val mode = NotesApp.prefs(v.context).haptics
        if (mode == 0) return
        if (mode == 2) {
            val vib = v.context.getSystemService(Vibrator::class.java)
            // "No" is two low knocks and "ready" a rising swell, so they never feel like "done".
            val shaped = when (k) {
                Kind.REJECT -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK to intArrayOf(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                Kind.RISE -> VibrationEffect.Composition.PRIMITIVE_QUICK_RISE to intArrayOf()
                else -> null
            }
            if (shaped != null && vib != null && vib.areAllPrimitivesSupported(shaped.first, *shaped.second)) {
                val c = VibrationEffect.startComposition().addPrimitive(shaped.first, 1f)
                for (p in shaped.second) c.addPrimitive(p, 1f, 70)
                vib.vibrate(c.compose())
                return
            }
            val e = when (k) {
                Kind.SOFT -> VibrationEffect.EFFECT_TICK
                Kind.TICK -> VibrationEffect.EFFECT_CLICK
                Kind.LONG -> VibrationEffect.EFFECT_HEAVY_CLICK
                Kind.CONFIRM -> VibrationEffect.EFFECT_DOUBLE_CLICK
                Kind.REJECT -> VibrationEffect.EFFECT_HEAVY_CLICK
                Kind.RISE -> VibrationEffect.EFFECT_TICK
            }
            vib?.vibrate(VibrationEffect.createPredefined(e))
            return
        }
        v.performHapticFeedback(when (k) {
            Kind.SOFT -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            Kind.TICK -> HapticFeedbackConstants.SEGMENT_TICK
            Kind.LONG -> HapticFeedbackConstants.LONG_PRESS
            Kind.CONFIRM -> HapticFeedbackConstants.CONFIRM
            Kind.REJECT -> HapticFeedbackConstants.REJECT
            Kind.RISE -> if (android.os.Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CLOCK_TICK
        })
    }
}

/** Stack traces only, never what's in a note. Readable and copyable in Settings to paste to Claude. */
object CrashLog {
    fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun install(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        val app = ctx.applicationContext
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                // Only what kind of error and where: an error's message could quote a note.
                var x: Throwable? = e
                var depth = 0
                while (x != null && depth < 5) {
                    sw.append(if (depth == 0) "" else "Caused by: ").append(x.javaClass.name).append('\n')
                    for (f in x.stackTrace.take(40)) sw.append("    at ").append(f.toString()).append('\n')
                    x = x.cause; depth++
                }
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val head = "Notes ${BuildInfo.version(app)} · Android ${Build.VERSION.RELEASE} · ${Build.MODEL} · $stamp · ${t.name}\n"
                val f = file(app)
                val old = if (f.exists()) f.readText().takeLast(20_000) else ""
                f.writeText(old + "\n" + head + sw.toString())
            } catch (x: Exception) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun read(ctx: Context): String = file(ctx).takeIf { it.exists() }?.readText().orEmpty()
    fun clear(ctx: Context) { file(ctx).delete() }
}

object BuildInfo {
    fun version(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    fun build(ctx: Context): Long = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
    } catch (e: Exception) { 0L }
}
