package app.umi.folio

/**
 * Bounded automatic ensemble. Only spend a second read on long, horizontal
 * prose. Mixed-script lines go first: code switching and full-width marks are
 * particularly easy to misread. Short labels, isolated names, clipped lines
 * and single-column lists of numbers are not candidates.
 */
internal fun autoRows(reading: Reading): List<Int> {
    val eligible = reading.lines.indices.filter { i ->
        val row = reading.lines[i]
        val b = row.box
        !row.clipped && i !in reading.chrome && row.text.length in 8..120 &&
            row.text.count { it.isHan() } >= 2 && b.h in 12..256 && b.w in 6 * b.h..34 * b.h
    }
    val priority = eligible.sortedByDescending { i ->
        val t = reading.lines[i].text
        when {
            commentPrefix(t) != null -> 3
            t.any { it in 'a'..'z' || it in 'A'..'Z' } -> 2
            t.any { it in "，。、；！？" } -> 1
            else -> 0
        }
    }
    // Hard page bound; repeated large pages cannot grow native memory with
    // document size. The manual path can still examine other lines.
    return priority.take(MAX_AUTO_ROWS)
}

private const val MAX_AUTO_ROWS = 20

internal fun Reading.combine(changes: Map<Int, String>): Reading {
    if (changes.isEmpty()) return this
    var remaining = MAX_PAGE_TEXT - raw.length
    val updated = lines.mapIndexed { i, row ->
        val value = changes[i]
        val before = row.originalText
        if (i in chrome || row.clipped || value.isNullOrBlank() || value == before ||
            value.length > 128 || value.length - before.length > remaining
        ) row else {
            remaining -= value.length - before.length
            row.copy(text = value, primary = before)
        }
    }
    return copy(lines = updated)
}

// Labels are vetoes, not sources of replacement text. They include common
// unpunctuated forms (notably contact/address lines and transaction fields).
// Ignore spacing only when *detecting* a field; never bridge it to infer a name.
private val protectedField = Regex(
    """姓名|联系人?|聯繫|联络|收件|寄件|发件|收货|签收|经办|负责人|代理商|供应商|客户|签名|签字|甲方|乙方|地址|住址|电话|邮箱|证件|身份证|开户|账户|账号|卡号|收款|付款|银行|发票|金额|订单|编号|货号|型号|规格|版本|固件|配置|代码|序列号"""
)

// A personal attribute can appear inside prose, not just after a field
// label. Treat introduction + a possible name as a veto, not as a spelling
// dictionary. False negatives are preferable to silently renaming someone.
private val attribution = Regex(
    """(?:由|致|给|給|向|找|邀请|邀請|感谢|感謝|联络|聯絡)[\u3400-\u9fff]{2,4}|[\u3400-\u9fff]{2,4}(?:先生|女士|老师|老師|同学|同學|教授|经理|經理|主持|署名)"""
)
private fun identity(s: String) = protectedField.containsMatchIn(s) || attribution.containsMatchIn(s)

private fun sensitive(text: String): Boolean =
    text.any { it.isDigit() || it.anchor() in ":=$¥￥@#|/\\%_" } || identity(text)

/**
 * An automatic change must have the exact same anchors as the primary pass.
 * No autocomplete or text model; do not silently change numeric separators,
 * quantities, unit suffixes, identifiers, or replace a whole name/label.
 * Manual review may still surface those cases as suggestions.
 */
internal fun automaticProposal(text: String, evidence: Evidence): String? {
    if (text.length !in 8..120 || text.count { it.isHan() } < 2) return null
    val suggestion = propose(text, evidence) ?: return null
    val a = text.filterNot(Char::isWhitespace)
    val b = suggestion.filterNot(Char::isWhitespace)
    if (sensitive(a) || sensitive(b)) return null
    if (b.length != a.length) {
        // OCR frequently loses a comma *between* Latin words. Never insert one
        // inside a token, across a number, or next to a non-letter delimiter.
        // An existing enumeration mark is independent context for a list.
        // Without it a gap can just as easily belong to a name or product.
        if ('、' !in a || b.replace("、", "") != a.replace("、", "") || b.length != a.length + 1) return null
        val j = a.indices.firstOrNull { a[it] != b[it] } ?: return null
        if (j == 0 || a[j - 1].isHan() || a[j].isHan()) return null
        return suggestion
    }
    val differences = a.indices.filter { a[it] != b[it] }
    if (differences.size !in 1..2) return null
    val first = differences.first()
    val last = differences.last()
    if (last - first + 1 != differences.size || first == 0 || last == a.lastIndex) return null
    // Require matching Han on both sides of the changed run. A solitary personal
    // name, a labelled account field, an initial/final token, and adjacent
    // quantities or currency units are therefore not interchangeable with prose.
    val source = text.indices.filterNot { text[it].isWhitespace() }
    val left = source[first] - 1
    val right = source[last] + 1
    if ((left..right).any { !text[it].isHan() }) return null
    val indexes = evidence.text.indices.filterNot { evidence.text[it].isWhitespace() }
    if (indexes.size != a.length) return null
    for (i in first..last) {
        if (!a[i].isHan() || !b[i].isHan() || evidence.scores[indexes[i]] < .992f) return null
    }
    return suggestion
}

/**
 * Preserve the strict standalone gate for short or isolated snippets. A longer
 * row in a confirmed paragraph also permits one unambiguous insertion/deletion
 * or two isolated substitutions. This is checked on each of two source crops.
 */
internal fun lineProposal(text: String, evidence: Evidence, reading: Reading, row: Int): String? {
    automaticProposal(text, evidence)?.let { return it }
    if (row !in reading.lines.indices || row in reading.chrome || text.length !in 14..120 ||
        evidence.text.length !in 14..160 || evidence.text.length != evidence.scores.size) return null
    val line = reading.lines[row]
    val box = line.box
    if (line.clipped || !box.valid() || box.w < 11 * box.h) return null
    fun adjacent(n: Int): Boolean {
        val side = reading.lines.getOrNull(n) ?: return false
        val b = side.box
        val h = maxOf(b.h, box.h)
        return maxOf(n,row) !in reading.breaks && n !in reading.chrome && !side.clipped &&
            b.valid() && b.w >= h * 8 && kotlin.math.abs(box.l - b.l) <= h * .55 &&
            kotlin.math.abs(b.cy - box.cy) in h / 2..(h * 5 / 2) && side.text.any { it.isHan() }
    }
    val follows = adjacent(row + 1)
    if (!follows && !adjacent(row - 1)) return null

    val src = text.indices.filterNot { text[it].isWhitespace() }
    val dst = evidence.text.indices.filterNot { evidence.text[it].isWhitespace() }
    val a = src.map { text[it].anchor() }
    val b = dst.map { evidence.text[it].anchor() }
    if (a == b || a.size < 14 || a.count { it.isHan() } < 5 ||
        kotlin.math.abs(a.size - b.size) > 1 ||
        dst.any { evidence.scores[it] !in 0f..1f } ||
        dst.map { evidence.scores[it] }.average() < .94) return null
    fun field(chars: List<Char>): Boolean {
        val s = chars.joinToString("")
        return identity(s) || s.dropLast(1).any { it in ":=$¥￥@#|/\\%_" } ||
            s.last() in "=$¥￥@#|/\\%_"
    }
    if (field(a) || field(b)) return null

    // Find the unique minimum-error alignment. Two equally good gap positions
    // (e.g. a repeated glyph) are ambiguous. No matching across a code or number.
    val delta = b.size - a.size
    val common = minOf(a.size, b.size)
    fun ai(k: Int, gap: Int) = if (delta < 0 && k >= gap) k + 1 else k
    fun bi(k: Int, gap: Int) = if (delta > 0 && k >= gap) k + 1 else k
    var gap = -1
    var best = Int.MAX_VALUE
    var tied = false
    for (at in 0..(if (delta == 0) 0 else common)) {
        var cost = 0
        for (k in 0 until common) {
            if (a[ai(k,at)] != b[bi(k,at)] && ++cost > best) break
        }
        if (cost < best) { best = cost; gap = at; tied = false }
        else if (cost == best) tied = true
    }
    if (tied || best > 2 || (best == 2 && delta != 0 && !(follows && delta > 0 && gap == a.size))) return null

    // Use original offsets, including spaces, for the neighborhood checks.
    // A mixed alphanumeric identifier elsewhere on a line is left byte-for-byte
    // intact. Never touch a quantity or its adjacent units on either reading.
    fun protected(chars: List<Char>, i: Int): Boolean =
        (maxOf(0,i - 2)..minOf(i + 1,chars.lastIndex)).any { chars[it].quantity() }
    fun certain(i: Int) = i in dst.indices && evidence.scores[dst[i]] >= .994f
    fun plain(c: Char?) = c != null && c.isHan() && !c.quantity()
    fun isolatedKana(c: Char) = c in '\u30a1'..'\u30fa' &&
        a.count { it in '\u3040'..'\u30ff' } == 1 && b.none { it in '\u3040'..'\u30ff' }
    val out = StringBuilder(text)
    for (k in 0 until common) {
        val i = ai(k, gap)
        val j = bi(k, gap)
        if (a[i] == b[j]) continue
        val left = text.getOrNull(src[i] - 1)
        val right = text.getOrNull(src[i] + 1)
        if ((!plain(a[i]) && !isolatedKana(a[i])) || !plain(b[j]) || !certain(j) ||
            !plain(right) || !(plain(left) || (left != null && left in ",，。；！？!?;")) ||
            protected(a,i) || protected(b,j)) return null
        out.setCharAt(src[i], b[j])
    }
    if (delta == 0) return out.toString()
    if (gap == 0 || protected(a,gap) || protected(b,gap)) return null
    if (delta < 0) {
        val at = src[gap]
        if (!plain(a[gap]) || !plain(text.getOrNull(at - 1)) || !plain(text.getOrNull(at + 1)) ||
            !certain(gap - 1) || !certain(gap)) return null
        out.deleteCharAt(at)
    } else {
        if (!plain(b[gap]) || !certain(gap) || !certain(gap - 1)) return null
        if (gap == a.size) {
            // A final glyph needs a visually complete right edge, continuation
            // below at the same measure, and a strong left anchor.
            val next = reading.lines.getOrNull(row + 1) ?: return null
            if (!follows || !plain(text.last()) || !plain(next.text.firstOrNull()) ||
                kotlin.math.abs(next.box.r - box.r) > box.h) return null
            out.append(b[gap])
        } else {
            val at = src[gap]
            if (!plain(text.getOrNull(at - 1)) || !plain(text[at]) || !certain(gap + 1)) return null
            out.insert(at, b[gap])
        }
    }
    return out.toString()
}

/** The textual shape alone is never grounds to remove a mark. Only inspect the
 * image after complete sentences. A bare box is deliberately not a candidate. */
internal fun commentPrefix(text: String): String? {
    if (text.isEmpty() || text.last() !in "□▢◻口囗") return null
    val body = text.dropLast(1).trimEnd()
    if (body.isEmpty() || body.last() !in "。！？.!?" || body.count { it.isHan() } < 4) return null
    return body
}

/** A saturated outlined speech bubble has two horizontal rules, hollow sides,
 * and a short off-centre tail underneath. A real printed □, ordinary checkbox,
 * punctuation or a line of colored text is not evidence of a comment icon. */
internal fun commentOutline(w: Int, h: Int, rgb: IntArray): Boolean {
    if (w < 10 || h < 10 || rgb.size != w * h) return false
    fun mark(x: Int, y: Int): Boolean {
        val c = rgb[y * w + x]
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        return maxOf(r,g,b) - minOf(r,g,b) >= 62
    }
    val bars = (0 until h).filter { y -> (0 until w).count { x -> mark(x, y) } >= w / 4 }
    if (bars.size < 2) return false
    val top = bars.first()
    val bottom = bars.last()
    if (bottom - top !in h / 5..h * 2 / 3) return false
    val cap = (0 until w).filter { x -> mark(x, top) }
    val l = cap.first()
    val r = cap.last()
    val span = r - l + 1
    if (span < 8 || span !in w / 4..w * 3 / 4 || cap.size < span * .8 ||
        span < (bottom - top) * 1.1 || span > (bottom - top) * 2.3) return false
    if ((l..r).count { x -> mark(x, bottom) } < span * .70) return false
    val mid = (top + bottom) / 2
    if ((l..l + span / 4).none { mark(it, mid) } ||
        (r - span / 4..r).none { mark(it, mid) } ||
        (l + span / 3..r - span / 3).any { mark(it, mid) }) return false
    val tail = (bottom + 1..minOf(bottom + span / 3,h - 1)).count { y ->
        val ticks = (l..r).filter { mark(it, y) }
        ticks.size in 1..span / 3 && ticks.first() > l && ticks.last() < l + span / 2
    }
    return tail >= 2
}
