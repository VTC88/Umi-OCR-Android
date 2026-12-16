package app.umi.folio

import android.content.Context
import android.graphics.Bitmap
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException

internal const val MODEL_NOTE = "中英混排由 PP-OCRv6 离线识别，不自动改字。「精校」使用独立的 v4 模型，仅在你确认后修改。仅拉丁文字使用另一款随包安装的模型。"

internal fun installedEngine(context: Context): OcrEngine = V6Engine(context.applicationContext)

/** Called only on the serial document worker. Never start the old mixed
 * model, even when loading the new one fails. Latin is an explicit action. */
internal class V6Engine(private val context: Context) : OcrEngine {
    private val latin by lazy { BundledText(context) }
    private var active: V6Core? = null
    override fun warm() = Unit
    override fun endPage() {
        val page = active
        active = null
        page?.close()
    }

    private fun map(name: String) = context.assets.openFd("ocr/$name").use { asset ->
        FileInputStream(asset.fileDescriptor).channel.use {
            it.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
        }
    }

    override fun read(image: Bitmap, latinOnly: Boolean): List<Line> = try {
        readTile(image, latinOnly) {}
    } finally { endPage() }

    override fun readTile(image: Bitmap, latinOnly: Boolean, guard: Guard): List<Line> {
        if (latinOnly) return latin.read(image, true)
        try {
            guard()
            val engine = active ?: V6Core(::map, context.assets.open("ocr/labels-v6.utf8")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }).also { active = it }
            guard()
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            return engine.run(pixels, image.width, image.height, guard)
        } catch (e: CancellationException) {
            throw e
        } catch (_: DenseTile) {
            throw InputProblem("本页文字区域过多，请裁剪后分段识别")
        } catch (_: LinkageError) {
            throw InputProblem("设备无法加载 V6，可尝试仅识别拉丁文字")
        } catch (_: Exception) {
            throw InputProblem("V6 离线识别失败，请重试或换一张图片")
        }
    }
}
