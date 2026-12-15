package app.umi.folio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Pixel-edge coordinates. All downstream coordinates are upright, never raw EXIF. */
data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
    val w get() = r - l
    val h get() = b - t
    val cy get() = (t + b) / 2
    fun clip(a: Box) = Box(max(l, a.l), max(t, a.t), min(r, a.r), min(b, a.b))
    fun valid() = w > 0 && h > 0
    fun includes(x: Float, y: Float) = x >= l && x <= r && y >= t && y <= b
}

data class Orientation(val w: Int, val h: Int, val tag: Int) {
    val paper = if (tag in 5..8) Box(0, 0, h, w) else Box(0, 0, w, h)
    fun raw(c: Box): Box = when (tag) {
        2 -> Box(w - c.r, c.t, w - c.l, c.b)
        3 -> Box(w - c.r, h - c.b, w - c.l, h - c.t)
        4 -> Box(c.l, h - c.b, c.r, h - c.t)
        5 -> Box(c.t, c.l, c.b, c.r)
        6 -> Box(c.t, h - c.r, c.b, h - c.l)
        7 -> Box(w - c.b, h - c.r, w - c.t, h - c.l)
        8 -> Box(w - c.b, c.l, w - c.t, c.r)
        else -> c
    }
}

data class Strip(val edge: Box, val sample: Int)
const val TILE_PIXELS = 3_600_000
const val PREVIEW_PIXELS = 1_900_000

fun sampling(box: Box, maxSide: Int, pixels: Int): Int {
    var s = 1
    while ((max(box.w, box.h) + s - 1) / s > maxSide ||
        ((box.w + s - 1) / s).toLong() * ((box.h + s - 1) / s) > pixels
    ) s *= 2
    return s
}

/** Do not let height reduce the resolution of an entire screenshot. */
fun strips(c: Box, pixels: Int = TILE_PIXELS): List<Strip> {
    require(pixels in 1_200_000..TILE_PIXELS)
    require(c.valid() && max(c.w, c.h) <= 150_000)
    var s = 1
    while (c.w > 2600 * s) s *= 2
    val tileH = min(3000, pixels / ((c.w + s - 1) / s)) * s
    val overlap = tileH / 5
    return buildList {
        var top = c.t
        while (top < c.b) {
            val bottom = min(c.b, top + tileH)
            add(Strip(Box(c.l, top, c.r, bottom), s))
            if (bottom == c.b) break
            top = bottom - overlap
        }
    }
}

data class Line(val text: String, val box: Box, val clipped: Boolean = false)

/** Only compete across adjacent strips. Geometric agreement is mandatory;
 * repeated text on another baseline or in another column must survive. */
class Seam {
    val lines = mutableListOf<Line>()
    private var prior: List<Int> = emptyList()
    val conflicts = mutableListOf<Pair<Line,Line>>()
    val ambiguous get() = conflicts.isNotEmpty()

    fun add(fresh: List<Line>) {
        val unused = prior.toMutableSet()
        prior = fresh.map { n ->
            val i = unused.asSequence().filter {
                val b = lines[it].box
                b.t < n.box.b && b.b > n.box.t
            }.maxByOrNull { similarity(lines[it], n) }
            if (i == null || similarity(lines[i], n) <= 0) {
                lines.add(n)
                lines.lastIndex
            } else {
                unused.remove(i)
                val old = lines[i]
                if (old.clipped && n.clipped && old.text != n.text) conflicts.add(old to n)
                if ((old.clipped && !n.clipped) ||
                    (old.clipped == n.clipped && n.text.length > old.text.length)
                ) lines[i] = n
                i
            }
        }
    }

    private fun similarity(a: Line, b: Line): Int {
        val x = a.box
        val y = b.box
        val overlap = x.clip(y)
        if (!overlap.valid()) return 0
        val vertical = overlap.h * 100 / min(x.h, y.h)
        val horizontal = overlap.w * 100 / min(x.w, y.w)
        if (vertical < 48 || horizontal < 62 ||
            abs(x.cy - y.cy) * 10 > max(x.h, y.h) * 6
        ) return 0
        val ta = a.text.trim().lowercase()
        val tb = b.text.trim().lowercase()
        val score = when {
            ta == tb -> 110
            ta.contains(tb) || tb.contains(ta) -> 90
            a.clipped || b.clipped -> 65
            horizontal >= 84 && vertical >= 78 -> 40
            else -> return 0
        }
        return score + vertical + horizontal
    }
}

data class Reading(
    val lines: List<Line>,
    val breaks: Set<Int>,
    val conflicts: List<Pair<Line, Line>> = emptyList()
) {
    val raw by lazy { lines.joinToString("\n") { it.text } }
    val smart by lazy { text(lines.indices.toSet(), true) }
    fun text(ids: Set<Int>, merged: Boolean): String = buildString {
        var last = -2
        for ((i, item) in lines.withIndex()) {
            if (i !in ids) continue
            if (isNotEmpty()) {
                when {
                    !merged -> append('\n')
                    last != i - 1 || i in breaks -> append("\n\n")
                    needsSpace(last(), item.text.first()) -> append(' ')
                }
            }
            append(item.text)
            last = i
        }
    }

    private fun needsSpace(a: Char, b: Char): Boolean =
        a !in "-/（([“‘" && b !in ",.?!:;)]，。！？；：、）》”’" &&
            !(a.code > 0x2e7f && b.code > 0x2e7f)
}

object Reflow {
    private val bullet = Regex("""^(?:[•●◆▪▶★·]|[-*]\s|\d{1,3}[.)、．]|[一二三四五六七八九十]+、|[（(]\d+[）)])""")

    fun build(input: List<Line>): Reading {
        val all = input.filter { it.text.isNotBlank() && it.box.valid() }
            .sortedWith(compareBy({ it.box.t }, { it.box.l }))
        if (all.isEmpty()) return Reading(emptyList(), emptySet())
        val typical = all.map { it.box.h }.sorted()[all.size / 2]
        val lines = mutableListOf<Line>()
        val breaks = mutableSetOf<Int>()
        for (col in columns(all, typical)) {
            val right = col.maxOf { it.box.r }
            for ((i, n) in col.withIndex()) {
                if (i == 0 || boundary(col[i - 1], n, right, typical)) breaks += lines.size
                lines += n
            }
        }
        return Reading(lines, breaks)
    }

    // A true gutter needs vertical overlap, not just whitespace between unrelated rows.
    private fun columns(rows: List<Line>, h: Int): List<List<Line>> {
        if (rows.size < 4) return listOf(rows)
        val span = rows.maxOf { it.box.r } - rows.minOf { it.box.l }
        val first = rows.first().box
        if (first.w >= span * .72f && rows.size >= 5 && first.b <= rows[1].box.t) {
            // A page-wide heading can hide a genuine two-column body.
            val body = split(rows.drop(1), h)
            if (body.size > 1) return listOf(rows.take(1)) + body
        }
        return split(rows, h)
    }

    private fun split(rows: List<Line>, h: Int): List<List<Line>> {
        var right = Int.MIN_VALUE
        var gap = h * 2
        var cut: Int? = null
        for (line in rows.sortedBy { it.box.l }) {
            val b = line.box
            if (right > Int.MIN_VALUE && b.l - right > gap) {
                cut = right
                gap = b.l - right
            }
            right = max(right, b.r)
        }
        val edge = cut ?: return listOf(rows)
        val (a, b) = rows.partition { it.box.r <= edge }
        if (min(a.size, b.size) < 2 ||
            min(a.last().box.b, b.last().box.b) - max(a.first().box.t, b.first().box.t) < h
        ) return listOf(rows)
        return listOf(a, b)
    }

    private fun boundary(prev: Line, next: Line, right: Int, h: Int): Boolean {
        val a = prev.box
        val b = next.box
        return b.t - a.b > h * 0.78 || abs(a.h - b.h) > h * 0.38 ||
            b.t < a.cy || b.l - a.l > h || a.l - b.l > h * 2.6 ||
            right - a.r > h * 2.4 || bullet.containsMatchIn(next.text) ||
            (prev.text.last() in "。！？；!?." && right - a.r > h * .45)
    }
}

data class Viewport(var zoom: Float = 1f, var x: Float = 0f, var y: Float = 0f) {
    fun sourceX(screen: Float, scale: Float, crop: Box) = (screen - x) / scale + crop.l
    fun sourceY(screen: Float, scale: Float, crop: Box) = (screen - y) / scale + crop.t
}
