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

/** The geometry and raw spelling always belong to the first recognizer. */
data class Line(
    val text: String, val box: Box, val clipped: Boolean = false,
    val primary: String? = null
) {
    val originalText get() = primary ?: text
    val refined get() = primary != null && primary != text
}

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
    val conflicts: List<Pair<Line, Line>> = emptyList(),
    // A view over the original lines. No deletion, renumbering or change to selection.
    val chrome: Set<Int> = emptySet(),
    val layout: Map<Int, RowFlow> = emptyMap()
) {
    val refinedCount = lines.count { it.refined }
    val raw by lazy { lines.joinToString("\n") { it.originalText } }
    val aligned by lazy { if (refinedCount == 0) raw else lines.joinToString("\n") { it.text } }
    private data class Typeset(val value: String, val runs: List<TextRun>)
    private val full by lazy { format(lines.indices.toSet(), true, false) }
    private val main by lazy { if (chrome.isEmpty()) full else format(lines.indices.toSet() - chrome, true, false) }
    val smart get() = full.value
    val rawSmart by lazy { if (refinedCount == 0) smart else format(lines.indices.toSet(), true, true).value }
    private val bodyRaw by lazy { if (chrome.isEmpty()) aligned else text(lines.indices.toSet() - chrome, false) }
    fun body(merged: Boolean) = if (merged) main.value else bodyRaw
    internal fun runs(clean: Boolean) = (if (clean) main else full).runs
    fun text(ids: Set<Int>, merged: Boolean): String = format(ids, merged, false).value

    // Only the separators are inferred. Derive style runs while writing the
    // exact string that copy, edit, search, share and TXT all consume.
    private fun format(ids: Set<Int>, merged: Boolean, original: Boolean): Typeset {
        val runs = mutableListOf<TextRun>()
        val text = StringBuilder()
        var last = -2
        for ((i, item) in lines.withIndex()) {
            if (i !in ids) continue
            val value = if (original) item.originalText else item.text
            val flow = if (merged) layout[i] else null
            val lead = flow?.lead ?: Lead.DEFAULT
            if (text.isNotEmpty()) {
                when {
                    !merged -> text.append('\n')
                    last != i - 1 || lead == Lead.PARAGRAPH ||
                        lead == Lead.DEFAULT && i in breaks -> text.append("\n\n")
                    lead == Lead.LINE -> text.append('\n')
                    lead == Lead.SPACE || needsSpace(text.last(), value.first()) -> text.append(' ')
                }
            }
            val start = text.length
            text.append(value)
            if (flow != null && flow.face != Face.BODY) {
                val prior = runs.lastOrNull()
                if (prior != null && prior.face == flow.face && last == i - 1 && start - prior.end <= 1)
                    runs[runs.lastIndex] = prior.copy(end = text.length)
                else runs += TextRun(start, text.length, flow.face)
            }
            last = i
        }
        return Typeset(text.toString(), runs)
    }

    private fun needsSpace(a: Char, b: Char): Boolean =
        a !in "-/（([“‘" && b !in ",.?!:;)]，。！？；：、）》”’" &&
            !(a.code > 0x2e7f && b.code > 0x2e7f)
}

/**
 * Full-screen phone articles only. A clock alone, an isolated footer number,
 * and a blank margin are NOT evidence of a toolbar. Require mutually supporting
 * signals from layout, actual pixels and whole OCR tokens. When in doubt keep it.
 */
class ScreenMargins(private val page: Box) {
    val possible = page.w in 320..2600 && page.h * 10 in page.w * 16..page.w * 26
    private val rules = sortedSetOf<Int>()
    private val clock = Regex("""(?:[01]?\d|2[0-3])[:：][0-5]\d""")
    private val system = Regex("""(?i)\d{1,3}[.,]\d{1,3}(?:[kmg]b/s)?|[kmg]b/s|\d{1,3}[kmg]b/s|[345]g|lte|\d{1,3}%""")
    private val navigation = Regex("""[‹〈＜<﹤く❮…·•.]{1,3}""")
    private val counts = Regex("""(?:\d{1,5}(?:\.\d{1,2})?[万萬亿億kKwW]\+?)*\d{0,5}\+?""")
    private val magnitude = Regex("""\d[万萬亿億kKwW]""")
    private val counter = Regex("""\d{1,5}(?:\.\d{1,2})?[万萬亿億kKwW]?\+?""")

    // Read a handful of vertical scanlines from the already decoded strip. A
    // separator must be a thin rule that returns to the same background.
    fun scan(strip: Box, height: Int, column: (Int, IntArray) -> Unit) {
        if (!possible || strip.w != page.w || height != strip.h) return
        val radius = (page.w / 180).coerceIn(3, 10)
        val votes = IntArray(height)
        val pixels = IntArray(height)
        for (k in 1..15) {
            column(page.w * k / 16, pixels)
            for (i in radius until height - radius) {
                val y = strip.t + i
                if (y * 100 !in page.h * 5..page.h * 14 && y * 100 !in page.h * 82..page.h * 94) continue
                val a = pixels[i - radius] shr 8 and 255
                val b = pixels[i + radius] shr 8 and 255
                val mid = pixels[i] shr 8 and 255
                if (abs(a - b) <= 8 && (mid < min(a, b) - 5 || mid > max(a, b) + 5)) votes[i]++
            }
        }
        for (i in votes.indices) if (votes[i] >= 13) rules += strip.t + i
    }

    fun find(lines: List<Line>): Set<Int> {
        if (!possible || lines.size < 5) return emptySet()
        val w = page.w
        val h = page.h
        if (lines.count { it.box.w >= w * .52 && it.box.cy in h / 7..h * 84 / 100 } < 3) return emptySet()
        fun token(i: Int) = lines[i].text.filterNot(Char::isWhitespace)
        val top = lines.indices.filter {
            val b = lines[it].box
            b.cy < h * .05 && b.h <= w * .065 && b.w < w * .39 && lines[it].text.length <= 20
        }
        val time = top.firstOrNull { lines[it].box.l < w * .33 && clock.matches(token(it)) }
            ?: return emptySet()
        val nav = lines.indices.filter {
            val b = lines[it].box
            b.cy in h / 20..h / 8 && (b.r < w * .16 || b.l > w * .84) &&
                b.w < w * .1 && lines[it].text.length <= 4 && navigation.matches(token(it))
        }
        val status = top.filter { lines[it].box.l >= w * .42 && system.matches(token(it)) }
        val bar = rules.firstOrNull { it < h * .14 }
        val telemetry = status.any { i -> token(i).any(Char::isLetter) }
        if (!telemetry && (bar == null || nav.none { lines[it].box.b < bar })) return emptySet()
        val hidden = mutableSetOf(time)
        if (telemetry) hidden += status
        if (bar != null) hidden += nav.filter { lines[it].box.b <= bar }

        // A social toolbar requires a stacked identity area left of at least
        // three aligned counters. A single row of totals is NOT a toolbar.
        val footer = rules.lastOrNull { it > h * .82 } ?: return hidden
        val below = lines.indices.filter { lines[it].box.t > footer }
        val metrics = below.filter {
            val b = lines[it].box
            b.l >= w * .44 && b.cy > h * .91 && b.h <= w * .055 &&
                lines[it].text.length <= 32 && counts.matches(token(it))
        }
        val badge = below.filter {
            val b = lines[it].box
            b.r < w * .48 && b.w < w * .37 && lines[it].text.length <= 16 &&
                lines[it].text.none(Char::isDigit)
        }
        if (badge.size == 2 && lines[badge.first()].box.b + w * .025 < lines[badge.last()].box.t &&
            metrics.sumOf { counter.findAll(token(it)).count() } >= 3 &&
            metrics.sumOf { magnitude.findAll(token(it)).count() } >= 2 &&
            abs(lines[badge.last()].box.cy - lines[metrics.first()].box.cy) <= w * .08 &&
            metrics.maxOf { lines[it].box.cy } - metrics.minOf { lines[it].box.cy } < w * .05 &&
            metrics.maxOf { lines[it].box.r } - metrics.minOf { lines[it].box.l } > w * .23 &&
            below.size == metrics.size + badge.size
        ) hidden += below
        return hidden
    }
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
        val layout = mutableMapOf<Int, RowFlow>()
        for (col in columns(all, typical)) {
            val right = col.maxOf { it.box.r }
            // Keep old paragraph barriers for recognition confidence checks.
            // A visual join alone cannot enable a new spelling adjustment.
            val legacy = col.indices.filterTo(mutableSetOf()) { i ->
                i == 0 || boundary(col[i - 1], col[i], right, typical)
            }
            ArticleLayout.append(col, legacy, bullet, lines, breaks, layout)
        }
        return Reading(lines, breaks, layout = layout)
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
        // CJK phone articles use generous line spacing. Measure leading against the
        // two local glyph heights, not the status bar or a smaller footer. Only a
        // long line that reaches the margin can wrap into an aligned continuation.
        val local = (a.h + b.h) / 2
        val wraps = a.w >= local * 9 && abs(a.l - b.l) <= local * .5 &&
            abs(a.h - b.h) <= local * .35 && right - a.r <= local * 1.4 &&
            prev.text.any { it.isHan() } && next.text.any { it.isHan() } &&
            prev.text.last() !in "。！？；!?.：:" && !prev.clipped && !next.clipped
        // On a mixed-script line the OCR rectangle can expand for Latin
        // ascenders/descenders without a change of font or line spacing. Only
        // relax the height test for two long rows with matching margins.
        fun mixed(s: String) = s.any { it.isHan() } && s.any { it in 'a'..'z' || it in 'A'..'Z' }
        val sameMeasure = minOf(a.w,b.w) >= local * 12 && abs(a.l - b.l) <= local * .5 &&
            abs(a.r - b.r) <= local * .5 && abs(a.h - b.h) <= local * .43 &&
            b.t >= a.b && b.cy - a.cy <= local * 2 &&
            !prev.clipped && !next.clipped && (mixed(prev.text) || mixed(next.text))
        val leading = if (wraps) local * 1.24 else h * .78
        return b.t - a.b > leading || (!sameMeasure && abs(a.h - b.h) > h * 0.38) ||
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
