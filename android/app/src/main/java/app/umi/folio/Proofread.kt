package app.umi.folio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.io.IOException
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * Manual review accepts a wider set of differences, never applying them.
 * Both modes own a single native session and decode one tile at a time.
 */
fun proofread(
    context: Context, source: Source, crop: Box, reading: Reading,
    guard: Guard, progress: (Int, Int) -> Unit
): Map<Int, String> = inspect(context, source, crop, reading, guard, null, progress)

internal fun firstPass(
    context: Context, source: Source, crop: Box, primary: Reading, guard: Guard
): Reading {
    val plan = autoRows(primary)
    if (plan.isEmpty()) return primary
    // If the optional verifier cannot load (unsupported ABI or missing assets)
    // return the complete, usable first recognition. Never swallow cancellation.
    val changes = try {
        inspect(context, source, crop, primary, guard, plan) { _, _ -> }
    } catch (_: InputProblem) {
        guard()
        return primary
    }
    guard()
    return primary.combine(changes)
}

private fun inspect(
    context: Context, source: Source, crop: Box, reading: Reading,
    guard: Guard, automatic: List<Int>?, progress: (Int, Int) -> Unit
): Map<Int, String> {
    guard()
    val jobs = automatic ?: reading.lines.indices.filter {
        val row = reading.lines[it]
        it !in reading.chrome && !row.clipped && row.text.length in 2..120 &&
            row.box.h >= 10 && row.box.w >= row.box.h && row.box.w <= 34 * row.box.h &&
            row.text.any { ch -> ch.isHan() }
    }
    if (jobs.isEmpty()) return emptyMap()
    if (jobs.size > 120) throw InputProblem("精校每次最多 120 行，请先裁剪")
    val stripes = strips(crop, minOf(tileBudget, 1_600_000))
    // Prefer a complete row away from a tile boundary; no repeated PDF opens per row.
    val groups = jobs.groupBy { i ->
        val b = reading.lines[i].box
        stripes.filter { b.clip(it.edge) == b }
            .maxByOrNull { minOf(b.t - it.edge.t, it.edge.b - b.b) }
    }.filterKeys { it != null }
    val total = groups.values.sumOf { it.size }
    if (total == 0) return emptyMap()
    val output = mutableMapOf<Int, String>()
    try {
        val alphabet = context.assets.open("ocr/labels.utf8").bufferedReader().use { it.readLines() }
        val bytes = context.assets.open("ocr/rec-v4.onnx").use { stream ->
            ByteArray(MODEL_BYTES).also { java.io.DataInputStream(stream).readFully(it) }
        }
        guard()
        val recognizer = LineVerifier(bytes, alphabet)
        recognizer.use {
            var n = 0
            for ((piece, ids) in groups) {
                guard()
                val (area, sample) = checkNotNull(piece)
                val tile = source.decode(area, sample)
                try {
                    fun x(v: Int) = ((v - area.l) * tile.width.toDouble() / area.w).roundToInt()
                    fun y(v: Int) = ((v - area.t) * tile.height.toDouble() / area.h).roundToInt()
                    for (i in ids) {
                        guard()
                        progress(++n, total)
                        val row = reading.lines[i]
                        // The recognizer cannot vote against a rare Han glyph
                        // missing from its own alphabet, e.g. a name variant.
                        if (automatic != null && !recognizer.coversHan(row.text)) continue
                        val b = row.box
                        val box = Box(x(b.l), y(b.t), x(b.r), y(b.b))
                        if (box.h < 10 || !box.valid()) continue
                        val (tight, wide) = proofCrops(box, tile.width, tile.height) ?: continue
                        fun read(region: Box): Evidence {
                            guard()
                            val src = Rect(region.l, region.t, region.r, region.b)
                            val w = lineWidth(src.width(), src.height())
                            val strip = Bitmap.createBitmap(w, ROW_HEIGHT, Bitmap.Config.ARGB_8888)
                            val pixels = IntArray(w * ROW_HEIGHT)
                            try {
                                Canvas(strip).drawBitmap(tile, src, Rect(0, 0, w, ROW_HEIGHT),
                                    Paint(Paint.FILTER_BITMAP_FLAG))
                                strip.getPixels(pixels, 0, w, 0, 0, w, ROW_HEIGHT)
                            } finally { strip.recycle() }
                            return recognizer.infer(pixels, w)
                        }
                        val baseline = if (automatic != null && !source.isPdf)
                            withoutCommentIcon(row.text, box, tile) else row.text
                        if (baseline != row.text) output[i] = baseline

                        // Consensus of two *distinct* crops. Inference on the second
                        // crop is only needed when the first has an actionable delta.
                        fun candidate(e: Evidence) = if (automatic == null) propose(baseline, e)
                            else lineProposal(baseline, e, reading, i)
                        val first = candidate(read(tight)) ?: continue
                        if (first == candidate(read(wide))) output[i] = first
                    }
                } finally { tile.recycle() }
            }
        }
    } catch (_: LinkageError) {
        throw InputProblem("此设备无法加载精校引擎，可继续使用原文")
    } catch (_: OrtException) {
        throw InputProblem("精校引擎不可用，可继续使用原文")
    } catch (e: IOException) {
        if (e is InputProblem) throw e
        throw InputProblem("读取精校资料失败，请保留原文")
    }
    guard()
    return output.toSortedMap()
}

private fun withoutCommentIcon(text: String, box: Box, tile: Bitmap): String {
    val body = commentPrefix(text) ?: return text
    val area = Box(box.r - box.h, box.t, box.r + box.h / 3, box.b + box.h / 5)
        .clip(Box(0, 0, tile.width, tile.height))
    val pixels = IntArray(area.w * area.h)
    tile.getPixels(pixels, 0, area.w, area.l, area.t, area.w, area.h)
    return if (commentOutline(area.w, area.h, pixels)) body else text
}

private const val MODEL_BYTES = 10_857_958
private const val ROW_HEIGHT = 48
internal fun lineWidth(w: Int, h: Int) = (w * 48.0 / h).roundToInt().coerceIn(1, 1440)

/** Integer rounding and image edges can collapse both reads into one. */
internal fun proofCrops(box: Box, width: Int, height: Int): Pair<Box, Box>? {
    fun crop(percent: Int): Box {
        val pad = (box.h * percent / 100).coerceAtLeast(1)
        return Box(box.l - pad, box.t - pad, box.r + pad, box.b + pad)
            .clip(Box(0, 0, width, height))
    }
    val tight = crop(10)
    val wide = crop(17)
    return if (tight.valid() && wide.valid() && tight != wide) tight to wide else null
}

internal data class Evidence(val text: String, val scores: List<Float>)

/** PP-OCRv4 mobile recognition only; alphabet is the model's own ordered metadata. */
internal class LineVerifier(model: ByteArray, alphabet: List<String>) : AutoCloseable {
    private val labels = listOf("") + alphabet + " "
    private val known = alphabet.mapNotNull { it.singleOrNull() }.toHashSet()
    fun coversHan(value: String) = value.none { it.isHan() && it !in known }
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        require(labels.size == 6625)
        env.setTelemetry(false)
        session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            options.setMemoryPatternOptimization(false)
            options.setCPUArenaAllocator(false)
            env.createSession(model, options)
        }
    }

    override fun close() = session.close()

    fun infer(pixels: IntArray, width: Int): Evidence {
        require(width in 1..1440 && pixels.size == width * ROW_HEIGHT)
        val padded = maxOf(width, 320)
        val plane = padded * ROW_HEIGHT
        val floats = FloatArray(3 * plane)
        for (y in 0 until ROW_HEIGHT) for (x in 0 until width) {
            val rgb = pixels[y * width + x]
            val j = y * padded + x
            // NCHW, BGR scaled to [-1, 1], neutral right padding.
            floats[j] = (rgb and 255) / 127.5f - 1f
            floats[j + plane] = (rgb shr 8 and 255) / 127.5f - 1f
            floats[j + plane * 2] = (rgb shr 16 and 255) / 127.5f - 1f
        }
        val shape = longArrayOf(1, 3, ROW_HEIGHT.toLong(), padded.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(floats), shape).use { input ->
            session.run(mapOf(session.inputNames.single() to input)).use { out ->
                val tensor = out[0] as OnnxTensor
                check(tensor.info.shape.last() == labels.size.toLong())
                val data = tensor.floatBuffer
                val logits = FloatArray(labels.size)
                var previous = 0
                val text = StringBuilder()
                val scores = ArrayList<Float>()
                while (data.hasRemaining()) {
                    data.get(logits)
                    var best = 0
                    for (j in 1 until logits.size) if (logits[j] > logits[best]) best = j
                    // CTC repeats are collapsed before removing blank tokens.
                    if (best != 0 && best != previous) {
                        val symbol = labels[best]
                        text.append(symbol)
                        repeat(symbol.length) { scores.add(logits[best]) }
                    }
                    previous = best
                }
                return Evidence(text.toString(), scores)
            }
        }
    }
}

internal fun Char.isHan() = this in '\u3400'..'\u4dbf' || this in '\u4e00'..'\u9fff'

// Width variants are only alignment anchors. Never reformat existing punctuation.
internal fun Char.anchor(): Char = if (this in '\uff01'..'\uff5e') this - 0xfee0 else this

internal fun Char.quantity() = isDigit() || this in
    "零〇一二三四五六七八九十百千万萬亿億兆两兩壹贰貳叁參肆伍陆陸柒捌玖拾佰仟廿卅"

// Protect digits, financial numerals and their immediate units on *both*
// readings. Refuse the entire line rather than combining unrelated changes.
private fun List<Char>.measured(i: Int): Boolean =
    this[i].quantity() || getOrNull(i - 1)?.quantity() == true ||
        (getOrNull(i - 2)?.quantity() == true && this[i - 1].isHan())

private fun enumerationGap(text: String, l: Int, r: Int): Boolean {
    if (text[l].isHan() && text[r].isHan()) return true
    if (r == l + 1) return false // never split an identifier
    fun Char.word() = isLetterOrDigit() || this in "_.-/+"
    var start = l
    var end = r
    while (start > 0 && text[start - 1].word()) start--
    while (end < text.lastIndex && text[end + 1].word()) end++
    return l > start && r < end && text.substring(start, l + 1).all(Char::isLetter) &&
        text.substring(r, end + 1).all(Char::isLetter)
}

/**
 * Retain original spelling, spaces, punctuation, identifiers and digits. Only
 * suggest strongly supported Han substitutions, an interior enumeration mark,
 * an apparent scan-edge bar, or a missing decimal in a quantity with units.
 * Refuse ambiguous alignments, including versions and unsupported punctuation.
 */
internal fun propose(original: String, evidence: Evidence): String? {
    if (original.length !in 2..120 || evidence.text.length !in 2..160 ||
        evidence.scores.size != evidence.text.length) return null
    val a = original.indices.filterNot { original[it].isWhitespace() }
    val b = evidence.text.indices.filterNot { evidence.text[it].isWhitespace() }
    if (a.size < 2 || b.size < 2) return null
    val x = a.map { original[it].anchor() }
    val y = b.map { evidence.text[it].anchor() }
    if (x == y || b.any { evidence.scores[it] !in 0f..1f } ||
        b.map { evidence.scores[it] }.average() < .90) return null
    val edits = StringBuilder(original)
    var i = 0
    var j = 0
    var delta = 0
    var changes = 0
    var decimal = false
    while (i < x.size && j < y.size) {
        if (x[i] == y[j]) { i++; j++; continue }
        if (++changes > (x.size / 4).coerceIn(1, 4)) return null
        val score = evidence.scores[b[j]]
        if (score < .985f) return null
        val at = a[i] + delta
        when {
            x[i].isHan() && y[j].isHan() && !x.measured(i) && !y.measured(j) -> {
                edits.setCharAt(at, y[j])
                i++; j++
            }
            i == 0 && x[i] == '|' && y[j].isHan() && x.getOrNull(1) == y[j] &&
                x.size >= 6 && x.count { it == '|' } == 1 -> {
                edits.deleteCharAt(at)
                i++; delta--
            }
            y[j] == '、' && i > 0 && !x.measured(i) && !x.measured(i - 1) &&
                enumerationGap(original, a[i - 1], a[i]) &&
                y.getOrNull(j + 1) == x[i] -> {
                edits.insert(a[i - 1] + delta + 1, '、')
                j++; delta++
            }
            y[j] == '.' && score >= .995f && y.getOrNull(j + 1) == x[i] &&
                quantityGap(original, a[i]) -> {
                decimal = true
                edits.insert(at, '.')
                j++; delta++
            }
            else -> return null
        }
    }
    return edits.toString().takeIf { changes > 0 && (!decimal || changes == 1) && i == x.size && j == y.size }
}

private fun quantityGap(text: String, at: Int): Boolean {
    if (at == 0 || text[at - 1] !in '0'..'9' || text[at] !in '0'..'9') return false
    var start = at - 1
    while (start > 0 && text[start - 1] in '0'..'9') start--
    var end = at + 1
    while (end < text.length && text[end] in '0'..'9') end++
    return (start == 0 || text[start - 1].isWhitespace() || text[start - 1] in "：:¥￥") &&
        end < text.length && text[end] in "元万萬亿億折" && end - at <= 2
}
