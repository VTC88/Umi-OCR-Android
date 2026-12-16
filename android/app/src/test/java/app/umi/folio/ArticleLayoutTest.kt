package app.umi.folio

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

/** Synthetic box replay only. No private screenshots or model outputs. */
class ArticleLayoutTest {
    private fun row(s: String, y: Int, r: Int, h: Int, x: Int = 50) =
        Line(s, Box(x, y, r, y + h))
    private val article = listOf(
        row("09:30", 40, 162, 28),
        row("踏着清晨的微风，在小巷深处寻找", 275, 831, 47),
        row("街坊们记忆中最熟悉的家常味", 346, 768, 50),
        row("道。", 417, 118, 47),
        row("原创", 519, 112, 27), row("城市散步", 515, 355, 32, 142),
        row("2026年1月2日 09:30", 584, 415, 32), row("平原", 582, 550, 35, 481),
        row("小巷里的第一家早餐店每天早晨五点准时开", 711, 852, 34),
        row("门，一碗热粥配上一根刚出锅的油条，是街", 773, 852, 38),
        row("坊的最爱。", 836, 231, 34),
        row("第二站，顺着旧街一直往里走，街角的茶", 954, 851, 34),
        row("馆里还挂着旧招牌，玻璃柜台里摆着一排", 1017, 829, 37),
        row("点心。", 1078, 166, 38),
        row("最后到达巷尾的公园，有人在这里晨练，", 1259, 829, 35),
        row("也有人遛狗。", 1322, 421, 34),
        row("City Post", 1451, 286, 19, 143), row("@city", 1477, 241, 18, 144),
        row("Walk with us", 1575, 456, 19, 91), row("PHOTO 01", 1579, 816, 11, 710),
        row("Park", 1612, 175, 9, 110), row("00:03", 1611, 293, 10, 250),
        row("River", 1610, 383, 10, 331), row("2x", 1613, 811, 8, 792),
        row("本期配乐", 1762, 884, 30, 718), row("TREE", 1797, 140, 11, 97),
        row("慢生活", 1913, 386, 32, 140), row("7.0万 3.21 990", 1946, 852, 24, 503)
    )
    private fun merged(rows: IntRange) = rows.joinToString("") { article[it].text }
    private val expected = listOf(
        merged(1..3), "原创 城市散步\n2026年1月2日 09:30 平原",
        merged(8..10), merged(11..13), merged(14..15),
        "City Post\n@city\nWalk with us PHOTO 01\nPark 00:03 River 2x\n本期配乐\nTREE\n慢生活\n7.0万 3.21 990"
    )

    @Test fun reflowUsesLocalTypeAndBaselinesWithoutRemovingOrInventingText() {
        for (scale in 1..3) {
            val lines = article.map { row ->
                val b = row.box
                row.copy(box = Box(b.l * scale + 24, b.t * scale + 9,
                    b.r * scale + 24, b.b * scale + 9))
            }
            val r = Reflow.build(lines.reversed()).copy(chrome = setOf(0))
            assertEquals(lines, r.lines)
            assertEquals(expected, r.body(true).split("\n\n"))
            assertEquals(article.joinToString("\n") { it.text }, r.raw)
            assertEquals(r.raw.substringAfter('\n'), r.body(false))
            assertEquals(r.raw.filterNot(Char::isWhitespace), r.smart.filterNot(Char::isWhitespace))
            for (clean in listOf(true, false)) {
                val value = if (clean) r.body(true) else r.smart
                val runs = r.runs(clean)
                assertEquals(listOf(Face.TITLE, Face.DETAIL, Face.DETAIL), runs.map { it.face })
                assertEquals(listOf(expected[0], expected[1], expected[5]), runs.map { value.substring(it.start, it.end) })
            }
        }
    }

    @Test fun smartFormattingDoesNotChangeProofEligibilityOrSelectHiddenRows() {
        val r = Reflow.build(article).copy(chrome = setOf(0))
        assertTrue(3 in r.breaks) // retain original spelling barrier at title tail
        assertEquals(merged(2..3), r.text(setOf(3,2), true))
        assertEquals(article[1].text + "\n\n道。", r.text(setOf(3,1), true))
        assertEquals("原创 城市散步", r.text(setOf(5,4), true))
        assertEquals("原创\n城市散步", r.text(setOf(5,4), false))
        assertEquals("09:30\n\n道。", r.text(setOf(3,0), true))
        assertTrue(r.smart.startsWith("09:30\n\n"))
        assertFalse(r.body(true).contains("09:30\n\n" + article[1].text))
    }

    @Test fun archiveAndBatchRoundTripWithAndWithoutFirstPassAndEdits() {
        val r = Reflow.build(article).copy(chrome = setOf(0))
        for (result in listOf(r, r.combine(mapOf(3 to "道！")))) {
            val metadata = NoteArchive.pack(result)
            val stored = checkNotNull(NoteArchive.unpack(r.raw, metadata))
            assertEquals(result.layout, stored.layout)
            assertEquals(result.raw, stored.raw)
            assertEquals(result.smart, stored.smart)
            assertEquals(result.rawSmart, stored.rawSmart)
            assertEquals(result.runs(true), stored.runs(true))
            assertTrue(stored.lines.none { it.box.valid() })
            assertNull(NoteArchive.unpack(r.raw, metadata.copyOf(metadata.size - 1)))
            if (result.refinedCount > 0) {
                assertNull(NoteArchive.unpack(r.raw, metadata.copyOf(8 + 4 * result.lines.size)))
            }
            val invalid = metadata.clone().apply { this[11] = 0x7c }
            assertNull(NoteArchive.unpack(r.raw, invalid))
            for (draft in listOf(null, "", "手动修改\n\n7.0万")) {
                val text = draft ?: result.body(true)
                val p = Leaf.reopen(1, Note("demo", 1, text, draft != null, stored))
                assertEquals(text, displayText(p))
                assertEquals(text, p.output)
                val stream = ByteArrayOutputStream()
                val batch = Batch(listOf(p))
                writePages(batch.pages, stream)
                assertEquals(text, batch.clipboardText())
                assertEquals(text, stream.toString("UTF-8"))
                p.mode = Mode.ORIGINAL
                assertEquals(r.raw, displayText(p))
                assertEquals(text, p.note().text)
            }
        }
    }

    @Test fun noNewJoinAcrossParagraphListClipOrSizeChange() {
        val nearEnd = article[2]
        val tail = article[3]
        val content = article.drop(4)
        fun split(a: Line, b: Line) {
            val page = Reflow.build(listOf(a, b) + content)
            assertTrue(page.smart, page.smart.startsWith(a.text + "\n\n" + b.text))
        }
        split(nearEnd.copy(text = nearEnd.text + "。"), tail)
        split(nearEnd, tail.copy(text = "1. 开门"))
        split(nearEnd, tail.copy(clipped = true))
        split(nearEnd, row("道。", 476, 118, 47))
        split(nearEnd, row("道。", 417, 118, 17))
        split(nearEnd, row("道。", 417, 348, 47, 245))
    }

    @Test fun multipleColumnsStaySeparateEvenAtMatchingBaselines() {
        val rows = listOf(row("甲", 10, 190, 24), row("乙", 41, 190, 24),
            row("丙", 8, 526, 24, 334), row("丁", 39, 526, 24, 334))
        val r = Reflow.build(rows)
        assertEquals("甲\n乙\n丙\n丁", r.raw)
        assertEquals("甲乙\n\n丙丁", r.smart)
        assertTrue(r.runs(false).isEmpty())
    }

    @Test fun denseLabelsNeverBecomeImplicitlyHiddenOrAnUnboundedArchive() {
        val rows = (0 until 8000).flatMap { n -> listOf(
            row("采购总计", n * 14, 130, 10),
            row("7.0万", n * 14 + 1, 170, 10, 139)
        ) }
        val r = Reflow.build(rows)
        assertTrue(r.chrome.isEmpty())
        assertEquals(rows.size, r.lines.size)
        assertTrue(r.smart.startsWith("采购总计 7.0万\n\n"))
        val blob = NoteArchive.pack(r)
        assertEquals(64_008, blob.size)
        assertEquals(r.smart, NoteArchive.unpack(r.raw, blob)?.smart)
    }

    @Test fun rightAlignedValuesDoNotBindToTheNextItemEvenIfTheNextRowIsOneBox() {
        val rows = listOf(
            row("本月采购总计", 10, 130, 20, 10), row("7.0万", 10, 209, 20, 166),
            row("上月采购总计", 42, 130, 20, 10), row("350.0万", 42, 209, 20, 145)
        )
        val mixed = listOf(
            row("深圳市东区营业厅", 10, 150, 20, 10), row("30万元", 10, 239, 20, 178),
            row("深圳市南区营业厅 40万元", 42, 239, 20, 10)
        )
        for ((input, expectedText) in listOf(
            rows to "本月采购总计 7.0万\n\n上月采购总计 350.0万",
            mixed to "深圳市东区营业厅 30万元\n\n深圳市南区营业厅 40万元",
            mixed.toMutableList().apply { this[1] = this[1].copy(text = "￥1,280.00") } to
                "深圳市东区营业厅 ￥1,280.00\n\n深圳市南区营业厅 40万元"
        )) {
            val r = Reflow.build(input.reversed())
            assertEquals(input.joinToString("\n") { it.text }, r.raw)
            assertEquals(expectedText, r.smart)
            assertEquals(expectedText, NoteArchive.unpack(r.raw, NoteArchive.pack(r))?.smart)
        }
    }

    @Test fun wideSparsePhoneTelemetryDoesNotStealTitleOrBreakTheByline() {
        for ((network, radio) in listOf("4G" to "5G", "MB/s" to "LTE", "KB/s" to "LTE")) {
            val status = listOf(row("09:10", 39, 150, 30, 65),
                row(network, 38, 611, 22, 550), row(radio, 39, 820, 22, 769))
            val articleText = article.drop(1)
            val page = Reflow.build(status + articleText)
            val hidden = ScreenMargins(Box(0, 0, 920, 2048)).find(page.lines)
            assertEquals(setOf(0, 1, 2), hidden)
            val r = page.copy(chrome = hidden)
            assertEquals(expected, r.body(true).split("\n\n"))
            assertEquals(listOf(Face.TITLE, Face.DETAIL, Face.DETAIL), r.runs(true).map { it.face })
            assertEquals(articleText.joinToString("\n") { it.text }, r.body(false))
            assertTrue(r.raw.contains(network))
        }
    }

    @Test fun separatedAmountFieldsCanUsePrefixesAndNonArabicNumerals() {
        for (value in listOf("7.0万", "约7.0万", "RMB350.0万", "人民币7万", "已付7万",
                "七万元", "叁拾伍萬圓", "3.5+万", "￥7.0万", "7,320.00元", "200台")) {
            val rows = listOf(
                row("本月采购总计", 10, 130, 20, 10), row(value, 10, 236, 20, 146),
                row("上月采购总计 350万", 42, 236, 20, 10)
            )
            val r = Reflow.build(rows)
            val wanted = "本月采购总计 $value\n\n上月采购总计 350万"
            assertEquals(wanted, r.smart)
            assertEquals(wanted, NoteArchive.unpack(r.raw, NoteArchive.pack(r))?.smart)
            assertEquals(rows.joinToString("\n") { it.text }, r.raw)
        }
    }

    @Test fun numeralStartingAHeadlineFragmentIsNotAValueCell() {
        for (fragment in listOf("5家早餐店看看老街坊心目中还", "几家早餐店看看老街坊心目中还",
                "5处周末适合城市漫步的街景", "2026年新开的店铺看看街坊心目中还")) {
            for (x in listOf(191, 209)) {
                val title = listOf(
                    row("带你逛", 275, 188, 47, 49), row(fragment, 275, 831, 47, x),
                    row("有什么值得一试的家常菜和味", 346, 768, 50, 48), row("道。", 417, 118, 47, 49)
                )
                val rows = title + article.drop(4)
                val r = Reflow.build(rows)
                val target = title.joinToString("") { it.text }
                val actual = r.smart.substringBefore("\n\n")
                assertEquals(target, actual.filterNot(Char::isWhitespace))
                val heading = r.runs(false).single { it.face == Face.TITLE }
                assertEquals(0, heading.start)
                assertEquals(actual.length, heading.end)
                assertEquals(rows, r.lines)
                val saved = checkNotNull(NoteArchive.unpack(r.raw, NoteArchive.pack(r)))
                assertEquals(r.smart, saved.smart)
                assertEquals(r.runs(false), saved.runs(false))
            }
        }
    }
}
