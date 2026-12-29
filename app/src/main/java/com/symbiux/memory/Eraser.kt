package com.symbiux.memory

import java.util.Random
import kotlin.math.max
import kotlin.math.min

/**
 * Removes a marked object by rebuilding it from similar parts of the same photo (PatchMatch).
 * It runs on the phone and needs no AI model. Good for small objects on sky, sand, grass, walls
 * and water. Large objects, or ones in front of faces and buildings, can leave marks.
 */
object Eraser {
    private const val R = 3 // patches are 7 x 7 pixels

    /** [mask] is true where something must go. Returns a new picture of the same size. */
    fun fill(px: IntArray, w: Int, h: Int, mask: BooleanArray, step: (Int) -> Unit = {}): IntArray {
        if (mask.none { it }) return px.clone()
        // Small copies first: they decide the big shapes, larger copies add the detail
        val levels = ArrayList<Level>().apply { add(Level(px, w, h, mask)) }
        while (min(levels.last().w, levels.last().h) > 40 && levels.last().deep() > 2 && levels.size < 7) levels.add(levels.last().half())
        val rnd = Random(7)
        var img = levels.last().start()
        var map: IntArray? = null
        for (n in levels.indices.reversed()) {
            val l = levels[n]
            if (n < levels.size - 1) { val up = levels[n + 1]; map = l.enlarge(map!!, up); img = l.vote(l.px.clone(), map) }
            val rounds = if (n == 0) 2 else 3 + 2 * n
            repeat(rounds) { map = l.search(img, map, rnd, if (n == 0) 2 else 4); img = l.vote(img, map!!) }
            step(100 * (levels.size - n) / levels.size)
        }
        return img
    }

    private class Level(val px: IntArray, val w: Int, val h: Int, val mask: BooleanArray) {
        /** Every place whose patch touches the hole must be matched. */
        val near = BooleanArray(w * h)
        /** Places whose whole patch is real picture. */
        val source = BooleanArray(w * h)
        val sources: IntArray
        val todo: IntArray

        init {
            // Running sums make it quick to ask "does this patch touch the hole?"
            val s = IntArray((w + 1) * (h + 1))
            for (y in 0 until h) for (x in 0 until w)
                s[(y + 1) * (w + 1) + x + 1] = s[y * (w + 1) + x + 1] + s[(y + 1) * (w + 1) + x] - s[y * (w + 1) + x] + if (mask[y * w + x]) 1 else 0
            for (y in 0 until h) for (x in 0 until w) {
                val x0 = max(0, x - R); val x1 = min(w, x + R + 1); val y0 = max(0, y - R); val y1 = min(h, y + R + 1)
                val c = s[y1 * (w + 1) + x1] - s[y0 * (w + 1) + x1] - s[y1 * (w + 1) + x0] + s[y0 * (w + 1) + x0]
                near[y * w + x] = c > 0
                source[y * w + x] = c == 0 && x >= R && y >= R && x < w - R && y < h - R
            }
            var list = source.indices.filter { source[it] }.toIntArray()
            if (list.isEmpty()) list = mask.indices.filter { !mask[it] }.toIntArray()
            sources = if (list.isEmpty()) intArrayOf(0) else list
            todo = near.indices.filter { near[it] }.toIntArray()
        }

        fun deep(): Int { // how many pixels wide the hole roughly is
            var best = 0
            for (y in 0 until h) { var run = 0; for (x in 0 until w) { run = if (mask[y * w + x]) run + 1 else 0; best = max(best, run) } }
            return best
        }

        fun half(): Level {
            val nw = w / 2; val nh = h / 2; val p = IntArray(nw * nh); val m = BooleanArray(nw * nh)
            for (y in 0 until nh) for (x in 0 until nw) {
                var r = 0; var g = 0; var b = 0; var c = 0; var hole = false
                for (d in 0..3) {
                    val i = (y * 2 + (d shr 1)) * w + x * 2 + (d and 1)
                    if (mask[i]) hole = true else { r += (px[i] shr 16) and 255; g += (px[i] shr 8) and 255; b += px[i] and 255; c++ }
                }
                m[y * nw + x] = hole
                if (c > 0) p[y * nw + x] = -0x1000000 or (r / c shl 16) or (g / c shl 8) or (b / c)
            }
            return Level(p, nw, nh, m)
        }

        /** First rough fill: spread the surrounding colours inwards. */
        fun start(): IntArray {
            val out = px.clone(); var hole = mask.clone()
            while (hole.any { it }) {
                val next = hole.clone(); var moved = false
                for (y in 0 until h) for (x in 0 until w) if (hole[y * w + x]) {
                    var r = 0; var g = 0; var b = 0; var c = 0
                    for (dy in -1..1) for (dx in -1..1) {
                        val xx = x + dx; val yy = y + dy
                        if (xx in 0 until w && yy in 0 until h && !hole[yy * w + xx]) { val p = out[yy * w + xx]; r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255; c++ }
                    }
                    if (c > 0) { out[y * w + x] = -0x1000000 or (r / c shl 16) or (g / c shl 8) or (b / c); next[y * w + x] = false; moved = true }
                }
                hole = next
                if (!moved) break
            }
            return out
        }

        private fun cost(img: IntArray, at: Int, from: Int, limit: Int): Int {
            val ax = at % w; val ay = at / w; val bx = from % w; val by = from / w
            var sum = 0
            for (dy in -R..R) {
                val y = ay + dy; val yb = by + dy
                if (y < 0 || y >= h || yb < 0 || yb >= h) continue
                for (dx in -R..R) {
                    val x = ax + dx; val xb = bx + dx
                    if (x < 0 || x >= w || xb < 0 || xb >= w) continue
                    val p = img[y * w + x]; val q = px[yb * w + xb]
                    val r = ((p shr 16) and 255) - ((q shr 16) and 255); val g = ((p shr 8) and 255) - ((q shr 8) and 255); val b = (p and 255) - (q and 255)
                    val d = r * r + g * g + b * b
                    sum += if (mask[y * w + x]) d else d * 3 // real pixels matter more than guessed ones
                }
                if (sum >= limit) return limit
            }
            return sum
        }

        /** PatchMatch: finds for each place the most similar real patch. */
        fun search(img: IntArray, before: IntArray?, rnd: Random, passes: Int): IntArray {
            val map = before ?: IntArray(w * h) { -1 }
            val best = IntArray(w * h)
            for (i in todo) { if (map[i] < 0 || !source[map[i]]) map[i] = sources[rnd.nextInt(sources.size)]; best[i] = cost(img, i, map[i], Int.MAX_VALUE) }
            repeat(passes) { pass ->
                val back = pass % 2 == 1; val d = if (back) 1 else -1
                for (n in todo.indices) {
                    val i = todo[if (back) todo.size - 1 - n else n]; val x = i % w; val y = i / w
                    fun attempt(c: Int) { if (c in source.indices && source[c] && c != map[i]) { val v = cost(img, i, c, best[i]); if (v < best[i]) { best[i] = v; map[i] = c } } }
                    if (x + d in 0 until w && near[i + d]) attempt(map[i + d] - d)
                    if (y + d in 0 until h && near[i + d * w]) attempt(map[i + d * w] - d * w)
                    var r = max(w, h)
                    while (r > 0) {
                        val cx = map[i] % w + rnd.nextInt(2 * r + 1) - r; val cy = map[i] / w + rnd.nextInt(2 * r + 1) - r
                        if (cx in 0 until w && cy in 0 until h) attempt(cy * w + cx)
                        r /= 2
                    }
                }
            }
            return map
        }

        /** Every missing pixel becomes a careful average of what the matched patches say. */
        fun vote(img: IntArray, map: IntArray): IntArray {
            val out = img.clone()
            for (i in todo) {
                if (!mask[i]) { out[i] = px[i]; continue }
                val x = i % w; val y = i / w
                var r = 0; var g = 0; var b = 0; var c = 0
                for (dy in -R..R) for (dx in -R..R) {
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val m = map[ny * w + nx]
                    if (m < 0) continue
                    val sx = m % w - dx; val sy = m / w - dy
                    if (sx < 0 || sy < 0 || sx >= w || sy >= h || mask[sy * w + sx]) continue
                    val k = if (dx == 0 && dy == 0) 24 else if (dx * dx + dy * dy <= 2) 6 else 1 // the closest patch counts most: keeps detail
                    val p = px[sy * w + sx]; r += k * ((p shr 16) and 255); g += k * ((p shr 8) and 255); b += k * (p and 255); c += k
                }
                if (c > 0) out[i] = -0x1000000 or (r / c shl 16) or (g / c shl 8) or (b / c)
            }
            return out
        }

        fun enlarge(small: IntArray, from: Level): IntArray {
            val map = IntArray(w * h) { -1 }
            for (i in todo) {
                val x = min(i % w / 2, from.w - 1); val y = min(i / w / 2, from.h - 1); val m = small[y * from.w + x]
                val c = if (m < 0) -1 else (m / from.w * 2 + i / w % 2) * w + m % from.w * 2 + i % w % 2
                map[i] = if (c in source.indices && source[c]) c else sources[(i * 31 and 0x7fffffff) % sources.size]
            }
            return map
        }
    }

    /** "Tap object": grows from the tapped spot over similar colours. */
    fun pick(px: IntArray, w: Int, h: Int, x: Int, y: Int, mask: BooleanArray, near: Int = 46) {
        if (x !in 0 until w || y !in 0 until h) return
        val seen = BooleanArray(w * h); val queue = IntArray(w * h); var head = 0; var tail = 0
        val first = px[y * w + x]; val most = w * h / 5
        queue[tail++] = y * w + x; seen[y * w + x] = true
        fun apart(a: Int, b: Int) = max(kotlin.math.abs(((a shr 16) and 255) - ((b shr 16) and 255)), max(kotlin.math.abs(((a shr 8) and 255) - ((b shr 8) and 255)), kotlin.math.abs((a and 255) - (b and 255))))
        while (head < tail && tail < most) {
            val i = queue[head++]
            for (d in 0..3) {
                val nx = i % w + (if (d == 0) 1 else if (d == 1) -1 else 0); val ny = i / w + (if (d == 2) 1 else if (d == 3) -1 else 0)
                if (nx !in 0 until w || ny !in 0 until h) continue
                val j = ny * w + nx
                if (!seen[j] && apart(px[j], px[i]) < near / 2 && apart(px[j], first) < near * 2) { seen[j] = true; queue[tail++] = j }
            }
        }
        // Take a few extra pixels around it, so no edge is left behind
        val g = max(2, min(w, h) / 110)
        for (n in 0 until tail) for (dy in -g..g) for (dx in -g..g) {
            val nx = queue[n] % w + dx; val ny = queue[n] / w + dy
            if (nx in 0 until w && ny in 0 until h) mask[ny * w + nx] = true
        }
    }
}
