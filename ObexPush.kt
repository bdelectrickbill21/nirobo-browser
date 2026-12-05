package org.nirobo.browser

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Sends files with Bluetooth's standard "Object Push", the one every phone already understands,
 * so the other side needs no app. The other phone asks its owner to accept. No Android classes here.
 */
internal class ObexPush(input: InputStream, private val out: OutputStream) {

    private val input = DataInputStream(input)
    private var packet = 255

    private fun reply(): Pair<Int, ByteArray> {
        val code = input.readUnsignedByte()
        val length = input.readUnsignedShort()
        if (length < 3) throw IOException("bad answer")
        val rest = ByteArray(length - 3)
        input.readFully(rest)
        return code to rest
    }

    private fun send(code: Int, body: ByteArray) {
        val length = body.size + 3
        out.write(byteArrayOf(code.toByte(), (length shr 8).toByte(), length.toByte()))
        out.write(body)
        out.flush()
    }

    fun connect() {
        send(0x80, byteArrayOf(0x10, 0, 0x20, 0))
        val (code, rest) = reply()
        if (code != 0xA0 || rest.size < 4) throw IOException("refused")
        val theirs = ((rest[2].toInt() and 255) shl 8) or (rest[3].toInt() and 255)
        packet = theirs.coerceIn(255, 8192)
    }

    private fun header(id: Int, data: ByteArray): ByteArray {
        val length = data.size + 3
        return byteArrayOf(id.toByte(), (length shr 8).toByte(), length.toByte()) + data
    }

    fun put(name: String, size: Long, source: InputStream, progress: (Long) -> Unit = {}) {
        if (size < 0 || size > 0xFFFFFFFFL) throw IOException("too big")
        val first = header(0x01, (name.take(100) + "\u0000").toByteArray(Charsets.UTF_16BE)) +
            byteArrayOf(0xC3.toByte(), (size shr 24).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte())
        // the name goes alone: the other phone asks its owner before any of the file is sent
        send(0x02, first)
        if (reply().first != 0x90) throw IOException("refused")
        val buffer = ByteArray(packet - 6)
        var done = 0L
        while (done < size) {
            val n = source.read(buffer, 0, minOf(buffer.size.toLong(), size - done).toInt())
            if (n < 0) throw IOException("file ended early")
            send(0x02, header(0x48, buffer.copyOf(n)))
            if (reply().first != 0x90) throw IOException("stopped by the other phone")
            done += n
            progress(done)
        }
        send(0x82, header(0x49, ByteArray(0)))
        if (reply().first != 0xA0) throw IOException("not saved")
    }

    fun disconnect() {
        send(0x81, ByteArray(0))
        reply()
    }
}
