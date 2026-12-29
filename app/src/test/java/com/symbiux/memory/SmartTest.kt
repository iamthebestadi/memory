package com.symbiux.memory

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import java.util.TimeZone

class SmartTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private fun rgb(r: Int, g: Int, b: Int) = -0x1000000 or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    private fun scene(w: Int, h: Int, seed: Long = 1): IntArray { val r = Random(seed); return IntArray(w * h) { val v = (it % w) * 200 / w + r.nextInt(40); rgb(v, v / 2 + 40, 200 - v) } }
    private fun blur(p: IntArray, w: Int, h: Int, times: Int): IntArray {
        var a = p
        repeat(times) { val s = a; a = IntArray(w * h) { i -> val x = i % w; val y = i / w
            var r = 0; var g = 0; var b = 0; var c = 0
            for (dy in -1..1) for (dx in -1..1) if (x + dx in 0 until w && y + dy in 0 until h) { val q = s[(y + dy) * w + x + dx]; r += (q shr 16) and 255; g += (q shr 8) and 255; b += q and 255; c++ }
            rgb(r / c, g / c, b / c) } }
        return a
    }

    @Test fun fingerprintsFindSimilarPhotos() {
        val a = scene(90, 80); val b = a.map { rgb(((it shr 16) and 255) + 8, ((it shr 8) and 255) + 8, (it and 255) + 8) }.toIntArray()
        val other = IntArray(90 * 80) { if ((it / 90 / 10 + it % 90 / 10) % 2 == 0) rgb(250, 250, 250) else rgb(5, 5, 5) }
        assertTrue(Smart.distance(Smart.fingerprint(a, 90, 80), Smart.fingerprint(b, 90, 80)) <= 6)
        assertTrue(Smart.distance(Smart.fingerprint(a, 90, 80), Smart.fingerprint(other, 90, 80)) > 12)
    }

    @Test fun poorPhotosAreFound() {
        val a = scene(200, 150)
        assertNull(Smart.quality(a, 200, 150).problem())
        assertEquals("Blurry", Smart.quality(blur(a, 200, 150, 6), 200, 150).problem())
        assertEquals("Too dark", Smart.quality(IntArray(200 * 150) { rgb(12, 12, 14) }, 200, 150).problem())
        assertEquals("Washed out", Smart.quality(IntArray(200 * 150) { rgb(246, 247, 248) }, 200, 150).problem())
    }

    private fun shot(min: Int, lat: Double = 18.52, lon: Double = 73.85, city: String = "Pune") = Smart.Shot("$min", 1_780_000_000_000 + min * 60_000L, lat, lon, city)

    @Test fun eventsSplitByTimeAndPlace() {
        val e = Smart.events(listOf(shot(0), shot(10), shot(400), shot(410, 18.64, 72.87, "Alibag"), shot(20)))
        assertEquals(listOf(3, 1, 1), e.map { it.size })
        assertEquals("Run", Smart.guess((0..12).map { shot(it * 4, 18.52 + it * 0.0063) }, "Pune", emptyList(), utc).kind)
        assertEquals("Walk", Smart.guess((0..12).map { shot(it * 5, 18.52 + it * 0.0036) }, "Pune", emptyList(), utc).kind)
        assertEquals("Trip", Smart.guess((0..20).map { shot(it * 5, 18.64, 72.87, "Alibag") }, "Pune", emptyList(), utc).kind)
        val wedding = (0..80).map { shot(it * 4) }
        assertEquals("Wedding", Smart.guess(wedding, "Pune", emptyList(), utc).kind)
        val lesson = Smart.Lesson(Smart.features(wedding, "Pune", utc), "Festival")
        assertEquals("Festival", Smart.guess((0..78).map { shot(it * 4 + 3) }, "Pune", listOf(lesson), utc).kind)
    }

    @Test fun trashKeepsSixtyDaysEvenWithAWrongClock() {
        var clock = 0L; var seen = 0L
        for (d in 1..59) { clock = Smart.tick(clock, seen, d * Smart.DAY); seen = d * Smart.DAY }
        assertFalse(Smart.expired(0, clock)); assertEquals(1, Smart.daysLeft(0, clock))
        assertTrue(Smart.expired(0, Smart.tick(clock, seen, 60 * Smart.DAY)))
        val jumped = Smart.tick(0, 0, 400 * Smart.DAY) // the phone date jumps a year ahead
        assertFalse(Smart.expired(0, jumped))
        assertEquals(5L, Smart.tick(5, 100, 50)) // and back again
    }

    @Test fun pinWaitsGrow() { assertEquals(0, Smart.pinWait(4)); assertTrue((5..9).zipWithNext().all { (a, b) -> Smart.pinWait(a) < Smart.pinWait(b) }) }

    @Test fun autoImproveLiftsDarkPhotosAndKeepsGoodOnes() {
        val dark = scene(100, 80).map { rgb(((it shr 16) and 255) / 4, ((it shr 8) and 255) / 4, (it and 255) / 4) }.toIntArray()
        val (look, _) = Smart.improve(dark, "Natural"); val p = dark.clone(); Smart.apply(p, look)
        assertTrue(p.sumOf { Smart.luma(it) } > dark.sumOf { Smart.luma(it) } * 1.2)
        val same = dark.clone(); Smart.apply(same, Smart.Look()); assertArrayEquals(dark, same)
        val bw = intArrayOf(rgb(0, 0, 0), rgb(255, 255, 255)); Smart.apply(bw, Smart.Look(light = 40, contrast = 30))
        assertEquals(rgb(0, 0, 0), bw[0]); assertEquals(rgb(255, 255, 255), bw[1])
    }

    @Test fun eraserRemovesAnObject() {
        val w = 160; val h = 120
        val clean = IntArray(w * h) { val y = it / w; val n = ((it * 7919L) % 13).toInt(); if (y < 60) rgb(120 + y, 170 + y / 2, 235) else rgb(210 + n, 180 + n, 120 + n) }
        val photo = clean.clone(); val mask = BooleanArray(w * h)
        for (y in 45..75) for (x in 70..88) { photo[y * w + x] = rgb(200, 20, 30); mask[y * w + x] = true }
        val out = Eraser.fill(photo, w, h, mask)
        var error = 0L
        for (i in out.indices) if (mask[i]) error += kotlin.math.abs(Smart.luma(out[i]) - Smart.luma(clean[i])) else assertEquals("outside the mark must not change", photo[i], out[i])
        assertTrue("average error ${error / mask.count { it }}", error / mask.count { it } < 9)
        val tapped = BooleanArray(w * h); Eraser.pick(photo, w, h, 78, 60, tapped)
        assertTrue(mask.indices.all { !mask[it] || tapped[it] }); assertTrue(tapped.count { it } < mask.count { it } * 2)
    }
}
