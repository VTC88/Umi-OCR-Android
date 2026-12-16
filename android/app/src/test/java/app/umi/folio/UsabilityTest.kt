package app.umi.folio

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class UsabilityTest {
    private fun text(value: String) = Leaf(1L).apply { draft = value }

    private fun article() = Leaf(1L).apply {
        reading = Reading(
            listOf("10:16", "今日行情", "原价 7.0 万", "评论").mapIndexed { n, t ->
                Line(t, Box(10, 60*n, 130, 60*n+34))
            }, setOf(0, 1, 2, 3), chrome = setOf(0, 3)
        )
    }

    @Test fun defaultBodyIsReversibleAndManualSelectionIncludesHiddenRows() {
        val p = article()
        assertEquals(Mode.TYPE, p.mode)
        assertEquals("正文", p.label)
        assertEquals("今日行情\n\n原价 7.0 万", p.output)
        p.showAll = true
        assertEquals("全文", p.label)
        assertEquals("10:16\n\n今日行情\n\n原价 7.0 万\n\n评论", p.output)
        p.smart = false
        assertEquals("10:16\n今日行情\n原价 7.0 万\n评论", p.output)
        p.showAll = false
        assertEquals("今日行情\n原价 7.0 万", p.output)
        p.draft = "已校对"
        p.picked.addAll(listOf(3, 0))
        assertEquals("所选原文 · 2 行", p.label)
        assertEquals("10:16\n评论", p.output)
        assertEquals("已校对", p.note().text)
        assertEquals(p.output, displayText(p))
        assertFalse(displayText(p).contains("已校对"))
        p.picked.clear()
        assertEquals("已校对", p.output)
        assertEquals("10:16\n今日行情\n原价 7.0 万\n评论", p.reading?.raw)
    }

    @Test fun archivedReadingRetainsFormattingAndTextWithoutInventingGeometry() {
        val article = article()
        val r = checkNotNull(article.reading)
        val restored = checkNotNull(NoteArchive.unpack(r.raw, NoteArchive.pack(r)))
        assertEquals(r.raw, restored.raw)
        assertEquals(r.smart, restored.smart)
        assertEquals(r.body(true), restored.body(true))
        assertEquals(r.body(false), restored.body(false))
        assertEquals(r.chrome, restored.chrome)
        assertTrue(restored.lines.none { it.box.valid() })
        assertNull(NoteArchive.unpack(r.raw.dropLast(1), NoteArchive.pack(r)))
        assertNull(NoteArchive.unpack(r.raw, ByteArray(7)))
    }

    @Test fun onlyExplicitlyAcceptedAndVisibleSuggestionsEnterANewDraft() {
        val p = article()
        p.proposed = mapOf(0 to "9:16", 1 to "今天行情", 2 to "市场价 7.0 万")
        assertNull(p.reviewedBody())
        p.accepted.add(0)
        assertNull("hidden header must not come back", p.reviewedBody())
        p.accepted.add(2)
        assertEquals("今日行情\n\n市场价 7.0 万", p.reviewedBody())
        assertEquals("今日行情\n\n原价 7.0 万", p.body)
        p.showAll = true
        assertEquals("9:16\n\n今日行情\n\n市场价 7.0 万\n\n评论", p.reviewedBody())
        p.draft = "已有编辑"
        assertNull("review must not overwrite an edit", p.reviewedBody())
        assertEquals("已有编辑", p.body)
        assertEquals("10:16\n今日行情\n原价 7.0 万\n评论", p.reading?.raw)
    }

    @Test fun batchSurvivesFailedFirstPageAndRetainsTheChosenSnapshot() {
        val article = article().apply { picked.add(0) }
        val draft = text("已校对")
        val leaves = mutableListOf(Leaf(1).apply { issue = "已损坏" }, article, text(""), draft, Leaf(1))
        val batch = Batch(leaves)
        leaves.add(text("后来完成"))
        draft.draft = "后来修改"
        article.showAll = true
        assertEquals(3, batch.skipped)
        assertEquals(2, batch.pages.size)
        val expected = "今日行情\n\n原价 7.0 万\n\n已校对"
        assertEquals(expected, batch.clipboardText())
        val stream = ByteArrayOutputStream()
        writePages(batch.pages, stream)
        assertArrayEquals(expected.toByteArray(Charsets.UTF_8), stream.toByteArray())
    }

    @Test fun mergedClipboardCountsUtf8BytesIncludingSeparatorsAndTxtStillWorks() {
        val a = text("字".repeat(MAX_CLIP_BYTES / 3 - 1))
        val exact = Batch(listOf(a, text("x")))
        assertEquals(MAX_CLIP_BYTES, exact.clipboardText()?.toByteArray()?.size)
        val over = Batch(listOf(a, text("xy")))
        assertNull(over.clipboardText())
        val bytes = ByteArrayOutputStream()
        writePages(over.pages, bytes)
        assertEquals(MAX_CLIP_BYTES+1, bytes.size())
    }
}
