// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-27).
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class DashboardFormatTest {

    private val paris: TimeZone = TimeZone.getTimeZone("Europe/Paris")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance(paris)
        cal.clear()
        cal.set(year, month, day, hour, minute, 0)
        return cal.timeInMillis
    }

    @Test
    fun scaleFitsTheDesignGridInsideTheCanvas() {
        assertEquals(1f, DashboardFormat.scale(960, 480), 0.0001f)
        // 800 x 400 landscape band: both axes give the same factor.
        assertEquals(0.8333f, DashboardFormat.scale(800, 400), 0.001f)
        // Near-square 720 x 712 panel: the width is the limit, the grid is letterboxed in height.
        assertEquals(0.75f, DashboardFormat.scale(720, 712), 0.0001f)
        // Tall portrait canvas: again limited by the width.
        assertEquals(0.4792f, DashboardFormat.scale(460, 750), 0.001f)
        // Nonsense sizes never give a zero or negative factor.
        assertEquals(0.25f, DashboardFormat.scale(0, 0), 0.0001f)
        assertEquals(0.25f, DashboardFormat.scale(100, 20), 0.0001f)
    }

    @Test
    fun pxRoundsAndNeverCollapsesAPositiveSize() {
        assertEquals(184, DashboardFormat.px(184f, 1f))
        assertEquals(153, DashboardFormat.px(184f, 0.8333f))
        assertEquals(1, DashboardFormat.px(1f, 0.25f))
        assertEquals(0, DashboardFormat.px(0f, 1f))
    }

    @Test
    fun clockUsesTwoDigitsIn24hAndNoSuffixIn12h() {
        val morning = at(2026, Calendar.DECEMBER, 27, 8, 5)
        val afternoon = at(2026, Calendar.DECEMBER, 27, 14, 30)
        val midnight = at(2026, Calendar.DECEMBER, 27, 0, 7)
        assertEquals("08:05", DashboardFormat.clock(morning, true, paris))
        assertEquals("14:30", DashboardFormat.clock(afternoon, true, paris))
        assertEquals("00:07", DashboardFormat.clock(midnight, true, paris))
        assertEquals("8:05", DashboardFormat.clock(morning, false, paris))
        assertEquals("2:30", DashboardFormat.clock(afternoon, false, paris))
        assertEquals("12:07", DashboardFormat.clock(midnight, false, paris))
    }

    @Test
    fun dateIsCapitalisedInTheRequestedLanguage() {
        val t = at(2026, Calendar.DECEMBER, 27, 14, 30)
        assertEquals("Dimanche 27 décembre", DashboardFormat.date(t, Locale.FRANCE, paris))
        assertEquals("Sunday 27 December", DashboardFormat.date(t, Locale.UK, paris))
    }

    @Test
    fun distanceKeepsOneDecimalBelowHundredKm() {
        assertEquals("0,0", DashboardFormat.distanceKm(0.0, Locale.FRANCE))
        assertEquals("38,4", DashboardFormat.distanceKm(38_400.0, Locale.FRANCE))
        assertEquals("38.4", DashboardFormat.distanceKm(38_400.0, Locale.US))
        assertEquals("212", DashboardFormat.distanceKm(212_300.0, Locale.FRANCE))
        assertEquals("0,0", DashboardFormat.distanceKm(-5.0, Locale.FRANCE))
        assertEquals("0,0", DashboardFormat.distanceKm(Double.NaN, Locale.FRANCE))
    }

    @Test
    fun durationSwitchesFromMinutesToHours() {
        assertEquals("0" to "min", DashboardFormat.duration(0L))
        assertEquals("47" to "min", DashboardFormat.duration(47 * 60_000L + 59_000L))
        assertEquals("1:00" to "h", DashboardFormat.duration(60 * 60_000L))
        assertEquals("1:05" to "h", DashboardFormat.duration(65 * 60_000L))
        assertEquals("0" to "min", DashboardFormat.duration(-1L))
    }

    @Test
    fun kmhConvertsFromMetresPerSecond() {
        assertEquals(0, DashboardFormat.kmh(0f))
        assertEquals(118, DashboardFormat.kmh(32.78f))
        assertEquals(0, DashboardFormat.kmh(-3f))
        assertEquals(0, DashboardFormat.kmh(Float.NaN))
    }

    @Test
    fun wrapIndexCyclesBothWays() {
        assertEquals(1, DashboardFormat.wrapIndex(0, 1, 6))
        assertEquals(0, DashboardFormat.wrapIndex(5, 1, 6))
        assertEquals(5, DashboardFormat.wrapIndex(0, -1, 6))
        assertEquals(4, DashboardFormat.wrapIndex(0, -8, 6))
        assertEquals(0, DashboardFormat.wrapIndex(3, 1, 0))
    }

    @Test
    fun wallsAreWellFormed() {
        val walls = DashboardWalls.all
        assertEquals(6, walls.size)
        assertEquals(walls.size, walls.map { it.id }.toSet().size)
        for (w in walls) {
            assertEquals("base colour must be opaque", 0xFF, w.base ushr 24)
            assertTrue(w.veil in 0..255)
            for (b in w.blobs) {
                assertEquals("glow colour must be opaque", 0xFF, b.color ushr 24)
                assertTrue(b.rx > 0f && b.ry > 0f)
                assertTrue(b.cx in 0f..1f && b.cy in 0f..1f)
                assertTrue(b.stop > 0f && b.stop <= 1f)
            }
        }
        assertEquals(0, DashboardWalls.indexOf("braise"))
        assertEquals(5, DashboardWalls.indexOf("nuit"))
        assertEquals(0, DashboardWalls.indexOf("unknown"))
        assertEquals(0, DashboardWalls.indexOf(null))
    }
}
