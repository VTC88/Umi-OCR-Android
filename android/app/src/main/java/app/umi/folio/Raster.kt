package app.umi.folio

import android.content.ContentResolver
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.math.ceil
import kotlin.math.min

class InputProblem(val reason: String) : IOException(reason)
typealias Guard = () -> Unit
// Keep headroom for ML Kit, native PDF resources, two upright conversion buffers
// and one incoming preview replacing the current one on small Android heaps.
val lowHeap get() = Runtime.getRuntime().maxMemory() < 192L * 1024 * 1024
val tileBudget get() = if (lowHeap) 1_600_000 else TILE_PIXELS
val previewBudget get() = if (lowHeap) 780_000 else PREVIEW_PIXELS
const val MAX_ITEMS = 100
const val MAX_PAGES = 300
const val MAX_BYTES = 192L * 1024 * 1024
const val MAX_PAGE_TEXT = 350_000
const val MAX_SESSION_TEXT = 2_000_000

class Incoming(private val resolver: ContentResolver, private val dir: File) {
    private var total = 0L

    fun copy(uri: Uri, guard: Guard): File {
        if (uri.scheme != "content") throw InputProblem("请选择本机图片或 PDF")
        dir.mkdirs()
        val f = File.createTempFile("folio-", ".source", dir)
        try {
            val stream = resolver.openInputStream(uri) ?: throw InputProblem("请重新授权文件")
            stream.use { source ->
                f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        guard()
                        val n = source.read(buf)
                        if (n < 0) break
                        total += n
                        if (n == 0 || total > MAX_BYTES) throw InputProblem("整批不能超过 192 MB")
                        out.write(buf, 0, n)
                    }
                }
            }
            if (f.length() == 0L) throw InputProblem("文件为空")
            return f
        } catch (e: Exception) {
            f.delete()
            throw e
        }
    }
}

private inline fun <T> File.pdf(run: (PdfRenderer) -> T): T {
    val descriptor = ParcelFileDescriptor.open(this, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = try {
        PdfRenderer(descriptor)
    } catch (e: Exception) {
        descriptor.close()
        throw InputProblem("PDF 已加密或损坏，请换用可打开的文件")
    }
    return renderer.use(run)
}

/** Parsing scans only dimensions and headers, never a full-size decoded bitmap. */
class Source private constructor(
    val file: File,
    val orientation: Orientation,
    private val pdfPage: PdfPage?
) {
    /** Images cannot carry a PDF page index. A PDF cannot be built with a sentinel. */
    constructor(file: File, orientation: Orientation) : this(file, orientation, null)

    private data class PdfPage(val index: Int, val scale: Float)

    val full get() = orientation.paper
    val isPdf get() = pdfPage != null

    companion object {
        fun pages(file: File): Int {
            val head = ByteArray(5)
            file.inputStream().use { it.read(head) }
            if (!head.contentEquals("%PDF-".toByteArray())) return 1
            return file.pdf {
                if (it.pageCount !in 1..MAX_PAGES) throw InputProblem("PDF 需为 1 至 300 页")
                it.pageCount
            }
        }

        fun open(file: File, i: Int): Source {
            val head = ByteArray(5)
            file.inputStream().use { it.read(head) }
            if (head.contentEquals("%PDF-".toByteArray())) {
                return file.pdf { doc ->
                    if (i < 0 || i >= doc.pageCount) throw InputProblem("找不到所选的 PDF 页")
                    doc.openPage(i).use { p ->
                        requireSize(p.width, p.height)
                        val s = min(200f / 72, 2304f / p.width)
                        val w = ceil(p.width * s).toInt()
                        val h = ceil(p.height * s).toInt()
                        requireSize(w, h)
                        Source(file, Orientation(w, h, 1), PdfPage(i, s))
                    }
                }
            }
            val o = BitmapFactory.Options().also { it.inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            requireSize(o.outWidth, o.outHeight)
            val tag = try {
                ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
            } catch (_: IOException) { 1 }
            return Source(file, Orientation(o.outWidth, o.outHeight, tag))
        }

        private fun requireSize(w: Int, h: Int) {
            if (min(w, h) < 8) throw InputProblem("图片太小、已损坏或格式不支持")
            if (w > 150_000 || h > 150_000 || w.toLong() * h > 220_000_000L ||
                w.toLong() > h * 10L || h.toLong() > w * 200L
            ) throw InputProblem("尺寸超出安全范围，请分张导入")
        }
    }

    /** One stripe per call. The returned image belongs exclusively to the caller. */
    fun decode(region: Box, sample: Int): Bitmap {
        require(region.valid() && region.clip(full) == region && sample > 0)
        val w = (region.w + sample - 1) / sample
        val h = (region.h + sample - 1) / sample
        require(w.toLong() * h <= TILE_PIXELS)
        val page = pdfPage ?: return image(region, sample)
        return file.pdf { renderer ->
            if (page.index < 0 || page.index >= renderer.pageCount) {
                throw InputProblem("找不到所选的 PDF 页")
            }
            renderer.openPage(page.index).use { p ->
                val dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    dst.eraseColor(Color.WHITE)
                    val mx = Matrix().apply {
                        setScale(page.scale / sample, page.scale / sample)
                        postTranslate(-region.l.toFloat() / sample, -region.t.toFloat() / sample)
                    }
                    p.render(dst, null, mx, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    dst
                } catch (e: Throwable) {
                    dst.recycle()
                    throw e
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun image(region: Box, sample: Int): Bitmap {
        val raw = orientation.raw(region)
        val decoder = BitmapRegionDecoder.newInstance(file.path, false)
            ?: throw InputProblem("不能安全分区解码，请改用 PNG 或 JPEG")
        val original = try {
            decoder.decodeRegion(Rect(raw.l, raw.t, raw.r, raw.b), BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: throw InputProblem("分区读取失败，请更换图片")
        } finally { decoder.recycle() }
        if (original.width.toLong() * original.height > TILE_PIXELS) {
            original.recycle()
            throw InputProblem("设备不支持按需缩放此图")
        }
        val tag = orientation.tag
        if (tag !in 2..8 && !original.hasAlpha()) return original
        val swap = tag in 5..8
        val dw = if (swap) original.height else original.width
        val dh = if (swap) original.width else original.height
        return try {
            val out = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.WHITE)
            canvas.translate(dw * .5f, dh * .5f)
            when (tag) {
                2 -> canvas.scale(-1f, 1f)
                3 -> canvas.rotate(180f)
                4 -> canvas.scale(1f, -1f)
                5 -> { canvas.rotate(90f); canvas.scale(1f, -1f) }
                6 -> canvas.rotate(90f)
                7 -> { canvas.rotate(90f); canvas.scale(-1f, 1f) }
                8 -> canvas.rotate(-90f)
            }
            canvas.drawBitmap(original, -original.width * .5f, -original.height * .5f, null)
            out
        } finally { original.recycle() }
    }
}

fun Throwable.explanation(): String = when (this) {
    is OutOfMemoryError -> "内存不足，请先裁剪或减少页数"
    is SecurityException -> "文件授权失效，请重新选择"
    is InputProblem -> reason
    is CancellationException -> "已取消"
    else -> "读取失败，请检查文件格式或存储空间"
}
