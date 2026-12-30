// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-30).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

/**
 * The whole link with a parked bike, on a real Android: our page, its encoder, the protocol, and [FakeBike] at the
 * other end. Seen on a real 800NK on 27 December: the link dropped and came back every minute, because a dashboard
 * that does not move gives no image and the bike hangs up after nine seconds without one.
 */
@RunWith(AndroidJUnit4::class)
class TdbLinkTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var bike: FakeBike
    private lateinit var prober: EasyConnProber

    private fun say(line: String) {
        Log.i("TdbLink", line)
    }

    @Before
    fun connect() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(8_000)
        bike = FakeBike(720, 712) { say(it) }
        DashboardSession.prepare()
        prober = EasyConnProber(app) { LogBus.log(it) }
        BikeLink.prober = prober
        val here = InetAddress.getByName("127.0.0.1") as Inet4Address
        prober.start(null, here, here)
        waitFor("the bike never linked", 60) { bike.images > 5 }
    }

    @After
    fun hangUp() {
        bike.close()
        prober.stop()
        BikeLink.prober = null
        DashboardSession.clear()
        LogBus.snapshot().lines().takeLast(120).forEach { say("app | $it") }
        Thread.sleep(2_000)
    }

    /** What the rider gets: three minutes parked, not one drop. */
    @Test
    fun parkedDashboardKeepsTheLink() {
        repeat(18) {
            Thread.sleep(10_000)
            say("parked ${(it + 1) * 10} s: ${bike.images} images, longest wait ${bike.longestWaitMs} ms, drops ${bike.drops}")
        }
        File(app.filesDir, "bike.h264").writeBytes(bike.film()) // the build prints it, to look at what the rider sees
        assertEquals("drops: ${bike.drops}", 0, bike.drops.size)
        assertTrue("longest wait ${bike.longestWaitMs} ms", bike.longestWaitMs < 3_000)
        assertTrue("only ${bike.images} images", bike.images > 150)
    }

    /** The phone in a pocket: locked, screen off, for a minute and a half. */
    @Test
    fun lockedPhoneKeepsTheLink() {
        shell("input keyevent 223") // KEYCODE_SLEEP
        repeat(9) {
            Thread.sleep(10_000)
            say("screen off ${(it + 1) * 10} s: ${bike.images} images, longest wait ${bike.longestWaitMs} ms, drops ${bike.drops}")
        }
        shell("input keyevent 224") // KEYCODE_WAKEUP
        assertEquals("drops: ${bike.drops}", 0, bike.drops.size)
        assertTrue("longest wait ${bike.longestWaitMs} ms", bike.longestWaitMs < 3_000)
    }

    /** The same without the pulse of [TdbDashWeb]: proof that this test sees the fault, and that the pulse is what cures it. */
    @Test
    fun withoutThePulseTheLinkDrops() {
        val pulse = pulseView()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { (pulse.parent as ViewGroup).removeView(pulse) }
        say("pulse removed after ${bike.images} images")
        repeat(15) {
            Thread.sleep(10_000)
            say("no pulse ${(it + 1) * 10} s: ${bike.images} images, longest wait ${bike.longestWaitMs} ms, drops ${bike.drops}")
        }
        assertTrue("the link held without the pulse: something else moves on this screen", bike.drops.isNotEmpty())
    }

    private fun shell(command: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).close()
    }

    private fun pulseView(): View {
        val web = field(field(prober, "video"), "tdbDashWeb") as TdbDashWeb
        return web.root.getChildAt(1)
    }

    private fun field(of: Any, name: String): Any =
        of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of) ?: error("$name is null")

    private fun waitFor(message: String, seconds: Int, ready: () -> Boolean) {
        repeat(seconds * 2) {
            if (ready()) return
            Thread.sleep(500)
        }
        LogBus.snapshot().lines().takeLast(120).forEach { say("app | $it") }
        error(message)
    }
}
