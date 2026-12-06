package org.nirobo.browser

import android.app.Activity
import android.os.Handler
import android.os.Looper
import net.kidoz.sdk.Kidoz
import net.kidoz.sdk.KidozError
import net.kidoz.sdk.KidozInitializationListener

/**
 * One small, closeable support ad, nothing more. It never shows in private tabs or the sandbox
 * profile, and it stops the moment the person turns "Support ads" off in Settings. It only earns
 * a few cents until Nirobo has real numbers of users - see CLAUDE.md.
 */
internal object Ads {
    // These identify Khondoker Al Shaif's Kidoz account; they are not secret the way a password is,
    // but there is no reason to publish them anywhere else.
    private const val PUBLISHER_ID = "15913"
    private const val SECURITY_TOKEN = "4i2AUt34MOFnw8iwjfVMkXwj0n2jEouY"

    private var started = false
    private var ready = false
    private val main = Handler(Looper.getMainLooper())

    /** Safe to call every time Nirobo opens; only does real work once per app run. */
    fun start(act: Activity, onReady: () -> Unit) {
        if (ready) {
            onReady()
            return
        }
        if (started) return
        started = true
        try {
            Kidoz.initialize(act, PUBLISHER_ID, SECURITY_TOKEN, object : KidozInitializationListener {
                override fun onInitSuccess() {
                    ready = true
                    main.post { onReady() }
                }

                override fun onInitError(error: KidozError) {
                    // no ad today; the browser works exactly the same without one
                    started = false
                    main.post {
                        try {
                            android.widget.Toast.makeText(act, "Ad setup failed: " + error.message, android.widget.Toast.LENGTH_LONG).show()
                        } catch (e: Throwable) { }
                    }
                }
            })
        } catch (e: Throwable) {
            started = false
            main.post {
                try {
                    android.widget.Toast.makeText(act, "Ad setup crashed: " + e.toString(), android.widget.Toast.LENGTH_LONG).show()
                } catch (e2: Throwable) { }
            }
        }
    }
}
