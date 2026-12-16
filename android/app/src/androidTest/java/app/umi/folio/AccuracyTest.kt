package app.umi.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.text.Normalizer

/**
 * Runs actual bundled models, never a stub. The first column of the report
 * is untouched ML Kit; the next is the actual first pass via the application
 * entry point; the last is hypothetical manual approval of every suggestion.
 * No user documents in CI.
 */
class AccuracyTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = BundledText(app)
    private fun normalize(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)
        .filterNot(Char::isWhitespace)

    private fun errors(target: String, observed: String): Int {
        val a = normalize(target)
        val b = normalize(observed)
        var prior = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val current = IntArray(prior.size)
            current[0] = i + 1
            for (j in b.indices) current[j+1] = minOf(
                prior[j + 1] + 1, current[j] + 1, prior[j] + if (a[i] == b[j]) 0 else 1
            )
            prior = current
        }
        return prior.last()
    }

    private fun compare(
        f: File, rawOnly: Boolean = false, rowOnly: Int? = null, firstOnly: Boolean = false,
        privateCheckpoint: ((JSONObject) -> Unit)? = null
    ): JSONObject {
        val source = Source.open(f, 0)
        val start = SystemClock.elapsedRealtime()
        var raw: JSONObject? = null
        var primaryMs = 0L
        val r = readPage(if (rawOnly) BundledText() else engine, source, source.full, false, {},
            primaryReady = { primary ->
                primaryMs = SystemClock.elapsedRealtime() - start
                raw = privateCheckpoint?.let { save ->
                    report(source, primary, primaryMs, primary.raw, null, null,
                        reportPhase = "raw-complete").also(save)
                }
            }) { _, _ -> }
        val middle = SystemClock.elapsedRealtime()
        val before = r.raw
        if (rawOnly) return checkNotNull(raw)
        if (firstOnly) return report(source, r, middle - start, before, null, null,
            reportPhase = "first-pass-complete", primaryMs = primaryMs)
        val aligned = r.aligned
        if (rowOnly != null) check(rowOnly in r.lines.indices) { "Row index outside the observed page" }
        val skip = if (rowOnly == null) emptySet() else r.lines.indices.toSet() - rowOnly
        val candidates = proofread(app, source, source.full, r.copy(chrome = skip), {}) { _, _ -> }
        val end = SystemClock.elapsedRealtime()
        check(before == r.raw && aligned == r.aligned)
        check(candidates.keys.all { it in r.lines.indices })
        val revised = r.copy(lines = r.lines.mapIndexed { i, line ->
            val text = candidates[i] ?: return@mapIndexed line
            // No shifted line number or digit/ASCII identifier substitutions.
            fun token(s: String) = s.filter { it.isDigit() || it in 'A'..'Z' || it in 'a'..'z' }
            check(token(line.text) == token(text))
            line.copy(text = text)
        })
        return report(source, r, middle - start, before, end - middle, candidates, revised,
            reportPhase = if (privateCheckpoint == null) null
            else if (rowOnly == null) "full-review-complete" else "single-row-review-complete",
            rowOnly = rowOnly, primaryMs = primaryMs)
    }

    private fun report(
        source: Source, r: Reading, ocrMs: Long, before: String,
        reviewMs: Long?, candidates: Map<Int, String>?, revised: Reading? = null,
        reportPhase: String? = null, rowOnly: Int? = null, primaryMs: Long = ocrMs
    ): JSONObject = JSONObject().apply {
        put("width", source.full.w)
        put("height", source.full.h)
        put("ocrMs", ocrMs)
        if (reviewMs != null) put("reviewMs", reviewMs)
        put("raw", before)
        put("primaryMs", primaryMs)
        put("fusionMs", ocrMs - primaryMs)
        put("refinedCount", r.refinedCount)
        put("aligned", r.aligned)
        put("smartBody", r.body(true))
        put("body", r.body(false))
        if (revised != null) {
            put("allSuggestionsApplied", revised.aligned)
            put("suggestedBody", revised.body(false))
        }
        if (reportPhase != null) put("phase", reportPhase)
        if (rowOnly != null) put("rowOnly", rowOnly)
        put("rows", JSONArray().apply {
            r.lines.forEachIndexed { i, line ->
                put(JSONObject().apply {
                    put("index", i)
                    put("box", line.box.toString())
                    put("original", line.originalText)
                    put("fused", line.text)
                    put("chrome", i in r.chrome)
                    if (reportPhase != null) put("clipped", line.clipped)
                    candidates?.get(i)?.let { put("candidate", it) }
                })
            }
        })
    }

    private fun AtomicFile.writeJson(json: JSONObject) {
        val output = startWrite()
        try {
            output.write(json.toString(2).toByteArray(Charsets.UTF_8))
            finishWrite(output)
        } catch (e: Exception) {
            failWrite(output)
            throw e
        }
    }

    private data class Fixture(val id: String, val size: Int, val text: List<String>)
    private val suite = listOf(
        Fixture("book", 50, listOf("海边书店的夏日来信", "把没来得及寄出的明信片，", "夹进第二章的最后一页。")),
        Fixture("receipt", 36, listOf("取件人 李小青", "订单号 NX-9072", "实付 38.50 元", "明日 16:20 前取件")),
        Fixture("night", 40, listOf("晚安，明天见。", "請核對地址與電話", "第六站 Central Station")),
        Fixture("compact", 23, listOf("交货日期 2026-09-18", "请及时核对收货信息", "型号 ZX-938 版本 v2.8.0")),
        Fixture("scan", 33, listOf("城市图书馆", "请将借阅的图书放回原处。", "开放时间 09:30 至 18:00"))
    )

    @Test fun compareBothModels() {
        // Explicit adb-only private experiment. Fixed path, not taken from a URI,
        // never discovered automatically. No input or result in the CI proof tree.
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("accuracyLocal") == "true") {
            val rawOnlyArg = args.getString("accuracyRawOnly")
            require(rawOnlyArg == null || rawOnlyArg in setOf("true","false"))
            val rawOnly = rawOnlyArg == "true"
            val firstArg = args.getString("accuracyFirstOnly")
            require(firstArg == null || firstArg in setOf("true","false"))
            val firstOnly = firstArg == "true"
            require(!firstOnly || !rawOnly)
            val rowOnly = args.getString("accuracyReviewRow")?.let {
                require(!rawOnly && !firstOnly && Regex("""\d{1,5}""").matches(it))
                it.toInt()
            }
            val dir = File(app.cacheDir, "accuracy-private")
            val out = AtomicFile(File(dir, "result.json"))
            val checkpoint = AtomicFile(File(dir, "raw.json"))
            out.delete()
            checkpoint.delete()
            val image = File(dir, "input.jpg")
            try {
                val result = compare(image, rawOnly, rowOnly, firstOnly) { snapshot ->
                    check(snapshot.getString("raw").isNotBlank())
                    checkpoint.writeJson(snapshot)
                }
                check(result.getString("raw").isNotBlank())
                out.writeJson(result)
            } finally { image.delete() }
            return
        }
        val dir = File(app.cacheDir,"proof").apply { mkdirs() }
        val report = File(dir,"accuracy.jsonl")
        report.writeText("")
        var original = 0
        var proposed = 0
        var total = 0
        engine.warm()
        for (sample in suite) {
            val file = File.createTempFile("synthetic-", ".source", app.cacheDir)
            val bmp = Bitmap.createBitmap(960, 590, Bitmap.Config.ARGB_8888)
            try {
                val dark = sample.id == "night"
                val scan = sample.id == "scan"
                val canvas = Canvas(bmp)
                canvas.drawColor(if (dark) Color.rgb(19,32,42) else Color.rgb(250,250,248))
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = sample.size.toFloat()
                    color = if (dark) Color.WHITE else if (scan) Color.GRAY else Color.rgb(25,42,45)
                    if (sample.id == "receipt") typeface = Typeface.DEFAULT_BOLD
                }
                sample.text.forEachIndexed { i, line ->
                    assertTrue(p.measureText(line) < 860)
                    canvas.drawText(line, 54f, 110f + i * 105f, p)
                }
                file.outputStream().use {
                    assertTrue(bmp.compress(if (scan) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG,
                        if (scan) 70 else 100, it))
                }
                bmp.recycle()
                val result = compare(file)
                val target = sample.text.joinToString("\n")
                val raw = result.getString("raw")
                val reviewed = result.getString("allSuggestionsApplied")
                val before = errors(target, raw)
                val actual = errors(target, result.getString("aligned"))
                val after = errors(target, reviewed)
                val length = normalize(target).length
                result.put("id", sample.id).put("expected", target)
                    .put("characters", length).put("beforeErrors", before).put("firstPassErrors", actual).put("afterErrors", after)
                report.appendText(result.toString() + "\n")
                assertTrue(sample.id, raw.isNotBlank())
                assertEquals("synthetic document was filtered", raw, result.getString("body"))
                assertEquals("synthetic first pass was filtered", result.getString("aligned"), result.getString("body"))
                assertTrue("worse first pass: " + sample.id, actual <= before)
                assertTrue("worse suggestions: " + sample.id, after <= before)
                original += before
                proposed += after
                total += length
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
                file.delete()
            }
        }
        assertTrue("Too many errors: " + proposed + "/" + total, proposed * 10 < total)
        assertTrue(proposed <= original)
    }
}
