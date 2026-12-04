package com.theprobyte.notes

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates, as Bloom does them: looks at this repo's newest GitHub release, downloads the newer
 * build and installs it over Notes. Android only accepts a build signed with Notes' own key, so
 * nobody else's build can replace it, and your notes stay. The first time, Android asks you to
 * allow installs from Notes; after that it installs without asking (Android 12 and up).
 * This is the only thing Notes ever uses the internet for.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/TheProbyte/notes/releases/latest"
    const val PAGE = "https://github.com/TheProbyte/notes/releases"
    private const val EVERY_MS = 6L * 3600 * 1000

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile var busy = false
        private set

    /** A newer build: its number, where its APK is and what's new in it. */
    class Found(val build: Long, val url: String, val notes: String)

    /** The newer build seen last, if there is one. */
    @Volatile var found: Found? = null
        private set

    /** Pure: the build number in a release tag ("build-42" is 42). */
    fun buildOf(tag: String): Long = tag.substringAfter("build-", "").toLongOrNull() ?: 0L

    /**
     * Looks for a newer build. [said] hears what to show ("Checking…", "You're on the newest"),
     * [onFound] gets a newer build. Without [force], only every few hours (and only if Settings allows).
     */
    fun check(ctx: Context, force: Boolean, said: ((String) -> Unit)? = null, onFound: ((Found) -> Unit)? = null) {
        val app = ctx.applicationContext
        val p = NotesApp.prefs(app)
        val now = System.currentTimeMillis()
        if (!force && (!p.autoCheckUpdates || now - p.lastUpdateCheck < EVERY_MS)) return
        if (busy) return
        busy = true
        p.lastUpdateCheck = now
        said?.invoke("Checking…")
        Thread {
            try {
                val json = JSONObject(get(LATEST))
                val remote = buildOf(json.optString("tag_name"))
                val mine = BuildInfo.build(app)
                if (remote <= mine) {
                    found = null
                    main.post { said?.invoke("You're on the newest version") }
                } else {
                    val assets = json.getJSONArray("assets")
                    var url: String? = null
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
                    }
                    if (url == null) throw IllegalStateException("no apk")
                    val f = Found(remote, url, json.optString("body"))
                    found = f
                    main.post {
                        said?.invoke("Version 0.1.$remote is ready")
                        onFound?.invoke(f)
                    }
                }
            } catch (e: Exception) {
                main.post { said?.invoke("Couldn't reach GitHub. Try again in a moment") }
            } finally {
                busy = false
            }
        }.start()
    }

    /** Downloads [f] (telling [progress] how far, 0 to 1) and installs it; Notes restarts on its own. */
    fun update(ctx: Context, f: Found, said: (String) -> Unit, progress: (Float) -> Unit = {}) {
        if (busy) return
        val app = ctx.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            said("Allow Notes to install updates, then tap Update again")
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { app.startActivity(i) } catch (e: Exception) { }
            return
        }
        busy = true
        said("Downloading…")
        Thread {
            try {
                val file = File(app.cacheDir, "update.apk")
                download(f.url, file) { k -> main.post { progress(k) } }
                main.post {
                    if (install(app, file)) said("Installing… Notes restarts by itself in a moment")
                    else said("It downloaded but didn't install. Try again")
                }
            } catch (e: Exception) {
                main.post { said("The download didn't finish. Try again in a moment") }
            } finally {
                busy = false
            }
        }.start()
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "Notes-app")
        c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        return c
    }

    private fun get(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun download(url: String, to: File, progress: (Float) -> Unit) {
        var c = open(url)
        var hops = 0
        // GitHub sends the file from another host: follow the hop by hand in case it isn't followed.
        while (c.responseCode in 300..399 && hops < 5) {
            val next = c.getHeaderField("Location") ?: break
            c.disconnect()
            c = open(next)
            hops++
        }
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            val tmp = File(to.parentFile, to.name + ".part")
            c.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    var lastTold = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        if (total > 0 && got - lastTold > total / 50) { lastTold = got; progress(got.toFloat() / total) }
                    }
                }
            }
            if (!tmp.renameTo(to)) throw IllegalStateException("rename")
            progress(1f)
        } finally {
            c.disconnect()
        }
    }

    private fun install(ctx: Context, apk: File): Boolean = try {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("update.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val status = Intent(ctx, InstallReceiver::class.java)
            val pending = PendingIntent.getBroadcast(ctx, id, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
        true
    } catch (e: Exception) { false }
}

/** Hears how an update install went: shows Android's confirm screen when it wants one, or what went wrong. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { context.startActivity(confirm) } catch (e: Exception) { }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                Toast.makeText(context, "The update didn't install: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** After an update installs, every reminder is booked again, to be safe. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // Kept alive until the notes are read and every reminder is booked again.
        val pending = goAsync()
        Reminders.scheduleAll(context.applicationContext)
        Store.whenLoaded { pending.finish() }
    }
}
