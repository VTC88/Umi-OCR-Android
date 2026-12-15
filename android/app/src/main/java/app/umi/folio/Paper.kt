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

/**
 * Recover an OCR box that starts/ends inside its first/last glyph.
 * Only follow nearby ink on a consistently colored background and the same
 * baseline, never expand through larger whitespace or into another row's box.
 */
fun recoverInkEdges(
    box: Box, width: Int, height: Int, leftLimit: Int = 0, rightLimit: Int = width,
    pixel: (Int, Int) -> Int
): Box {
    if (box.h < 10 || box.t < 2 || box.b > height - 2) return box
    val reach = min(64, box.h * 3 / 4)
    val maxGap = (box.h / 8).coerceIn(2, 10)
    val step = max(1, box.h / 48)
    fun colorDistance(a: Int, b: Int) = maxOf(
        abs((a shr 16 and 255) - (b shr 16 and 255)),
        abs((a shr 8 and 255) - (b shr 8 and 255)),
        abs((a and 255) - (b and 255))
    )
    fun explore(edge: Int, limit: Int, direction: Int): Int {
        var x = if (direction < 0) edge - 1 else edge
        var best = edge
        var gap = 0
        val reference = pixel(x.coerceIn(0, width-1), box.t-2)
        while (if (direction < 0) x >= limit else x < limit) {
            // If the border changes color, stop before a colored bubble, box,
            // photo or separate mixed-background label.
            if (colorDistance(reference,pixel(x,box.t-2)) > 27 ||
                colorDistance(reference,pixel(x,box.b+1)) > 27) break
            var marks = 0
            for (y in box.t+1 until box.b-1 step step) {
                if (colorDistance(reference,pixel(x,y)) >= 60) marks++
            }
            if (marks >= max(2,box.h / (step * 13))) {
                best = if (direction < 0) x else x+1
                gap = 0
            } else if (++gap > maxGap) break
            x += direction
        }
        return best
    }
    val left = maxOf(0,box.l-reach,leftLimit)
    val right = minOf(width,box.r+reach,rightLimit)
    return box.copy(l = explore(box.l,left,-1), r = explore(box.r,right,1))
}

/** Limit the size of a visible text-list child without changing export text. */
fun readingSlices(text: String): List<String> {
    if (text.isEmpty()) return listOf("")
    return buildList {
        var start = 0
        while (start < text.length) {
            var end = minOf(start + 1_300, text.length)
            var lastBreak = -1
            var lines = 0
            for (i in start until end) {
                if (text[i] == '\n') {
                    lastBreak = i
                    if (++lines == 16) {
                        end = i + 1
                        break
                    }
                }
            }
            if (end < text.length && lastBreak >= start + 600) end = lastBreak + 1
            if (end < text.length && text[end-1].isHighSurrogate()) end--
            add(text.substring(start, end))
            start = end
        }
    }
}

data class Viewport(var zoom: Float = 1f, var x: Float = 0f, var y: Float = 0f) {
    fun sourceX(screen: Float, scale: Float, crop: Box) = (screen - x) / scale + crop.l
    fun sourceY(screen: Float, scale: Float, crop: Box) = (screen - y) / scale + crop.t
}
