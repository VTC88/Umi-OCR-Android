package app.umi.folio

import java.nio.FloatBuffer
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class V6CoreTest {
    @Test fun alphabetAndGreedyCtcRespectBlankAndCodePoints() {
        val symbols = MutableList(18708) { "文" }.apply {
            this[0] = "0"
            this[1] = "."
            this[2] = "I"
            this[3] = "l"
            this[4] = "陳"
            this[5] = "𠮷"
            this[6] = "7"
            this[lastIndex] = "萬"
        }
        val labels = V6Core.alphabet(symbols.joinToString("\n"))
        assertEquals(18710, labels.size)
        val ids = intArrayOf(0, 7, 7, 2, 1, 0, 1, 18708, 18709, 3, 4, 5, 6, 6)
        val data = FloatArray(labels.size * ids.size)
        for ((i, id) in ids.withIndex()) data[i * labels.size + id] = .9f
        val read = V6Core.decode(FloatBuffer.wrap(data), labels)
        assertEquals("7.00萬 Il陳𠮷", read.text)
        assertEquals(.90f, read.mean, .0001f)
    }

    @Test fun invalidDimensionsFailClosed() {
        assertThrows(IllegalArgumentException::class.java) { V6Core.alphabet("wrong") }
        assertThrows(IllegalArgumentException::class.java) {
            V6Core.decode(FloatBuffer.allocate(19), listOf("", "文"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            detect(Grid.forTile(32, 32), FloatBuffer.allocate(1)) {}
        }
    }

    @Test fun normalizationIsBgrAndPaddingIsNeutral() {
        val pixels = Pixels(intArrayOf(0xffff0000.toInt(), 0), 2, 1)
        val det = pixels.detectorInput(Grid(2, 1, 2, 1))
        assertArrayEquals(floatArrayOf(-1f, 1f, -1f, 1f, 1f, 1f),
            FloatArray(6).also { det.get(it) }, .0001f)
        val rect = Quad(Vertex(0.0, 0.0), Vertex(1.0, 0.0), Vertex(1.0, 1.0), Vertex(0.0, 1.0))
        val rec = pixels.readerInput(rect)
        assertEquals(3 * 48 * 320, rec.capacity())
        assertEquals(-1f, rec[0], .0001f)
        assertEquals(1f, rec[48 * 320 * 2], .0001f)
        for (i in 0..2) for (y in 0 until 48)
            assertEquals(0f, rec[i * 48 * 320 + y * 320 + 48], .0001f)
    }

    @Test fun gridCapsVeryTallAndWideTilesWithoutZeroDimensions() {
        for ((w, h) in listOf(8 to 1600, 2600 to 8, 1200 to 3000, 920 to 2048, 2600 to 1384, 8 to 8)) {
            val grid = Grid.forTile(w, h)
            assertTrue(grid.count in 1..1_900_000)
            assertEquals(0, grid.cols % 32)
            assertEquals(0, grid.rows % 32)
        }
    }

    @Test fun connectedComponentsPreserveBorderAndRejectWeakNoise() {
        val grid = Grid(320, 160, 160, 80)
        val data = FloatArray(grid.count)
        fun block(l: Int, t: Int, w: Int, h: Int, value: Float) {
            for (x in l until l+w) for (y in t until t+h) data[y*grid.cols+x] = value
        }
        block(0, 5, 30, 13, .96f)
        block(130, 5, 30, 13, .98f)
        block(60, 53, 48, 15, .4f)
        val rows = detect(grid, FloatBuffer.wrap(data)) {}.sortedBy { it.a.x }
        assertEquals(2, rows.size)
        assertEquals(0, rows.first().bounds().l)
        assertEquals(320, rows.last().bounds().r)
        assertTrue(rows.first().bounds().includes(4f, 20f))
        assertTrue(rows.last().bounds().includes(315f, 20f))
    }

    @Test fun rotatedAndVerticalRowsKeepOriginalCoordinates() {
        val grid = Grid(192, 160, 192, 160)
        val data = FloatArray(grid.count)
        for (x in 22 until 145) for (y in 32..45) data[(y+x/5)*192+x] = 1f
        for (x in 156 until 170) for (y in 83 until 145) data[y*192+x] = 1f
        val rects = detect(grid, FloatBuffer.wrap(data)) {}
        assertEquals(2, rects.size)
        val sloped = rects.first()
        assertTrue(sloped.b.y - sloped.a.y > 15)
        assertTrue(sloped.bounds().includes(115f, 61f))
        val y = rects.last()
        assertTrue(y.h > y.w)
        assertTrue(y.horizontal().w > y.horizontal().h)
        assertEquals(y.bounds(), y.horizontal().bounds())
    }

    @Test fun emptyOrCancelledTileNeverFabricatesAReading() {
        val grid = Grid(320, 160, 160, 80)
        val zeros = FloatBuffer.allocate(grid.count)
        assertTrue(detect(grid, zeros) {}.isEmpty())
        assertThrows(CancellationException::class.java) {
            detect(grid, zeros) { throw CancellationException() }
        }
    }
}
