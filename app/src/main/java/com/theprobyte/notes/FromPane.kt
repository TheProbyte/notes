package com.theprobyte.notes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Pane's scratchpad (swipe left on the home screen) hands what you wrote or drew to Notes when you close it:
 * it arrives here quietly and becomes a new note (a drawing lands on its page), no screen opening. Only Pane may send it (Android tells us
 * who sent it); anything else is ignored.
 */
class FromPaneReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION) return
        if (Build.VERSION.SDK_INT >= 34 && sentFromPackage != PANE) return
        if (Build.VERSION.SDK_INT < 34) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val ink = intent.getStringExtra(EXTRA_INK)?.let { inkFrom(it) }
        if (ink == null && (text.isEmpty() || text.length > 20_000)) return
        val done = goAsync()
        val app = ctx.applicationContext
        Store.whenLoaded {
            val n = Note(body = text)
            if (ink != null) {
                // A page drawn on Pane's scratchpad: a canvas just as tall as the drawing, the drawing at its top.
                val c = Block.canvas(ink.first)
                c.drawings.add(ink.second)
                // Alone it is the note's page, from the top; under words it goes after them (the editor lays it
                // onto the page there, with room made for it).
                if (text.isEmpty()) n.page = c else n.blocks.add(c)
            }
            // On top of the board, sorted by hand too.
            n.order = Order.top(Store.all())
            Store.put(app, n)
            done.finish()
        }
    }

    /**
     * Pane's drawing: {"tall": height as a part of the width, "k": [{"c": colour, "w": width, "p": [x, y, …]}]},
     * every length a part of the pad's width. Null if it's empty or not one.
     */
    private fun inkFrom(json: String): Pair<Float, Drawing>? = try {
        if (json.length > 2_000_000) null else {
            val o = org.json.JSONObject(json)
            val tall = o.optDouble("tall", 1.6).toFloat().coerceIn(0.2f, 6f)
            val a = o.getJSONArray("k")
            val strokes = ArrayList<Stroke>()
            for (i in 0 until a.length()) {
                val k = a.getJSONObject(i)
                val p = k.getJSONArray("p")
                if (p.length() < 2) continue
                val pts = FloatArray(p.length() and 1.inv()) { j -> p.getDouble(j).toFloat() }
                strokes.add(Stroke(k.optInt("c", 0xFFF3E7D3.toInt()), k.optDouble("w", 0.008).toFloat(), Stroke.PEN, pts))
            }
            if (strokes.isEmpty()) null else {
                // Up to the top: the empty pad above where you started drawing isn't kept, nor below where you stopped.
                val dr = Drawing(strokes = strokes)
                val b = dr.bounds()
                val lift = b[1] - EDGE
                val moved = strokes.map { k ->
                    val pts = k.pts.copyOf()
                    var j = 1
                    while (j < pts.size) { pts[j] -= lift; j += 2 }
                    Stroke(k.color, k.width, k.pen, pts, k.ws)
                }
                val h = (b[3] - b[1] + EDGE * 2f).coerceIn(0.2f, tall)
                h to Drawing(strokes = moved.toMutableList())
            }
        }
    } catch (e: Exception) { null }

    companion object {
        const val EXTRA_INK = "com.theprobyte.notes.extra.INK"
        /** The room kept around a drawing from Pane, as a part of the width. */
        private const val EDGE = 0.04f
        const val ACTION = "com.theprobyte.notes.FROM_PANE"
        const val PANE = "tv.latentdiffusion.launcher"
    }
}
