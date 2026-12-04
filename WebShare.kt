package org.nirobo.browser

import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Lets any phone or computer on the same hotspot send and get files with just its web browser.
 * A code is needed, and each upload must be accepted on this phone. It is plain http, so it is NOT
 * encrypted: only for people you trust. No Android classes here.
 */
internal class WebShare(private val code: String, private val listener: Listener) {

    interface Listener {
        /** Ask the user; wait for the answer. null = refused. */
        fun openUpload(name: String, size: Long): OutputStream?
        fun uploadEnded(name: String, ok: Boolean)
    }

    class Item(val name: String, val size: Long, val open: () -> InputStream?)

    val items = CopyOnWriteArrayList<Item>()
    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private var server: ServerSocket? = null
    private val workers = Executors.newFixedThreadPool(6)
    @Volatile private var wrong = 0
    private val open = CopyOnWriteArrayList<Socket>()

    fun start(port: Int) {
        val s = ServerSocket(port)
        server = s
        Thread {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: Exception) { break }
                open.add(c)
                try {
                    workers.execute { serve(c) }
                } catch (e: Exception) {
                    c.close()
                }
            }
        }.start()
    }

    fun stop() {
        try { server?.close() } catch (e: Exception) { }
        // cut transfers that are still running, so nothing continues after you stop
        for (c in open) try { c.close() } catch (e: Exception) { }
        workers.shutdownNow()
    }

    private fun line(input: InputStream): String {
        val b = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) b.append(c.toChar())
            if (b.length > 4000) throw java.io.IOException("too long")
        }
        return b.toString()
    }

    private fun reply(out: OutputStream, status: String, body: String, extra: String = "") {
        val bytes = body.toByteArray()
        out.write(
            ("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n$extra\r\n").toByteArray()
        )
        out.write(bytes)
        out.flush()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(body: String) =
        "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<title>Nirobo sharing</title><style>body{font:18px sans-serif;margin:16px;max-width:560px}" +
            "input,button{font:inherit;padding:10px;margin:6px 0;max-width:100%}a{display:block;padding:10px 0}</style>" +
            "<h2>Nirobo sharing</h2>$body"

    private fun login(message: String) = page(
        "<p>$message</p><form method=\"post\" action=\"/login\">" +
            "<input name=\"code\" placeholder=\"Code from the phone\" autocomplete=\"off\"><br><button>Open</button></form>"
    )

    private fun home(): String {
        val list = items.mapIndexed { n, i ->
            "<a href=\"/f/$n\">${esc(i.name)} (${i.size / 1024} KB)</a>"
        }.joinToString("").ifEmpty { "<p>Nothing shared yet. Refresh after the phone adds a file.</p>" }
        return page(
            "<h3>Download from the phone</h3>$list<h3>Send to the phone</h3>" +
                "<input type=\"file\" id=\"f\"><br><button onclick=\"send()\">Send</button><p id=\"s\"></p>" +
                "<script>function send(){var f=document.getElementById('f').files[0],s=document.getElementById('s');" +
                "if(!f)return;s.textContent='Waiting for the phone to accept...';var x=new XMLHttpRequest();" +
                "x.open('POST','/up?name='+encodeURIComponent(f.name));x.setRequestHeader('X-Nirobo','1');" +
                "x.upload.onprogress=function(e){s.textContent='Sending '+Math.round(e.loaded*100/e.total)+'%'};" +
                "x.onload=function(){s.textContent=x.status==200?'Sent.':'The phone did not take the file.'};" +
                "x.onerror=function(){s.textContent='Could not send.'};x.send(f)}</script>"
        )
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 90_000
            val input = socket.getInputStream().buffered()
            val out = socket.getOutputStream().buffered()
            val first = line(input).split(" ")
            if (first.size < 2) return
            val method = first[0]
            val path = first[1]
            val headers = HashMap<String, String>()
            while (true) {
                val h = line(input)
                if (h.isEmpty()) break
                if (headers.size > 60) return
                headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
            }
            // only a plain number address: stops a web page elsewhere from reaching this server by name
            val host = (headers["host"] ?: "").substringBefore(':')
            if (!host.matches(Regex("[0-9.]+"))) return reply(out, "403 Forbidden", page("Use the number address."))
            val length = headers["content-length"]?.toLongOrNull() ?: 0L
            val signedIn = (headers["cookie"] ?: "").split(";").any { it.trim() == "t=$token" }

            if (method == "POST" && path == "/login") {
                if (length !in 0..200) return
                val body = ByteArray(length.toInt())
                java.io.DataInputStream(input).readFully(body)
                val given = URLDecoder.decode(String(body).substringAfter("code="), "UTF-8").trim().uppercase()
                synchronized(this) {
                    if (wrong >= 20) return reply(out, "403 Forbidden", page("Too many wrong codes. Start sharing again."))
                    if (given != code) {
                        wrong++
                        Thread.sleep(1000)
                        return reply(out, "403 Forbidden", login("Wrong code."))
                    }
                }
                return reply(out, "303 See Other", "", "Location: /\r\nSet-Cookie: t=$token; HttpOnly; SameSite=Strict; Path=/\r\n")
            }
            if (!signedIn) return reply(out, if (path == "/") "200 OK" else "403 Forbidden", login("Type the code shown on the phone."))

            if (method == "GET" && path == "/") return reply(out, "200 OK", home())

            if (method == "GET" && path.startsWith("/f/")) {
                val item = path.substring(3).toIntOrNull()?.let { items.getOrNull(it) }
                    ?: return reply(out, "404 Not Found", page("Not found."))
                val stream = item.open() ?: return reply(out, "404 Not Found", page("Not available."))
                stream.use {
                    val name = URLEncoder.encode(item.name, "UTF-8").replace("+", "%20")
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${item.size}\r\n" +
                            "Content-Disposition: attachment; filename*=UTF-8''$name\r\nConnection: close\r\n\r\n").toByteArray()
                    )
                    it.copyTo(out)
                    out.flush()
                }
                return
            }

            if (method == "POST" && path.startsWith("/up?name=") && headers["x-nirobo"] == "1" && length >= 0) {
                val name = URLDecoder.decode(path.substringAfter("name="), "UTF-8")
                val target = listener.openUpload(name, length) ?: return reply(out, "403 Forbidden", "refused")
                var ok = false
                try {
                    val buffer = ByteArray(32 * 1024)
                    var left = length
                    while (left > 0) {
                        val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                        if (n < 0) break
                        target.write(buffer, 0, n)
                        left -= n
                    }
                    ok = left == 0L
                } finally {
                    listener.uploadEnded(name, ok)
                }
                return reply(out, if (ok) "200 OK" else "400 Bad Request", "done")
            }
            reply(out, "404 Not Found", page("Not found."))
        } catch (e: Exception) {
        } finally {
            try { socket.close() } catch (e: Exception) { }
            open.remove(socket)
        }
    }
}
