package app.umi.folio

import java.nio.FloatBuffer
import kotlin.math.*

/** Corners in the upright, decoded tile (not sampled detector coordinates). */
internal data class Vertex(val x: Double, val y: Double)
internal data class Quad(val a: Vertex, val b: Vertex, val c: Vertex, val d: Vertex) {
    private val points get() = listOf(a, b, c, d)
    private fun span(s: Vertex, t: Vertex) = hypot(s.x - t.x, s.y - t.y)
    val w = max(span(a, b), span(c, d)).toInt()
    val h = max(span(a, d), span(b, c)).toInt()
    fun bounds() = Box(points.minOf { it.x }.toInt(), points.minOf { it.y }.toInt(),
        points.maxOf { it.x }.toInt() + 1, points.maxOf { it.y }.toInt() + 1)
    // 90° counter-clockwise crop, without rotating the public geometry.
    fun horizontal() = if (h >= w * 1.5) Quad(b, c, d, a) else this
}

internal data class Grid(val width: Int, val height: Int, val cols: Int, val rows: Int) {
    val count = cols * rows
    companion object {
        fun forTile(w: Int, h: Int): Grid {
            require(w in 1..2600 && h in 1..3000 && w.toLong() * h <= TILE_PIXELS)
            // 32-pixel stride. Bound the DB activation maps: no huge upscaling
            // for receipt strips, single rows or tiny crops.
            val scale = minOf(2000.0 / max(w, h), sqrt(1_800_000.0 / (w * h)),
                (736.0 / min(w, h)).coerceIn(1.0, 1.5))
            fun side(n: Int) = round((n * scale).toInt() / 32.0).toInt().coerceAtLeast(1) * 32
            return Grid(w, h, side(w), side(h))
        }
    }
}

private data class Fit(val co: Double, val si: Double, val l: Double, val t: Double, val r: Double, val b: Double) {
    val area get() = (r - l) * (b - t)
    val short get() = min(r - l, b - t)
    fun corners(grid: Grid): Quad {
        val delta = area * 1.6 / (2 * (r - l + b - t))
        fun project(u: Double, v: Double) = Vertex(
            round((u * co - v * si) * grid.width / grid.cols).coerceIn(0.0, grid.width - 1.0),
            round((u * si + v * co) * grid.height / grid.rows).coerceIn(0.0, grid.height - 1.0)
        )
        return Quad(project(l - delta, t - delta), project(r + delta, t - delta),
            project(r + delta, b + delta), project(l - delta, b + delta))
    }
}

/** Keep only the upper/lower envelope per column. Its convex hull is the
 * component's exact hull, even for slanted text and enclosed gaps. */
private fun fit(lo: IntArray, hi: IntArray, left: Int, right: Int): Fit? {
    val hull = ArrayList<Vertex>()
    fun add(x: Int, y: Int, floor: Int) {
        while (hull.size >= floor + 2) {
            val p = hull[hull.lastIndex - 1]
            val q = hull.last()
            if ((q.x - p.x) * (y - p.y) > (q.y - p.y) * (x - p.x)) break
            hull.removeAt(hull.lastIndex)
        }
        hull.add(Vertex(x.toDouble(), y.toDouble()))
    }
    for (x in left..right) add(x, lo[x], 0)
    val cut = hull.size
    for (x in right downTo left) add(x, hi[x], cut)
    var best: Fit? = null
    for (i in hull.indices) {
        val p = hull[i]
        val q = hull[(i + 1) % hull.size]
        if (p == q) continue
        // Rectangle axes are interchangeable. Choose the more horizontal
        // axis first, always reading in the positive x direction.
        val angle = Math.IEEEremainder(atan2(q.y - p.y, q.x - p.x), PI / 2)
        val co = cos(angle)
        val si = sin(angle)
        var l = Double.POSITIVE_INFINITY
        var r = Double.NEGATIVE_INFINITY
        var t = l
        var b = r
        for (v in hull) {
            val u = v.x * co + v.y * si
            val z = v.y * co - v.x * si
            l = min(l, u); r = max(r, u); t = min(t, z); b = max(b, z)
        }
        val box = Fit(co, si, l, t, r, b)
        if (best == null || box.area < best.area) best = box
    }
    return best
}

/** DB 0.30, bottom/right 2x2 dilation, 8-connected components. Score on
 * the original map, before unclip. Never infer a line from supplied text. */
internal fun detect(grid: Grid, scores: FloatBuffer, guard: () -> Unit): List<Quad> {
    val w = grid.cols
    val h = grid.rows
    val n = grid.count
    require(scores.remaining() == n)
    val mask = ByteArray(n)
    for (i in 0 until n) if (scores[i] > .3f) {
        mask[i] = 1
        if (i % w != w - 1) mask[i + 1] = 1
        if (i + w < n) {
            mask[i + w] = 1
            if (i % w != w - 1) mask[i + w + 1] = 1
        }
    }
    val todo = IntArray(n)
    val lo = IntArray(w) { h }
    val hi = IntArray(w) { -1 }
    val result = mutableListOf<Quad>()
    var budget = n.toLong() * 16
    for (start in 0 until n) {
        if (start % 65536 == 0) guard()
        if (mask[start].toInt() == 0) continue
        var head = 0
        var tail = 1
        todo[0] = start
        mask[start] = 0
        var left = w
        var right = 0
        var top = h
        var bottom = 0
        while (head < tail) {
            val i = todo[head++]
            val x = i % w
            val y = i / w
            left = min(x, left); right = max(x, right)
            top = min(y, top); bottom = max(y, bottom)
            lo[x] = min(y, lo[x]); hi[x] = max(y, hi[x])
            for (j in max(0, y - 1)..min(h - 1, y + 1)) {
                for (k in j * w + max(0, x - 1)..j * w + min(w - 1, x + 1)) {
                    if (mask[k].toInt() == 0) continue
                    mask[k] = 0
                    todo[tail++] = k
                }
            }
        }
        val rect = if (right - left >= 3 && bottom - top >= 3) fit(lo, hi, left, right) else null
        lo.fill(h, left, right + 1)
        hi.fill(-1, left, right + 1)
        if (rect == null || rect.short < 3) continue
        budget -= (right - left + 1L) * (bottom - top + 1L)
        if (budget < 0 || result.size >= 1000) throw DenseTile()
        var sum = 0.0
        var count = 0
        for (y in top..bottom) for (x in left..right) {
            if (x * rect.co + y * rect.si !in rect.l - .5..rect.r + .5 ||
                y * rect.co - x * rect.si !in rect.t - .5..rect.b + .5) continue
            sum += scores[y * w + x]
            count++
        }
        if (count == 0 || sum < count * .5) continue
        val quad = rect.corners(grid)
        if (min(quad.w, quad.h) > 3) result.add(quad)
    }
    return result
}

internal class DenseTile : IllegalArgumentException()

