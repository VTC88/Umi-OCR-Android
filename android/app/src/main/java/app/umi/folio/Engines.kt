package app.umi.folio

import android.content.Context
import android.graphics.*
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.zxing.*
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.roundToInt

/** The UI never depends on SDK result types or a downloadable model. */
interface OcrEngine {
    fun warm()
    fun read(image: Bitmap, latinOnly: Boolean): List<Line>
    fun readTile(image: Bitmap, latinOnly: Boolean, guard: Guard): List<Line> = read(image, latinOnly)
    fun endPage() {}
}

class BundledText(internal val context: Context? = null) : OcrEngine {
    private val zh: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val latin: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override fun warm() {
        val seed = Bitmap.createBitmap(80, 48, Bitmap.Config.ARGB_8888)
        try {
            seed.eraseColor(Color.WHITE)
            Canvas(seed).drawText("文", 14f, 34f, Paint().apply { textSize = 30f })
            read(seed, false)
        } finally { seed.recycle() }
    }

    override fun read(image: Bitmap, latinOnly: Boolean): List<Line> {
        try {
            // Worker is never interrupted. Cancellation is observed after SDK ownership ends.
            val client = if (latinOnly) latin else zh
            val response = Tasks.await(client.process(InputImage.fromBitmap(image, 0)))
            return response.textBlocks.flatMap { block ->
                block.lines.mapNotNull {
                    val b = it.boundingBox?.let(::Rect) ?: return@mapNotNull null
                    if (it.text.isBlank() || b.isEmpty) return@mapNotNull null
                    // SDK line and sub-line bounds can disagree. Keep the public
                    // text's full element/symbol extent before correcting clipped ink.
                    for (element in it.elements) {
                        element.boundingBox?.let { extent -> b.union(extent) }
                        element.symbols.forEach { symbol ->
                            symbol.boundingBox?.let { extent -> b.union(extent) }
                        }
                    }
                    val box = Box(b.left,b.top,b.right,b.bottom).clip(Box(0,0,image.width,image.height))
                    if (!box.valid()) return@mapNotNull null
                    Line(it.text.trim(),box)
                }
            }
        } catch (_: LinkageError) {
            throw InputProblem("设备无法加载离线模型，仍可使用二维码和记录")
        } catch (_: Exception) {
            throw InputProblem(if (latinOnly) "拉丁模型不可用，请检查设备兼容性"
                else "离线识别失败，可尝试仅识别拉丁文字")
        }
    }
}

fun readPage(
    engine: OcrEngine, source: Source, crop: Box, latin: Boolean, guard: Guard,
    // Used by local accuracy diagnostics to save the primary pass before
    // native inference. No listener, logging or extra files in production.
    primaryReady: ((Reading) -> Unit)? = null,
    progress: (Int, Int) -> Unit
): Reading = try {
    readStrips(engine, source, crop, latin, guard, primaryReady, progress)
} finally {
    engine.endPage()
}

private fun readStrips(
    engine: OcrEngine, source: Source, crop: Box, latin: Boolean, guard: Guard,
    primaryReady: ((Reading) -> Unit)?, progress: (Int, Int) -> Unit
): Reading {
    val seam = Seam()
    val screen = if (source.isPdf || source.full != crop) null else ScreenMargins(crop)
    val parts = strips(crop, tileBudget)
    var characters = 0
    parts.forEachIndexed { index, (bounds, sample) ->
        guard()
        progress(index + 1, parts.size)
        val tile = source.decode(bounds, sample)
        try {
            guard()
            if (screen != null && sample == 1) {
                screen.scan(bounds, tile.height) { x, pixels ->
                    tile.getPixels(pixels, 0, 1, x, 0, 1, tile.height)
                }
            }
            val input = engine.readTile(tile, latin, guard)
            guard()
            val limit = Box(0,0,tile.width,tile.height)
            val within = input.mapNotNull {
                val box = it.box.clip(limit)
                if (box.valid()) it.copy(box = box) else null
            }.sortedBy { it.box.t }
            val lines = within.mapIndexed { i, line ->
                if (i % 16 == 0) guard()
                val b = line.box
                var left = 0
                var right = tile.width
                // Only boxes near the same baseline can limit edge recovery.
                for (j in i-1 downTo 0) {
                    val n = within[j].box
                    if (b.t - n.t > maxOf(150,b.h*2)) break
                    if (n.b > b.t && n.r <= b.l) left = maxOf(left,(n.r+b.l)/2)
                    if (n.b > b.t && n.l >= b.r) right = minOf(right,(n.l+b.r)/2)
                }
                for (j in i+1 until within.size) {
                    val n = within[j].box
                    if (n.t >= b.b) break
                    if (n.r <= b.l) left = maxOf(left,(n.r+b.l)/2)
                    if (n.l >= b.r) right = minOf(right,(n.l+b.r)/2)
                }
                line.copy(box = recoverInkEdges(b,tile.width,tile.height,left,right,tile::getPixel))
            }
            fun x(n: Int) = bounds.l + (n.toDouble() * bounds.w / tile.width).roundToInt()
            fun y(n: Int) = bounds.t + (n.toDouble() * bounds.h / tile.height).roundToInt()
            seam.add(lines.mapNotNull { row ->
                characters += row.text.length
                if (characters > MAX_PAGE_TEXT || seam.lines.size > 15_000) {
                    throw InputProblem("此页文字过多，请分段识别")
                }
                val b = row.box
                val coord = Box(x(b.l), y(b.t), x(b.r), y(b.b)).clip(bounds)
                if (!coord.valid()) return@mapNotNull null
                Line(row.text, coord, (index > 0 && b.t <= 5) ||
                    (index < parts.lastIndex && b.b >= tile.height - 5))
            })
        } finally { tile.recycle() }
    }
    val reading = Reflow.build(seam.lines)
    val primary = reading.copy(conflicts = seam.conflicts.toList(), chrome = screen?.find(reading.lines).orEmpty())
    primaryReady?.invoke(primary)
    val context = (engine as? BundledText)?.context
    if (latin || context == null || primary.lines.isEmpty()) return primary
    return firstPass(context, source, crop, primary, guard)
}

object Qr {
    fun find(bitmap: Bitmap): String {
        val w = bitmap.width
        val h = bitmap.height
        val colors = IntArray(w * h)
        bitmap.getPixels(colors, 0, w, 0, 0, w, h)
        val source = RGBLuminanceSource(w, h, colors)
        for (plane in listOf(source, source.invert())) {
            for (converter in listOf(HybridBinarizer(plane), GlobalHistogramBinarizer(plane))) {
                try {
                    return QRCodeReader().decode(
                        BinaryBitmap(converter), mapOf(DecodeHintType.TRY_HARDER to true)
                    ).text
                } catch (_: ReaderException) { /* try another binarization */ }
            }
        }
        throw InputProblem("没有找到二维码，请换一张清楚的图片")
    }

    fun make(text: String): Bitmap {
        if (text.isBlank() || text.toByteArray().size > 2000) {
            throw InputProblem("请输入 1 至 2000 字节的内容")
        }
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 800, 800,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 4))
        val pixels = IntArray(m.width * m.height) {
            if (m[it % m.width, it / m.width]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
    }
}
