// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-30).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * The bike's side of the link, on the phone itself (127.0.0.1): it answers the probe on :10930, connects back to the
 * media ports, asks for one image at a time and hangs up after nine seconds without one, like the 800NK. Then it
 * waits to be invited again.
 */
internal class FakeBike(
    private val width: Int,
    private val height: Int,
    private val patienceMs: Int = 9_000,
    private val log: (String) -> Unit,
) : Closeable {
    private val here: InetAddress = InetAddress.getByName("127.0.0.1")
    private val door = ServerSocket(EasyConnProber.BIKE_PROBE_PORT, 5, here)
    private val born = System.nanoTime()

    @Volatile private var open = true
    @Volatile var links = 0
        private set
    @Volatile var images = 0
        private set
    @Volatile var longestWaitMs = 0L
        private set

    /** Forget the waits so far: the first image is slow to come on a virtual phone, and that is another question. */
    fun startTheClock() {
        longestWaitMs = 0
    }

    /** What the bike received, as is (H.264), to look at it afterwards. */
    private val received = ByteArrayOutputStream()
    fun film(): ByteArray = synchronized(received) { received.toByteArray() }

    /** When the link was lost, in seconds since the start, and why. */
    val drops: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

    init {
        thread(name = "bike-door", isDaemon = true) {
            while (open) {
                val caller = try { door.accept() } catch (_: Exception) { break }
                try { answer(caller) } catch (e: Exception) { log("bike: probe failed $e") }
            }
        }
    }

    private fun seconds(): Long = (System.nanoTime() - born) / 1_000_000_000

    private fun answer(caller: Socket) {
        caller.use {
            PxcFrame.read(it.getInputStream()) ?: return
            PxcFrame(PxcFrame.CMD_MDNS_RESPOND_ACK, "{\"status\":true}".toByteArray()).write(it.getOutputStream())
        }
        thread(name = "bike-link", isDaemon = true) { link() }
    }

    private fun link() {
        val sockets = ArrayList<Socket>()
        try {
            val control = Socket(here, EasyConnProber.PORT_MEDIA_CTRL).also { sockets.add(it) }
            control.soTimeout = patienceMs
            ask(control, 16, config())
            reply(control.getInputStream(), 17)
            val data = Socket(here, EasyConnProber.PORT_MEDIA_DATA).also { sockets.add(it) }
            data.soTimeout = patienceMs
            ask(data, 112, ByteArray(0))
            reply(data.getInputStream(), 113)
            links++
            log("bike: linked (${seconds()} s)")
            while (open) {
                val asked = System.nanoTime()
                ask(data, 114, ByteArray(0))
                val image = bytes(data.getInputStream(), int(data.getInputStream()))
                synchronized(received) { if (received.size() < FILM_BYTES) received.write(image) }
                longestWaitMs = maxOf(longestWaitMs, (System.nanoTime() - asked) / 1_000_000)
                images++
                Thread.sleep(30)
            }
        } catch (e: Exception) {
            if (open) {
                val why = when (e) {
                    is SocketTimeoutException -> "no image for ${patienceMs / 1000} s"
                    is EOFException -> "the phone hung up"
                    else -> e.toString()
                }
                drops.add("${seconds()} s: $why")
                log("bike: link lost after $images images, $why (${seconds()} s)")
            }
        } finally {
            sockets.forEach { try { it.close() } catch (_: Exception) {} }
        }
    }

    /** REQ_RV_CONFIG_CAPTURE: width, height, images per second, H.264. */
    private fun config(): ByteArray = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(width.toShort()).putShort(height.toShort()).putInt(30).putInt(2).array()

    private fun ask(to: Socket, what: Int, body: ByteArray) {
        val head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(what.toShort()).putShort(body.size.toShort()).putInt(0)
        to.getOutputStream().apply {
            write(head.array())
            write(body)
            flush()
        }
    }

    private fun reply(from: InputStream, expected: Int) {
        val head = ByteBuffer.wrap(bytes(from, 8)).order(ByteOrder.LITTLE_ENDIAN)
        val what = head.getShort(0).toInt()
        bytes(from, head.getShort(2).toInt() and 0xFFFF)
        check(what == expected) { "expected $expected, got $what" }
    }

    private fun int(from: InputStream): Int = ByteBuffer.wrap(bytes(from, 4)).order(ByteOrder.LITTLE_ENDIAN).getInt(0)

    private fun bytes(from: InputStream, count: Int): ByteArray {
        val all = ByteArray(count)
        if (!PxcFrame.readFully(from, all, count)) throw EOFException()
        return all
    }

    override fun close() {
        open = false
        try { door.close() } catch (_: Exception) {}
    }

    private companion object {
        const val FILM_BYTES = 1_500_000
    }
}
