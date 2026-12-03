package org.nirobo.browser

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.IBinder

/**
 * Google refuses sign-in inside WebView. This opens a page in a "Custom Tab": a window drawn by
 * Chrome (or another installed browser) on top of Nirobo. The sign-in stays in that browser;
 * Nirobo never sees the password or the cookies.
 */
internal object ChromeWindow {

    /** True for the pages where Google asks you to sign in. */
    fun isGoogleSignIn(url: String): Boolean {
        val u = Uri.parse(url)
        if (u.scheme != "https" || u.host != "accounts.google.com") return false
        val path = u.path ?: return false
        return path.startsWith("/gsi/") || path.startsWith("/o/oauth2/") ||
            path.contains("/signin") || path.startsWith("/ServiceLogin")
    }

    /** A browser that can draw such a window: your default one if it can, else Chrome, else any. */
    private fun provider(act: Activity): String? {
        val pm = act.packageManager
        val able = pm.queryIntentServices(Intent("android.support.customtabs.action.CustomTabsService"), 0)
            .mapNotNull { it.serviceInfo?.packageName }
            .filter { it != act.packageName }
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        val usual = pm.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        return when {
            usual != null && usual in able -> usual
            "com.android.chrome" in able -> "com.android.chrome"
            else -> able.firstOrNull()
        }
    }

    /** False when no installed browser can do it. */
    fun open(act: Activity, url: String): Boolean {
        if (!url.startsWith("https://")) return false
        return try {
            val pkg = provider(act) ?: return false
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            i.setPackage(pkg)
            // an empty "session" is what asks for a window instead of the whole browser
            val extras = Bundle()
            extras.putBinder("android.support.customtabs.extra.SESSION", null as IBinder?)
            i.putExtras(extras)
            act.startActivity(i)
            true
        } catch (e: Exception) {
            false
        }
    }
}
