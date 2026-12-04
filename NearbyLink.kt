package org.nirobo.browser

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Phones on one Wi-Fi or hotspot talking to each other, with no internet. One phone hosts, the others
 * join with its code. Everything after the greeting is encrypted with a key made from the code
 * (AES-GCM), and numbered so an old message cannot be played back. The host passes messages on,
 * so the host can read everything. No Android classes here.
 */
internal class NearbyLink(private val listener: Listener) {

    interface Listener {
        fun onPeers(names: List<String>)
        /** Called on a network thread. */
        fun onMessage(type: Int, from: String, data: ByteArray)
        fun onClosed(reason: String)
    }

    private class Peer(val socket: Socket, val input: DataInputStream, val output: DataOutputStream, val key: SecretKeySpec) {
        var name = ""
        var sent = 0L
        var received = 0L
    }

    private val peers = CopyOnWriteArrayList<Peer>()
    private var server: ServerSocket? = null
    private val writer = Executors.newSingleThreadExecutor()
    private val random = SecureRandom()
    @Volatile private var open = true
    @Volatile var names: List<String> = emptyList()
        private set
    var me = ""
        private set
    var hosting = false
        private set

    companion object {
        const val PORT = 47123
        const val MAX_GUESTS = 8
        private const val MAX_FRAME = 200_000
        private const val ROSTER = 1
        private const val HELLO = 2
        private const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        /** 10 characters: far too many to guess. */
        fun newCode(): String {
            val r = SecureRandom()
            return (1..10).map { LETTERS[r.nextInt(LETTERS.length)] }.joinToString("")
        }
    }

    private fun keyFrom(code: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(code.trim().uppercase().toCharArray(), salt, 60_000, 256)
        return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
    }

    private fun cipher(mode: Int, key: SecretKeySpec, iv: ByteArray, number: Long, fromHost: Boolean): Cipher {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, key, GCMParameterSpec(128, iv))
        c.updateAAD(ByteBuffer.allocate(9).putLong(number).put(if (fromHost) 1.toByte() else 0.toByte()).array())
        return c
    }

    private fun write(p: Peer, type: Int, from: String, to: String, data: ByteArray) {
        val bytes = java.io.ByteArrayOutputStream()
        val d = DataOutputStream(bytes)
        d.writeByte(type)
        d.writeUTF(from)
        d.writeUTF(to)
        d.write(data)
        synchronized(p) {
            val iv = ByteArray(12)
            random.nextBytes(iv)
            val sealed = cipher(Cipher.ENCRYPT_MODE, p.key, iv, p.sent++, hosting).doFinal(bytes.toByteArray())
            p.output.writeInt(sealed.size)
            p.output.write(iv)
            p.output.write(sealed)
            p.output.flush()
        }
    }

    private class Frame(val type: Int, val from: String, val to: String, val data: ByteArray)

    private fun read(p: Peer): Frame {
        val size = p.input.readInt()
        if (size < 16 || size > MAX_FRAME) throw java.io.IOException("bad frame")
        val iv = ByteArray(12)
        p.input.readFully(iv)
        val sealed = ByteArray(size)
        p.input.readFully(sealed)
        val plain = cipher(Cipher.DECRYPT_MODE, p.key, iv, p.received++, !hosting).doFinal(sealed)
        val d = DataInputStream(plain.inputStream())
        val type = d.readUnsignedByte()
        val from = d.readUTF()
        val to = d.readUTF()
        return Frame(type, from, to, d.readBytes())
    }

    private fun greet(socket: Socket, code: String, asHost: Boolean): Peer {
        socket.soTimeout = 10_000
        socket.tcpNoDelay = true
        val input = DataInputStream(socket.getInputStream().buffered())
        val output = DataOutputStream(socket.getOutputStream().buffered())
        val mine = ByteArray(16)
        random.nextBytes(mine)
        output.write(mine)
        output.flush()
        val theirs = ByteArray(16)
        input.readFully(theirs)
        val salt = if (asHost) mine + theirs else theirs + mine
        return Peer(socket, input, output, keyFrom(code, salt))
    }

    /** Throws if the port cannot be opened. */
    fun host(name: String, code: String) {
        hosting = true
        me = name
        names = listOf(name)
        val s = ServerSocket(PORT)
        server = s
        Thread {
            while (open) {
                val socket = try { s.accept() } catch (e: Exception) { break }
                if (peers.size >= MAX_GUESTS) {
                    socket.close()
                    continue
                }
                // one at a time, so a stranger can only try codes slowly
                try {
                    val p = greet(socket, code, true)
                    val hello = read(p)
                    if (hello.type != HELLO) throw java.io.IOException("no greeting")
                    var wanted = hello.from.take(20).ifBlank { "Guest" }
                    while (wanted == me || peers.any { it.name == wanted }) wanted += "+"
                    p.name = wanted
                    socket.soTimeout = 0
                    peers.add(p)
                    write(p, HELLO, me, wanted, ByteArray(0))
                    shareNames()
                    Thread { serve(p) }.start()
                } catch (e: Exception) {
                    try { socket.close() } catch (x: Exception) { }
                    Thread.sleep(1000)
                }
            }
        }.start()
        listener.onPeers(names)
    }

    private fun shareNames() {
        names = listOf(me) + peers.map { it.name }
        val data = names.joinToString("\n").toByteArray()
        for (p in peers) try { write(p, ROSTER, me, "", data) } catch (e: Exception) { }
        listener.onPeers(names)
    }

    private fun serve(p: Peer) {
        try {
            while (open) {
                val f = read(p)
                if (f.type == ROSTER || f.type == HELLO) continue
                // the sender's name is set here, so a guest cannot pretend to be someone else
                for (other in peers) {
                    if (other !== p && (f.to.isEmpty() || f.to == other.name)) {
                        try { write(other, f.type, p.name, f.to, f.data) } catch (e: Exception) { }
                    }
                }
                if (f.to.isEmpty() || f.to == me) listener.onMessage(f.type, p.name, f.data)
            }
        } catch (e: Exception) {
        }
        peers.remove(p)
        try { p.socket.close() } catch (e: Exception) { }
        if (open) shareNames()
    }

    /** Blocks while connecting; throws when the address or code is wrong. */
    fun join(address: String, name: String, code: String) {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, PORT), 8000)
            val p = greet(socket, code, false)
            write(p, HELLO, name, "", ByteArray(0))
            val answer = read(p)
            me = answer.to
            socket.soTimeout = 0
            peers.add(p)
            Thread {
                try {
                    while (open) {
                        val f = read(p)
                        if (f.type == ROSTER) {
                            names = String(f.data).split("\n")
                            listener.onPeers(names)
                        } else {
                            listener.onMessage(f.type, f.from, f.data)
                        }
                    }
                } catch (e: Exception) {
                }
                if (open) {
                    close()
                    listener.onClosed("Connection lost. Move closer to the host.")
                }
            }.start()
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    /** Sends and waits. [to] empty = everyone. Never call on the screen's thread. */
    fun sendNow(type: Int, to: String, data: ByteArray) {
        if (!open) throw java.io.IOException("closed")
        for (p in peers) {
            if (hosting && to.isNotEmpty() && p.name != to) continue
            try {
                write(p, type, me, to, data)
            } catch (e: Exception) {
                try { p.socket.close() } catch (x: Exception) { }
            }
        }
    }

    /** Sends in the background, in order. */
    fun send(type: Int, to: String, data: ByteArray) {
        if (!open) return
        writer.execute { try { sendNow(type, to, data) } catch (e: Exception) { } }
    }

    fun close() {
        open = false
        writer.shutdown()
        try { server?.close() } catch (e: Exception) { }
        for (p in peers) try { p.socket.close() } catch (e: Exception) { }
        peers.clear()
    }
}
