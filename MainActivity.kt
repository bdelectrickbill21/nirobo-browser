package org.nirobo.browser

import android.annotation.SuppressLint
import android.app.Activity
import java.util.Locale
import android.speech.tts.TextToSpeech
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SweepGradient
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.os.Message
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.Filter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** One open page. */
internal class Tab(val web: WebView) {
    var title: String = ""
    var url: String = ""
    var progress: Int = 100
    var blocked: Int = 0
    var desktop: Boolean = false
    var reader: Boolean = false
    var isAbout: Boolean = false
    /** A restored tab waits here and only loads when you open it, to save memory and data. */
    var pending: String? = null
    /** Small picture of the page for the tab screen. Kept in memory only, never written to the phone. */
    var thumb: Bitmap? = null
    var icon: Bitmap? = null
    /** The page that opened this tab as a pop-up. */
    var openerUrl: String? = null
    var offeredChrome: Boolean = false
    var offeredAuth: Boolean = false
    @Volatile var host: String = ""
}

/** Address bar suggestions: the list is rebuilt for every letter you type. */
private class SuggestAdapter(ctx: Context, private val source: (String) -> List<String>) :
    ArrayAdapter<String>(ctx, android.R.layout.simple_dropdown_item_1line, ArrayList<String>()) {
    override fun getFilter(): Filter = object : Filter() {
        override fun performFiltering(c: CharSequence?): FilterResults {
            val r = FilterResults()
            val list = if (c.isNullOrBlank()) emptyList() else source(c.toString())
            r.values = list
            r.count = list.size
            return r
        }

        @Suppress("UNCHECKED_CAST")
        override fun publishResults(c: CharSequence?, r: FilterResults) {
            clear()
            addAll((r.values as? List<String>) ?: emptyList())
        }
    }
}

/**
 * Nirobo Browser.
 *
 * - Nirobo is the home page and the search engine.
 * - about: pages are built inside the app and work with no internet.
 * - Ads and trackers are blocked per site, with a switch for each.
 * - NewsHub is saved to the phone once a day and shown when there is no internet.
 */
open class BrowserActivity : Activity() {

    protected open val isPrivate: Boolean get() = false

    /** The sandbox is a private window that is locked down much further (see SandboxActivity). */
    protected open val isSandbox: Boolean get() = false

    /** A website opened from its home screen icon, shown full screen like an app (see WebAppActivity). */
    protected open val isApp: Boolean get() = false
    private var appHost = ""

    /** "" = the normal Personal space, "work" = the Work space (own process, own logins, own tabs). */
    protected open val space: String get() = ""

    private val homeUrl: String get() = store.homeUrl
    private val searchUrl = "https://nirobo.pages.dev/?q="
    private val desktopUa =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private val desktopViewportJs =
        "(function(){var m=document.querySelector('meta[name=viewport]');" +
            "if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m)}" +
            "m.setAttribute('content','width=1024');})();"

    private val hosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val tabs = ArrayList<Tab>()
    private var current: Tab? = null
    private var mobileUa = ""

    internal lateinit var store: Store
    private lateinit var bridge: Bridge

    private lateinit var root: FrameLayout
    private lateinit var page: LinearLayout
    internal var adBar: FrameLayout? = null
    private lateinit var holder: FrameLayout
    private lateinit var addr: EditText
    private lateinit var shield: TextView
    private lateinit var bar: ProgressBar
    private lateinit var tabCount: TextView
    private lateinit var switcher: LinearLayout
    private lateinit var switcherGrid: TabGrid
    private lateinit var switcherCount: TextView
    private lateinit var switcherSearch: EditText
    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var reloadBtn: TextView
    private lateinit var lockBtn: TextView

    // sandbox only: scripts are off until you turn them on (never saved)
    private var scriptsOn = false

    /** Where a new tab starts. */
    private val startUrl: String get() = if (isSandbox) "about:sandbox" else homeUrl

    private var fullView: View? = null
    private var fullCb: WebChromeClient.CustomViewCallback? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null

    /** Nirobo always looks like an old DVD player (WinDVD / PowerDVD era). */
    private val dvd: Boolean get() = true

    /** The glowing "LCD" colour: cyan normally, violet in private windows, red in the sandbox. */
    private val lcd: Int get() = Color.parseColor(if (isSandbox) "#FF8A80" else if (isPrivate) "#C9A6FF" else "#7FF3FF")
    private val lcdDim: Int get() = Color.parseColor(if (isSandbox) "#8A4A46" else if (isPrivate) "#6E5A94" else "#3F8A94")

    private val barColor: Int
        get() = Color.parseColor(
            if (isSandbox) "#6B1414" else if (isPrivate) "#2A1F4B" else if (dvd) "#14171C"
            else if (space == "work") "#0B3A5B" else "#0E3B2C"
        )

    /** Icons on the bottom bar: silver on the DVD theme, green otherwise. */
    private val iconColor: Int get() = if (dvd) lcd else barColor

    /** Brushed dark metal like the panel of a DVD player; the tint shows which window this is. */
    private fun glossBar(): GradientDrawable {
        val c = if (isSandbox) intArrayOf(0xFF7A2A2A.toInt(), 0xFF4A1414.toInt(), 0xFF2A0A0A.toInt(), 0xFF3A1010.toInt())
        else if (isPrivate) intArrayOf(0xFF4C4270.toInt(), 0xFF2C2550.toInt(), 0xFF17122F.toInt(), 0xFF221B40.toInt())
        else intArrayOf(0xFF4A515C.toInt(), 0xFF2A2F38.toInt(), 0xFF161A20.toInt(), 0xFF20252D.toInt())
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, c)
    }

    /** A glossy silver button (round, or a rounded rectangle for MENU) like the keys on a DVD player. */
    private fun silverKey(round: Boolean): GradientDrawable {
        val g = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFFF4F7FB.toInt(), 0xFFB4BECE.toInt(), 0xFF7C8798.toInt(), 0xFFC9D1DD.toInt())
        )
        g.shape = if (round) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        if (!round) g.cornerRadius = dp(8).toFloat()
        g.setStroke(dp(1), Color.parseColor("#4B5360"))
        return g
    }

    /** The glowing display panel (address bar and chapter counter). */
    private fun lcdPanel(radius: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(Color.parseColor(if (isSandbox) "#1A0606" else if (isPrivate) "#0E0818" else "#031018"))
        g.cornerRadius = dp(radius).toFloat()
        g.setStroke(dp(1), Color.parseColor("#8A96A8"))
        return g
    }

    /** The dark metal panel used by the menu popup. */
    private fun metalPanel(radius: Int): GradientDrawable {
        val c = if (isSandbox) intArrayOf(0xFF3A1414.toInt(), 0xFF1E0808.toInt())
        else if (isPrivate) intArrayOf(0xFF2E2650.toInt(), 0xFF140F2A.toInt())
        else intArrayOf(0xFF2A2F38.toInt(), 0xFF12151A.toInt())
        val g = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, c)
        g.cornerRadius = dp(radius).toFloat()
        g.setStroke(dp(1), Color.parseColor("#8A96A8"))
        return g
    }

    /** A menu row that glows gold from the left while pressed, like the selector in a DVD menu. */
    private fun selectorBg(): android.graphics.drawable.StateListDrawable {
        val s = android.graphics.drawable.StateListDrawable()
        val gold = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x66FFD45A, 0x00FFD45A))
        s.addState(intArrayOf(android.R.attr.state_pressed), gold)
        s.addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        return s
    }

    // ---------- plain http (only when the person says so) ----------
    // https is always tried first. If a site has no https (many government and older sites), the error page
    // offers "Open once" or "Always open this site on http". Router / LAN addresses never need asking.

    private val httpSession = HashSet<String>()

    private fun httpAllowed(host: String): Boolean {
        val h = host.lowercase()
        if (h.isEmpty()) return false
        return isPrivateHost(h) || httpSession.contains(h) || (!isPrivate && !isSandbox && store.httpAllowed(h))
    }

    private fun allowHttp(host: String, always: Boolean) {
        val h = host.lowercase()
        httpSession.add(h)
        if (always && !isPrivate && !isSandbox) store.addHttpAllowed(h)
    }

    private fun hasInternet(): Boolean = try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val n = cm.activeNetwork
        val c = if (n != null) cm.getNetworkCapabilities(n) else null
        c != null && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: Exception) {
        true
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    /** True when the app should draw its own pages dark. */
    internal fun isDark(): Boolean {
        val t = store.theme
        if (t == 1) return false
        if (t == 2) return true
        val mode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    // ---------- start ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this, space)
        Downloader.init(this, space)
        bridge = Bridge(this, store)
        window.statusBarColor = barColor
        applySecure()
        if (isSandbox) CookieManager.getInstance().setAcceptCookie(false)
        mobileUa = WebSettings.getDefaultUserAgent(this).replace("; wv", "")
        buildUi()
        if (savedInstanceState == null && !isPrivate && !isSandbox && !isApp) showDiscSplash()
        if (isPrivate) wipePrivateData()
        loadBlocklist()
        askNotificationsOnce()
        if (!isPrivate && space.isEmpty()) {
            NewsSaver.ensureScheduled(this)
            NewsSaver.saveIfDue(this) { }
        }
        val data = intent?.dataString
        // like Chrome: bring back last time's tabs, then open a tapped link on top of them
        val restored = !isPrivate && !isSandbox && !isApp && restoreSession()
        if (isApp) appHost = hostOf(data ?: "")
        if (isWebAddress(data) || !restored) newTab(if (isWebAddress(data)) data else startUrl, false)
        handleWidget(intent)
        if (isApp) updateAppBars(appHost)
    }

    /**
     * App mode has no browser bars. The address bar comes back whenever the page is on another
     * website, so you can always see where you are before typing a password.
     */
    private fun updateAppBars(host: String) {
        bottomBar.visibility = View.GONE
        tabStrip?.visibility = View.GONE
        rail?.visibility = View.GONE
        topBar.visibility = if (host.isEmpty() || host == appHost) View.GONE else View.VISIBLE
    }

    /** "Loading disc": a spinning disc on a blue screen for about a second and a half. Tap to skip. */
    private fun showDiscSplash() {
        val splash = FrameLayout(this)
        splash.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF1D4DB8.toInt(), 0xFF0A1F66.toInt(), 0xFF030A24.toInt())
        )
        splash.isClickable = true
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        val disc = object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                val r = minOf(width, height) / 2f - 4f
                p.style = Paint.Style.FILL
                p.shader = SweepGradient(
                    cx, cy,
                    intArrayOf(
                        0xFFE8EEF8.toInt(), 0xFF8FB4FF.toInt(), 0xFFFFE08A.toInt(),
                        0xFFB8F5C8.toInt(), 0xFFFF9EC8.toInt(), 0xFFE8EEF8.toInt()
                    ),
                    null
                )
                c.drawCircle(cx, cy, r, p)
                p.shader = null
                p.color = 0x66FFFFFF
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3f
                c.drawCircle(cx, cy, r * 0.34f, p)
                p.style = Paint.Style.FILL
                p.color = 0xFF0A1330.toInt()
                c.drawCircle(cx, cy, r * 0.14f, p)
            }
        }
        col.addView(disc, LinearLayout.LayoutParams(dp(130), dp(130)))
        val name = label("NIROBO", 30f, Color.WHITE)
        name.typeface = android.graphics.Typeface.DEFAULT_BOLD
        name.letterSpacing = 0.25f
        name.setPadding(0, dp(22), 0, 0)
        col.addView(name)
        col.addView(label("PLAYER", 13f, Color.parseColor("#B9C9F2")).also { it.letterSpacing = 0.6f })
        val lcdText = label("LOADING DISC...", 13f, Color.parseColor("#7FF3FF"))
        lcdText.typeface = android.graphics.Typeface.MONOSPACE
        lcdText.setPadding(0, dp(26), 0, 0)
        col.addView(lcdText)
        splash.addView(col, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(splash, FrameLayout.LayoutParams(-1, -1))
        disc.animate().rotationBy(360f).setDuration(600).setInterpolator(LinearInterpolator()).start()
        var gone = false
        fun dismiss() {
            if (gone) return
            gone = true
            splash.animate().alpha(0f).setDuration(280).withEndAction { root.removeView(splash) }.start()
        }
        splash.setOnClickListener { dismiss() }
        Handler(Looper.getMainLooper()).postDelayed({ dismiss() }, 600)
    }

    /** Opens the tabs that were open when the app was last left. Only the tab you were on loads right away. */
    private fun restoreSession(): Boolean {
        if (!store.restoreTabs) return false
        val urls = store.sessionUrls()
        if (urls.isEmpty()) return false
        val keep = store.sessionIndex().coerceIn(0, urls.size - 1)
        var chosen: Tab? = null
        for ((i, u) in urls.withIndex()) {
            val t = createTab()
            tabs.add(t)
            t.url = u
            t.title = u
            t.pending = u
            if (i == keep) chosen = t
        }
        chosen?.let { switchTo(it) }
        updateTabCount()
        return true
    }

    private fun saveSession() {
        if (isPrivate || isSandbox || isApp) return
        val urls = tabs.map { it.url }.filter { it.isNotEmpty() }
        if (urls.isEmpty()) return
        val c = current
        val pos = if (c == null) -1 else tabs.indexOf(c)
        val idx = if (pos < 0) 0 else tabs.take(pos).count { it.url.isNotEmpty() }
        store.saveSession(urls, idx)
    }

    /** Menu: bring back the tab you closed last. */
    private fun reopenClosedTab() {
        val u = store.popClosed()
        if (u == null) toast("No recently closed tabs") else newTab(u, false)
    }

    /** Matches for the address bar: bookmarks first, then history. Runs off the main thread. */
    private fun suggestionsFor(q: String): List<String> {
        val s = q.trim().lowercase()
        if (s.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        fun scan(a: org.json.JSONArray) {
            for (i in 0 until a.length()) {
                if (out.size >= 40) return
                val o = a.optJSONObject(i) ?: continue
                val u = o.optString("u")
                if (u.isEmpty() || u.startsWith("about:")) continue
                if (u.lowercase().contains(s) || o.optString("t").lowercase().contains(s)) out.add(u)
            }
        }
        scan(store.bookmarks())
        scan(store.history())
        fun bare(u: String) = u.removePrefix("https://").removePrefix("http://").lowercase()
        return out.sortedBy { if (bare(it).startsWith(s) || bare(it).startsWith("www.$s")) 0 else 1 }.take(6)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val data = intent?.dataString
        // tapping an app's icon again just brings it back as you left it
        if (isWebAddress(data) && !isApp) newTab(data, false)
        handleWidget(intent)
    }

    /** A tap on one of the home screen widgets. */
    private fun handleWidget(intent: Intent?) {
        val what = intent?.getStringExtra("nirobo_widget") ?: return
        intent?.removeExtra("nirobo_widget")
        if (what.startsWith("open:")) {
            // a tap on a "Download complete" notification
            openDownload(what.substring(5))
            return
        }
        when (what) {
            "search" -> addr.post {
                addr.requestFocus()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(addr, 0)
            }
            "voice" -> startVoiceSearch()
            "charge" -> current?.let { loadInto(it, "about:phone") }
            "speed" -> current?.let { loadInto(it, "about:internet") }
            "news" -> current?.let { loadInto(it, "about:news") }
            "newtab" -> newTab(startUrl, false)
            "private" -> if (!isPrivate && !isSandbox) openPrivate(null)
            "downloads" -> current?.let { loadInto(it, "about:downloads") }
            "bookmarks" -> current?.let { loadInto(it, "about:bookmarks") }
            "history" -> current?.let { loadInto(it, "about:history") }
        }
    }

    /** Menu: puts this page on the phone's home screen as an icon, like Chrome. */
    private fun addToHomeScreen(t: Tab) {
        val url = t.web.url ?: t.url
        if (url.isEmpty() || url.startsWith("about:") || !url.startsWith("https://")) {
            toast("Only secure web pages can be added")
            return
        }
        val sm = getSystemService(android.content.pm.ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            toast("Your home screen does not allow this")
            return
        }
        val title = (if (t.title.isEmpty() || t.title == url) hostOf(url) else t.title).take(24)
        val fallback = t.icon
        toast("Getting the website's logo\u2026")
        t.web.evaluateJavascript(SiteIcon.FIND_JS) { answer ->
            // the answer arrives as a quoted string
            val found = try {
                org.json.JSONTokener(answer).nextValue() as? String ?: ""
            } catch (e: Exception) {
                ""
            }
            Thread {
                val site = SiteIcon.load(found)
                runOnUiThread {
                    if (!isFinishing) pinApp(url, (site.name ?: title).take(24), site.icon ?: fallback)
                }
            }.start()
        }
    }

    private fun pinApp(url: String, label: String, picture: Bitmap?) {
        val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(url), this, WebAppActivity::class.java)
        val icon = if (picture != null) android.graphics.drawable.Icon.createWithBitmap(picture)
        else android.graphics.drawable.Icon.createWithResource(this, applicationInfo.icon)
        // a new id, so icons made the old way are left as they were
        val info = android.content.pm.ShortcutInfo.Builder(this, "app_" + url.hashCode())
            .setShortLabel(label)
            .setIcon(icon)
            .setIntent(open)
            .build()
        sm.requestPinShortcut(info, null)
    }

    private fun isWebAddress(s: String?): Boolean =
        s != null && (s.startsWith("http://") || s.startsWith("https://"))

    // ---------- the screen ----------

    private fun label(text: String, size: Float, color: Int): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(color)
        return t
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        root = FrameLayout(this)
        page = LinearLayout(this)
        page.orientation = LinearLayout.VERTICAL

        val top = LinearLayout(this)
        topBar = top
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        if (dvd) top.background = glossBar() else top.setBackgroundColor(barColor)
        top.setPadding(dp(8), dp(6), dp(8), dp(6))

        // the address bar suggests bookmarks and history as you type (never in private or sandbox windows)
        val omni = object : AutoCompleteTextView(this@BrowserActivity) {
            // only while you are typing in it, not when a page sets the address
            override fun enoughToFilter(): Boolean = hasFocus() && super.enoughToFilter()
        }
        addr = omni
        omni.threshold = 1
        if (!isPrivate && !isSandbox) {
            val sug = SuggestAdapter(this@BrowserActivity) { suggestionsFor(it) }
            omni.setAdapter(sug)
            omni.setOnItemClickListener { _, _, pos, _ ->
                val picked = sug.getItem(pos)
                if (picked != null) {
                    go(picked)
                    hideKeyboard()
                }
            }
        }
        omniBox = omni
        addr.setSingleLine(true)
        addr.hint = if (isSandbox) "Sandbox: type an address" else if (isPrivate) "Private: search or type address" else "Search or type address"
        addr.textSize = 14f
        addr.setTextColor(lcd)
        addr.setHintTextColor(lcdDim)
        addr.typeface = android.graphics.Typeface.MONOSPACE
        addr.imeOptions = EditorInfo.IME_ACTION_GO
        addr.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        addr.background = lcdPanel(6)
        addr.setPadding(dp(14), dp(8), dp(14), dp(8))
        addr.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                go(addr.text.toString())
                hideKeyboard()
                true
            } else {
                false
            }
        }
        addr.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) addr.post { addr.selectAll() }
        }
        // like Chrome: a lock (or info) button on the left, reload or stop on the right
        lockBtn = label("\u24D8", 18f, Color.WHITE)
        lockBtn.setPadding(dp(4), dp(4), dp(10), dp(4))
        lockBtn.setOnClickListener { showSiteInfo() }
        top.addView(lockBtn, LinearLayout.LayoutParams(wrap, wrap))
        top.addView(addr, LinearLayout.LayoutParams(0, wrap, 1f))
        // voice search: tap to speak, long-press to change the language (not in private or sandbox)
        if (!isPrivate && !isSandbox) {
            val mic = label("\uD83C\uDFA4", 18f, Color.WHITE)
            mic.setPadding(dp(10), dp(4), dp(2), dp(4))
            mic.setOnClickListener { startVoiceSearch() }
            mic.setOnLongClickListener {
                val bangla = store.voiceLang != "bn-BD"
                store.voiceLang = if (bangla) "bn-BD" else "en-US"
                toast(if (bangla) "Voice language: Bangla" else "Voice language: English")
                true
            }
            top.addView(mic, LinearLayout.LayoutParams(wrap, wrap))
        }
        reloadBtn = label("\u21BB", 20f, Color.WHITE)
        reloadBtn.setPadding(dp(10), dp(4), dp(4), dp(4))
        reloadBtn.setOnClickListener { reloadOrStop() }
        top.addView(reloadBtn, LinearLayout.LayoutParams(wrap, wrap))

        shield = label("\uD83D\uDEE1 0", 14f, Color.WHITE)
        shield.setPadding(dp(10), dp(4), dp(4), dp(4))
        shield.setOnClickListener { showShieldMenu() }
        top.addView(shield, LinearLayout.LayoutParams(wrap, wrap))

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.visibility = View.GONE

        holder = FrameLayout(this)

        // find-in-page bar, hidden until you ask for it
        findBar = LinearLayout(this)
        findBar.orientation = LinearLayout.HORIZONTAL
        findBar.gravity = Gravity.CENTER_VERTICAL
        findBar.background = glossBar()
        findBar.setPadding(dp(10), dp(6), dp(6), dp(6))
        findBar.visibility = View.GONE
        findInput = EditText(this)
        findInput.setSingleLine(true)
        findInput.hint = "Find in page"
        findInput.textSize = 14f
        findInput.setTextColor(lcd)
        findInput.setHintTextColor(lcdDim)
        findInput.typeface = android.graphics.Typeface.MONOSPACE
        findInput.background = lcdPanel(6)
        findInput.setPadding(dp(10), dp(6), dp(10), dp(6))
        findInput.imeOptions = EditorInfo.IME_ACTION_SEARCH
        findInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                current?.web?.findAllAsync(s?.toString() ?: "")
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        findInput.setOnEditorActionListener { _, _, _ ->
            current?.web?.findNext(true)
            true
        }
        findBar.addView(findInput, LinearLayout.LayoutParams(0, wrap, 1f))
        fun findBtn(t: String, action: () -> Unit) {
            val v = label(t, 16f, lcd)
            v.setPadding(dp(12), dp(8), dp(12), dp(8))
            v.setOnClickListener { action() }
            findBar.addView(v, LinearLayout.LayoutParams(wrap, wrap))
        }
        findBtn("\u25B2") { current?.web?.findNext(false) }
        findBtn("\u25BC") { current?.web?.findNext(true) }
        findBtn("\u2715") { closeFind() }

        val bottom = LinearLayout(this)
        bottomBar = bottom
        bottom.orientation = LinearLayout.HORIZONTAL
        if (dvd) bottom.background = glossBar()
        else bottom.setBackgroundColor(Color.parseColor(if (isPrivate) "#EEEAF6" else "#F1F4F2"))
        fun button(symbol: String, action: () -> Unit) {
            val menu = symbol == "MENU"
            val cell = FrameLayout(this)
            val t = label(symbol, if (menu) 11f else if (symbol.length > 1) 12f else 16f, Color.parseColor("#1A2230"))
            t.gravity = Gravity.CENTER
            t.typeface = android.graphics.Typeface.DEFAULT_BOLD
            t.background = silverKey(!menu)
            cell.setOnClickListener { action() }
            cell.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) t.alpha = 0.6f
                else if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) t.alpha = 1f
                false
            }
            cell.addView(t, FrameLayout.LayoutParams(if (menu) dp(54) else dp(38), dp(34), Gravity.CENTER))
            bottom.addView(cell, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        button("\u25C0\u25C0") { current?.web?.let { if (it.canGoBack()) it.goBack() } }
        button("\u25B6\u25B6") { current?.web?.let { if (it.canGoForward()) it.goForward() } }
        button("\u25B2") { newTab(startUrl, false) }
        button("\u25A0") { go(startUrl) }

        // chapter counter: the number of open tabs, shown like the display on a DVD player
        tabCount = label("01", 14f, lcd)
        tabCount.gravity = Gravity.CENTER
        tabCount.typeface = android.graphics.Typeface.MONOSPACE
        tabCount.background = lcdPanel(5)
        val tabCell = FrameLayout(this)
        tabCell.setOnClickListener { showSwitcher() }
        tabCell.addView(tabCount, FrameLayout.LayoutParams(dp(40), dp(30), Gravity.CENTER))
        bottom.addView(tabCell, LinearLayout.LayoutParams(0, dp(52), 1f))

        button("MENU") { showMenu() }

        setupAds()
        applyBarPosition()
        applyBarPosition()
        root.addView(page, FrameLayout.LayoutParams(match, match))

        buildSwitcher()

        setContentView(root)
    }

    /**
     * One thin, closeable strip just above the toolbar. Never in private tabs, never in the
     * sandbox profile, never unless "Support ads" is on in Settings. Closing it hides it for the
     * rest of this time the app is open; turning the setting off stops it for good.
     */
    /** Called once from onCreate, and again (safe to repeat) whenever "Support ads" is turned on
     * from Settings in an already-running session, since onCreate only runs once per window. */
    internal fun setupAds() {
        if (isPrivate || isSandbox || !store.showAds) return
        if (adBar != null) return
        Ads.start(this) {
            if (isFinishing || isDestroyed) return@start
            try {
                val banner = net.kidoz.ads.banner.KidozBannerView(this)
                banner.setBannerPosition(net.kidoz.ads.banner.KidozBannerView.Position.BOTTOM_CENTER)
                banner.setAutoShow(false)

                val strip = FrameLayout(this)
                strip.setBackgroundColor(Color.parseColor(if (dvd) "#0B1512" else "#EDEDED"))
                strip.addView(banner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

                val tag = label("AD", 9f, Color.parseColor("#888888"))
                tag.setPadding(dp(5), dp(1), dp(5), dp(1))
                val tagLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
                tagLp.leftMargin = dp(4); tagLp.topMargin = dp(2)
                strip.addView(tag, tagLp)

                val close = label("✕", 14f, Color.parseColor("#888888"))
                close.setPadding(dp(10), dp(6), dp(10), dp(6))
                close.setOnClickListener {
                    AlertDialog.Builder(this)
                        .setTitle("Keep supporting Nirobo?")
                        .setMessage(
                            "Nirobo is completely free - no subscriptions, no hidden fees. This one " +
                            "small ad is the only thing that can help us keep building Nirobo and, " +
                            "one day, publish it properly on Google Play, the App Store and other " +
                            "app stores for everyone to use."
                        )
                        .setPositiveButton("Keep it on", null)
                        .setNegativeButton("Turn off anyway") { _, _ ->
                            try { banner.close() } catch (e: Throwable) { }
                            adBar?.visibility = View.GONE
                            store.showAds = false
                            toast("No problem at all - thank you for trying Nirobo. You can turn the ad back on anytime in Settings.")
                        }
                        .show()
                }
                strip.addView(close, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))

                strip.visibility = View.GONE
                banner.setBannerCallback(object : net.kidoz.ads.banner.KidozBannerAdCallback {
                    override fun onAdLoaded() {
                        if (!isFinishing && !isDestroyed && store.showAds) {
                            strip.visibility = View.VISIBLE
                            try { banner.show() } catch (e: Throwable) { }
                        }
                    }
                    override fun onAdFailedToLoad(error: net.kidoz.sdk.KidozError) {
                        try { toast("No ad right now: " + error.message) } catch (e: Throwable) { }
                    }
                    override fun onAdShown() { }
                    override fun onAdFailedToShow(error: net.kidoz.sdk.KidozError) { }
                    override fun onAdImpression() { }
                    override fun onAdClosed() { strip.visibility = View.GONE }
                })

                adBar = strip
                try { banner.load() } catch (e: Throwable) { toast("Ad load crashed: " + e.toString()) }
                applyBarPosition()
            } catch (e: Throwable) {
                // any problem here, and Nirobo just has no ad - never a crash over it
                try { toast("Ad setup crashed: " + e.toString()) } catch (e2: Throwable) { }
            }
        }
    }

    /** Called from Settings when "Support ads" is turned off, so the strip (if one is showing
     * right now) disappears immediately instead of waiting for a restart. */
    internal fun hideAdsNow() {
        adBar?.visibility = View.GONE
    }

    // ---------- tabs ----------

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTab(): Tab {
        val w = WebView(this)
        val t = Tab(w)
        val s = w.settings
        s.textZoom = store.textZoom
        s.javaScriptEnabled = !isSandbox || scriptsOn
        s.domStorageEnabled = !isSandbox
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mediaPlaybackRequiresUserGesture = true
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(!isSandbox)
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.useWideViewPort = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setGeolocationEnabled(false)
        s.safeBrowsingEnabled = true
        if (isPrivate) s.cacheMode = WebSettings.LOAD_NO_CACHE
        s.userAgentString = mobileUa
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, store.thirdCookies && !isPrivate)

        // dark mode for ordinary web pages
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            s.forceDark = if (isDark()) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
        }

        // The Bridge is added only while an about: page is showing (see loadInto).
        // A real website must never be able to reach it, or it could read your
        // bookmarks and history.
        w.setOnLongClickListener { v -> onLongPress(v as WebView) }
        // remembers where the finger is (to find the picture or video under a long press)
        // and gives Chrome's pull-down-to-refresh when the page is at the very top
        w.setOnTouchListener { v, e ->
            val web = v as WebView
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchX = e.x
                    touchY = e.y
                    pullStartY = if (web.scrollY == 0 && fullView == null) e.y else -1f
                    pullStartX = e.x
                }
                MotionEvent.ACTION_MOVE -> {
                    touchX = e.x
                    touchY = e.y
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> pullStartY = -1f
                MotionEvent.ACTION_UP -> {
                    val down = e.y - pullStartY
                    val side = Math.abs(e.x - pullStartX)
                    if (pullStartY >= 0f && down > dp(140) && side < down / 2 &&
                        web.scrollY == 0 && current?.web === web && fullView == null
                    ) {
                        toast("Refreshing…")
                        web.reload()
                    }
                    pullStartY = -1f
                }
            }
            false
        }

        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                val scheme = u.scheme ?: ""
                if (scheme == "about") {
                    val s = u.toString()
                    if (s.startsWith("about:openhttp")) {
                        // from the "no https" page: open the plain http version
                        val target = Uri.decode(s.substringAfter("&u=", ""))
                        if (target.startsWith("http://")) {
                            allowHttp(Uri.parse(target).host ?: "", s.contains("always=1"))
                            view.loadUrl(target)
                        }
                        return true
                    }
                    loadInto(t, s)
                    return true
                }
                if (scheme == "https" || scheme == "http") {
                    // leaving one of our own pages: take the Bridge away before the website loads
                    if (t.isAbout) {
                        t.isAbout = false
                        view.removeJavascriptInterface("Bridge")
                    }
                    if (scheme == "https") {
                        // layer 5: remove tracking parts (utm_, fbclid, gclid ...) from the link
                        if (store.cleanLinks) {
                            val clean = cleanTracking(u.toString())
                            if (clean != u.toString()) {
                                view.loadUrl(clean)
                                return true
                            }
                        }
                        return false
                    }
                    if (httpAllowed(u.host ?: "")) return false
                    view.loadUrl(u.buildUpon().scheme("https").build().toString())
                    return true
                }
                if (isSandbox) {
                    toast("Blocked in the sandbox")
                    return true
                }
                if (scheme != "mailto" && scheme != "tel" && scheme != "sms" &&
                    scheme != "smsto" && scheme != "geo" && scheme != "market"
                ) {
                    toast("Blocked a link that tried to open another app")
                    return true
                }
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (e: Exception) {
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.isForMainFrame) return null
                val host = request.url.host ?: return null
                // sandbox: a page may only load files from its own site
                if (isSandbox && !sameSite(host, t.host)) return blockedResponse(t)
                // local network shield: a website may not poke at your router or other devices
                if (store.localShield && isPrivateHost(host) && !isPrivateHost(t.host)) return blockedResponse(t)
                // per-site switch belongs to the PAGE the user is on, not to the file being loaded
                if (!store.siteShield(t.host)) return null
                // layer 1: the list of ad and tracker sites
                if (isBlocked(host)) return blockedResponse(t)
                // gambling / betting sites loaded as ads inside other pages
                if (store.adPatterns && !sameSite(host, t.host) && gamblingHost.containsMatchIn(host.lowercase())) {
                    return blockedResponse(t)
                }
                // YouTube ad calls (same site as the video, so layer 2 skips them)
                if (store.adPatterns && isYoutube(t.host) && isYoutube(host) &&
                    ytAdUrl.containsMatchIn(request.url.toString().lowercase())
                ) {
                    return blockedResponse(t)
                }
                // layer 2: ad addresses, only for files that come from another site
                if (store.adPatterns && !sameSite(host, t.host) &&
                    adPattern.containsMatchIn(request.url.toString().lowercase())
                ) {
                    return blockedResponse(t)
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                t.blocked = 0
                if (!isPrivate && !isSandbox && !t.offeredChrome && ChromeWindow.isGoogleSignIn(url)) {
                    t.offeredChrome = true
                    // go back to the site that asked for the sign-in, not to Google's middle step
                    val from = t.openerUrl ?: t.url
                    val site = if (from.startsWith("https://") && !ChromeWindow.isGoogleSignIn(from)) from else url
                    view.post {
                        offerChromeWindow(
                            t, site, "Google sign-in",
                            "Google does not allow sign-in inside Nirobo. Open " + hostOf(site) +
                                " in a Chrome window and sign in there? You stay signed in only in that " +
                                "window, and Nirobo's ad blocking does not work in it."
                        )
                    }
                }
                if (!isPrivate && !isSandbox && url.startsWith("https://")) {
                    // tells NiroboAuth.needed() if the page tries a fingerprint/security-key sign-in;
                    // put back after every navigation, since a new page has none of this
                    view.evaluateJavascript(
                        "(function(){var c=navigator.credentials;if(!c)return;" +
                            "['get','create'].forEach(function(m){var o=c[m];if(typeof o!=='function')return;" +
                            "c[m]=function(){try{NiroboAuth.needed()}catch(e){}return o.apply(c,arguments)}})" +
                            "})()",
                        null
                    )
                }
                if (hostOf(url) != t.host) t.icon = null
                // password manager fills in only on secure pages, never in private or sandbox windows
                // AUTO lets whichever password manager the person picked in Android Settings decide for
                // itself; forcing YES on every https page fought some password managers and broke
                // their autofill.
                view.importantForAutofill =
                    if (isPrivate || isSandbox) View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    else View.IMPORTANT_FOR_AUTOFILL_AUTO
                // our own pages keep the about: name we gave them
                if (!(t.isAbout && (url.startsWith("data:") || url == "about:blank"))) {
                    t.url = url
                    t.isAbout = AboutPages.isAbout(url)
                    t.host = hostOf(url)
                    if (isApp && t === current) updateAppBars(t.host)
                }
                if (t === current) {
                    shield.text = "\uD83D\uDEE1 0"
                    if (!addr.hasFocus()) addr.setText(t.url)
                    updateChrome(t)
                }
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (t.desktop) view.evaluateJavascript(desktopViewportJs, null)
                injectShieldScripts(view, t)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (t.desktop) view.evaluateJavascript(desktopViewportJs, null)
                t.progress = 100
                if (t === current) {
                    bar.visibility = View.GONE
                    updateChrome(t)
                }
                if (!t.isAbout) {
                    injectShieldScripts(view, t)
                    if (store.cookieBlock) view.evaluateJavascript(COOKIE_JS, null)
                    if (t.reader) applyReader(t)
                    if (!isPrivate) store.addHistoryLater(url, t.title)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    val why = TextUtils.htmlEncode(error.description.toString())
                    val failed = request.url
                    val code = error.errorCode
                    // connect / timeout / io / ssl / unknown on an https address while the internet itself works:
                    // the site probably has no (working) https
                    val offerHttp = failed.scheme == "https" &&
                        code in intArrayOf(-1, -6, -7, -8, -11) && hasInternet() &&
                        !isPrivateHost(failed.host ?: "")
                    val saved = File(filesDir, "news_saved.json")
                    val hasNews = saved.exists() && saved.length() > 1000
                    fun btn(href: String, text: String, gold: Boolean) =
                        "<p><a href='" + href + "' style='display:block;text-align:center;padding:13px;" +
                            "border-radius:999px;text-decoration:none;font-weight:700;" +
                            (if (gold) "background:linear-gradient(#ffe9a3,#ffd45a 50%,#e0a92a);color:#3a2a00;"
                            else "background:linear-gradient(#f7f9ff,#c3d0ee 48%,#8da2d0 52%,#d3ddf4);color:#0a1f66;") +
                            "border:1px solid #fff'>" + text + "</a></p>"
                    var body = ""
                    if (offerHttp) {
                        val plain = "http://" + failed.toString().substring(8)
                        val enc = Uri.encode(plain)
                        body += "<div style='margin:16px 0;padding:14px;border-radius:12px;" +
                            "background:rgba(255,212,90,.15);border:1px solid #ffd45a;color:#ffe9a3'>" +
                            "<b>This site may have no secure (https) version.</b><br>" +
                            "Some government and older sites still use plain http. Others on the same network " +
                            "could read what you type there, so do not enter passwords or private data.</div>" +
                            btn("about:openhttp?always=0&u=$enc", "Open once on http", true) +
                            btn("about:openhttp?always=1&u=$enc", "Always open this site on http", false)
                    }
                    body += btn(TextUtils.htmlEncode(failed.toString()), "Try again (https)", false)
                    if (hasNews) body += btn("about:news", "Read the saved news", false)
                    val html = "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                        "</head><body style='font-family:Trebuchet MS,sans-serif;padding:24px;color:#fff;" +
                        "background:radial-gradient(ellipse at 50% -10%,#2a66e0,#0e2d8f 40%,#030a24) fixed;" +
                        "line-height:1.55'>" +
                        "<h2 style='margin:0 0 8px;letter-spacing:3px;text-transform:uppercase'>" +
                        (if (offerHttp) "No secure version" else "No disc") + "</h2>" +
                        "<p style='color:#b9c9f2;word-break:break-word'>" + TextUtils.htmlEncode(failed.host ?: "") +
                        " - " + why + "</p>" +
                        (if (offerHttp) "" else "<p style='color:#b9c9f2'>Check your internet connection. " +
                            "Nirobo opens secure (https) pages first.</p>") +
                        body + "</body></html>"
                    view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                }
            }
        }

        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                t.progress = newProgress
                if (t === current) {
                    bar.progress = newProgress
                    bar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                    updateChrome(t)
                }
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                t.title = title ?: ""
            }

            override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                t.icon = icon
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (isSandbox || !isUserGesture) return false
                // a link you tapped loads behind the page you are reading;
                // a window opened by a button (sign-in, payment) comes to the front
                val hit = view.hitTestResult.type
                val isLink = hit == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    hit == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                val nt = newTab(null, isLink && view === current?.web)
                nt.openerUrl = t.url
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = nt.web
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                tabs.firstOrNull { it.web === window }?.let { closeTab(it) }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullView = view
                fullCb = callback
                view.setBackgroundColor(Color.BLACK)
                root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                page.visibility = View.GONE
                this@BrowserActivity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }

            override fun onHideCustomView() {
                exitFullscreen()
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { handleSitePermission(request) }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                runOnUiThread { handleSiteLocation(origin, callback) }
            }

            override fun onShowFileChooser(
                view: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                if (isSandbox) {
                    filePathCallback.onReceiveValue(null)
                    return true
                }
                fileCb?.onReceiveValue(null)
                fileCb = filePathCallback
                return try {
                    startActivityForResult(fileChooserParams.createIntent(), 1)
                    true
                } catch (e: Exception) {
                    fileCb = null
                    false
                }
            }
        }

        // lets the page hand over a blob: file in pieces (needs a secret token, see BlobSaver)
        if (!isSandbox) w.addJavascriptInterface(blobSaver, "NiroboBlob")
        // a page's own fingerprint/face/security-key sign-in: WebView cannot show that system
        // prompt, so offer a Chrome window instead, where it works
        if (!isSandbox) w.addJavascriptInterface(object : Any() {
            @JavascriptInterface
            fun needed() {
                runOnUiThread {
                    if (!isPrivate && !t.offeredAuth && t === current) {
                        t.offeredAuth = true
                        offerChromeWindow(
                            t, t.url, "Fingerprint sign-in",
                            "This page wants fingerprint, face or security-key sign-in. Nirobo cannot show " +
                                "that prompt. Open " + hostOf(t.url) + " in a Chrome window and try there?"
                        )
                    }
                }
            }
        }, "NiroboAuth")
        w.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            if (isSandbox) {
                toast("Downloads are blocked in the sandbox")
                return@setDownloadListener
            }
            when {
                url.startsWith("blob:") -> saveBlob(w, url, contentDisposition, mimetype)
                url.startsWith("data:") -> saveDataLink(url, contentDisposition, mimetype)
                else -> enqueueDownload(url, userAgent, contentDisposition, mimetype, w.url)
            }
        }
        return t
    }

    // ---------- site permissions (camera, microphone, location) ----------
    // Each website asks through our own prompt. "Allow" / "Block" are remembered per site (never in
    // private windows); the sandbox always says no. Android's own permission is asked only after Allow.

    private var pendingPermRequest: PermissionRequest? = null
    private var pendingPermResources: Array<String> = emptyArray()
    private var pendingGeoCb: GeolocationPermissions.Callback? = null
    private var pendingGeoOrigin: String = ""

    private fun osGranted(p: String): Boolean = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Result: 2 = allow and remember, 1 = allow this time, 0 = block and remember, -1 = block this time. */
    private fun askSite(host: String, what: String, result: (Int) -> Unit) {
        if (isFinishing) {
            result(-1)
            return
        }
        var done = false
        fun decide(c: Int) {
            if (done) return
            done = true
            result(c)
        }
        val b = AlertDialog.Builder(this)
            .setTitle("Allow $what?")
            .setMessage("$host wants to use your $what.")
            .setOnCancelListener { decide(-1) }
        if (isPrivate) {
            b.setPositiveButton("Allow") { _, _ -> decide(1) }
            b.setNegativeButton("Block") { _, _ -> decide(-1) }
        } else {
            b.setPositiveButton("Allow") { _, _ -> decide(2) }
            b.setNeutralButton("Only this time") { _, _ -> decide(1) }
            b.setNegativeButton("Block") { _, _ -> decide(0) }
        }
        try {
            b.show()
        } catch (e: Exception) {
            decide(-1)
        }
    }

    private fun handleSitePermission(request: PermissionRequest) {
        val origin = request.origin
        val host = origin.host ?: ""
        if (isSandbox || origin.scheme != "https" || host.isEmpty()) {
            request.deny()
            return
        }
        val kinds = ArrayList<String>()
        val res = ArrayList<String>()
        for (r in request.resources) {
            if (r == PermissionRequest.RESOURCE_VIDEO_CAPTURE) {
                kinds.add("cam")
                res.add(r)
            } else if (r == PermissionRequest.RESOURCE_AUDIO_CAPTURE) {
                kinds.add("mic")
                res.add(r)
            }
        }
        if (kinds.isEmpty()) {
            request.deny()
            return
        }
        if (kinds.any { store.sitePerm(host, it) == "deny" }) {
            request.deny()
            return
        }
        if (kinds.all { store.sitePerm(host, it) == "allow" }) {
            grantSite(request, res)
            return
        }
        val what = if (kinds.size == 2) "camera and microphone" else if (kinds[0] == "cam") "camera" else "microphone"
        askSite(host, what) { c ->
            when (c) {
                2 -> {
                    kinds.forEach { store.setSitePerm(host, it, "allow") }
                    grantSite(request, res)
                }
                1 -> grantSite(request, res)
                0 -> {
                    kinds.forEach { store.setSitePerm(host, it, "deny") }
                    request.deny()
                }
                else -> request.deny()
            }
        }
    }

    /** The website may use it; Android must also allow Nirobo itself, so ask for that now if needed. */
    private fun grantSite(request: PermissionRequest, res: List<String>) {
        val need = ArrayList<String>()
        if (res.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) && !osGranted(android.Manifest.permission.CAMERA)) {
            need.add(android.Manifest.permission.CAMERA)
        }
        if (res.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) && !osGranted(android.Manifest.permission.RECORD_AUDIO)) {
            need.add(android.Manifest.permission.RECORD_AUDIO)
        }
        if (need.isEmpty()) {
            try {
                request.grant(res.toTypedArray())
            } catch (e: Exception) {
            }
            return
        }
        try {
            pendingPermRequest?.deny()
        } catch (e: Exception) {
        }
        pendingPermRequest = request
        pendingPermResources = res.toTypedArray()
        requestPermissions(need.toTypedArray(), 710)
    }

    private fun handleSiteLocation(origin: String, cb: GeolocationPermissions.Callback) {
        val host = hostOf(origin)
        if (isSandbox || !origin.startsWith("https://") || host.isEmpty()) {
            cb.invoke(origin, false, false)
            return
        }
        when (store.sitePerm(host, "loc")) {
            "deny" -> cb.invoke(origin, false, false)
            "allow" -> grantLocation(origin, cb)
            else -> askSite(host, "location") { c ->
                when (c) {
                    2 -> {
                        store.setSitePerm(host, "loc", "allow")
                        grantLocation(origin, cb)
                    }
                    1 -> grantLocation(origin, cb)
                    0 -> {
                        store.setSitePerm(host, "loc", "deny")
                        cb.invoke(origin, false, false)
                    }
                    else -> cb.invoke(origin, false, false)
                }
            }
        }
    }

    private fun grantLocation(origin: String, cb: GeolocationPermissions.Callback) {
        if (osGranted(android.Manifest.permission.ACCESS_FINE_LOCATION) ||
            osGranted(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            cb.invoke(origin, true, false)
            return
        }
        try {
            pendingGeoCb?.invoke(pendingGeoOrigin, false, false)
        } catch (e: Exception) {
        }
        pendingGeoCb = cb
        pendingGeoOrigin = origin
        requestPermissions(
            arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION),
            711
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 710) {
            val r = pendingPermRequest
            pendingPermRequest = null
            if (r != null) {
                val ok = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
                try {
                    if (ok) r.grant(pendingPermResources) else r.deny()
                } catch (e: Exception) {
                }
                if (!ok) toast("Allow it in Android settings to use it here")
            }
        } else if (requestCode == 711) {
            val cb = pendingGeoCb
            pendingGeoCb = null
            if (cb != null) {
                val ok = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
                try {
                    cb.invoke(pendingGeoOrigin, ok, false)
                } catch (e: Exception) {
                }
                if (!ok) toast("Allow location in Android settings to use it here")
            }
        }
    }

    // ---------- downloads ----------

    private var askedNotification = false

    private val blobSaver by lazy { BlobSaver(applicationContext) { m -> runOnUiThread { toast(m) } } }

    /** Android 9 asks before a file is saved, Android 13 asks once so progress can show as a notification. */
    private fun askStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 702)
            toast("Allow storage, then start the download again")
            return false
        }
        if (Build.VERSION.SDK_INT >= 33 && !askedNotification &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotification = true
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 701)
        }
        return true
    }

    /** A blob: link only exists inside its page, so the page itself reads it and hands the bytes over. */
    private fun saveBlob(w: WebView, url: String, cd: String?, mime: String?) {
        if (!askStoragePermission()) return
        Downloader.init(this)
        blobSaver.fetch(w, url, parseDisposition(cd) ?: "download", mime ?: "", isPrivate)
        toast("Saving file\u2026")
    }

    /** A data: link holds the whole file inside the address. */
    private fun saveDataLink(url: String, cd: String?, mime: String?) {
        if (!askStoragePermission()) return
        Downloader.init(this)
        val name = parseDisposition(cd) ?: "download"
        if (Downloader.saveDataUrl(url, name, mime ?: "", isPrivate)) toast("Saving $name") else toast("Can't save this file")
    }

    /** Menu: "Download page" keeps the whole page (pictures included) in one .mht file you can open offline. */
    private fun downloadPage(t: Tab) {
        if (!askStoragePermission()) return
        Downloader.init(this)
        val title = if (t.title.isEmpty()) hostOf(t.url) else t.title
        val name = cleanFileName(title.take(60)) + ".mht"
        val tmp = java.io.File(Downloader.tempDir(this), "p" + System.currentTimeMillis() + ".tmp")
        t.web.saveWebArchive(tmp.absolutePath, false) { path ->
            if (path == null) {
                toast("Can't save this page")
            } else {
                Downloader.addLocal(java.io.File(path), name, "multipart/related", isPrivate)
                toast("Saving page")
            }
        }
    }

    /**
     * Starts a download with Nirobo's own downloader (see Downloader.kt). Returns true when it started.
     * [referer] is the page the download came from; many websites refuse a download without it.
     */
    internal fun enqueueDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?,
        referer: String? = null
    ): Boolean {
        if (!url.startsWith("https://")) {
            toast("Blocked: downloads must use a secure (https) link")
            return false
        }
        try {
            // the server's own file name wins, like in Chrome; then the address; every name is made safe
            val name = parseDisposition(contentDisposition)
                ?: cleanFileName(URLUtil.guessFileName(url, contentDisposition, mimetype))
            val lower = name.lowercase()
            val program = listOf(".exe", ".bat", ".cmd", ".msi", ".scr", ".jar", ".vbs", ".ps1", ".sh")
            if (store.dangerFiles && program.any { lower.endsWith(it) }) {
                toast("Blocked: program files can harm your devices")
                return false
            }
            if (!askStoragePermission()) return false
            val ua = userAgent ?: (if (mobileUa.isNotEmpty()) mobileUa else "Mozilla/5.0 (Linux; Android) NiroboBrowser")
            val ext = name.substringAfterLast('.', "").lowercase()
            val type = if (!mimetype.isNullOrEmpty() && mimetype != "application/octet-stream") mimetype
            else (android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: mimetype ?: "")
            val ref = referer ?: current?.web?.url ?: ""
            val go = {
                Downloader.init(this)
                Downloader.enqueue(name, url, ua, ref, type, isPrivate)
                toast("Downloading $name")
            }
            if (lower.endsWith(".apk") || mimetype == "application/vnd.android.package-archive") {
                // like Chrome: an app file is allowed, but only after a warning
                AlertDialog.Builder(this)
                    .setTitle("This file can harm your phone")
                    .setMessage("$name is an app file. Keep it only if you trust this website.")
                    .setPositiveButton("Keep") { _, _ -> go() }
                    .setNegativeButton("Discard", null)
                    .show()
                return true
            }
            go()
            return true
        } catch (e: Exception) {
            toast("Can't download this file")
            return false
        }
    }

    /** What the Downloads page shows: every download with its live state, plus the storage numbers. */
    internal fun downloadsJson(): String {
        Downloader.init(this)
        return Downloader.snapshot(isPrivate)
    }

    internal fun clearDownloadList() {
        Downloader.clearFinished(isPrivate)
    }

    internal fun copyDownloadLink(idText: String) {
        val u = Downloader.find(idText.toLongOrNull() ?: return)?.url ?: return
        if (u.isNotEmpty()) copyText("download link", u, "Link copied")
    }

    internal fun openDownload(idText: String) {
        val id = idText.toLongOrNull() ?: return
        val d = Downloader.find(id) ?: return
        val uri = Downloader.uriFor(id)
        if (uri == null) {
            toast("The file is not there anymore")
            return
        }
        FileOpener.open(this, uri, d.name, d.mime) { msg -> toast(msg) }
    }

    internal fun shareDownload(idText: String) {
        val id = idText.toLongOrNull() ?: return
        val d = Downloader.find(id) ?: return
        val uri = Downloader.uriFor(id)
        if (uri == null) {
            toast("The file is not there anymore")
            return
        }
        try {
            val send = Intent(Intent.ACTION_SEND)
            send.type = if (d.mime.isEmpty()) "*/*" else d.mime
            send.putExtra(Intent.EXTRA_STREAM, uri)
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Share"))
        } catch (e: Exception) {
            toast("Can't share this file")
        }
    }

    /** Cancel, or delete the saved file. */
    internal fun deleteDownload(idText: String) {
        val id = idText.toLongOrNull() ?: return
        Downloader.remove(id, true)
    }

    internal fun pauseDownload(idText: String) {
        Downloader.pause(idText.toLongOrNull() ?: return)
    }

    /** Resume, or retry after a failure: the download continues where it stopped. */
    internal fun retryDownload(idText: String) {
        Downloader.resume(idText.toLongOrNull() ?: return)
    }

    private fun newTab(input: String?, background: Boolean): Tab {
        val t = createTab()
        tabs.add(t)
        if (!background) switchTo(t)
        // a tab that is not on the screen still needs a size, or some pages lay out wrongly
        else if (holder.width > 0 && holder.height > 0) {
            t.web.measure(
                View.MeasureSpec.makeMeasureSpec(holder.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(holder.height, View.MeasureSpec.EXACTLY)
            )
            t.web.layout(0, 0, holder.width, holder.height)
        }
        updateTabCount()
        if (input != null) loadInto(t, input)
        if (background && winMode) rebuildTabStrip()
        if (background) Toast.makeText(this, "Opened in a background tab", Toast.LENGTH_SHORT).show()
        return t
    }

    /** Loads either a real address or one of the internal about: pages. */
    internal fun loadInto(t: Tab, input: String) {
        val low = input.trim().lowercase()
        // hidden command: "about:sandbox" or "sandbox:<address>" opens the sandbox window
        if (!isSandbox && (low == "about:sandbox" || low.startsWith("sandbox:"))) {
            val rest = if (low.startsWith("sandbox:")) input.trim().substring(8).trim() else ""
            openSandbox(if (rest.isEmpty()) null else toUrl(rest))
            return
        }
        if (AboutPages.isAbout(input)) {
            val name = AboutPages.name(input)
            if (isSandbox && name != "blank" && name != "sandbox") {
                toast("Internal pages are switched off in the sandbox")
                return
            }
            val shown = "about:" + name
            t.isAbout = true
            t.url = shown
            t.host = ""
            t.title = shown
            // The bridge exists only for internal pages, and is removed again
            // before any real website is loaded.
            t.web.removeJavascriptInterface("Bridge")
            val html: String
            if (isSandbox) {
                AboutPages.dvd = dvd
                html = if (name == "blank") AboutPages.build("about:blank", true) else sandboxPage()
            } else {
                t.web.addJavascriptInterface(bridge, "Bridge")
                AboutPages.dvd = dvd
                html = AboutPages.build(shown, true)
            }
            // the page name is also the history address, so back/forward and the address bar keep the right name
            t.web.loadDataWithBaseURL(shown, html, "text/html", "utf-8", shown)
            if (t === current) {
                addr.setText(shown)
                shield.text = "\uD83D\uDEE1 0"
                updateChrome(t)
            }
            return
        }
        val u = toUrl(input) ?: return
        t.isAbout = false
        t.web.removeJavascriptInterface("Bridge")
        // tell the website: please do not track me (Global Privacy Control + Do Not Track)
        t.web.loadUrl(u, mapOf("Sec-GPC" to "1", "DNT" to "1"))
    }

    private fun switchTo(t: Tab) {
        current?.let { if (it !== t) captureThumb(it) }
        current = t
        holder.removeAllViews()
        (t.web.parent as? ViewGroup)?.removeView(t.web)
        holder.addView(t.web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addr.setText(t.url)
        if (isApp && t.host.isNotEmpty()) updateAppBars(t.host)
        shield.text = "\uD83D\uDEE1 ${t.blocked}"
        updateChrome(t)
        bar.progress = t.progress
        bar.visibility = if (t.progress in 1..99) View.VISIBLE else View.GONE
        updateTabCount()
        t.web.requestFocus()
        // a restored tab loads the first time you open it
        t.pending?.let {
            t.pending = null
            loadInto(t, it)
        }
    }

    private fun closeTab(t: Tab) {
        val i = tabs.indexOf(t)
        if (i < 0) return
        if (!isPrivate && !isSandbox && !isApp) store.pushClosed(t.url, t.title)
        tabs.removeAt(i)
        (t.web.parent as? ViewGroup)?.removeView(t.web)
        t.web.stopLoading()
        t.web.destroy()
        if (tabs.isEmpty()) {
            if (isPrivate || isApp) {
                finish()
                return
            }
            newTab(startUrl, false)
        } else if (current === t) {
            switchTo(tabs[minOf(i, tabs.size - 1)])
        }
        updateTabCount()
        refreshSwitcher()
        if (winMode) rebuildTabStrip()
    }

    private fun closeAll() {
        for (t in ArrayList(tabs)) {
            if (!isPrivate && !isSandbox) store.pushClosed(t.url, t.title)
            (t.web.parent as? ViewGroup)?.removeView(t.web)
            t.web.destroy()
        }
        tabs.clear()
        current = null
        if (isPrivate) {
            finish()
            return
        }
        newTab(startUrl, false)
        hideSwitcher()
    }

    private fun updateTabCount() {
        tabCount.text = String.format("%02d", tabs.size)
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(radius).toFloat()
        return g
    }

    private fun buildSwitcher() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val ink = Color.parseColor("#E8E8EA")

        switcher = LinearLayout(this)
        switcher.orientation = LinearLayout.VERTICAL
        switcher.setBackgroundColor(Color.parseColor("#131314"))
        switcher.isClickable = true
        switcher.visibility = View.GONE

        switcherCount = label("1", 15f, ink)
        switcherCount.gravity = Gravity.CENTER
        switcherCount.typeface = android.graphics.Typeface.DEFAULT_BOLD
        switcherCount.background = rounded(Color.parseColor("#38393C"), 14)
        val head = FrameLayout(this)
        head.addView(switcherCount, FrameLayout.LayoutParams(dp(80), dp(40), Gravity.CENTER))
        if (isPrivate) {
            val kind = label(if (isSandbox) "Sandbox" else "Private", 13f, Color.parseColor("#C9A6FF"))
            head.addView(kind, FrameLayout.LayoutParams(wrap, wrap, Gravity.START or Gravity.CENTER_VERTICAL))
        }
        head.setPadding(dp(16), dp(10), dp(16), dp(10))
        switcher.addView(head, LinearLayout.LayoutParams(match, wrap))

        switcherSearch = EditText(this)
        switcherSearch.setSingleLine(true)
        switcherSearch.hint = "Search your tabs"
        switcherSearch.textSize = 16f
        switcherSearch.setTextColor(ink)
        switcherSearch.setHintTextColor(Color.parseColor("#A8A9AD"))
        switcherSearch.background = rounded(Color.parseColor("#333436"), 22)
        switcherSearch.setPadding(dp(18), dp(10), dp(18), dp(10))
        // what you type here must not be learned by the keyboard in a private window
        if (isPrivate) switcherSearch.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        switcherSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                filterSwitcher()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val searchLp = LinearLayout.LayoutParams(match, wrap)
        searchLp.setMargins(dp(16), 0, dp(16), dp(4))
        switcher.addView(switcherSearch, searchLp)

        val scroll = ScrollView(this)
        switcherGrid = TabGrid(this, scroll) { from, to -> moveTab(from, to) }
        scroll.addView(switcherGrid, FrameLayout.LayoutParams(match, wrap))
        switcher.addView(scroll, LinearLayout.LayoutParams(match, 0, 1f))

        val foot = FrameLayout(this)
        val back = label("\u2190", 24f, ink)
        back.contentDescription = "Back to the page"
        back.setPadding(dp(18), dp(8), dp(18), dp(8))
        back.setOnClickListener { hideSwitcher() }
        foot.addView(back, FrameLayout.LayoutParams(wrap, wrap, Gravity.START or Gravity.CENTER_VERTICAL))
        val plus = label("\uFF0B", 24f, Color.parseColor("#1B2447"))
        plus.contentDescription = "New tab"
        plus.gravity = Gravity.CENTER
        plus.background = rounded(Color.parseColor("#BAC6F5"), 14)
        plus.setOnClickListener {
            hideSwitcher()
            newTab(startUrl, false)
        }
        foot.addView(plus, FrameLayout.LayoutParams(dp(54), dp(48), Gravity.CENTER))
        val more = label("\u22EE", 24f, ink)
        more.contentDescription = "More tab actions"
        more.setPadding(dp(22), dp(8), dp(22), dp(8))
        more.setOnClickListener { showSwitcherMenu() }
        foot.addView(more, FrameLayout.LayoutParams(wrap, wrap, Gravity.END or Gravity.CENTER_VERTICAL))
        foot.setPadding(0, dp(8), 0, dp(8))
        switcher.addView(foot, LinearLayout.LayoutParams(match, wrap))

        root.addView(switcher, FrameLayout.LayoutParams(match, match))
    }

    private fun showSwitcherMenu() {
        val names = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(name: String, action: () -> Unit) {
            names.add(name)
            acts.add(action)
        }
        if (!isPrivate) {
            add("New private tab") {
                hideSwitcher()
                openPrivate(null)
            }
            add("Reopen closed tab") {
                hideSwitcher()
                reopenClosedTab()
            }
        }
        add(if (isPrivate) "Close private tabs" else "Close all tabs") { closeAll() }
        AlertDialog.Builder(this).setItems(names.toTypedArray()) { _, i -> acts[i]() }.show()
    }

    /** Takes the small picture of a page that has been on the screen. */
    private fun captureThumb(t: Tab) {
        val w = t.web
        if (!w.isAttachedToWindow || w.width <= 0 || w.height <= 0) return
        try {
            val tw = 360
            val scale = tw.toFloat() / w.width
            val th = minOf((w.height * scale).toInt(), 460)
            if (th <= 0) return
            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565)
            val c = Canvas(bmp)
            c.drawColor(Color.WHITE)
            c.scale(scale, scale)
            c.translate(-w.scrollX.toFloat(), -w.scrollY.toFloat())
            w.draw(c)
            t.thumb = bmp
        } catch (e: Exception) {
        } catch (e: OutOfMemoryError) {
        }
    }

    private fun offerChromeWindow(t: Tab, site: String, title: String, message: String) {
        if (isFinishing || t !== current) {
            t.offeredChrome = false
            t.offeredAuth = false
            return
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Open") { _, _ ->
                if (!ChromeWindow.open(this, site)) toast("Install or update Chrome first")
                else if (t.openerUrl != null) closeTab(t)
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun showSwitcher() {
        hideKeyboard()
        current?.let { captureThumb(it) }
        switcherSearch.setText("")
        switcher.visibility = View.VISIBLE
        refreshSwitcher()
    }

    private fun hideSwitcher() {
        if (switcher.visibility != View.VISIBLE) return
        hideKeyboard()
        switcher.visibility = View.GONE
    }

    private fun refreshSwitcher() {
        switcherGrid.removeAllViews()
        switcherCount.text = tabs.size.toString()
        if (switcher.visibility != View.VISIBLE) return
        for (t in tabs) switcherGrid.addCard(tabCard(t))
        filterSwitcher()
    }

    private fun filterSwitcher() {
        val q = switcherSearch.text.toString().trim().lowercase()
        for (i in 0 until minOf(switcherGrid.childCount, tabs.size)) {
            val t = tabs[i]
            val hit = q.isEmpty() || t.title.lowercase().contains(q) || t.url.lowercase().contains(q)
            switcherGrid.getChildAt(i).visibility = if (hit) View.VISIBLE else View.GONE
        }
        switcherGrid.canDrag = q.isEmpty()
        switcherGrid.requestLayout()
    }

    private fun moveTab(from: Int, to: Int) {
        if (from !in tabs.indices || to !in tabs.indices) return
        val t = tabs.removeAt(from)
        tabs.add(to, t)
        refreshSwitcher()
        if (winMode) rebuildTabStrip()
        saveSession()
    }

    private fun tabCard(t: Tab): View {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val on = t === current
        val ink = Color.parseColor(if (on) "#1B2447" else "#E8E8EA")
        val name = if (t.title.isNotEmpty()) t.title else if (t.url.isNotEmpty()) t.url else "New tab"

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(Color.parseColor(if (on) "#BAC6F5" else "#333436"), 18)
        card.setPadding(dp(5), dp(4), dp(5), dp(5))

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val icon = t.icon
        if (icon != null) {
            val iv = android.widget.ImageView(this)
            iv.setImageBitmap(icon)
            val lp = LinearLayout.LayoutParams(dp(18), dp(18))
            lp.leftMargin = dp(6)
            head.addView(iv, lp)
        }
        val title = label(name, 14f, ink)
        title.setSingleLine(true)
        title.ellipsize = TextUtils.TruncateAt.END
        title.setPadding(dp(8), 0, 0, 0)
        head.addView(title, LinearLayout.LayoutParams(0, wrap, 1f))
        val x = label("\u2715", 17f, ink)
        x.contentDescription = "Close tab"
        x.setPadding(dp(10), dp(7), dp(8), dp(7))
        x.setOnClickListener { closeTab(t) }
        head.addView(x, LinearLayout.LayoutParams(wrap, wrap))
        card.addView(head, LinearLayout.LayoutParams(match, wrap))

        val preview = FrameLayout(this)
        preview.background = rounded(Color.parseColor("#1E1F22"), 14)
        preview.clipToOutline = true
        val thumb = t.thumb
        if (thumb != null) {
            val iv = android.widget.ImageView(this)
            iv.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            iv.setImageBitmap(thumb)
            preview.addView(iv, FrameLayout.LayoutParams(match, match))
        } else {
            // not looked at yet (for example a background tab): show its address instead
            val hint = label(if (t.host.isNotEmpty()) t.host else t.url, 12f, Color.parseColor("#A8A9AD"))
            hint.gravity = Gravity.CENTER
            hint.setPadding(dp(8), dp(8), dp(8), dp(8))
            preview.addView(hint, FrameLayout.LayoutParams(match, match))
        }
        card.addView(preview, LinearLayout.LayoutParams(match, 0, 1f))

        card.contentDescription = name
        card.setOnClickListener {
            hideSwitcher()
            switchTo(t)
        }
        return card
    }

    // ---------- find in page ----------

    private fun openFind() {
        findBar.visibility = View.VISIBLE
        findInput.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeFind() {
        findBar.visibility = View.GONE
        findInput.setText("")
        current?.web?.clearMatches()
        hideKeyboard()
    }

    // ---------- reader mode ----------

    private fun applyReader(t: Tab) {
        val size = store.readerSize
        val js = """
        (function(){
          if(document.getElementById('__nirobo_reader'))return;
          var best=null,bestLen=0;
          var cands=document.querySelectorAll('article,main,[role=main],.post,.entry-content,.article-body,#content,.content');
          for(var i=0;i<cands.length;i++){
            var n=cands[i].innerText?cands[i].innerText.length:0;
            if(n>bestLen){bestLen=n;best=cands[i]}
          }
          if(!best||bestLen<400){
            var ps=document.querySelectorAll('p');var sum=0;
            for(var j=0;j<ps.length;j++)sum+=ps[j].innerText.length;
            if(sum<400)return;
            best=document.body;
          }
          var title=document.title||'';
          var h1=document.querySelector('h1');
          if(h1&&h1.innerText)title=h1.innerText;
          var html=best.innerHTML;
          var dark=${if (isDark()) "true" else "false"};
          var bg=dark?'#0B1512':'#FBFCFB', ink=dark?'#E8F1EC':'#16241E',
              dim=dark?'#8FA79C':'#5C7A6C', line=dark?'#1E3A32':'#E2EAE5';
          var wrap=document.createElement('div');
          wrap.id='__nirobo_reader';
          wrap.style.cssText='position:fixed;inset:0;z-index:2147483647;overflow:auto;'+
            'background:'+bg+';color:'+ink+';padding:22px 18px 60px;'+
            'font-family:Georgia,serif;font-size:${size}px;line-height:1.75';
          wrap.innerHTML='<div style="max-width:680px;margin:0 auto">'+
            '<div style="font-family:-apple-system,Roboto,sans-serif;font-size:11px;'+
            'letter-spacing:1.2px;text-transform:uppercase;color:'+dim+';margin-bottom:10px">'+
            'Reader mode</div>'+
            '<h1 style="font-size:1.55em;line-height:1.25;margin:0 0 18px;color:'+ink+'">'+
            title.replace(/[<>&]/g,'')+'</h1>'+
            '<div id="__nirobo_body">'+html+'</div>'+
            '<div style="margin-top:34px;padding-top:18px;border-top:1px solid '+line+'">'+
            '<button id="__nirobo_exit" style="font-family:-apple-system,Roboto,sans-serif;'+
            'font-size:14px;font-weight:600;border:0;border-radius:10px;padding:11px 18px;'+
            'background:#0B5D3B;color:#fff">Exit reader</button></div></div>';
          document.body.appendChild(wrap);
          var b=document.getElementById('__nirobo_body');
          b.querySelectorAll('script,style,nav,aside,form,iframe,button').forEach(function(e){e.remove()});
          b.querySelectorAll('img').forEach(function(im){
            im.style.cssText='max-width:100%;height:auto;border-radius:10px;margin:14px 0';
          });
          b.querySelectorAll('a').forEach(function(a){
            a.style.color='#0B5D3B';a.style.textDecoration='underline';
          });
          b.querySelectorAll('p').forEach(function(p){p.style.margin='0 0 1.1em'});
          document.getElementById('__nirobo_exit').onclick=function(){
            var w=document.getElementById('__nirobo_reader');
            if(w)w.remove();
          };
        })();
        """
        t.web.evaluateJavascript(js, null)
    }

    private fun toggleReader() {
        val t = current ?: return
        if (t.isAbout) {
            Toast.makeText(this, "Reader mode works on web pages", Toast.LENGTH_SHORT).show()
            return
        }
        t.reader = !t.reader
        if (t.reader) {
            applyReader(t)
            Toast.makeText(this, "Reader mode on", Toast.LENGTH_SHORT).show()
        } else {
            t.web.evaluateJavascript(
                "(function(){var w=document.getElementById('__nirobo_reader');if(w)w.remove()})();", null
            )
            Toast.makeText(this, "Reader mode off", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- helpers: buttons, screen lock, sandbox ----------

    /** Android 13 and newer: ask once, so download progress can show as a notification. */
    private fun askNotificationsOnce() {
        if (isPrivate || Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED) return
        if (store.getString("notif_asked", "") == "1") return
        store.putString("notif_asked", "1")
        requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 7)
    }

    private fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }

    private fun hostOf(u: String): String = try {
        Uri.parse(u).host ?: ""
    } catch (e: Exception) {
        ""
    }

    // endings made of two parts: "a.com.bd" and "b.com.bd" are different sites
    private val twoPartEndings = setOf(
        "com.bd", "gov.bd", "edu.bd", "org.bd", "net.bd", "ac.bd", "mil.bd", "info.bd",
        "co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "co.in", "co.jp", "com.br",
        "co.za", "com.pk", "com.np", "com.lk"
    )

    private fun lastTwo(h: String): String {
        val p = h.lowercase().split('.')
        if (p.size <= 2) return h.lowercase()
        val end = p[p.size - 2] + "." + p[p.size - 1]
        return if (end in twoPartEndings) p[p.size - 3] + "." + end else end
    }

    /** Same site, roughly: the last two parts of the name match. */
    private fun sameSite(a: String, b: String): Boolean = b.isEmpty() || lastTwo(a) == lastTwo(b)

    /** Block screen mirroring, casting, recording and screenshots. Always on in private and sandbox windows. */
    internal fun applySecure() {
        if (isPrivate || store.secureScreen) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** Lock or info symbol on the left, reload or stop on the right. */
    private fun updateChrome(t: Tab) {
        reloadBtn.text = if (t.progress in 1..99) "\u2715" else "\u21BB"
        lockBtn.text = if (t.url.startsWith("https://")) "\uD83D\uDD12" else "\u24D8"
        syncWindowLayout()
    }

    private fun reloadOrStop() {
        val t = current ?: return
        if (t.progress in 1..99) {
            t.web.stopLoading()
            t.progress = 100
            bar.visibility = View.GONE
            updateChrome(t)
            return
        }
        if (t.isAbout) loadInto(t, t.url) else t.web.reload()
    }

    private fun showSiteInfo() {
        val t = current ?: return
        val message = when {
            t.isAbout -> "This page is inside Nirobo Browser. It never leaves your phone."
            t.url.startsWith("https://") -> "The connection is secure (https).\n\nBlocked on this page: ${t.blocked}"
            t.url.startsWith("http://") ->
                "NOT secure (http).\n\nOthers on the network can read what you send to this site. " +
                    "Do not type passwords or private data here.\n\nBlocked on this page: ${t.blocked}"
            else -> t.url
        }
        val b = AlertDialog.Builder(this)
            .setTitle(if (t.host.isEmpty()) "Nirobo Browser" else t.host)
            .setMessage(message)
            .setNeutralButton("Copy address") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("link", t.url))
                toast("Address copied")
            }
            .setNegativeButton("Close", null)
        if (!t.isAbout) b.setPositiveButton("Shield options") { _, _ -> showShieldMenu() }
        b.show()
    }

    private fun toggleSandboxScripts() {
        scriptsOn = !scriptsOn
        for (x in tabs) x.web.settings.javaScriptEnabled = scriptsOn
        val t = current
        if (t != null && !t.isAbout) t.web.reload()
        toast(if (scriptsOn) "Scripts are ON. Be careful." else "Scripts are OFF")
    }

    private fun sandboxPage(): String {
        val dark = isDark()
        val bg = if (dark) "#1A0F0F" else "#FFF6F4"
        val ink = if (dark) "#F3DCDC" else "#4A1414"
        return "<!DOCTYPE html><html><head><meta charset='utf-8'>" +
            "<meta name='viewport' content='width=device-width,initial-scale=1'><title>Sandbox</title></head>" +
            "<body style='font-family:sans-serif;padding:22px;line-height:1.6;background:" + bg + ";color:" + ink + "'>" +
            "<h2 style='margin:0 0 6px'>Nirobo Sandbox</h2>" +
            "<p>A locked room for links you do not trust. Type an address above.</p>" +
            "<ul style='padding-left:18px'>" +
            "<li>Scripts are off (turn them on in the menu only if you must).</li>" +
            "<li>No cookies and no stored data.</li>" +
            "<li>A page can load files only from its own site.</li>" +
            "<li>No downloads, no pop-ups, no file uploads, no other apps.</li>" +
            "<li>Nothing is saved. Closing the sandbox erases it.</li>" +
            "<li>Screenshots and screen mirroring are blocked.</li>" +
            "</ul></body></html>"
    }

    // ---------- links (long press) ----------

    private var touchX = 0f
    private var touchY = 0f
    private var pullStartY = -1f
    private var pullStartX = 0f

    /**
     * Looks at what is under the finger: a video, a sound, a picture (also a CSS background).
     * Players put a see-through layer on top of the video, so videos are also found by position.
     * Calls [done] with (kind, address, poster) or null when there is nothing to save.
     */
    @Suppress("DEPRECATION")
    private fun probeMedia(w: WebView, done: (Triple<String, String, String>?) -> Unit) {
        val sc = if (w.scale > 0f) w.scale else resources.displayMetrics.density
        val x = (touchX / sc).toInt()
        val y = (touchY / sc).toInt()
        val js = "(function(x,y){" +
            "function pick(n){var t=n.tagName;" +
            "if(t=='VIDEO'||t=='AUDIO'){var u=n.currentSrc||n.src||'';" +
            "if(!u){var s=n.querySelector('source');if(s)u=s.src;}" +
            "return JSON.stringify({k:t.toLowerCase(),u:u,p:n.poster||''});}" +
            "if(t=='IMG'){return JSON.stringify({k:'img',u:n.currentSrc||n.src||'',p:''});}" +
            "return null;}" +
            "var el=document.elementFromPoint(x,y);if(!el)return '';" +
            "for(var n=el,i=0;n&&i<6;n=n.parentElement,i++){var r=pick(n);if(r)return r;}" +
            "var vs=document.querySelectorAll('video,audio');" +
            "for(var j=0;j<vs.length;j++){var b=vs[j].getBoundingClientRect();" +
            "if(x>=b.left&&x<=b.right&&y>=b.top&&y<=b.bottom)return pick(vs[j]);}" +
            "var bg=getComputedStyle(el).backgroundImage||'';" +
            "var m=/url\\([\"']?([^\"')]+)/.exec(bg);" +
            "if(m){try{return JSON.stringify({k:'img',u:new URL(m[1],document.baseURI).href,p:''});}catch(e){}}" +
            "return '';})($x,$y)"
        w.evaluateJavascript(js) { raw ->
            var out: Triple<String, String, String>? = null
            try {
                val s = org.json.JSONTokener(raw ?: "").nextValue() as? String
                if (!s.isNullOrEmpty()) {
                    val o = org.json.JSONObject(s)
                    val u = o.optString("u")
                    if (u.isNotEmpty()) out = Triple(o.optString("k"), u, o.optString("p"))
                }
            } catch (e: Exception) {
                // nothing usable under the finger
            }
            done(out)
        }
    }

    /** The menu for a video or a sound. */
    private fun showMediaMenu(kind: String, url: String, poster: String) {
        val word = if (kind == "audio") "audio" else "video"
        val items = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(name: String, action: () -> Unit) {
            items.add(name)
            acts.add(action)
        }
        val low = url.substringBefore('#').substringBefore('?').lowercase()
        if (!isSandbox) {
            add("Download $word") {
                when {
                    url.startsWith("blob:") -> current?.web?.let { saveBlob(it, url, null, if (kind == "audio") "audio/mpeg" else "video/mp4") }
                    low.endsWith(".m3u8") || low.endsWith(".mpd") -> toast("Live or streamed $word can't be saved directly")
                    else -> downloadMedia(url, if (kind == "audio") "audio/" else "video/", if (kind == "audio") "audio/mpeg" else "video/mp4")
                }
            }
        }
        if (url.startsWith("https://")) {
            add("Open $word in new tab") { newTab(url, true) }
            add("Copy $word link") { copyText("$word link", url, "Link copied") }
            add("Share $word link") { shareText(url) }
        }
        if (poster.startsWith("https://") && !isSandbox) add("Download cover picture") { downloadImage(poster) }
        if (items.isEmpty()) {
            toast("This $word can't be saved")
            return
        }
        AlertDialog.Builder(this)
            .setTitle(if (url.length > 60) url.substring(0, 60) + "..." else url)
            .setItems(items.toTypedArray()) { _, which -> acts[which]() }
            .show()
    }

    /** Like downloadImage, but for videos and sounds: the real type is asked from the server when the name does not say. */
    private fun downloadMedia(url: String, typePrefix: String, fallback: String) {
        if (!url.startsWith("https://")) {
            toast("Blocked: downloads must use a secure (https) link")
            return
        }
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        val known = listOf(".mp4", ".webm", ".mkv", ".mov", ".m4v", ".3gp", ".mp3", ".m4a", ".aac", ".ogg", ".wav", ".opus", ".flac")
            .any { path.endsWith(it) }
        if (known) {
            enqueueDownload(url, null, null, null)
            return
        }
        Thread {
            var type = fallback
            try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.requestMethod = "HEAD"
                c.connectTimeout = 6000
                c.readTimeout = 6000
                val ct = c.contentType?.substringBefore(';')?.trim()?.lowercase()
                if (c.responseCode == 200 && ct != null && ct.startsWith(typePrefix)) type = ct
                c.disconnect()
            } catch (e: Exception) {
                // keep the guess
            }
            runOnUiThread { enqueueDownload(url, null, null, type) }
        }.start()
    }

    private fun onLongPress(w: WebView): Boolean {
        val hit = w.hitTestResult
        val type = hit.type
        val extra = hit.extra
        // a picture on its own
        if (type == WebView.HitTestResult.IMAGE_TYPE) {
            if (extra != null && extra.startsWith("https://")) {
                showLinkMenu(null, extra)
            } else {
                toast("This picture can't be saved")
            }
            return true
        }
        // a link, or a picture that is also a link
        if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            val img = if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) extra else null
            val h = Handler(Looper.getMainLooper()) { m ->
                val u = m.data.getString("url")
                if (u != null) showLinkMenu(u, img)
                true
            }
            w.requestFocusNodeHref(h.obtainMessage())
            return true
        }
        if (type == WebView.HitTestResult.UNKNOWN_TYPE) {
            // a video, a sound or a covered picture? then show the save menu
            probeMedia(w) { found ->
                if (found != null && current?.web === w) {
                    if (found.first == "img") showLinkMenu(null, found.second) else showMediaMenu(found.first, found.second, found.third)
                } else {
                    // pressing on text selects it. Only when nothing got selected do we show the page menu.
                    w.postDelayed({
                        w.evaluateJavascript("(window.getSelection()+'').length") { v ->
                            if (v == "0" && current?.web === w) showPageMenu()
                        }
                    }, 300)
                }
            }
        }
        return false
    }

    private fun showPageMenu() {
        val t = current ?: return
        val items = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(name: String, action: () -> Unit) {
            items.add(name)
            acts.add(action)
        }
        if (t.web.canGoBack()) add("Back") { t.web.goBack() }
        if (t.web.canGoForward()) add("Forward") { t.web.goForward() }
        add("Reload") { reloadOrStop() }
        if (!t.isAbout) {
            add("Save as PDF or print") { printPage() }
            if (!isSandbox) add("Download page") { downloadPage(t) }
            add("Share") {
                val send = Intent(Intent.ACTION_SEND)
                send.type = "text/plain"
                send.putExtra(Intent.EXTRA_TEXT, t.web.url ?: t.url)
                startActivity(Intent.createChooser(send, "Share"))
            }
            add(if (t.reader) "Exit reading mode" else "Open in reading mode") { toggleReader() }
            add("Summarize page") { summarizePage() }
            if (!isSandbox && t.url.startsWith("https://")) add("Translate page") { translatePage() }
        }
        AlertDialog.Builder(this)
            .setItems(items.toTypedArray()) { _, which -> acts[which]() }
            .show()
    }

    /** Google Translate opens the page: Google gets its address, so ask first. */
    private fun translatePage() {
        val t = current ?: return
        if (t.isAbout || !t.url.startsWith("https://")) {
            toast("Translation works on https web pages")
            return
        }
        val names = arrayOf("বাংলা (Bangla)", "English", "العربية (Arabic)", "हिन्दी (Hindi)", "اردو (Urdu)")
        val codes = arrayOf("bn", "en", "ar", "hi", "ur")
        val address = t.url
        AlertDialog.Builder(this)
            .setTitle("Translate with Google to:\n(Google will get this page's address)")
            .setItems(names) { _, n ->
                loadInto(
                    t, "https://translate.google.com/translate?sl=auto&tl=" + codes[n] +
                        "&u=" + URLEncoder.encode(address, "UTF-8")
                )
            }
            .show()
    }

    /** Main sentences of the page, worked out on the phone. */
    private fun summarizePage() {
        val t = current ?: return
        if (t.isAbout) {
            toast("Summary works on web pages")
            return
        }
        val js = "(function(){var best=null,len=0;" +
            "document.querySelectorAll('article,main,[role=main],.entry-content,.article-body').forEach(function(e){" +
            "var n=(e.innerText||'').length;if(n>len){len=n;best=e}});" +
            "if(len<400)best=document.body;if(!best)return '';" +
            "var out=[];best.querySelectorAll('p,li,blockquote').forEach(function(e){" +
            "if(!e.closest('nav,header,footer,aside'))out.push(e.innerText)});" +
            "var s=out.join('\\n');if(s.length<400)s=best.innerText||'';return s.slice(0,150000)})()"
        t.web.evaluateJavascript(js) { raw ->
            val text = try {
                org.json.JSONTokener(raw ?: "").nextValue() as? String ?: ""
            } catch (e: Exception) {
                ""
            }
            val points = Summarizer.summarize(text)
            if (isDestroyed) return@evaluateJavascript
            if (points.isEmpty()) toast("Not enough text on this page to summarize")
            else showSummary(points)
        }
    }

    private var voice: TextToSpeech? = null

    private fun showSummary(points: List<String>) {
        stopVoice()
        val box = AlertDialog.Builder(this)
            .setTitle("Main points")
            .setMessage(points.joinToString("\n\n") { "• $it" })
            .setNeutralButton("Listen", null)
            .setPositiveButton("Translate") { _, _ -> translateText(points.joinToString("\n")) }
            .setNegativeButton("Close", null)
            .setOnDismissListener { stopVoice() }
            .show()
        // set after showing, so that Listen does not close the box
        val listen = box.getButton(AlertDialog.BUTTON_NEUTRAL)
        listen.setOnClickListener {
            if (voice != null) {
                stopVoice()
                listen.text = "Listen"
            } else {
                listen.text = "Stop"
                readAloud(points)
            }
        }
    }

    private fun readAloud(lines: List<String>) {
        val all = lines.joinToString(" ")
        val language = when {
            all.count { it in 'ঀ'..'৿' } > all.length / 4 -> Locale("bn", "BD")
            all.count { it in '؀'..'ۿ' } > all.length / 4 -> Locale("ar")
            all.count { it in 'ऀ'..'ॿ' } > all.length / 4 -> Locale("hi", "IN")
            else -> Locale.US
        }
        voice = TextToSpeech(applicationContext) { status ->
            runOnUiThread {
                val v = voice
                if (v != null) {
                    if (status != TextToSpeech.SUCCESS) toast("This phone has no reading voice")
                    else if (v.setLanguage(language) < TextToSpeech.LANG_AVAILABLE)
                        toast("No ${language.displayLanguage} voice. Add it in phone Settings, Text-to-speech.")
                    else lines.forEachIndexed { n, line -> v.speak(line.take(3900), TextToSpeech.QUEUE_ADD, null, "line$n") }
                }
            }
        }
    }

    private fun stopVoice() {
        voice?.stop()
        voice?.shutdown()
        voice = null
    }

    /** Opens Google Translate with the summary; its speaker button can read the translation. */
    private fun translateText(text: String) {
        val names = arrayOf("বাংলা (Bangla)", "English", "العربية (Arabic)", "हिन्दी (Hindi)", "اردو (Urdu)")
        val codes = arrayOf("bn", "en", "ar", "hi", "ur")
        AlertDialog.Builder(this)
            .setTitle("Translate with Google to:\n(Google will get this summary)")
            .setItems(names) { _, n ->
                newTab(
                    "https://translate.google.com/?sl=auto&op=translate&tl=" + codes[n] +
                        "&text=" + URLEncoder.encode(text.take(1500), "UTF-8"), false
                )
            }
            .show()
    }

    private fun printPage() {
        val t = current ?: return
        try {
            val pm = getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
            pm.print("Nirobo page", t.web.createPrintDocumentAdapter("Nirobo page"), null)
        } catch (e: Exception) {
            toast("Can't print this page")
        }
    }

    internal fun applyCookiePolicy() {
        for (x in tabs) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(x.web, store.thirdCookies && !isPrivate)
        }
    }

    private fun copyText(label: String, text: String, message: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND)
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share"))
    }

    /** Saves a picture. If the address has no file ending, the server is asked what kind of picture it is. */
    private fun downloadImage(url: String) {
        if (!url.startsWith("https://")) {
            toast("This picture can't be downloaded")
            return
        }
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        val known = listOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp").any { path.endsWith(it) }
        if (known) {
            enqueueDownload(url, null, null, null)
            return
        }
        Thread {
            var type = "image/jpeg"
            try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.requestMethod = "HEAD"
                c.connectTimeout = 6000
                c.readTimeout = 6000
                val ct = c.contentType?.substringBefore(';')?.trim()?.lowercase()
                if (c.responseCode == 200 && ct != null && ct.startsWith("image/")) type = ct
                c.disconnect()
            } catch (e: Exception) {
                // keep the guess
            }
            runOnUiThread { enqueueDownload(url, null, null, type) }
        }.start()
    }

    private fun showLinkMenu(url: String?, image: String? = null) {
        // only secure pictures can be saved
        val img = if (image != null && image.startsWith("https://")) image else null
        val items = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(name: String, action: () -> Unit) {
            items.add(name)
            acts.add(action)
        }
        if (img != null) {
            if (!isSandbox) add("Download image") { downloadImage(img) }
            add("Open image in new tab") { newTab(img, true) }
            add("Copy image link") { copyText("image link", img, "Image link copied") }
            add("Share image link") { shareText(img) }
            // sends the picture's address to Google, so it is only offered in normal windows
            if (!isPrivate && !isSandbox) {
                add("Search this image (Google Lens)") {
                    newTab("https://lens.google.com/uploadbyurl?url=" + URLEncoder.encode(img, "UTF-8"), false)
                }
            }
        }
        if (url != null) {
            add("Open in new tab") { newTab(url, true) }
            add("Open in new tab and go there") { newTab(url, false) }
            if (!isPrivate) add("Open in private tab") { openPrivate(url) }
            if (!isSandbox) add("Open in sandbox") { openSandbox(url) }
            if (!isSandbox) add("Download link") { enqueueDownload(url, null, null, null) }
            add("Copy link") { copyText("link", url, "Link copied") }
            add("Share link") { shareText(url) }
        }
        val shown = url ?: img ?: return
        AlertDialog.Builder(this)
            .setTitle(if (shown.length > 60) shown.substring(0, 60) + "..." else shown)
            .setItems(items.toTypedArray()) { _, which -> acts[which]() }
            .show()
    }

    private fun openPrivate(url: String?) {
        val i = Intent(this, PrivateActivity::class.java)
        if (url != null) i.data = Uri.parse(url)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    /** Opens the other space (Personal <-> Work) in its own window. */
    internal fun openSpace(work: Boolean, url: String?) {
        val i = Intent(this, if (work) WorkActivity::class.java else MainActivity::class.java)
        if (url != null) i.data = Uri.parse(url)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    private fun openSandbox(url: String?) {
        val i = Intent(this, SandboxActivity::class.java)
        if (url != null) i.data = Uri.parse(url)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    private fun wipePrivateData() {
        try {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            val tmp = WebView(this)
            tmp.clearCache(true)
            tmp.destroy()
        } catch (e: Exception) {
        }
    }

    // ---------- opening pages ----------

    private fun toUrl(input: String): String? {
        val t = input.trim()
        if (t.isEmpty()) return null
        if (AboutPages.isAbout(t)) return t
        return when {
            t.startsWith("https://") -> t
            t.startsWith("http://") ->
                if (httpAllowed(Uri.parse(t).host ?: "")) t else "https://" + t.substring(7)
            !t.contains(" ") && isPrivateHost(t.substringBefore('/').substringBefore(':')) -> "http://$t"
            t.contains(" ") || !t.contains(".") -> searchLink(t)
            else -> "https://$t"
        }
    }

    /** Builds the search address. A custom engine may have %s in the middle. */
    private fun searchLink(words: String): String {
        val q = URLEncoder.encode(words, "UTF-8")
        val s = store.searchUrl
        return if (s.contains("%s")) s.replace("%s", q) else s + q
    }

    private fun go(input: String) {
        val t = current ?: return
        loadInto(t, input)
    }

    /** Called from an about: page when the user taps a link. */
    internal fun openFromPage(url: String) {
        if (url.isEmpty()) return
        val t = current ?: return
        loadInto(t, url)
    }

    /** Runs JavaScript in the page the user is looking at. */
    internal fun evalInCurrent(js: String) {
        current?.web?.evaluateJavascript(js, null)
    }

    internal fun saveNewsNow(done: (Boolean) -> Unit) {
        NewsSaver.save(this) { ok -> done(ok) }
    }

    private var omniBox: AutoCompleteTextView? = null

    private fun hideKeyboard() {
        omniBox?.dismissDropDown()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(addr.windowToken, 0)
        current?.web?.requestFocus()
    }

    // ---------- the shield button ----------

    private fun showShieldMenu() {
        val t = current ?: return
        val host = try {
            Uri.parse(t.url).host ?: ""
        } catch (e: Exception) {
            ""
        }
        if (host.isEmpty()) {
            Toast.makeText(this, "Blocked ${t.blocked} ads and trackers on this page", Toast.LENGTH_SHORT).show()
            return
        }
        val on = store.siteShield(host)
        val items = arrayOf(
            if (on) "Turn blocking off for $host" else "Turn blocking on for $host",
            if (store.cookieBlock) "Stop blocking cookie pop-ups" else "Block cookie pop-ups",
            "Ad shield settings",
            "Blocked on this page: ${t.blocked}"
        )
        AlertDialog.Builder(this)
            .setTitle(host)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        store.setSiteShield(host, !on)
                        Toast.makeText(this, if (!on) "Blocking on for $host" else "Blocking off for $host", Toast.LENGTH_SHORT).show()
                        t.web.reload()
                    }
                    1 -> {
                        store.cookieBlock = !store.cookieBlock
                        Toast.makeText(this, if (store.cookieBlock) "Cookie pop-ups blocked" else "Cookie pop-ups allowed", Toast.LENGTH_SHORT).show()
                        t.web.reload()
                    }
                    2 -> loadInto(t, "about:shield")
                }
            }
            .show()
    }

    // ---------- menu ----------

    private var menuPopup: PopupWindow? = null

    private fun showMenu() {
        val t = current ?: return
        menuPopup?.dismiss()
        val ink = Color.parseColor("#EAF1FF")
        val soft = lcd
        val line = Color.parseColor("#56606F")
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val ref = arrayOfNulls<PopupWindow>(1)

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = metalPanel(12)
        box.setPadding(0, dp(6), 0, dp(6))
        val menuTitle = label("\u25B6  MAIN MENU", 12f, lcd)
        menuTitle.typeface = android.graphics.Typeface.MONOSPACE
        menuTitle.letterSpacing = 0.2f
        menuTitle.setPadding(dp(18), dp(8), dp(18), dp(6))
        box.addView(menuTitle)

        fun divider() {
            val v = View(this)
            v.setBackgroundColor(line)
            val lp = LinearLayout.LayoutParams(match, dp(1))
            lp.setMargins(dp(14), dp(6), dp(14), dp(6))
            box.addView(v, lp)
        }

        fun item(glyph: String, name: String, trailing: String, action: () -> Unit) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(18), 0, dp(18), 0)
            row.background = selectorBg()
            val gl = label(glyph, 18f, soft)
            gl.gravity = Gravity.CENTER
            row.addView(gl, LinearLayout.LayoutParams(dp(30), dp(48)))
            val nm = label(name, 16f, ink)
            nm.setPadding(dp(14), 0, 0, 0)
            row.addView(nm, LinearLayout.LayoutParams(0, wrap, 1f))
            if (trailing.isNotEmpty()) {
                row.addView(label(trailing, 18f, Color.parseColor("#FFD45A")), LinearLayout.LayoutParams(wrap, wrap))
            }
            row.setOnClickListener {
                ref[0]?.dismiss()
                action()
            }
            box.addView(row, LinearLayout.LayoutParams(match, wrap))
        }

        // top icon row: forward, bookmark, downloads, info, reload
        val icons = LinearLayout(this)
        icons.orientation = LinearLayout.HORIZONTAL
        icons.setPadding(dp(8), dp(2), dp(8), dp(2))
        fun icon(symbol: String, action: () -> Unit) {
            val cell = FrameLayout(this)
            val v = label(symbol, 17f, Color.parseColor("#1A2230"))
            v.gravity = Gravity.CENTER
            v.typeface = android.graphics.Typeface.DEFAULT_BOLD
            v.background = silverKey(true)
            cell.setOnClickListener {
                ref[0]?.dismiss()
                action()
            }
            cell.addView(v, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))
            icons.addView(cell, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        icon("\u25B6") { if (t.web.canGoForward()) t.web.goForward() }
        if (!isPrivate) {
            icon(if (store.isBookmarked(t.url)) "\u2605" else "\u2606") { toggleBookmark(t) }
            icon("\u2193") { loadInto(t, "about:downloads") }
        }
        icon("\u24D8") { showSiteInfo() }
        icon("\u21BB") { reloadOrStop() }
        box.addView(icons, LinearLayout.LayoutParams(match, wrap))
        divider()

        item("\uFF0B", "New tab", "") { newTab(startUrl, false) }
        if (!isSandbox) item("\u25A6", "Search mosaic", "") { loadInto(t, "about:search") }
        if (!isPrivate && !isSandbox) item("\uD83D\uDCE1", "Nearby (no internet)", "") {
            startActivity(Intent(this, NearbyActivity::class.java))
        }
        if (!isPrivate && !isSandbox) item("\u21BA", "Reopen closed tab", "") { reopenClosedTab() }
        if (!isPrivate) item("\uD83D\uDD76", "New private tab", "") { openPrivate(null) }
        divider()
        if (!isPrivate) {
            item("\u2193", "Downloads", "") { loadInto(t, "about:downloads") }
            item("\u2605", "Bookmarks", "") { loadInto(t, "about:bookmarks") }
            item("\uD83D\uDD52", "History", "") { loadInto(t, "about:history") }
            divider()
        }
        if (!isPrivate && !isSandbox && t.url.startsWith("https://")) {
            item("\u2197", "Open in Chrome window", "") {
                if (!ChromeWindow.open(this, t.url)) toast("Install or update Chrome first")
            }
        }
        item("\uD83D\uDCE4", "Share\u2026", "") {
            val send = Intent(Intent.ACTION_SEND)
            send.type = "text/plain"
            send.putExtra(Intent.EXTRA_TEXT, current?.web?.url ?: homeUrl)
            startActivity(Intent.createChooser(send, "Share"))
        }
        if (!isPrivate && !isSandbox) item("\uD83D\uDCCC", "Add to Home screen", "") { addToHomeScreen(t) }
        item("\uD83D\uDD0D", "Find in page", "") { openFind() }
        if (!t.isAbout) item("\uD83D\uDCDD", "Summarize page", "") { summarizePage() }
        if (!isSandbox && !t.isAbout) item("\uD83C\uDF10", "Translate page", "") { translatePage() }
        item("\uD83D\uDCD6", if (t.reader) "Exit reading mode" else "Show reading mode", "") { toggleReader() }
        item("\uD83D\uDDA5", "Desktop site", if (t.desktop) "\u2611" else "\u2610") { toggleDesktop() }
        if (!isSandbox) {
            item("\u2197", "Open in another app", "") {
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(current?.web?.url ?: homeUrl))
                startActivity(Intent.createChooser(view, "Open with"))
            }
        }
        if (isSandbox) {
            item("\u26A0", "Scripts", if (scriptsOn) "ON" else "OFF") { toggleSandboxScripts() }
        }
        divider()
        if (!isPrivate) item("\u2699", "Settings", "") { loadInto(t, "about:settings") }
        if (!isPrivate) item("\uD83D\uDD04", "Check for updates", "") { Updater.check(this, true) }
        item(
            "\uD83D\uDDD1",
            if (isSandbox) "Close the sandbox" else if (isPrivate) "Close all private tabs" else "Clear browsing data",
            ""
        ) { clearData() }
        if (!isSandbox) item("\u24D8", "About Nirobo Browser", "") { loadInto(t, "about:version") }

        val scroll = ScrollView(this)
        scroll.addView(box, FrameLayout.LayoutParams(match, wrap))
        val width = dp(270)
        box.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val maxH = (resources.displayMetrics.heightPixels * 0.72).toInt()
        val pw = PopupWindow(scroll, width, minOf(box.measuredHeight, maxH), true)
        ref[0] = pw
        pw.isOutsideTouchable = true
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        menuPopup = pw
        val lift = bottomBar.height + (if (store.barBottom) topBar.height else 0) + dp(6)
        pw.showAtLocation(root, Gravity.BOTTOM or Gravity.END, dp(8), lift)
    }

    // ---------- Windows-style desktop layout: tab strip on top, quick buttons on the right ----------

    private var winMode = false
    private var lastTabSig = ""
    private var tabStrip: android.widget.HorizontalScrollView? = null
    private var tabRow: LinearLayout? = null
    private var rail: LinearLayout? = null
    private var winBody: LinearLayout? = null

    private fun ensureWindowViews() {
        if (winBody != null) return
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val sv = android.widget.HorizontalScrollView(this)
        sv.isHorizontalScrollBarEnabled = false
        sv.setBackgroundColor(Color.parseColor("#202124"))
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.BOTTOM
        row.setPadding(dp(6), dp(6), dp(6), 0)
        sv.addView(row, FrameLayout.LayoutParams(wrap, wrap))
        tabStrip = sv
        tabRow = row

        val r = LinearLayout(this)
        r.orientation = LinearLayout.VERTICAL
        r.gravity = Gravity.CENTER_HORIZONTAL
        r.setBackgroundColor(Color.parseColor("#F1F4F2"))
        r.setPadding(0, dp(6), 0, dp(6))
        fun railBtn(symbol: String, action: () -> Unit) {
            val b = label(symbol, 20f, barColor)
            b.gravity = Gravity.CENTER
            b.setOnClickListener { action() }
            r.addView(b, LinearLayout.LayoutParams(dp(52), dp(48)))
        }
        railBtn("\u25C0") { current?.web?.let { if (it.canGoBack()) it.goBack() } }
        railBtn("\u25B6") { current?.web?.let { if (it.canGoForward()) it.goForward() } }
        railBtn("\u2606") { current?.let { loadInto(it, "about:bookmarks") } }
        railBtn("\uD83D\uDD52") { current?.let { loadInto(it, "about:history") } }
        railBtn("\u2B07") { current?.let { loadInto(it, "about:downloads") } }
        railBtn("\uD83D\uDEE1") { showShieldMenu() }
        railBtn("\u2699") { current?.let { loadInto(it, "about:settings") } }
        railBtn("\uD83D\uDCF1") { toggleDesktop() }
        railBtn("\u22EE") { showMenu() }
        rail = r

        val body = LinearLayout(this)
        body.orientation = LinearLayout.HORIZONTAL
        winBody = body
    }

    private fun tabSignature(): String {
        val sb = StringBuilder()
        for (x in tabs) {
            sb.append(if (x === current) "*" else "-").append(x.title).append('~').append(x.url).append('|')
        }
        return sb.toString()
    }

    private fun rebuildTabStrip() {
        val row = tabRow ?: return
        lastTabSig = tabSignature()
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        row.removeAllViews()
        for (x in tabs) {
            val selected = x === current
            val chip = LinearLayout(this)
            chip.orientation = LinearLayout.HORIZONTAL
            chip.gravity = Gravity.CENTER_VERTICAL
            val bg = GradientDrawable()
            bg.setColor(Color.parseColor(if (selected) "#3C4043" else "#2B2C30"))
            val r = dp(10).toFloat()
            bg.cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            chip.background = bg
            chip.setPadding(dp(12), dp(8), dp(4), dp(8))
            val name = if (x.title.isNotEmpty()) x.title else if (x.url.isNotEmpty()) x.url else "New tab"
            val title = label(name, 13f, if (selected) Color.WHITE else Color.parseColor("#B0B3B8"))
            title.setSingleLine(true)
            title.ellipsize = TextUtils.TruncateAt.END
            title.maxWidth = dp(150)
            chip.addView(title, LinearLayout.LayoutParams(wrap, wrap))
            val close = label("\u2715", 13f, Color.parseColor("#B0B3B8"))
            close.setPadding(dp(8), dp(2), dp(8), dp(2))
            close.setOnClickListener { closeTab(x) }
            chip.addView(close, LinearLayout.LayoutParams(wrap, wrap))
            chip.setOnClickListener { switchTo(x) }
            val lp = LinearLayout.LayoutParams(wrap, wrap)
            lp.rightMargin = dp(2)
            row.addView(chip, lp)
        }
        val plus = label("\uFF0B", 18f, Color.parseColor("#B0B3B8"))
        plus.setPadding(dp(12), dp(4), dp(12), dp(6))
        plus.setOnClickListener { newTab(startUrl, false) }
        row.addView(plus, LinearLayout.LayoutParams(wrap, wrap))
    }

    /** Switches between the phone layout and the Windows-style layout when desktop mode changes. */
    private fun syncWindowLayout() {
        if (!::bottomBar.isInitialized) return
        val want = current?.desktop == true
        if (want != winMode) {
            winMode = want
            applyBarPosition()
        } else if (winMode && tabSignature() != lastTabSig) {
            rebuildTabStrip()
        }
    }

    /** Puts the address bar on top or at the bottom (Settings, Address bar). */
    internal fun applyBarPosition() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        (holder.parent as? ViewGroup)?.removeView(holder)
        page.removeAllViews()
        if (winMode) {
            ensureWindowViews()
            val body = winBody!!
            body.removeAllViews()
            body.addView(holder, LinearLayout.LayoutParams(0, match, 1f))
            body.addView(rail!!, LinearLayout.LayoutParams(dp(52), match))
            page.addView(tabStrip!!, LinearLayout.LayoutParams(match, wrap))
            page.addView(topBar, LinearLayout.LayoutParams(match, wrap))
            page.addView(bar, LinearLayout.LayoutParams(match, dp(3)))
            page.addView(findBar, LinearLayout.LayoutParams(match, wrap))
            page.addView(body, LinearLayout.LayoutParams(match, 0, 1f))
            rebuildTabStrip()
            return
        }
        if (store.barBottom) {
            page.addView(bar, LinearLayout.LayoutParams(match, dp(3)))
            page.addView(holder, LinearLayout.LayoutParams(match, 0, 1f))
            page.addView(findBar, LinearLayout.LayoutParams(match, wrap))
            page.addView(topBar, LinearLayout.LayoutParams(match, wrap))
            adBar?.let { page.addView(it, LinearLayout.LayoutParams(match, wrap)) }
            page.addView(bottomBar, LinearLayout.LayoutParams(match, wrap))
        } else {
            page.addView(topBar, LinearLayout.LayoutParams(match, wrap))
            page.addView(bar, LinearLayout.LayoutParams(match, dp(3)))
            page.addView(findBar, LinearLayout.LayoutParams(match, wrap))
            page.addView(holder, LinearLayout.LayoutParams(match, 0, 1f))
            adBar?.let { page.addView(it, LinearLayout.LayoutParams(match, wrap)) }
            page.addView(bottomBar, LinearLayout.LayoutParams(match, wrap))
        }
    }

    /** Text size of web pages (Settings, Accessibility). */
    internal fun applyTextZoom() {
        for (x in tabs) x.web.settings.textZoom = store.textZoom
    }

    internal fun clearBrowsingData() {
        clearData()
    }

    internal fun blocklistSize(): Int = hosts.size

    /** "on", "off" or "unsupported": is a password manager chosen in Android's settings? */
    internal fun autofillState(): String {
        return try {
            val am = getSystemService(android.view.autofill.AutofillManager::class.java)
            if (am == null || !am.isAutofillSupported) "unsupported"
            else if (am.hasEnabledAutofillServices()) "on"
            else "off"
        } catch (e: Exception) {
            "unsupported"
        }
    }

    internal fun hostBlocked(host: String): Boolean = isBlocked(host)

    internal fun clearCookiesNow() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        toast("Cookies cleared")
    }

    internal fun clearCacheNow() {
        current?.web?.clearCache(true)
        toast("Cache cleared")
    }

    internal fun clearSiteDataNow() {
        WebStorage.getInstance().deleteAllData()
        android.webkit.GeolocationPermissions.getInstance().clearAll()
        toast("Site data cleared")
    }

    /** Opens a page of Android's own settings (default browser, notifications). */
    internal fun openSystemSetting(what: String) {
        try {
            val i = when (what) {
                "default", "autofill" -> Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                "notifications" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                else -> return
            }
            startActivity(i)
        } catch (e: Exception) {
            toast("Can't open this setting on your phone")
        }
    }

    private fun toggleBookmark(t: Tab) {
        if (t.isAbout || !t.url.startsWith("http")) {
            toast("This page can't be bookmarked")
            return
        }
        if (store.isBookmarked(t.url)) {
            store.removeBookmark(t.url)
            toast("Bookmark removed")
        } else {
            store.addBookmark(t.url, t.title)
            toast("Bookmarked")
        }
    }

    private fun clearData() {
        if (isPrivate) {
            closeAll()
            return
        }
        current?.web?.clearCache(true)
        current?.web?.clearHistory()
        current?.web?.clearFormData()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        store.clearHistory()
        store.clearClosed()
        store.clearHttpAllowed()
        store.clearSitePerms()
        httpSession.clear()
        toast("Cleared")
    }

    private fun toggleDesktop() {
        val t = current ?: return
        t.desktop = !t.desktop
        val s = t.web.settings
        s.userAgentString = if (t.desktop) desktopUa else mobileUa
        s.useWideViewPort = true
        s.loadWithOverviewMode = t.desktop
        if (!t.isAbout) t.web.reload()
        syncWindowLayout()
    }

    // ---------- ad and tracker blocking ----------

    // ---------- protection layers ----------

    private val gamblingHost = Regex("(casino|1xbet|melbet|mostbet|parimatch|bet365|betway|22bet|linebet|megapari|jackpot|sportsbet|pinup|1win)")
    private val ytAdUrl = Regex("(/pagead/|/api/stats/ads|/ptracking|/get_midroll|ad_break|/youtubei/v1/player/ad_break|[?&]adformat=|doubleclick)")
    private fun isYoutube(h: String?): Boolean {
        val x = h?.lowercase() ?: return false
        return x == "youtube.com" || x.endsWith(".youtube.com") || x == "youtu.be"
    }
    private val adPattern = Regex("(/ads?/|/adserver|/adframe|/adview|/banners?/|pagead|adsbygoogle|doubleclick|googlesyndication|/prebid|adservice|/advert)")

    private val trackParams = setOf(
        "fbclid", "gclid", "dclid", "msclkid", "yclid", "igshid", "mc_eid", "mc_cid",
        "_hsenc", "_hsmi", "ref_src", "twclid", "wbraid", "gbraid"
    )

    private fun blockedResponse(t: Tab): WebResourceResponse {
        t.blocked++
        if (t === current) runOnUiThread { shield.text = "\uD83D\uDEE1 ${t.blocked}" }
        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
    }

    /** Addresses that only exist inside your home or on your own phone. */
    private fun isPrivateHost(h: String): Boolean {
        val x = h.lowercase()
        if (x == "localhost" || x == "::1" || x.endsWith(".local") || x.endsWith(".localhost") || x.endsWith(".internal")) return true
        val m = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\$").matchEntire(x) ?: return false
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].toInt()
        return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }

    /** Takes tracking parts out of a link: utm_*, fbclid, gclid ... */
    private fun cleanTracking(url: String): String {
        return try {
            val u = Uri.parse(url)
            val names = u.queryParameterNames
            if (names.none { it.lowercase() in trackParams || it.lowercase().startsWith("utm_") }) return url
            val b = u.buildUpon().clearQuery()
            for (n in names) {
                val l = n.lowercase()
                if (l in trackParams || l.startsWith("utm_")) continue
                for (v in u.getQueryParameters(n)) b.appendQueryParameter(n, v)
            }
            b.build().toString()
        } catch (e: Exception) {
            url
        }
    }

    /** Layer 3 hides ad boxes, layer 4 stops pop-ups that nobody asked for. */
    private fun injectShieldScripts(view: WebView, t: Tab) {
        if (t.isAbout) return
        if (store.siteShield(t.host) && store.adHide) view.evaluateJavascript(AD_HIDE_JS, null)
        if (store.siteShield(t.host) && store.adHide && isYoutube(t.host)) view.evaluateJavascript(YT_JS, null)
        if (store.popupBlock) view.evaluateJavascript(POPUP_JS, null)
    }

    private fun isBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        while (h.contains('.')) {
            if (hosts.contains(h)) return true
            h = h.substringAfter('.')
        }
        return false
    }

    private fun addHost(line: String) {
        val l = line.trim().lowercase()
        if (l.isEmpty() || l.startsWith("#")) return
        val h = l.split(Regex("\\s+")).last()
        if (h == "pages.dev" || h == "nirobo.pages.dev" || h.endsWith(".nirobo.pages.dev")) return
        if (h.contains('.') && !h.contains('/') && !h.contains(':') && h != "localhost") hosts.add(h)
    }

    private fun loadBlocklist() {
        val mayDownload = !isPrivate
        Thread {
            try {
                assets.open("blocklist.txt").bufferedReader().useLines { lines -> lines.forEach { addHost(it) } }
            } catch (e: Exception) {
            }
            val saved = File(filesDir, "blocklist_extra.txt")
            if (saved.exists()) {
                try {
                    saved.useLines { lines -> lines.forEach { addHost(it) } }
                } catch (e: Exception) {
                }
            }
            val weekMs = 7L * 24 * 3600 * 1000
            val old = !saved.exists() || System.currentTimeMillis() - saved.lastModified() > weekMs
            if (old && mayDownload) {
                try {
                    val c = URL("https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext")
                        .openConnection() as HttpURLConnection
                    c.connectTimeout = 15000
                    c.readTimeout = 30000
                    if (c.responseCode == 200) {
                        val buf = java.io.ByteArrayOutputStream()
                        c.inputStream.use { ins ->
                            val chunk = ByteArray(8192)
                            while (buf.size() < 3_000_000) {
                                val n = ins.read(chunk)
                                if (n < 0) break
                                buf.write(chunk, 0, n)
                            }
                        }
                        val text = buf.toString("UTF-8")
                        if (text.length > 1000) {
                            saved.writeText(text)
                            text.lineSequence().forEach { addHost(it) }
                        }
                    }
                    c.disconnect()
                } catch (e: Exception) {
                }
            }
        }.start()
    }

    // ---------- the phone's own buttons ----------

    private fun exitFullscreen() {
        val v = fullView ?: return
        root.removeView(v)
        fullView = null
        fullCb?.onCustomViewHidden()
        fullCb = null
        page.visibility = View.VISIBLE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    override fun onBackPressed() {
        val t = current
        when {
            fullView != null -> exitFullscreen()
            findBar.visibility == View.VISIBLE -> closeFind()
            switcher.visibility == View.VISIBLE -> hideSwitcher()
            t != null && t.web.canGoBack() -> t.web.goBack()
            t != null && tabs.size > 1 -> closeTab(t)
            else -> super.onBackPressed()
        }
    }

    /** Opens Android's own voice screen. The phone asks for the microphone itself, and Nirobo never records you. */
    private fun startVoiceSearch() {
        val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(
            android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
        )
        i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, store.voiceLang)
        i.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        i.putExtra(
            android.speech.RecognizerIntent.EXTRA_PROMPT,
            if (store.voiceLang == "bn-BD") "Speak to search (Bangla)" else "Speak to search"
        )
        try {
            startActivityForResult(i, 7001)
        } catch (e: Exception) {
            toast("Voice search is not available on this phone")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 7001) {
            if (resultCode == RESULT_OK && data != null) {
                val said = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()?.trim()
                if (!said.isNullOrEmpty()) go(said)
            }
            return
        }
        if (requestCode == 1) {
            fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCb = null
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onPause() {
        if (!isPrivate) CookieManager.getInstance().flush()
        saveSession()
        current?.web?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        current?.web?.onResume()
        if (isPrivate && !isSandbox) PrivateNotice.show(this)
        if (!isPrivate) {
            NewsSaver.saveIfDue(this) { }
            Updater.check(this, false)
        }
    }

    override fun onDestroy() {
        for (t in ArrayList(tabs)) {
            (t.web.parent as? ViewGroup)?.removeView(t.web)
            t.web.destroy()
        }
        tabs.clear()
        if (isPrivate) wipePrivateData()
        if (isPrivate && !isSandbox) {
            PrivateNotice.closer = null
            PrivateNotice.hide(this)
        }
        super.onDestroy()
    }

    companion object {
        /**
         * Hides cookie-consent banners and answers the common ones.
         * Runs on every page when "Block cookie pop-ups" is on.
         */
        private const val AD_HIDE_JS = """
        (function(){
          if(window.__nirobo_adhide)return; window.__nirobo_adhide=1;
          var css='ins.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],[class*="adsbygoogle"],'+
            'iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[src*="adservice"],'+
            '[data-ad-slot],[data-ad-client],[aria-label="Advertisement"],[class~="ad-banner"],'+
            '[class~="ad-container"],[class~="ad-slot"],[class~="advert"],[class~="advertisement"],'+
            '[id~="ad-banner"],[id~="ad-container"],.sponsored-ad,.sticky-ad,.ad-placeholder'+
            '{display:none!important}';
          var s=document.createElement('style');s.textContent=css;
          (document.head||document.documentElement).appendChild(s);
        })();
        """

        /**
         * YouTube: skips video ads, hides ad boxes and "sponsored" cards, and hides cards
         * that look like gambling / betting adverts or "unverified advertiser" notices.
         * Runs on youtube.com pages only; it keeps checking because YouTube changes pages without reloading.
         */
        private const val YT_JS = """
        (function(){
          if(window.__nirobo_yt)return; window.__nirobo_yt=1;
          var css='#player-ads,#masthead-ad,ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,'+
            'ytd-display-ad-renderer,ytd-promoted-sparkles-web-renderer,ytd-promoted-video-renderer,'+
            'ytd-banner-promo-renderer,ytd-statement-banner-renderer,ytd-companion-slot-renderer,'+
            '.ytp-ad-overlay-container,.ytp-ad-module,.ytp-ad-image-overlay,'+
            '.ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ytm-companion-ad-renderer,'+
            '.video-ads,ad-slot-renderer,.ytd-ad-slot-renderer{display:none!important}';
          var s=document.createElement('style');s.textContent=css;
          (document.head||document.documentElement).appendChild(s);
          var bad=/(casino|betting|bet365|1xbet|melbet|mostbet|parimatch|jackpot|slots|sportsbook|unverified advertiser|advertiser verification|not verified)/i;
          function tick(){
            try{
              var v=document.querySelector('video.html5-main-video')||document.querySelector('video');
              var p=document.querySelector('.html5-video-player');
              var ad=p&&(p.classList.contains('ad-showing')||p.classList.contains('ad-interrupting'));
              if(ad&&v){
                v.muted=true;
                if(isFinite(v.duration)&&v.duration>0){v.currentTime=v.duration;}
                v.playbackRate=16;
              }
              var sk=document.querySelectorAll('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,button[class*="skip-button"]');
              for(var i=0;i<sk.length;i++){try{sk[i].click();}catch(e){}}
              var cl=document.querySelectorAll('.ytp-ad-overlay-close-button,.ytp-ad-text-overlay .ytp-ad-overlay-close-button');
              for(var j=0;j<cl.length;j++){try{cl[j].click();}catch(e){}}
              var cards=document.querySelectorAll('ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,ytd-display-ad-renderer,ytd-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,.ytp-ad-module,.ytp-ad-player-overlay,ytd-companion-slot-renderer');
              for(var k=0;k<cards.length;k++){
                var c=cards[k];
                if(c.style.display==='none')continue;
                if(bad.test(c.innerText||'')){c.style.setProperty('display','none','important');}
              }
              if(ad&&p&&bad.test(p.innerText||'')&&v){v.pause();v.currentTime=isFinite(v.duration)?v.duration:0;}
            }catch(e){}
          }
          setInterval(tick,300);
          tick();
        })();
        """

        private const val POPUP_JS = """
        (function(){
          if(window.__nirobo_popup)return; window.__nirobo_popup=1;
          var last=0;
          function mark(){last=Date.now()}
          ['touchstart','click','keydown'].forEach(function(e){document.addEventListener(e,mark,true)});
          var real=window.open;
          window.open=function(){
            if(Date.now()-last<1200)return real.apply(window,arguments);
            return null;
          };
        })();
        """

        private const val COOKIE_JS = """
        (function(){
          if(window.__nirobo_cookie)return; window.__nirobo_cookie=1;
          var sel=[
            '#onetrust-banner-sdk','#onetrust-consent-sdk','.onetrust-pc-dark-filter',
            '#CybotCookiebotDialog','#CybotCookiebotDialogBodyUnderlay',
            '.cc-window','.cookie-consent','.cookie-banner','.cookie-notice',
            '#cookie-banner','#cookie-notice','#cookieConsent','#cookie-law-info-bar',
            '.qc-cmp2-container','#qc-cmp2-container','.fc-consent-root',
            '#gdpr-banner','.gdpr-banner','.cmp-container',
            '[id^="sp_message_container"]','.truste_box_overlay','#truste-consent-track',
            '.osano-cm-window','#didomi-host','.didomi-popup-container'
          ];
          function kill(){
            for(var i=0;i<sel.length;i++){
              var els=document.querySelectorAll(sel[i]);
              for(var j=0;j<els.length;j++){
                var e=els[j];
                if(e&&e.style){e.style.setProperty('display','none','important');
                  e.style.setProperty('visibility','hidden','important')}
              }
            }
            if(document.body){
              document.body.style.setProperty('overflow','auto','important');
              document.documentElement.style.setProperty('overflow','auto','important');
            }
          }
          kill();
          var n=0,iv=setInterval(function(){kill();if(++n>20)clearInterval(iv)},400);
          var mo=new MutationObserver(kill);
          try{mo.observe(document.documentElement,{childList:true,subtree:true})}catch(e){}
          setTimeout(function(){try{mo.disconnect()}catch(e){}},12000);
        })();
        """
    }
}

/** The normal browser. */
class MainActivity : BrowserActivity() {
    override fun onResume() {
        super.onResume()
        // only once per start of the screen, and after the opening animation
        if (!countChecked) {
            countChecked = true
            window.decorView.postDelayed({ if (!isDestroyed) UsageCount.askOnce(this) }, 1500)
        }
    }

    private var countChecked = false

    // changed when you leave the app, so the home screen never jumps while you are using it
    override fun onStop() {
        super.onStop()
        DayIcon.apply(this)
    }
}

/** A website opened from its home screen icon. Same logins as the browser, but no browser bars. */
class WebAppActivity : BrowserActivity() {
    override val isApp: Boolean get() = true
}

/**
 * The Work space: a second set of logins, cookies, tabs, bookmarks and history, so one phone can hold a
 * personal and a business Facebook, Gmail, WhatsApp Web and so on. Its own process and its own storage.
 */
class WorkActivity : BrowserActivity() {
    override val space: String get() = "work"

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            WebView.setDataDirectorySuffix("work")
        } catch (e: Exception) {
        }
        super.onCreate(savedInstanceState)
    }
}

/** The private browser: its own window, its own storage, no screenshots, erased when closed. */
class PrivateActivity : BrowserActivity() {
    override val isPrivate: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            WebView.setDataDirectorySuffix("private")
        } catch (e: Exception) {
        }
        super.onCreate(savedInstanceState)
        PrivateNotice.closer = { finishAndRemoveTask() }
    }
}

/**
 * The sandbox: a window for links you do not trust.
 * It is its own process with its own storage, like the private window, and on top of that:
 * scripts off, no cookies, no stored data, no downloads, no pop-ups, no file uploads,
 * no opening other apps, and a page may only load files from its own site.
 */
class SandboxActivity : BrowserActivity() {
    override val isPrivate: Boolean get() = true
    override val isSandbox: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            WebView.setDataDirectorySuffix("sandbox")
        } catch (e: Exception) {
        }
        super.onCreate(savedInstanceState)
    }
}
