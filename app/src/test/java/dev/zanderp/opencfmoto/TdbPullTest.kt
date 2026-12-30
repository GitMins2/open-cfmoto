// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-30).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class TdbPullTest {
    private val image = byteArrayOf(1, 2, 3)

    @Test
    fun anImageThatIsReadyGoesOutAtOnce() {
        var late = 0
        assertArrayEquals(image, TdbPull.next({ image }, { error("no need to look at the link") }, { true }, { late++ }))
        assertEquals(0, late)
    }

    @Test
    fun aLateImageStillAnswersTheRequest() {
        var looks = 0
        var late = 0
        val got = TdbPull.next({ ms -> Thread.sleep(ms); if (++looks < 12) null else image }, { false }, { true }, { late++ })
        assertArrayEquals(image, got) // three seconds late: it used to be lost, and the link with it
        assertEquals("told once", 1, late)
    }

    @Test
    fun itStopsWhenTheBikeHangsUpOrThePhoneStops() {
        var looks = 0
        assertNull(TdbPull.next({ null }, { ++looks == 3 }, { true }, {}))
        assertEquals(3, looks)
        assertNull(TdbPull.next({ error("must not look for an image") }, { false }, { false }, {}))
    }

    @Test
    fun aLookAtTheLinkTakesNothingFromIt() {
        val here = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, here).use { door ->
            Socket(here, door.localPort).use { bike ->
                door.accept().use { phone ->
                    val input = BufferedInputStream(phone.getInputStream())
                    repeat(3) { assertFalse("silent, but there", TdbPull.hungUp(phone, input)) }
                    bike.getOutputStream().write(byteArrayOf(7, 8))
                    Thread.sleep(80)
                    repeat(3) { assertFalse("it has just spoken", TdbPull.hungUp(phone, input)) }
                    assertEquals("nothing is lost", 7, input.read())
                    assertEquals(8, input.read())
                    assertFalse(TdbPull.hungUp(phone, input))
                    assertEquals("reads wait again for as long as they need", 0, phone.soTimeout)
                    thread { Thread.sleep(300); bike.getOutputStream().write(9) }
                    assertEquals(9, input.read())
                    bike.close()
                    Thread.sleep(80)
                    assertTrue("gone", TdbPull.hungUp(phone, input))
                }
            }
        }
    }
}
