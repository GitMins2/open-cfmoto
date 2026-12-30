// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-30).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * One request of the bike, one image.
 *
 * The bike asks for an image (114), waits, and only asks again once it has got it. A request left without an answer was
 * lost for good: the bike went on waiting while images piled up on the phone, and hung up after nine seconds. One image
 * late by more than a second and a half was enough. So look for as long as the bike waits.
 */
internal object TdbPull {
    private const val LOOK_MS = 250L
    private const val LATE_MS = 1_500L

    /**
     * @param poll the next image, or null when none came in that many milliseconds
     * @param hungUp whether the bike has closed the link
     * @param going false once the phone has stopped the link
     * @param late called once when the image is late
     * @return the image, or null when the link is over
     */
    fun next(poll: (Long) -> ByteArray?, hungUp: () -> Boolean, going: () -> Boolean, late: () -> Unit): ByteArray? {
        val asked = System.nanoTime()
        var told = false
        while (going()) {
            val image = poll(LOOK_MS)
            if (image != null) return image
            if (hungUp()) return null
            if (!told && System.nanoTime() - asked >= LATE_MS * 1_000_000) {
                told = true
                late()
            }
        }
        return null
    }

    /**
     * Whether the bike has closed [socket]. It sends nothing while it waits for its image: a look at the next byte is
     * enough, and that byte is put back when there is one. [input] must be able to go back (mark and reset).
     */
    fun hungUp(socket: Socket, input: InputStream): Boolean = try {
        socket.soTimeout = 1
        input.mark(1)
        if (input.read() < 0) {
            true
        } else {
            input.reset()
            false
        }
    } catch (_: SocketTimeoutException) {
        false
    } catch (_: IOException) {
        true
    } finally {
        try { socket.soTimeout = 0 } catch (_: IOException) {}
    }
}
