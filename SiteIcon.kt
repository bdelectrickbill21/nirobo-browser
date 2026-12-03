package org.nirobo.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Finds a website's own logo and name, for its home screen icon. Only https, only small files. */
internal object SiteIcon {

    /** Run in the page: where its app manifest and icons are. */
    const val FIND_JS =
        "(function(){var m=document.querySelector('link[rel=\"manifest\"]');var i=[];" +
            "document.querySelectorAll('link[rel^=\"apple-touch-icon\"],link[rel~=\"icon\"]').forEach(function(l){" +
            "i.push({h:l.href,s:parseInt(l.getAttribute('sizes'))||(l.rel.indexOf('apple')===0?180:32)})});" +
            "return JSON.stringify({m:m?m.href:'',i:i})})()"

    class Result(val icon: Bitmap?, val name: String?)

    private fun fetch(url: String): ByteArray? {
        if (!url.startsWith("https://")) return null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 6000
            try {
                if (c.responseCode != 200) return null
                c.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > 2_000_000) return null
                    }
                    out.toByteArray()
                }
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun picture(url: String): Bitmap? {
        val data = fetch(url) ?: return null
        val size = BitmapFactory.Options()
        size.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(data, 0, data.size, size)
        if (size.outWidth <= 0 || size.outWidth > 4096 || size.outHeight > 4096) return null
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        return Bitmap.createScaledBitmap(bmp, 192, 192, true)
    }

    /** [found] is what FIND_JS returned. Uses the network, so call it off the main thread. */
    fun load(found: String): Result {
        var name: String? = null
        val choices = ArrayList<Pair<Int, String>>()
        try {
            val page = JSONObject(found)
            val manifest = page.optString("m")
            val text = if (manifest.isEmpty()) null else fetch(manifest)
            if (text != null) {
                val m = JSONObject(String(text, Charsets.UTF_8))
                name = m.optString("short_name").ifEmpty { m.optString("name") }.ifEmpty { null }
                val icons = m.optJSONArray("icons")
                for (n in 0 until (icons?.length() ?: 0)) {
                    val o = icons!!.optJSONObject(n) ?: continue
                    val size = o.optString("sizes").substringBefore('x').toIntOrNull() ?: 0
                    // manifest icons come first: they are made for exactly this use
                    choices.add(10000 + size to URL(URL(manifest), o.optString("src")).toString())
                }
            }
            val links = page.optJSONArray("i")
            for (n in 0 until (links?.length() ?: 0)) {
                val o = links!!.optJSONObject(n) ?: continue
                choices.add(o.optInt("s") to o.optString("h"))
            }
        } catch (e: Exception) {
        }
        // biggest first; Android cannot draw SVG files here, so those are simply skipped
        for ((_, url) in choices.sortedByDescending { it.first }.take(5)) {
            val bmp = picture(url)
            if (bmp != null) return Result(bmp, name)
        }
        return Result(null, name)
    }
}
