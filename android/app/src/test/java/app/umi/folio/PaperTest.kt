package app.umi.folio

import org.junit.Assert.*
import org.junit.Test

class PaperTest {
    private fun line(s: String, t: Int, l: Int = 10, r: Int = 190, clipped: Boolean = false) =
        Line(s, Box(l, t, r, t + 20), clipped)

    @Test fun longScreenshotsStayNativeAndBounded() {
        val box = Box(0, 90, 1080, 30_000)
        val pieces = strips(box)
        assertTrue(pieces.size > 10)
        assertEquals(box.t, pieces.first().edge.t)
        assertEquals(box.b, pieces.last().edge.b)
        assertTrue(pieces.all { it.sample == 1 })
        pieces.zipWithNext().forEach { (a, b) -> assertEquals(600, a.edge.b - b.edge.t) }
        for (c in listOf(box, Box(25,40,4430,8120), Box(0,0,65000,10000))) {
            for ((region, sample) in strips(c)) {
                val pixels = ((region.w+sample-1)/sample).toLong() * ((region.h+sample-1)/sample)
                assertTrue(pixels <= TILE_PIXELS)
            }
            val s = sampling(c,3100,PREVIEW_PIXELS)
            assertTrue(maxOf(c.w,c.h) <= 3100*s)
        }
    }

    @Test fun exifInverseMatchesManuallyMarkedCorners() {
        val marks = listOf(
            Box(1,0,3,1), Box(4,0,6,1), Box(4,4,6,5), Box(1,4,3,5),
            Box(0,1,1,3), Box(0,2,1,4), Box(6,2,7,4), Box(6,1,7,3)
        )
        marks.forEachIndexed { i, expected ->
            assertEquals("EXIF " + (i+1), expected, Orientation(7,5,i+1).raw(Box(1,0,3,1)))
        }
    }

    @Test fun hitTestingWithCropZoomAndGutter() {
        val crop = Box(10,70,810,600)
        val v = Viewport(2f, -35f,-85f)
        fun hits(px: Float) = listOf(Box(0,120,100,170),Box(180,120,330,170))
            .map { it.includes(v.sourceX(px,1.5f,crop), v.sourceY(20f,1.5f,crop)) }
        assertEquals(listOf(true,false), hits(30f))
        assertEquals(listOf(false,false), hits(160f))
        assertEquals(listOf(false,true), hits(290f))
    }

    @Test fun seamPrefersCompleteCorrectLineWithoutDroppingNeighbors() {
        val seam = Seam()
        seam.add(listOf(line("前文",40),line("同一句",68),
            Line("有错半", Box(11,92,120,104),true)))
        seam.add(listOf(line("同一句",69),line("同一句",68,220,390),
            line("完整的一行",90),line("同一句",116)))
        assertEquals(listOf("前文","同一句","完整的一行","同一句","同一句"),seam.lines.map { it.text })
        seam.add(listOf(line("唯一一侧",170)))
        assertEquals("唯一一侧",seam.lines.last().text)
    }

    @Test fun disputedClippedLinesAreReviewable() {
        val seam = Seam()
        seam.add(listOf(line("不完整甲",88,clipped = true)))
        seam.add(listOf(line("不完整乙",81,clipped = true)))
        assertTrue(seam.ambiguous)
        val (a,b) = seam.conflicts.single()
        assertEquals("不完整甲",a.text)
        assertEquals("不完整乙",b.text)
        assertEquals(88,a.box.t)
        assertEquals(81,b.box.t)
        assertTrue(seam.lines.single().clipped)
    }

    @Test fun documentOrderSelectionAndPunctuation() {
        val r = Reflow.build(listOf(line("好。",27),line("你",0),line("1. Item",54),
            line("continues",81),line("2. next",108)))
        assertEquals("你好。\n\n1. Item continues\n\n2. next", r.smart)
        assertEquals("你\n好。\n1. Item\ncontinues\n2. next", r.raw)
        assertEquals("你\n\ncontinues",r.text(linkedSetOf(3,0),true))
        assertEquals("multi-lingual, yes", Reflow.build(listOf(
            line("multi-",0), line("lingual",25),line(", yes",50))).smart)
    }

    @Test fun titleDoesNotCollapseARealGutter() {
        val r = Reflow.build(listOf(line("标题",0,10,510),
            line("A",32),line("B",58),line("C",32,300,510),line("D",58,300,510)))
        assertEquals("标题\nA\nB\nC\nD", r.raw)
        assertEquals("标题\n\nA B\n\nC D",r.smart)
    }

    @Test fun manuscriptSlicesBoundRenderSizeWithoutLosingText() {
        val draft = (1..160).joinToString("\n") { "第 $it 行  ·  本机校对" }
        val parts = readingSlices(draft)
        assertTrue(parts.size >= 10)
        assertTrue(parts.all { it.count { c -> c == '\n' } <= 16 })
        assertEquals(draft,parts.joinToString(""))
        val longLine = "x".repeat(1299) + "𠮷" + "z".repeat(2500)
        val slices = readingSlices(longLine)
        assertEquals(longLine,slices.joinToString(""))
        assertTrue(slices.all { it.length <= 1300 && !it.last().isHighSurrogate() })
    }

    @Test fun firstAndLastGlyphGeometryRecoverButFarInkDoesNot() {
        val b = Box(40,20,100,60)
        for ((paper,ink) in listOf(0xffffff to 0x102f30,0x101d1d to 0xeef5ef)) {
            fun color(x: Int, y: Int): Int =
                if (y in 24..55 && (x in 18..35 || x in 38..101 || x in 120..128)) ink else paper
            val actual = recoverInkEdges(b,160,90,pixel = ::color)
            assertEquals(Box(18,20,102,60),actual)
            assertTrue(actual.includes(22f,35f))
            assertFalse(actual.includes(11f,35f))
            val protected = recoverInkEdges(b,160,90,27,99,pixel = ::color)
            assertEquals(Box(27,20,100,60),protected)
        }
    }

}
