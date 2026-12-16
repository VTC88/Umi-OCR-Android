package app.umi.folio

import kotlin.math.abs

/** Ordinals are on disk in NoteArchive v4. Append only. */
enum class Face { BODY, TITLE, DETAIL }
enum class Lead { DEFAULT, WRAP, SPACE, LINE, PARAGRAPH }
data class RowFlow(val face: Face, val lead: Lead)
internal data class TextRun(val start: Int, val end: Int, val face: Face)

/**
 * Infer typography on one already separated column. Never substitute, split or
 * discard an OCR string. Keep the recognizer's individual boxes for picking.
 * Layout-only joins must NOT relax the adjacent-prose check used by fusion.
 */
internal object ArticleLayout {
    private data class Band(
        val ids: List<Int>, val box: Box, val text: String, val clipped: Boolean,
        val inkWidth: Int = box.w, val hasValueCell: Boolean = false
    )

    // ML Kit can emit separate boxes for fields on the same baseline. A
    // smaller font can start lower, so top-to-bottom order alone is unstable.
    // Anchor at a single row: a chain of touching boxes is NOT one line.
    private fun bands(lines: List<Line>): List<Band> = buildList {
        var i = 0
        while (i < lines.size) {
            val a = lines[i].box
            var end = i + 1
            while (end < lines.size) {
                val b = lines[end].box
                if (b.t >= a.b || a.clip(b).h < minOf(a.h, b.h) * .65 ||
                    abs(b.cy - a.cy) > maxOf(a.h, b.h) * .38) break
                end++
            }
            val ids = (i until end).sortedBy { lines[it].box.l }
            if (ids.size == 1 || ids.zipWithNext().any { (l, r) ->
                    val x = lines[l].box
                    val y = lines[r].box
                    x.r - y.l > minOf(x.h, y.h) * .15
                }) {
                // Overlapping or competing OCR hypotheses: retain existing order.
                for (j in i until end) {
                    val row = lines[j]
                    add(Band(listOf(j), row.box, row.text, row.clipped))
                }
            } else {
                val box = Box(lines[ids.first()].box.l, ids.minOf { lines[it].box.t },
                    ids.maxOf { lines[it].box.r }, ids.maxOf { lines[it].box.b })
                // A separate numeric cell stays on this row. There need not
                // be a matching left tab stop on the next row: amounts can
                // be right-aligned, or OCR can return the next row as one box.
                val tail = lines[ids.last()]
                val prior = lines[ids[ids.lastIndex - 1]].box
                val separated = tail.box.l - prior.r > minOf(prior.h, tail.box.h) * .32
                // A short field may include a currency prefix, a unit, or
                // Chinese numerals. A leading digit by itself says nothing
                // about a tightly adjacent or prose-length title fragment.
                val valueCell = separated && tail.text.any { it.quantity() } &&
                    tail.text.count { it.isLetter() && !it.quantity() } <= 5
                add(Band(ids, box, ids.joinToString(" ") { lines[it].text },
                    ids.any { lines[it].clipped }, ids.sumOf { lines[it].box.w }, valueCell))
            }
            i = end
        }
    }

    private val date = Regex("""\d{4}\s*[年./-]\s*\d{1,2}\s*[月./-]\s*\d{1,2}""")
    private const val terminal = "。！？；!?;."
    // A clock and short network labels can span almost the whole display
    // without constituting a broad line of type. Coverage excludes the gaps.
    private fun Band.longText() = !hasValueCell && box.w >= box.h * 8 &&
        inkWidth >= box.w * .57 && text.count { it.isLetter() } >= 5
    private fun Band.ends() = text.last() in terminal

    /** A full line in its own font may stop two large glyphs before the
     * page's rightmost pixel. A tiny closing fragment should not become a
     * paragraph just because the screenshot has small captions elsewhere. */
    private fun continues(prev: Band, next: Band, right: Int, isList: Boolean): Boolean {
        val a = prev.box
        val b = next.box
        val local = (a.h + b.h) / 2.0
        if (prev.clipped || next.clipped || next.hasValueCell || isList ||
            prev.ends() || prev.text.last() in ":：" ||
            !prev.longText() || !prev.text.any { it.isHan() } || !next.text.any { it.isHan() } ||
            abs(a.l - b.l) > local * .5 || abs(a.h - b.h) > local * .40 ||
            (b.cy - a.cy).toDouble() !in local * .9..local * 2.17) return false
        val tail = next.text.length <= 5 && next.ends() &&
            next.text.all { it.isHan() || it in terminal + "”」』" }
        return right - a.r <= local * (if (tail) 2.25 else 1.5)
    }

    private fun classify(rows: List<Band>, span: Int, wraps: BooleanArray): Array<Face> {
        val faces = Array(rows.size) { Face.BODY }
        // Estimate type size from sustained, substantial text, not a dozen
        // small toolbar boxes or an isolated line of display type.
        val broad = rows.indices.filter { rows[it].longText() && rows[it].box.w >= span * .58 }
        if (broad.size < 3) return faces
        val h = broad.map { rows[it].box.h }.sorted()[broad.size / 2]
        val start = broad.first()
        val first = rows[start]
        if (first.box.h >= h * 1.17 && !first.clipped) {
            var last = start
            while (last < rows.lastIndex && last - start < 3 && wraps[last + 1] &&
                rows[last + 1].box.h >= first.box.h * .72) last++
            // Require a size drop after the heading, not just an inflated
            // mixed-script box in an otherwise uniform paragraph.
            val after = rows.getOrNull(last + 1)
            if (after != null && after.box.h <= first.box.h * .88 &&
                (last > start || after.box.t - rows[last].box.b >= h * .9)) {
                for (i in start..last) faces[i] = Face.TITLE
                // An article byline and dateline are one compact block.
                // Don't guess at an author's name or strip a repeated byline.
                for (i in last + 1..minOf(last + 3, rows.lastIndex - 1)) {
                    val row = rows[i]
                    if (row.box.h > h * 1.15 || row.ends() ||
                        row.box.t - rows[i-1].box.b > h * 2.5) break
                    if (date.containsMatchIn(row.text) && rows[i+1].box.t - row.box.b > h) {
                        for (j in last + 1..i) faces[j] = Face.DETAIL
                        break
                    }
                }
            }
        }

        // A run of smaller captions follows the article or interrupts it.
        // Compact it, but never guess that a number, name or label is chrome.
        var prose = 0
        var caption = false
        for ((i, row) in rows.withIndex()) {
            if (faces[i] != Face.BODY) continue
            val b = row.box
            if (prose >= 2 && !caption && i < rows.lastIndex && b.h <= h * .79 &&
                rows[i+1].box.h <= h * .85 && b.t - rows[i-1].box.b >= h * .85 &&
                rows[i+1].box.t - b.b < h * 2.5) caption = true
            if (caption && (b.h > h * 1.16 || b.h > h * .81 && row.longText() ||
                    b.t - rows[i-1].box.b > h * 5)) caption = false
            if (caption) faces[i] = Face.DETAIL
            else if (row.longText() && b.w >= span * .58) prose++
        }
        return faces
    }

    fun append(
        col: List<Line>, legacy: Set<Int>, bullet: Regex,
        output: MutableList<Line>, breaks: MutableSet<Int>, layout: MutableMap<Int, RowFlow>
    ) {
        val rows = bands(col)
        val span = rows.maxOf { it.box.r } - rows.minOf { it.box.l }
        val edges = rows.filter { it.longText() && it.box.w >= span * .58 }.map { it.box.r }.sorted()
        // Ignore one outlying edge (a corner icon, side note, or floating control).
        val right = edges.getOrNull(if (edges.size >= 6) edges.size - 2 else edges.lastIndex)
            ?: rows.maxOf { it.box.r }
        val wraps = BooleanArray(rows.size) { i ->
            if (i == 0) return@BooleanArray false
            val above = rows[i-1]
            val here = rows[i]
            // Matching internal tab stops are evidence of separate records,
            // not a wrapped sentence (e.g. item and amount on every line).
            val repeatedFields = above.ids.size > 1 && above.ids.size == here.ids.size &&
                (1 until here.ids.size).all { j ->
                    abs(col[above.ids[j]].box.l - col[here.ids[j]].box.l) <= here.box.h * .6
                }
            !repeatedFields && continues(above, here, right, bullet.containsMatchIn(here.text))
        }
        val faces = classify(rows, span, wraps)
        var previous = -2
        for ((i, band) in rows.withIndex()) {
            val face = faces[i]
            for ((j, id) in band.ids.withIndex()) {
                val row = col[id]
                val at = output.size
                val discontinuity = previous + 1 != id
                if (id in legacy || discontinuity) breaks += at
                val lead = when {
                    j > 0 -> {
                        val before = col[previous].box
                        val gap = row.box.l - before.r
                        if (gap > minOf(before.h, row.box.h) * .32) Lead.SPACE else Lead.WRAP
                    }
                    i == 0 || face != faces[i-1] -> Lead.PARAGRAPH
                    face == Face.DETAIL -> Lead.LINE
                    wraps[i] -> Lead.WRAP
                    rows[i-1].ids.size > 1 || band.ids.size > 1 -> Lead.PARAGRAPH
                    else -> Lead.DEFAULT
                }
                if (face != Face.BODY || (lead != Lead.DEFAULT && !(i == 0 && j == 0) &&
                        !(lead == Lead.WRAP && at !in breaks))) {
                    layout[at] = RowFlow(face, lead)
                }
                output += row
                previous = id
            }
        }
    }
}

