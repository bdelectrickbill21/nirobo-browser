package org.nirobo.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * The anonymous count. Nothing is sent unless the user taps Yes. What is sent: a random number made
 * on this phone, the phone model, the app version and the chosen search engine. Never searches,
 * websites, history or names.
 */
internal object UsageCount {
    private const val ADDRESS = "https://nirobo-count.infinitealphas0602.workers.dev/ping"
    private const val AGAIN_AFTER = 14L * 24 * 3600 * 1000

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("count", Context.MODE_PRIVATE)

    fun isOn(ctx: Context): Boolean = prefs(ctx).getBoolean("on", false)

    /** Asks once, the second time the app is opened or later. */
    fun askOnce(act: Activity) {
        val p = prefs(act)
        if (p.getBoolean("asked", false)) {
            sendIfDue(act)
            return
        }
        val opens = p.getInt("opens", 0) + 1
        p.edit().putInt("opens", opens).apply()
        if (opens >= 2) choose(act)
    }

    /** The question; also used by the menu to change your mind. */
    fun choose(act: Activity) {
        if (act.isFinishing) return
        AlertDialog.Builder(act)
            .setTitle("Help improve Nirobo?")
            .setMessage(
                "Share your phone model, app version and chosen search engine, with a random number so " +
                    "your phone is counted once?\n\nNever your name, searches or websites. " +
                    "You can change this any time in the menu."
            )
            .setPositiveButton("Yes, share") { _, _ ->
                prefs(act).edit().putBoolean("asked", true).putBoolean("on", true).remove("last").apply()
                sendIfDue(act)
                Toast.makeText(act, "Thank you. Sharing is on.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("No") { _, _ -> stop(act) }
            .show()
    }

    private fun stop(ctx: Context) {
        val p = prefs(ctx)
        val id = p.getString("id", null)
        p.edit().putBoolean("asked", true).putBoolean("on", false).remove("last").apply()
        // ask the counter to forget this phone; the number is kept until that has worked
        if (id != null) post(ctx, JSONObject().put("id", id).put("stop", true)) {
            prefs(ctx).edit().remove("id").apply()
        }
    }

    private fun sendIfDue(ctx: Context) {
        val p = prefs(ctx)
        if (!isOn(ctx)) {
            if (p.contains("id")) stop(ctx)
            return
        }
        val chosen = Store(ctx).searchUrl
        val engine = AboutPages.ENGINES.firstOrNull { it.third == chosen }?.first ?: "other"
        val version = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
        } catch (e: Exception) {
            "?"
        }
        val now = System.currentTimeMillis()
        val what = "$engine $version"
        if (what == p.getString("what", "") && now - p.getLong("last", 0) < AGAIN_AFTER) return
        val id = p.getString("id", null) ?: UUID.randomUUID().toString().also { p.edit().putString("id", it).apply() }
        val body = JSONObject()
            .put("id", id)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("version", version)
            .put("engine", engine)
        post(ctx, body) { prefs(ctx).edit().putString("what", what).putLong("last", now).apply() }
    }

    private fun post(ctx: Context, body: JSONObject, done: () -> Unit) {
        Thread {
            try {
                val c = URL(ADDRESS).openConnection() as HttpURLConnection
                try {
                    c.requestMethod = "POST"
                    c.connectTimeout = 8000
                    c.readTimeout = 8000
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                    if (c.responseCode == 200) done()
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
                // no internet: it is tried again next time
            }
        }.start()
    }
}
