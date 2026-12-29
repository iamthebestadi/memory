package com.symbiux.memory

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Photo logic without any Android code, so it can be tested on a computer. Pixels are 0xAARRGGBB. */
object Smart {
    fun luma(p: Int) = (((p shr 16) and 255) * 54 + ((p shr 8) and 255) * 183 + (p and 255) * 19) shr 8

    /** Average colour of small blocks: turns any picture into w x h grey values. */
    fun shrinkGrey(px: IntArray, w: Int, h: Int, tw: Int, th: Int): IntArray = IntArray(tw * th) { i ->
        val x0 = (i % tw) * w / tw; val x1 = max(x0 + 1, (i % tw + 1) * w / tw)
        val y0 = (i / tw) * h / th; val y1 = max(y0 + 1, (i / tw + 1) * h / th)
        var s = 0L
        for (y in y0 until min(y1, h)) for (x in x0 until min(x1, w)) s += luma(px[y * w + x])
        (s / ((min(y1, h) - y0) * (min(x1, w) - x0))).toInt()
    }

    /** A 64-bit fingerprint. Photos that look alike have fingerprints with few different bits. */
    fun fingerprint(px: IntArray, w: Int, h: Int): Long {
        val g = shrinkGrey(px, w, h, 9, 8)
        var r = 0L
        for (y in 0 until 8) for (x in 0 until 8) r = (r shl 1) or (if (g[y * 9 + x] < g[y * 9 + x + 1]) 1L else 0L)
        return r
    }
    fun distance(a: Long, b: Long) = java.lang.Long.bitCount(a xor b)

    class Quality(val sharp: Double, val light: Int, val spread: Int, val paper: Boolean) {
        /** Why the photo looks poor, or null when it is fine. */
        fun problem(): String? = when {
            light < 34 -> "Too dark"
            light > 228 && !paper -> "Washed out"
            sharp < 22.0 && spread > 25 -> "Blurry"
            else -> null
        }
        /** Higher is better. Used to suggest which similar shot to keep. */
        val score get() = min(sharp, 1500.0) + spread * 4 - abs(light - 125) * 2
    }

    /** Measures a small copy of the photo (about 256 pixels wide). */
    fun quality(px: IntArray, w: Int, h: Int): Quality {
        val g = IntArray(w * h) { luma(px[it]) }
        var sum = 0L; var sq = 0L; var n = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x; val l = (4 * g[i] - g[i - 1] - g[i + 1] - g[i - w] - g[i + w]).toLong()
            sum += l; sq += l * l; n++
        }
        val mean = sum.toDouble() / max(1, n); val sharp = sq.toDouble() / max(1, n) - mean * mean
        val sorted = g.sortedArray()
        val spread = if (g.isEmpty()) 0 else sorted[g.size * 95 / 100] - sorted[g.size * 5 / 100]
        // Paper: mostly bright and colourless, with many fine dark marks
        var white = 0; var dark = 0
        for (p in px) {
            val r = (p shr 16) and 255; val gr = (p shr 8) and 255; val b = p and 255
            if (min(r, min(gr, b)) > 150 && max(r, max(gr, b)) - min(r, min(gr, b)) < 42) white++
            if (luma(p) < 110) dark++
        }
        val paper = white > px.size * 0.58 && dark > px.size * 0.015 && dark < px.size * 0.30 && sharp > 250
        return Quality(sharp, if (g.isEmpty()) 0 else (g.sumOf { it.toLong() } / g.size).toInt(), spread, paper)
    }

    // ---- Places ----

    fun km(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = Math.PI / 180
        val h = sin((bLat - aLat) * r / 2).pow(2) + cos(aLat * r) * cos(bLat * r) * sin((bLon - aLon) * r / 2).pow(2)
        return 12742 * asin(sqrt(min(1.0, h)))
    }

    /** One photo, as the event finder sees it. Latitude and longitude are NaN when unknown. */
    class Shot(val key: String, val time: Long, val lat: Double, val lon: Double, val city: String, val video: Boolean = false) {
        val placed get() = !lat.isNaN() && !lon.isNaN()
    }

    /** Time and place first: a new event starts after 3 quiet hours or a jump of more than 30 km. */
    fun events(shots: List<Shot>): List<List<Shot>> {
        val out = ArrayList<MutableList<Shot>>()
        var place: Shot? = null
        for (s in shots.sortedBy { it.time }) {
            val last = out.lastOrNull()?.last()
            val p = place
            val far = p != null && s.placed && km(p.lat, p.lon, s.lat, s.lon) > 30
            if (last == null || s.time - last.time > 3 * 3600_000L || far) { out.add(ArrayList()); place = null }
            out.last().add(s)
            if (s.placed) place = s
        }
        return out
    }

    val KINDS = listOf("Wedding", "Engagement", "Reception", "Birthday", "Festival", "Party", "Trip", "Walk", "Run", "Cycling", "Trek", "Day out")

    class Guess(val kind: String, val reason: String)
    /** What the user chose before for an event like this one. */
    class Lesson(val features: DoubleArray, val kind: String)

    fun features(e: List<Shot>, homeCity: String, zone: TimeZone = TimeZone.getDefault()): DoubleArray {
        val c = Calendar.getInstance(zone).apply { timeInMillis = e[e.size / 2].time }
        val hours = (e.last().time - e.first().time) / 3600_000.0
        val moved = e.filter { it.placed }.zipWithNext { a, b -> km(a.lat, a.lon, b.lat, b.lon) }.sum()
        val day = c.get(Calendar.DAY_OF_WEEK)
        return doubleArrayOf(
            c.get(Calendar.HOUR_OF_DAY) / 24.0, min(hours, 12.0) / 12, min(e.size, 200) / 200.0,
            if (hours > 0.2) min(moved / hours, 40.0) / 40 else 0.0, min(moved, 40.0) / 40,
            if (day == Calendar.SATURDAY || day == Calendar.SUNDAY) 1.0 else 0.0,
            if (homeCity.isNotEmpty() && e.any { it.city.isNotEmpty() } && e.none { it.city == homeCity }) 1.0 else 0.0
        )
    }

    /** An honest guess from time, place, speed and count. It does not look at faces or objects. */
    fun guess(e: List<Shot>, homeCity: String, lessons: List<Lesson>, zone: TimeZone = TimeZone.getDefault()): Guess {
        val f = features(e, homeCity, zone)
        val near = lessons.map { l -> l to sqrt(f.indices.sumOf { (f[it] - l.features[it]).pow(2) }) }.minByOrNull { it.second }
        if (near != null && near.second < 0.28) return Guess(near.first.kind, "You chose this for a similar event before")
        val hour = f[0] * 24; val hours = f[1] * 12; val speed = f[3] * 40; val moved = f[4] * 40
        return when {
            f[6] == 1.0 && e.size >= 10 -> Guess("Trip", "Away from your usual city")
            moved > 1.5 && speed in 2.0..6.5 && hours < 3 -> Guess("Walk", "You moved at walking speed")
            moved > 2 && speed in 6.5..13.0 && hours < 3 -> Guess("Run", "You moved at running speed")
            moved > 4 && speed in 13.0..32.0 && hours < 6 -> Guess("Cycling", "You moved at cycling speed")
            e.size >= 60 && hours >= 3 -> Guess("Wedding", "${e.size} photos over ${hours.toInt()} hours")
            e.size >= 20 && hour >= 18 -> Guess("Party", "Many photos in one evening")
            else -> Guess("Day out", "Taken close together in time")
        }
    }

    // ---- Safe clock for the 60-day Trash ----

    /**
     * Moves Memory's own clock forward. A wrong phone date (say, one year ahead) can add
     * at most 3 days per check, so it can never empty the Trash at once.
     */
    fun tick(clock: Long, lastSeen: Long, now: Long): Long = clock + (now - lastSeen).coerceIn(0, 3 * DAY)
    const val DAY = 86_400_000L
    const val TRASH_DAYS = 60
    fun daysLeft(trashedAt: Long, clock: Long): Int = (TRASH_DAYS - (clock - trashedAt) / DAY).toInt().coerceIn(0, TRASH_DAYS)
    fun expired(trashedAt: Long, clock: Long) = clock - trashedAt >= TRASH_DAYS * DAY

    /** Waiting time after wrong PINs, in milliseconds. */
    fun pinWait(wrong: Int): Long = when {
        wrong < 5 -> 0; wrong == 5 -> 30_000; wrong == 6 -> 60_000; wrong == 7 -> 300_000; wrong == 8 -> 900_000; else -> 3600_000
    }

    // ---- Auto improve ----

    /** Slider values from -100 to 100. */
    data class Look(val light: Int = 0, val contrast: Int = 0, val colour: Int = 0, val warmth: Int = 0, val sharp: Int = 0) {
        fun scaled(s: Int) = Look(light * s / 100, contrast * s / 100, colour * s / 100, warmth * s / 100, sharp * s / 100)
        val plain get() = this == Look()
    }

    val STYLES = listOf("Natural", "People", "Scenery", "Food", "Night")

    /** Looks at the photo and picks gentle corrections, then leans them towards the chosen style. */
    fun improve(px: IntArray, style: String): Pair<Look, String> {
        val g = IntArray(px.size) { luma(px[it]) }.also { it.sort() }
        val lo = g[g.size * 2 / 100]; val hi = g[g.size * 98 / 100]; val mid = g[g.size / 2]
        var r = 0L; var gr = 0L; var b = 0L; var sat = 0L
        for (p in px) {
            val pr = (p shr 16) and 255; val pg = (p shr 8) and 255; val pb = p and 255
            r += pr; gr += pg; b += pb; sat += max(pr, max(pg, pb)) - min(pr, min(pg, pb))
        }
        val n = px.size.toDouble(); val colour = sat / n; val cast = (r - b) / n
        var light = ((112 - mid) * 0.42).toInt().coerceIn(-22, 38)
        var contrast = ((190 - (hi - lo)) * 0.28).toInt().coerceIn(0, 34)
        var c = ((58 - colour) * 0.35).toInt().coerceIn(0, 22)
        var warm = (-cast * 0.30).toInt().coerceIn(-16, 16)
        var sharp = 18
        when (style) {
            "People" -> { light += 5; contrast -= 4; warm += 5; sharp = 8; c = min(c, 10) }
            "Scenery" -> { contrast += 8; c += 14; sharp = 28 }
            "Food" -> { light += 6; c += 12; warm += 8; sharp = 22 }
            "Night" -> { light = max(light, 0) + 10; contrast += 6; c = min(c, 8); sharp = 6 }
        }
        val look = Look(light.coerceIn(-30, 50), contrast.coerceIn(-10, 45), c.coerceIn(0, 36), warm.coerceIn(-20, 24), sharp)
        val said = listOfNotNull(
            if (look.light > 6) "lifted the shadows" else if (look.light < -6) "calmed bright areas" else null,
            if (look.contrast > 6) "added contrast" else null, if (look.colour > 6) "richer colour" else null,
            if (look.warmth > 5) "warmer" else if (look.warmth < -5) "cooler" else null
        ).take(3)
        return look to (if (said.isEmpty()) "Already well balanced. Slightly sharper." else said.joinToString(", ").replaceFirstChar { it.uppercase() } + ".")
    }

    /** Applies the sliders to pixels, in place. Works row by row so large photos fit in memory. */
    fun apply(px: IntArray, look: Look) {
        if (look.plain) return
        // A curve lifts dark areas while keeping black black and white white
        val gamma = 2.0.pow(-look.light / 70.0); val k = look.contrast / 100.0
        val curve = IntArray(256) { v ->
            var x = (v / 255.0).pow(gamma)
            val s = x * x * (3 - 2 * x)
            x = if (k >= 0) x + (s - x) * k * 1.4 else x + (0.5 - x) * -k * 0.6
            (x * 255 + 0.5).toInt().coerceIn(0, 255)
        }
        val sat = 256 + look.colour * 256 / 100; val warm = look.warmth * 22 / 100
        for (i in px.indices) {
            val p = px[i]
            val r = curve[(p shr 16) and 255] + warm; val g = curve[(p shr 8) and 255]; val b = curve[p and 255] - warm
            val y = (r * 54 + g * 183 + b * 19) shr 8
            px[i] = (p and -0x1000000) or (clip(y + ((r - y) * sat shr 8)) shl 16) or (clip(y + ((g - y) * sat shr 8)) shl 8) or clip(y + ((b - y) * sat shr 8))
        }
    }
    private fun clip(v: Int) = if (v < 0) 0 else if (v > 255) 255 else v

    /** Gentle sharpening, in place, keeping only three rows in memory. */
    fun sharpen(px: IntArray, w: Int, h: Int, amount: Int) {
        if (amount <= 0 || w < 3 || h < 3) return
        var above = px.copyOfRange(0, w); var row = px.copyOfRange(w, 2 * w)
        val a = amount * 90 / 100
        for (y in 1 until h - 1) {
            val below = px.copyOfRange((y + 1) * w, (y + 2) * w)
            for (x in 1 until w - 1) {
                var out = row[x] and -0x1000000
                var s = 16
                while (s >= 0) {
                    val c = (row[x] shr s) and 255
                    val m = (((row[x - 1] shr s) and 255) + ((row[x + 1] shr s) and 255) + ((above[x] shr s) and 255) + ((below[x] shr s) and 255)) / 4
                    out = out or (clip(c + (c - m) * a / 100) shl s); s -= 8
                }
                px[y * w + x] = out
            }
            above = row; row = below
        }
    }
}
