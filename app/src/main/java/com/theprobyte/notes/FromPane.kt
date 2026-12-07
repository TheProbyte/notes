package com.theprobyte.notes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Pane's scratchpad (swipe left on the home screen) hands what you typed to Notes when you close it:
 * it arrives here quietly and becomes a new note, no screen opening. Only Pane may send it (Android tells us
 * who sent it); anything else is ignored.
 */
class FromPaneReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION) return
        if (Build.VERSION.SDK_INT >= 34 && sentFromPackage != PANE) return
        if (Build.VERSION.SDK_INT < 34) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty() || text.length > 20_000) return
        val done = goAsync()
        val app = ctx.applicationContext
        Store.whenLoaded {
            Store.put(app, Note(body = text))
            done.finish()
        }
    }

    companion object {
        const val ACTION = "com.theprobyte.notes.FROM_PANE"
        const val PANE = "tv.latentdiffusion.launcher"
    }
}
