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
 * The anonymous count. It is on by default, but the user is told on screen before anything is sent
 * and can turn it off there or later in the menu. Never make it silent or hide the switch.
 * What is sent: a random number made on this phone, the phone model, the app version and the chosen
 * search engine. Never searches, websites, history or names.
 */
internal object UsageCount {
    private const val ADDRESS = "https://nirobo-count.infinitealphas0602.workers.dev/ping"
    private const val AGAIN_AFTER = 14L * 24 * 3600 * 1000

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("count", Context.MODE_PRIVATE)

    fun isOn(ctx: Context): Boolean = prefs(ctx).getBoolean("on", false)

    private const val WHAT_IS_SENT =
        "Nirobo counts its users: your phone model, app version and chosen search engine, with a random " +
            "number so your phone is counted once.\n\nNever your name, searches or websites."

    /** On app start: the first time, tells the user; after that, sends if the count is on. */
    fun askOnce(act: Activity) {
        // someone who already answered keeps their answer, including "No"
        if (prefs(act).getBoolean("asked", false)) {
            sendIfDue(act)
            return
        }
        if (act.isFinishing) return
        AlertDialog.Builder(act)
            .setTitle("Anonymous count is on")
            .setMessage("$WHAT_IS_SENT\n\nYou can turn it off now, or any time in the menu.")
            .setCancelable(false)
            .setPositiveButton("OK") { _, _ -> start(act) }
            .setNegativeButton("Turn off") { _, _ -> stop(act) }
            .show()
    }

    /** From the menu, to change your mind. */
    fun choose(act: Activity) {
        if (act.isFinishing) return
        AlertDialog.Builder(act)
            .setTitle("Anonymous count")
            .setMessage(WHAT_IS_SENT)
            .setPositiveButton(if (isOn(act)) "Keep on" else "Turn on") { _, _ ->
                start(act)
                Toast.makeText(act, "The count is on.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Turn off") { _, _ -> stop(act) }
            .show()
    }

    private fun start(ctx: Context) {
        prefs(ctx).edit().putBoolean("asked", true).putBoolean("on", true).remove("last").apply()
        sendIfDue(ctx)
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

    /** Also called when the search engine is changed, so the count stays true. */
    fun sendIfDue(ctx: Context) {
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
