package app.umi.folio

import org.junit.Assert.*
import org.junit.Test

class ReaderScopeTest {
    private fun sample() = Leaf(1L).apply {
        val b = Box(0, 0, 80, 15)
        reading = Reading(listOf(
            Line("关注", b),
            Line("小店开门了。", b, primary = "小店开们了。"),
            Line("Books", b)
        ), setOf(0, 1, 2), chrome = setOf(0))
    }

    @Test fun switchBetweenRawAndFusedWithoutChangingTheWorkingCopy() {
        val p = sample()
        assertEquals("小店开门了。\n\nBooks", displayText(p))
        p.smart = false
        assertEquals("小店开门了。\nBooks", p.output)
        p.showAll = true
        assertEquals("关注\n小店开门了。\nBooks", p.output)
        p.draft = "另存"
        p.mode = Mode.ORIGINAL
        assertEquals("识别原文", p.label)
        assertEquals("关注\n小店开们了。\nBooks", displayText(p))
        assertEquals("另存", p.note().text)
        p.mode = Mode.TYPE
        assertEquals("另存", displayText(p))
    }

    @Test fun batchUsesWholeVisibleVersionEvenWhenThePrivateDraftIsEmpty() {
        val page = sample().apply { mode = Mode.ORIGINAL }
        val original = requireNotNull(page.reading).raw
        val other = sample().apply { draft = "第二页"; picked.add(0) }
        for (value in listOf(null, "个人编辑稿", "")) {
            page.draft = value
            val snapshot = Batch(listOf(page, other))
            assertEquals(1, snapshot.originals)
            assertEquals(0, snapshot.skipped)
            assertEquals(listOf(original, "第二页"), snapshot.pages)
            page.mode = Mode.TYPE
            assertEquals(original + "\n\n第二页", snapshot.clipboardText())
            if (value == "") assertEquals(1, Batch(listOf(page, other)).skipped)
            page.mode = Mode.ORIGINAL
        }
    }

    @Test fun selectionIncludesHiddenRowsButNeverPretendsFusedRowsAreRaw() {
        val p = sample()
        p.picked.add(0)
        assertEquals("所选原文 · 1 行", p.label)
        p.picked.add(1)
        assertEquals("所选文字 · 2 行", p.label)
        assertEquals("关注\n\n小店开门了。", p.output)
        assertEquals(p.output, displayText(p))
        assertEquals("关注\n\n小店开们了。\n\nBooks", p.reading?.rawSmart)
        p.picked.clear()
        assertEquals("正文", p.label)
        assertFalse(p.output.contains("关注"))
    }
}
