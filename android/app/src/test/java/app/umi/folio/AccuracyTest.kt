package app.umi.folio

import org.junit.Assert.*
import org.junit.Test

/** Pure decision logic. No simulated model results counted as OCR measurements. */
class AccuracyTest {
    private fun evidence(s: String, confidence: Float = .999f) =
        Evidence(s, List(s.length) { confidence })

    @Test fun proofNeedsDistinctVisibleSourceCrops() {
        for (h in 10..11) assertNull(proofCrops(Box(15,10,100,10+h),130,50))
        assertNull(proofCrops(Box(1,2,121,29),122,30))
        assertEquals(Box(14,9,101,23) to Box(13,8,102,24), proofCrops(Box(15,10,100,22),130,50))
        val (a,b) = requireNotNull(proofCrops(Box(0,1,110,29),122,30))
        assertNotEquals(a,b)
        assertEquals(0,b.l)
    }

    @Test fun proofreadingRequiresStrongAlignedVisualSupport() {
        val input = "中丈排版  Page 17, Unit 9"
        val alternative = "中文排版Page17，Unit9"
        assertEquals("中文排版  Page 17, Unit 9", propose(input, evidence(alternative)))
        assertNull(propose(input, evidence(alternative, .9f)))
        assertNull(propose("书店", evidence("書架")))
        assertNull(propose("明日开门", evidence("明天")))
        assertNull(propose("书店", Evidence("书架", listOf(.99f))))
        assertNull(propose("书店", evidence("书架", Float.NaN)))
        assertNull(propose("张  伟", evidence("张伟")))
    }

    @Test fun credentialsAmountsAndIdentifiersAreNotRewritten() {
        for ((a,b) in listOf(
            "收款 29.50元" to "收款 2950元",
            "编号 010" to "编号 017",
            "版本 4.7.0-rc1" to "版本 4.7.O-rc1",
            "版本 v123" to "版本 v1.23",
            "版本 vAB-4" to "版本 vA、B-4",
            "版本 vA B-4" to "版本 vA、B-4",
            "金额 350万元" to "金额 350亿元",
            "订货 3万元" to "订货 3万日",
            "手机售价三千元" to "手机售价五千元",
            "价格叁佰元" to "价格捌佰元",
            "预付18美元" to "预付18美分",
            "订贷单金额：850元" to "订货单金额：8.50元",
            "订单 0309" to "订单 03.09",
            "金额 1.280元" to "金额 1.2.80元",
            "核对 Jane Lee" to "核对 Jane Li",
            "从A|B中选取" to "从AB中选取",
            "零件 31A 94B" to "零件 31A、94B"
        )) assertNull(a, propose(a, evidence(b)))
        assertEquals("金额：16.50元", propose("金额：1650元", evidence("金额：16.50元")))
        assertNull(propose("金额：1650元", evidence("金额：16.50元", .99f)))
        assertEquals("使用 Red、 Blue 两组", propose("使用 Red Blue 两组", evidence("使用Red、Blue两组")))
    }

    private val page = Box(0,0,900,1920)
    private fun line(value: String, left: Int, right: Int, y: Int) =
        Line(value, Box(left,y,right,y+32))
    private val body = listOf(
        line("第一章：月台", 50,380,246),
        line("这是正文第一行。", 49,801,384),
        line("这是正文第二行。", 51,809,446),
        line("这是正文第三行。", 49,801,502),
        line("本页的末行必须保留。", 50,804,1584)
    )
    private val status = listOf(line("08:52",52,158,32), line("45.2",502,552,26),
        line("MB/s",502,552,55), line("<",35,72,135))
    private val footer = listOf(line("Zhang",93,262,1690),line("Travel",96,375,1774),
        line("2.2万 1.8万 625 12",498,832,1810))
    private fun margins(width: Int = page.w, height: Int = page.h) =
        ScreenMargins(Box(0,0,width,height)).apply {
            scan(page,page.h) { _, column ->
                column.fill(0xffffff)
                column[184] = 0xf2f2f2
                column[1675] = 0xf4f4f4
            }
        }

    @Test fun articleViewIsReversibleIncludingNumbersAndTitle() {
        val rows = status + body + footer
        val hidden = margins().find(rows)
        assertEquals(setOf(0,1,2,3,9,10,11), hidden)
        val r = Reading(rows, setOf(0), chrome = hidden)
        assertEquals(body.joinToString("\n") { it.text }, r.body(false))
        assertTrue(r.body(true).startsWith(body.first().text))
        assertTrue(r.body(true).endsWith(body.last().text))
        assertEquals(rows.joinToString("\n") { it.text }, r.raw)
        assertEquals(footer.last().text,r.text(setOf(rows.lastIndex),true))
        assertSame(r.body(true),r.body(true))
    }

    @Test fun doNotTreatEveryPhoneShapeOrTopTimeAsAnArticle() {
        val costs = listOf(line("总计",75,135,1794),line("198.00元",538,749,1800))
        assertTrue(margins().find(status.take(2) + body + costs).isEmpty())
        assertTrue(margins().find(body + footer).isEmpty())
        assertTrue(margins(1700,900).find(status + body + footer).isEmpty())
        val lines = status + body + costs
        assertEquals(setOf(0,1,2,3), margins().find(lines))
        val notMetrics = status + body + footer.dropLast(1) + line("付款 12万 6万 到期",498,819,1810)
        assertEquals(setOf(0,1,2,3),margins().find(notMetrics))
        assertFalse(ScreenMargins(page).find(status+body+footer).contains(11))
        val totals = listOf(line("采购总计",75,226,1794),line("12万",500,578,1800),line("27万",758,835,1800))
        val invoice = status + body + totals
        val invoiceView = Reading(invoice, setOf(0), chrome = margins().find(invoice))
        assertTrue(invoiceView.body(false).endsWith("采购总计\n12万\n27万"))
        assertTrue(invoiceView.body(true).contains("27万"))
        val ledger = status + body + totals + line("86万",630,710,1800)
        assertEquals(setOf(0,1,2,3), margins().find(ledger))
    }
}
