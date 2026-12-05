package org.nirobo.browser

import android.app.DownloadManager
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.NetworkInterface
import java.util.concurrent.Executors

/**
 * Nearby (no internet): messages, walkie-talkie, file and app sending and a maths race between
 * phones on one hotspot. It refuses to work while this phone has internet.
 */
class NearbyActivity : Activity(), NearbyLink.Listener {

    private var web: WebShare? = null
    private var webFiles: TextView? = null
    /** Files that came from another app's Share button, waiting for you to send them. */
    private val shared = ArrayList<Offered>()
    private var upload: Incoming? = null

    private val chat = 10
    private val audio = 20
    private val offer = 30
    private val accept = 31
    private val chunk = 32
    private val end = 33
    private val quizStart = 43
    private val quizScore = 44
    private val rate = 16000

    private var link: NearbyLink? = null
    private val main = Handler(Looper.getMainLooper())
    private val files = Executors.newSingleThreadExecutor()
    private val speaker = Executors.newSingleThreadExecutor()
    private var track: AudioTrack? = null
    @Volatile private var talking = false

    private lateinit var page: LinearLayout
    private var status: TextView? = null
    private var log: TextView? = null
    private var logScroll: ScrollView? = null
    private var code = ""
    private var address = ""

    /** A file you offered, waiting for someone to accept it. */
    private class Offered(val name: String, val size: Long, val open: () -> InputStream?)
    private class Incoming(val id: String, val name: String, val size: Long) {
        var out: OutputStream? = null
        var uri: Uri? = null
        var got = 0L
    }
    private val offered = HashMap<String, Offered>()
    private val incoming = java.util.concurrent.ConcurrentHashMap<String, Incoming>()
    private var nextId = 0

    private var quizId = ""
    private var quizTimer: CountDownTimer? = null
    private var quizDialog: AlertDialog? = null
    private var rankDialog: AlertDialog? = null
    private val scores = LinkedHashMap<String, QuizRound.Score>()

    private val watch = object : Runnable {
        override fun run() {
            if (web != null) {
                if (online()) leave("Internet came on, so sharing was stopped.")
                else main.postDelayed(this, 4000)
                return
            }
            val l = link ?: return
            if (online()) {
                leave("Internet came on, so the group was closed to keep you offline.")
                return
            }
            status?.text = statusText(l)
            main.postDelayed(this, 4000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Nearby (no internet)"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page = LinearLayout(this)
        page.orientation = LinearLayout.VERTICAL
        val pad = (14 * resources.displayMetrics.density).toInt()
        page.setPadding(pad, pad, pad, pad)
        setContentView(page)
        takeShared(intent)
        showStart()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        takeShared(intent)
        if (link == null && web == null) showStart()
        else if (web != null) {
            for (f in shared) addToWeb(f)
            shared.clear()
        } else showGroup()
    }

    @Suppress("DEPRECATION")
    private fun takeShared(i: Intent?) {
        val intent = i ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList<Uri>()
            else -> return
        }
        for (uri in uris.take(30)) {
            // only files another app really handed over; never a path into Nirobo's own private files
            if (uri.scheme != "content" || (uri.authority ?: "").startsWith(packageName)) continue
            describe(uri)?.let { shared.add(it) }
        }
        if (shared.isNotEmpty()) toast("${shared.size} file(s) ready. Choose how to send.")
    }

    private fun describe(uri: Uri): Offered? {
        return try {
            var name = "file"
            var size = -1L
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (n >= 0) name = c.getString(n) ?: name
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
            if (size < 0) null else Offered(safeName(name), size) { contentResolver.openInputStream(uri) }
        } catch (e: Exception) {
            null
        }
    }

    // ---------- sharing with any web browser ----------

    private fun addToWeb(f: Offered) {
        web?.items?.add(WebShare.Item(f.name, f.size, f.open))
        webFiles?.append(f.name + " is ready to download\n")
    }

    private fun startWeb() {
        if (online()) {
            toast("Turn off mobile data and internet first")
            return
        }
        val pass = NearbyLink.newCode().take(8)
        val server = WebShare(pass, object : WebShare.Listener {
            override fun openUpload(name: String, size: Long) = askUpload(safeName(name), size)
            override fun uploadEnded(name: String, ok: Boolean) {
                val i = upload ?: return
                upload = null
                val saved = ok && finishFile(i)
                if (!saved) discard(i)
                runOnUiThread { webFiles?.append((if (saved) "Saved ${i.name} in Downloads" else "${i.name} did not arrive") + "\n") }
            }
        })
        try {
            server.start(8080)
        } catch (e: Exception) {
            toast("Could not start. Close Nirobo fully and try again.")
            return
        }
        web = server
        page.removeAllViews()
        val where = myAddresses().split("  or  ").filter { it.isNotEmpty() }.joinToString("\nor ") { "http://$it:8080" }
        text(
            "On the other phone or computer: join this phone's hotspot, then open in any web browser:\n" +
                where.ifEmpty { "(no address: turn the hotspot ON, then stop and start again)" } +
                "\n\nCode: $pass\n\nThis way is not encrypted. Use it only with people you trust.\n"
        )
        val row = LinearLayout(this)
        page.addView(row)
        button("Add file", row) { pickFile() }
        button("Add app", row) { pickApp() }
        button("Stop sharing") { leave("Sharing stopped.") }
        webFiles = text("")
        for (f in shared) addToWeb(f)
        shared.clear()
        main.postDelayed(watch, 4000)
    }

    /** Runs on a server thread and waits for your answer. */
    private fun askUpload(name: String, size: Long): OutputStream? {
        synchronized(this) {
            if (upload != null) return null
            val answered = java.util.concurrent.CountDownLatch(1)
            var yes = false
            runOnUiThread {
                if (isDestroyed || web == null) answered.countDown()
                else AlertDialog.Builder(this)
                    .setTitle("Receive a file?")
                    .setMessage("$name\n${size / 1024} KB\n\nAccept only if you expect it.")
                    .setPositiveButton("Accept") { _, _ -> yes = true }
                    .setNegativeButton("No", null)
                    .setOnDismissListener { answered.countDown() }
                    .show()
            }
            if (!answered.await(60, java.util.concurrent.TimeUnit.SECONDS) || !yes) return null
            val i = create("1", name, size) ?: return null
            upload = i
            return i.out
        }
    }

    private fun create(id: String, name: String, size: Long): Incoming? {
        val i = Incoming(id, name, size)
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues()
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                v.put(MediaStore.MediaColumns.IS_PENDING, 1)
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException()
                i.uri = uri
                i.out = contentResolver.openOutputStream(uri)
            } else {
                val file = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name)
                i.uri = Uri.fromFile(file)
                i.out = file.outputStream()
            }
            i
        } catch (e: Exception) {
            discard(i)
            null
        }
    }

    private fun text(s: String): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = 15f
        page.addView(t)
        return t
    }

    private fun button(s: String, into: LinearLayout = page, onTap: () -> Unit): Button {
        val b = Button(this)
        b.text = s
        b.isAllCaps = false
        b.setOnClickListener { onTap() }
        if (into === page) into.addView(b) else into.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        return b
    }

    private fun field(hint: String, value: String): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setSingleLine(true)
        page.addView(e)
        return e
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------- joining ----------

    private fun online(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.any {
            cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }
    }

    private fun wifi(): WifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private fun myAddresses(): String {
        return try {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filter { it.address.size == 4 && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                .joinToString("  or  ") { it.hostAddress ?: "" }
        } catch (e: Exception) {
            ""
        }
    }

    @Suppress("DEPRECATION")
    private fun gateway(): String {
        val g = wifi().dhcpInfo?.gateway ?: 0
        if (g == 0) return ""
        return "${g and 255}.${g shr 8 and 255}.${g shr 16 and 255}.${g shr 24 and 255}"
    }

    private fun showStart() {
        page.removeAllViews()
        status = null
        log = null
        text(
            "1. Everyone turns mobile data OFF.\n" +
                "2. One phone turns its hotspot ON and taps Host.\n" +
                "3. The others turn their own hotspot OFF, connect Wi-Fi to that hotspot,\n" +
                "    type the host's code and tap Join.\n"
        )
        val prefs = getSharedPreferences("nearby", Context.MODE_PRIVATE)
        val name = field("Your name", prefs.getString("name", "") ?: "")
        val joinCode = field("Code from the host (to join)", "")
        val hostAt = field("Host address (usually filled in)", gateway())
        fun who(): String {
            val n = name.text.toString().trim().take(20).ifEmpty { Build.MODEL.take(20) }
            prefs.edit().putString("name", n).apply()
            return n
        }
        if (shared.isNotEmpty()) text("Ready to send: " + shared.joinToString(", ") { it.name })
        button("Share with any web browser") { startWeb() }
        button("Send by Bluetooth") {
            if (online()) toast("Turn off mobile data and internet first")
            else pickForOtherApp()
        }
        button("Open received files") {
            try {
                startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
            } catch (e: Exception) {
                toast("Open your Files app and look in Download or Bluetooth")
            }
        }
        button("Host a group") {
            if (online()) toast("Turn off mobile data and internet first")
            else {
                code = NearbyLink.newCode()
                val l = NearbyLink(this)
                try {
                    link = l
                    l.host(who(), code)
                    showGroup()
                } catch (e: Exception) {
                    link = null
                    toast("Could not start. Close Nirobo fully and try again.")
                }
            }
        }
        button("Join") {
            val c = joinCode.text.toString().trim()
            val a = hostAt.text.toString().trim()
            val n = who()
            if (online()) toast("Turn off mobile data and internet first")
            else if (c.length != 10 || a.isEmpty()) toast("Type the 10-letter code and the host address")
            else {
                toast("Connecting…")
                val l = NearbyLink(this)
                Thread {
                    try {
                        l.join(a, n, c)
                        runOnUiThread {
                            if (isDestroyed) l.close() else {
                                link = l
                                address = a
                                showGroup()
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread { toast("Could not join. Turn YOUR hotspot off, connect Wi-Fi to the host's hotspot, then try again.") }
                    }
                }.start()
            }
        }
    }

    // ---------- the group ----------

    @Suppress("DEPRECATION")
    private fun statusText(l: NearbyLink): String {
        val who = "In the group (${l.names.size}): ${l.names.joinToString(", ")}"
        if (l.hosting) {
            return "Code: $code\nAddress: ${myAddresses().ifEmpty { "(hidden by this phone - others get it filled in)" }}\n$who\n" +
                "Range is your hotspot's: very roughly 10-30 m indoors."
        }
        val rssi = wifi().connectionInfo?.rssi ?: -127
        val signal = when {
            rssi > -60 -> "strong (near)"
            rssi > -72 -> "medium"
            else -> "weak - move closer or you may drop"
        }
        return "$who\nSignal to host: $signal"
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showGroup() {
        val l = link ?: return
        page.removeAllViews()
        status = text(statusText(l))
        val scroll = ScrollView(this)
        val lines = TextView(this)
        lines.textSize = 15f
        scroll.addView(lines)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        log = lines
        logScroll = scroll

        val message = field("Message", "")
        button("Send message") {
            val m = message.text.toString().trim().take(2000)
            if (m.isNotEmpty()) {
                link?.send(chat, "", m.toByteArray())
                say("You: $m")
                message.setText("")
            }
        }

        val talk = button("Hold to talk") {}
        talk.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    startTalking()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    talking = false
                }
            }
            true
        }

        val row = LinearLayout(this)
        page.addView(row)
        button("Send file", row) { pickFile() }
        button("Send app", row) { pickApp() }
        button("Maths quiz", row) { chooseQuiz() }

        if (shared.isNotEmpty()) button("Send ${shared.size} shared file(s)") {
            if ((link?.names?.size ?: 0) < 2) toast("Wait until someone joins")
            else {
                for (f in shared) offerFile(f.name, f.size, f.open)
                shared.clear()
            }
        }
        button("Leave group") { leave("You left the group.") }
        main.removeCallbacks(watch)
        main.postDelayed(watch, 4000)
    }

    private fun say(s: String) {
        val v = log ?: return
        v.append(s + "\n")
        logScroll?.post { logScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun leave(why: String) {
        stopQuiz()
        rankDialog?.dismiss()
        stopBluetooth()
        talking = false
        main.removeCallbacks(watch)
        link?.close()
        link = null
        web?.stop()
        web = null
        webFiles = null
        for (i in incoming.values) discard(i)
        incoming.clear()
        offered.clear()
        showStart()
        toast(why)
    }

    override fun onPeers(names: List<String>) {
        runOnUiThread { link?.let { status?.text = statusText(it) } }
    }

    override fun onClosed(reason: String) {
        runOnUiThread { leave(reason) }
    }

    override fun onMessage(type: Int, from: String, data: ByteArray) {
        // voice and file pieces are handled right here, off the screen's thread
        when (type) {
            audio -> play(data)
            chunk -> {
                val i = incoming[from] ?: return
                try {
                    i.got += data.size
                    if (i.got > i.size) throw java.io.IOException("too big")
                    i.out?.write(data)
                } catch (e: Exception) {
                    incoming.remove(from)
                    discard(i)
                    runOnUiThread { say("Could not save ${i.name}") }
                }
            }
            end -> {
                val i = incoming.remove(from) ?: return
                val ok = i.got == i.size && finishFile(i)
                if (!ok) discard(i)
                runOnUiThread { say(if (ok) "Saved ${i.name} in Downloads" else "${i.name} did not arrive complete") }
            }
            else -> {
                val s = String(data)
                runOnUiThread { handle(type, from, s) }
            }
        }
    }

    private fun handle(type: Int, from: String, s: String) {
        if (isDestroyed || link == null) return
        val parts = s.split("\n", limit = 3)
        when (type) {
            chat -> say("$from: $s")
            offer -> {
                val size = parts.getOrNull(1)?.toLongOrNull() ?: return
                val name = safeName(parts.getOrNull(2) ?: return)
                AlertDialog.Builder(this)
                    .setTitle("$from wants to send a file")
                    .setMessage("$name\n${size / 1024} KB\n\nAccept only if you expect it.")
                    .setPositiveButton("Accept") { _, _ -> receive(from, parts[0], name, size) }
                    .setNegativeButton("No", null)
                    .show()
            }
            accept -> sendFile(from, s)
            quizStart -> invited(from, parts)
            quizScore -> {
                if (parts[0] != quizId) return
                val correct = parts.getOrNull(1)?.toIntOrNull() ?: return
                val answered = parts.getOrNull(2)?.toIntOrNull() ?: return
                scores[from] = QuizRound.Score(from, correct, answered)
                say("$from finished: $correct correct")
                if (rankDialog?.isShowing == true) showRanking()
            }
        }
    }

    // ---------- walkie-talkie ----------

    @SuppressLint("MissingPermission")
    private fun startTalking() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        if (talking) return
        talking = true
        Thread {
            var mic: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val r = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400)
                )
                mic = r
                r.startRecording()
                val buffer = ByteArray(3200)
                while (talking) {
                    val n = r.read(buffer, 0, buffer.size)
                    if (n <= 0) break
                    link?.send(audio, "", buffer.copyOf(n))
                }
            } catch (e: Exception) {
                runOnUiThread { toast("The microphone is not available") }
            } finally {
                talking = false
                mic?.release()
            }
        }.start()
    }

    private fun play(data: ByteArray) {
        if (speaker.isShutdown) return
        speaker.execute {
            try {
                val t = track ?: AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                    .setAudioFormat(
                        AudioFormat.Builder().setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                    )
                    .setBufferSizeInBytes(12800)
                    .build().also {
                        it.play()
                        track = it
                    }
                t.write(data, 0, data.size)
            } catch (e: Exception) {
            }
        }
    }

    // ---------- files and apps ----------

    private fun pickForOtherApp() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            startActivityForResult(i, 3)
        } catch (e: Exception) {
            toast("No file picker on this phone")
        }
    }

    private var bluetooth: BluetoothSocket? = null

    private fun mayUseBluetooth(): Boolean {
        if (Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        ) return true
        requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 4)
        return false
    }

    @SuppressLint("MissingPermission")
    private fun chooseBluetoothPhone(data: Intent?) {
        val uris = ArrayList<Uri>()
        val clip = data?.clipData
        if (clip != null) for (n in 0 until clip.itemCount) clip.getItemAt(n).uri?.let { uris.add(it) }
        else data?.data?.let { uris.add(it) }
        val picked = ArrayList<Offered>()
        for (u in uris) describe(u)?.let { picked.add(it) }
        if (picked.isEmpty()) {
            toast("These files cannot be sent")
            return
        }
        if (!mayUseBluetooth()) {
            toast("Allow Nearby devices, then tap Send by Bluetooth again")
            return
        }
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            toast("Turn Bluetooth ON, then try again")
            return
        }
        val phones = adapter.bondedDevices.toList()
        if (phones.isEmpty()) {
            toast("First pair the other phone once in your phone's Bluetooth settings")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Send to which paired phone?")
            .setItems(phones.map { it.name ?: it.address }.toTypedArray()) { _, n -> pushTo(phones[n], picked) }
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun pushTo(phone: BluetoothDevice, list: List<Offered>) {
        if (online()) {
            toast("Turn off internet before sending")
            return
        }
        stopBluetooth()
        val progress = AlertDialog.Builder(this)
            .setTitle("Bluetooth")
            .setMessage("Connecting. The other phone must tap Accept.")
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> stopBluetooth() }
            .show()
        Thread {
            var sent = 0
            var socket: BluetoothSocket? = null
            try {
                // 0x1105 is the standard "Object Push" service every phone has
                val s = phone.createRfcommSocketToServiceRecord(
                    java.util.UUID.fromString("00001105-0000-1000-8000-00805f9b34fb")
                )
                socket = s
                bluetooth = s
                s.connect()
                val push = ObexPush(s.inputStream, s.outputStream)
                push.connect()
                for (f in list) {
                    var shown = -1L
                    val input = f.open() ?: continue
                    input.use {
                        push.put(f.name, f.size, it) { done ->
                            val percent = done * 100 / maxOf(f.size, 1L)
                            if (percent != shown) {
                                shown = percent
                                runOnUiThread { progress.setMessage("${f.name}: $percent%") }
                            }
                        }
                    }
                    sent++
                }
                push.disconnect()
            } catch (e: Exception) {
            } finally {
                try { socket?.close() } catch (e: Exception) { }
            }
            runOnUiThread {
                if (!isDestroyed) {
                    progress.dismiss()
                    toast(if (sent == list.size) "Sent by Bluetooth" else "Sent $sent of ${list.size}. Keep both phones close and tap Accept.")
                }
            }
        }.start()
    }

    private fun stopBluetooth() {
        try { bluetooth?.close() } catch (e: Exception) { }
        bluetooth = null
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        try {
            startActivityForResult(i, 2)
        } catch (e: Exception) {
            toast("No file picker on this phone")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 3) {
            if (resultCode == RESULT_OK) chooseBluetoothPhone(data)
            return
        }
        val uri = data?.data ?: return
        if (requestCode != 2 || resultCode != RESULT_OK) return
        var name = "file"
        var size = -1L
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s = c.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0) name = c.getString(n) ?: name
                if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
            }
        }
        if (size < 0) toast("This file cannot be sent") else offerFile(name, size) { contentResolver.openInputStream(uri) }
    }

    private fun pickApp() {
        val pm = packageManager
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launch, 0)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            // apps split into several files would not install from one, so they are left out
            .filter { it.splitSourceDirs.isNullOrEmpty() }
            .map { pm.getApplicationLabel(it).toString() to File(it.sourceDir) }
            .sortedBy { it.first.lowercase() }
        AlertDialog.Builder(this)
            .setTitle("Send which app?")
            .setItems(apps.map { it.first }.toTypedArray()) { _, n ->
                val (label, apk) = apps[n]
                offerFile("$label.apk", apk.length()) { apk.inputStream() }
            }
            .show()
    }

    private fun offerFile(name: String, size: Long, open: () -> InputStream?) {
        if (link == null && web == null) return
        if (online()) {
            leave("Turn off internet before sending.")
            return
        }
        if (web != null) {
            addToWeb(Offered(safeName(name), size, open))
            return
        }
        val id = (++nextId).toString()
        offered[id] = Offered(name, size, open)
        link?.send(offer, "", "$id\n$size\n$name".toByteArray())
        say("Offered $name. Waiting for others to accept.")
    }

    private fun sendFile(to: String, id: String) {
        val f = offered[id] ?: return
        val l = link ?: return
        say("Sending ${f.name} to $to")
        // one file at a time, so pieces of two files never mix
        files.execute {
            try {
                f.open()?.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        l.sendNow(chunk, to, buffer.copyOf(n))
                    }
                }
                l.sendNow(end, to, id.toByteArray())
                runOnUiThread { say("Sent ${f.name} to $to") }
            } catch (e: Exception) {
                runOnUiThread { say("Could not send ${f.name}") }
            }
        }
    }

    private fun safeName(s: String): String {
        val clean = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.')
        return clean.takeLast(100).ifEmpty { "file" }
    }

    private fun receive(from: String, id: String, name: String, size: Long) {
        if (incoming.containsKey(from)) {
            toast("Wait for the first file from $from to finish, then ask for this one again")
            return
        }
        val i = create(id, name, size)
        if (i == null) {
            toast("Could not create the file")
            return
        }
        incoming[from] = i
        link?.send(accept, from, id.toByteArray())
        say("Receiving $name from $from")
    }

    private fun finishFile(i: Incoming): Boolean {
        return try {
            i.out?.close()
            val uri = i.uri
            if (Build.VERSION.SDK_INT >= 29 && uri != null) {
                val v = ContentValues()
                v.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(uri, v, null, null)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun discard(i: Incoming) {
        try {
            i.out?.close()
            val uri = i.uri ?: return
            if (uri.scheme == "file") File(uri.path ?: return).delete() else contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
        }
    }

    // ---------- maths quiz: everyone gets the same questions and the same time ----------

    private fun chooseQuiz() {
        if ((link?.names?.size ?: 0) < 2) {
            toast("Wait until someone joins")
            return
        }
        if (quizTimer != null) return
        val minutes = intArrayOf(1, 2, 3, 5)
        AlertDialog.Builder(this)
            .setTitle("Quiz time?")
            .setItems(minutes.map { "$it minute" + if (it > 1) "s" else "" }.toTypedArray()) { _, n ->
                val seed = java.security.SecureRandom().nextLong()
                val seconds = minutes[n] * 60
                link?.send(quizStart, "", "$seed\n$seconds".toByteArray())
                playQuiz(seed, seconds)
            }
            .show()
    }

    private fun invited(from: String, parts: List<String>) {
        val seed = parts[0].toLongOrNull() ?: return
        val seconds = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(30, 600) ?: return
        if (quizTimer != null) return
        AlertDialog.Builder(this)
            .setTitle("$from started a maths quiz")
            .setMessage("Time: ${seconds / 60} minute(s). Your time starts when you tap Start.")
            .setPositiveButton("Start") { _, _ -> if (link != null && quizTimer == null) playQuiz(seed, seconds) }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun playQuiz(seed: Long, seconds: Int) {
        rankDialog?.dismiss()
        if (quizId != seed.toString()) scores.clear()
        quizId = seed.toString()
        val round = QuizRound(seed)
        var correct = 0
        var answered = 0
        var now = round.next()

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (16 * resources.displayMetrics.density).toInt()
        box.setPadding(pad, pad, pad, pad)
        val ask = TextView(this)
        ask.textSize = 30f
        ask.gravity = android.view.Gravity.CENTER
        box.addView(ask)
        val tally = TextView(this)
        tally.gravity = android.view.Gravity.CENTER
        val choices = List(4) { Button(this) }
        fun show() {
            ask.text = now.text + " = ?"
            choices.forEachIndexed { n, b -> b.text = now.options[n].toString() }
            tally.text = "Correct: $correct of $answered"
        }
        choices.forEachIndexed { n, b ->
            b.textSize = 22f
            b.setOnClickListener {
                answered++
                if (n == now.right) correct++
                now = round.next()
                show()
            }
            box.addView(b, LinearLayout.LayoutParams(-1, -2))
        }
        box.addView(tally)
        show()
        val scroll = ScrollView(this)
        scroll.addView(box)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Time left")
            .setView(scroll)
            .setCancelable(false)
            .setNegativeButton("Give up") { _, _ -> stopQuiz() }
            .show()
        quizDialog = dialog
        quizTimer = object : CountDownTimer(seconds * 1000L, 500) {
            override fun onTick(millisUntilFinished: Long) {
                val s = (millisUntilFinished + 999) / 1000
                dialog.setTitle("Time left " + s / 60 + ":" + (s % 60).toString().padStart(2, '0'))
            }

            override fun onFinish() {
                stopQuiz()
                val me = link?.me ?: return
                scores[me] = QuizRound.Score("$me (you)", correct, answered)
                link?.send(quizScore, "", "$quizId\n$correct\n$answered".toByteArray())
                showRanking()
            }
        }.start()
    }

    private fun showRanking() {
        if (isFinishing || isDestroyed) return
        rankDialog?.dismiss()
        val waiting = (link?.names?.size ?: 0) - scores.size
        rankDialog = AlertDialog.Builder(this)
            .setTitle("Ranking")
            .setMessage(
                QuizRound.ranking(scores.values) +
                    if (waiting > 0) "\n\nWaiting for $waiting more (or they did not play)" else ""
            )
            .setPositiveButton("Close", null)
            .show()
    }

    private fun stopQuiz() {
        quizTimer?.cancel()
        quizTimer = null
        quizDialog?.dismiss()
        quizDialog = null
    }

    // ---------- leaving ----------

    override fun onPause() {
        talking = false
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (link == null && web == null) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setMessage("Stop and leave?")
            .setPositiveButton("Leave") { _, _ -> finish() }
            .setNegativeButton("Stay", null)
            .show()
    }

    override fun onDestroy() {
        stopQuiz()
        stopBluetooth()
        talking = false
        main.removeCallbacks(watch)
        link?.close()
        link = null
        web?.stop()
        web = null
        for (i in incoming.values) discard(i)
        files.shutdownNow()
        speaker.execute { track?.release() }
        speaker.shutdown()
        super.onDestroy()
    }
}
