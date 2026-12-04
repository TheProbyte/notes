package com.theprobyte.notes

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal

/**
 * Locked notes. Opening one, or taking its lock off, asks for your fingerprint or the phone's PIN
 * with Android's own prompt, every time (no grace period); Notes never sees either, Android only
 * says yes or no. On the board a locked note shows only its title and a lock, and search finds it
 * by its title alone. Leaving Notes closes an open locked note (see MainActivity.onStop), except
 * while a photo is being picked or taken for it.
 */
object Locks {
    private const val ALLOWED = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /** True while Android's prompt is up (typing the PIN leaves Notes for a moment: that isn't leaving). */
    @Volatile var asking = false
        private set

    /** What a locked note is called on the board and in the prompt. */
    fun name(n: Note): String = n.title.trim().ifEmpty { "Locked note" }

    /** Whether the phone has a fingerprint or a screen lock to ask for. */
    fun canAsk(a: Activity): Boolean =
        a.getSystemService(BiometricManager::class.java)?.canAuthenticate(ALLOWED) == BiometricManager.BIOMETRIC_SUCCESS

    /** Asks for your fingerprint (or the phone's PIN, pattern or password); [done] only if it's you, [cancelled] if not. */
    fun unlock(activity: Activity, title: String, cancelled: () -> Unit = {}, done: () -> Unit) {
        if (asking) return
        if (!canAsk(activity)) {
            // A phone with no screen lock has nothing to ask for: the note opens rather than being lost behind it.
            (activity as? MainActivity)?.note("The phone has no screen lock, so locked notes open as they are")
            done()
            return
        }
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle("Unlock with your fingerprint or the phone's PIN")
            .setAllowedAuthenticators(ALLOWED)
            .setConfirmationRequired(false)
            .build()
        asking = true
        try {
            prompt.authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    asking = false
                    done()
                }

                override fun onAuthenticationError(code: Int, message: CharSequence?) {
                    asking = false
                    cancelled()
                    // Closed by you: nothing to say.
                    if (code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) return
                    (activity as? MainActivity)?.note(message?.toString()?.takeIf { it.isNotBlank() } ?: "Couldn't unlock it")
                }
            })
        } catch (e: RuntimeException) {
            asking = false
            (activity as? MainActivity)?.note("Couldn't ask for your fingerprint")
            cancelled()
        }
    }

    /**
     * Locks [n] (at once) or takes its lock off (only after your fingerprint or PIN), kept through the
     * Store; the pill can undo either.
     */
    fun setLocked(host: MainActivity, n: Note, on: Boolean) {
        if (on == n.locked) return
        if (on) {
            if (!canAsk(host)) { host.note("Set a screen lock on the phone first, then notes can be locked"); return }
            n.locked = true
            Store.put(host, n, touch = false)
            host.undo.show("Locked") { n.locked = false; Store.put(host, n, touch = false) }
            return
        }
        unlock(host, name(n)) {
            n.locked = false
            Store.put(host, n, touch = false)
            host.undo.show("Unlocked") { n.locked = true; Store.put(host, n, touch = false) }
        }
    }
}
