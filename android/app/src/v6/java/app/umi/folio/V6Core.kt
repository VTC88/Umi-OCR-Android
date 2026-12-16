package app.umi.folio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*

/** Android and the portable replay use this exact inference path. */
internal class V6Core(
    private val weights: (String) -> ByteBuffer,
    dictionary: String
) : AutoCloseable {
    private val labels = alphabet(dictionary)
    private val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val detector = open("PP-OCRv6_det_tiny.onnx", false)
    private var reader: OrtSession? = null

    private fun open(name: String, recognition: Boolean): OrtSession {
        val model = weights(name)
        val session = OrtSession.SessionOptions().use {
            it.setIntraOpNumThreads(2)
            it.setInterOpNumThreads(1)
            it.setMemoryPatternOptimization(false)
            it.setCPUArenaAllocator(false)
            it.addConfigEntry("session.intra_op.allow_spinning", "0")
            env.createSession(model, it)
        }
        try {
            val input = (session.inputInfo.values.single().info as TensorInfo).shape
            val output = (session.outputInfo.values.single().info as TensorInfo).shape
            require(input.size == 4 && input[1] == 3L)
            if (recognition) {
                require(input[2] == 48L && output.size == 3 && output.last() == labels.size.toLong())
            } else require(output.size == 4 && output[1] == 1L)
            return session
        } catch (e: Throwable) {
            session.close()
            throw e
        }
    }

    override fun close() {
        try { reader?.close() } finally { detector.close() }
    }

    private fun infer(session: OrtSession, data: FloatBuffer, w: Int, h: Int): FloatBuffer {
        val shape = longArrayOf(1, 3, h.toLong(), w.toLong())
        return OnnxTensor.createTensor(env, data, shape).use { input ->
            session.run(mapOf(session.inputNames.single() to input)).use { result ->
                val tensor = result[0] as OnnxTensor
                val dims = tensor.info.shape
                if (session === detector) require(dims.contentEquals(longArrayOf(1, 1, h.toLong(), w.toLong())))
                else require(dims.size == 3 && dims[0] == 1L && dims.last() == labels.size.toLong())
                // ORT getFloatBuffer() copies. No native output escapes use{}.
                tensor.floatBuffer
            }
        }
    }

    private fun boxes(image: Pixels, guard: () -> Unit): List<Quad> {
        val grid = Grid.forTile(image.width, image.height)
        val data = image.detectorInput(grid)
        guard()
        val scores = infer(detector, data, grid.cols, grid.rows)
        guard()
        return detect(grid, scores, guard)
    }

    fun run(argb: IntArray, width: Int, height: Int, guard: () -> Unit): List<Line> {
        val image = Pixels(argb, width, height)
        val regions = boxes(image, guard)
        if (regions.isEmpty()) return emptyList()
        guard()
        val session = reader ?: open("PP-OCRv6_rec_small.onnx", true).also { reader = it }
        return regions.mapNotNull { region ->
            guard()
            val strip = image.readerInput(region.horizontal())
            val scores = infer(session, strip, strip.capacity() / (48 * 3), 48)
            guard()
            val result = decode(scores, labels)
            if (result.text.isBlank() || result.mean < .5f) null
            else Line(result.text, region.bounds())
        }.sortedWith(compareBy({ it.box.t }, { it.box.l }))
    }

    companion object {
        fun alphabet(metadata: String): List<String> {
            val symbols = metadata.split('\n')
            require(symbols.size == 18_708 && symbols.none { it.isEmpty() })
            return listOf("") + symbols + " "
        }

        data class Readout(val text: String, val mean: Float)

        /** Blank 0; collapse runs BEFORE removing blanks. Never case fold,
         * replace digits, guess punctuation or remap traditional characters. */
        fun decode(scores: FloatBuffer, labels: List<String>): Readout {
            require(scores.hasRemaining() && scores.remaining() % labels.size == 0)
            val step = FloatArray(labels.size)
            var previous = 0
            var count = 0
            var confidence = 0f
            val result = StringBuilder()
            while (scores.hasRemaining()) {
                scores.get(step)
                var best = 0
                for (j in 1 until step.size) if (step[j] > step[best]) best = j
                if (best != 0 && best != previous) {
                    result.append(labels[best])
                    confidence += step[best]
                    count++
                }
                previous = best
            }
            return Readout(result.toString(), confidence / max(1, count))
        }
    }
}

/** Half-pixel bilinear resampling on original upright pixels. ARGB is
 * composited on white in-place before producing BGR NCHW [-1, 1]. */
internal class Pixels(private val pixels: IntArray, val width: Int, val height: Int) {
    init {
        require(width.toLong() * height == pixels.size.toLong())
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = p ushr 24
            if (a == 255) continue
            fun onWhite(c: Int) = (c * a + 127) / 255 + 255 - a
            pixels[i] = (onWhite(p ushr 16 and 255) shl 16) or
                (onWhite(p ushr 8 and 255) shl 8) or onWhite(p and 255)
        }
    }

    private fun sample(data: FloatBuffer, plane: Int, i: Int, x: Double, y: Double) {
        val u = x.coerceIn(0.0, width - 1.0)
        val v = y.coerceIn(0.0, height - 1.0)
        val l = u.toInt()
        val t = v.toInt()
        val r = min(l + 1, width - 1)
        val b = min(t + 1, height - 1)
        val p = pixels[t * width + l]
        val q = pixels[t * width + r]
        val s = pixels[b * width + l]
        val z = pixels[b * width + r]
        val dx = (u - l).toFloat()
        val dy = (v - t).toFloat()
        for (channel in 0..2) {
            val shift = channel * 8
            val above = (p ushr shift and 255) * (1f - dx) + (q ushr shift and 255) * dx
            val below = (s ushr shift and 255) * (1f - dx) + (z ushr shift and 255) * dx
            val value = (above * (1f - dy) + below * dy).roundToInt()
            data.put(i + plane * channel, value / 127.5f - 1f)
        }
    }

    private fun buffer(plane: Int) = ByteBuffer.allocateDirect(plane * 3 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun detectorInput(grid: Grid): FloatBuffer {
        val data = buffer(grid.count)
        val dx = width.toDouble() / grid.cols
        val dy = height.toDouble() / grid.rows
        for (y in 0 until grid.rows) for (x in 0 until grid.cols) {
            sample(data, grid.count, y * grid.cols + x, (x + .5) * dx - .5, (y + .5) * dy - .5)
        }
        return data
    }

    fun readerInput(q: Quad): FloatBuffer {
        val ratio = q.w.toDouble() / q.h
        val padded = (48 * ratio).toInt().coerceIn(320, 1440)
        val w = min(ceil(48 * ratio).toInt(), padded).coerceAtLeast(1)
        val data = buffer(padded * 48)
        for (y in 0 until 48) {
            val t = ((y + .5) / 48 - .5 / q.h).coerceIn(0.0, 1.0)
            val l = q.a.x + (q.d.x - q.a.x) * t
            val r = q.b.x + (q.c.x - q.b.x) * t
            val u = q.a.y + (q.d.y - q.a.y) * t
            val v = q.b.y + (q.c.y - q.b.y) * t
            for (x in 0 until w) {
                val s = ((x + .5) / w - .5 / q.w).coerceIn(0.0, 1.0)
                sample(data, padded * 48, y * padded + x, l + (r - l) * s, u + (v - u) * s)
            }
        }
        return data
    }
}

