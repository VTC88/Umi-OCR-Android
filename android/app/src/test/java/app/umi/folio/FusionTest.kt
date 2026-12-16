package app.umi.folio

import org.junit.Assert.*
import org.junit.Test

/** Decision/formatting tests with synthetic evidence, not OCR benchmarks. */
class FusionTest {
    private fun reading(vararg text: String, chrome: Set<Int> = emptySet()) = Reading(
        text.mapIndexed { i, t -> Line(t, Box(30, i * 60, 720, i * 60 + 32)) },
        breaks = setOf(0), chrome = chrome
    )

    private fun score(text: String, score: Float = .999f) = Evidence(text, List(text.length) { score })

    @Test fun combinePreservesOriginalAndManualSelectionAcrossArchive() {
        val a = "翻阅这本珍蒇的图册，"
        val b = "翻阅这本珍藏的图册，"
        val suffix = "寻找遗失的明信片。"
        val r = reading("08:50", a, suffix, chrome = setOf(0))
        val first = r.combine(mapOf(0 to "08:59", 1 to b))
        assertEquals(r.raw, first.raw)
        assertEquals(r.smart, first.rawSmart)
        assertEquals("08:50\n$b\n$suffix", first.aligned)
        assertEquals(b + suffix, first.body(true))
        assertEquals("$b\n$suffix", first.body(false))
        assertEquals(1, first.refinedCount)
        assertEquals(b, first.text(setOf(1), false))
        val packed = NoteArchive.pack(first)
        val copy = checkNotNull(NoteArchive.unpack(first.raw, packed))
        assertEquals(first.raw, copy.raw)
        assertEquals(first.rawSmart, copy.rawSmart)
        assertEquals(first.smart, copy.smart)
        assertEquals(first.body(false), copy.body(false))
        assertEquals(a, copy.lines[1].originalText)
        assertEquals(b, copy.lines[1].text)
        assertNull(NoteArchive.unpack(first.raw, packed.copyOf(packed.size - 1)))
        assertNull(NoteArchive.unpack(first.raw, packed.copyOf(packed.size + 4)))
        val unmodified = readLegacy(r)
        assertEquals(r.smart, unmodified.smart)
        assertEquals(r.raw, unmodified.aligned)
    }

    private fun readLegacy(r: Reading): Reading {
        val legacy = java.nio.ByteBuffer.allocate(r.lines.size * 4)
        r.lines.forEachIndexed { i, line ->
            legacy.putInt((line.text.length shl 2) or if (i == 0) 3 else 0)
        }
        assertArrayEquals(legacy.array(), NoteArchive.pack(r))
        return checkNotNull(NoteArchive.unpack(r.raw, legacy.array()))
    }

    @Test fun strongEvidenceForSmallLocalChangesOnly() {
        val x = "翻阅这本珍蒇的图册，"
        val y = "翻阅这本珍藏的图册，"
        assertEquals(y, automaticProposal(x, score(y)))
        assertNull(automaticProposal(x, score(y, .99f)))
        val uncertain = "输入设备 USB HDMI 及其他"
        val oneMark = score("输入设备USB、HDMI及其他")
        assertEquals("输入设备 USB、 HDMI 及其他", propose(uncertain, oneMark))
        assertNull(automaticProposal(uncertain, oneMark))
        assertEquals("输入设备 USB、 HDMI、DP 及其他", automaticProposal(
            "输入设备 USB HDMI、DP 及其他", score("输入设备USB、HDMI、DP及其他")))
        assertNull(automaticProposal("图舒目绿 Index 格式说明", score("图书目录Index格式说明")))
        assertEquals("图书目录 Index 格式说明", automaticProposal(
            "图舒日录 Index 格式说明", score("图书目录Index格式说明")))
        for ((a, b) in listOf(
            "收件人：房小敏，地址见附件" to "收件人：方小敏，地址见附件",
            "请联系 Jane Sael 明天领取" to "请联系 Jane Sale 明天领取",
            "收款金额 5500元，已付款" to "收款金额 55.00元，已付款",
            "本期采购金额伍仟陆佰元" to "本期采购金额伍仟捌佰元",
            "合同金额约 38美金，签收" to "合同金额约 38美元，签收",
            "供应商发票编号 89726" to "供应商发票编号 89725",
            "已安装 2.0.0-beta 版本" to "已安装 2.0.O-beta 版本",
            "房小敏" to "方小敏",
            "用户 AB CD 记录" to "用户 AB.CD 记录",
            "手机配件|包装|样品" to "手机配件包装样品"
        )) assertNull(a, automaticProposal(a, score(b)))
    }

    @Test fun neverBridgeNamesOrSplitIdentifiersEvenAtHighConfidence() {
        for ((from, to) in listOf(
            "收件人 房小敏，请查收" to "收件人 方小敏，请查收",
            "请联系房小敏领取快递" to "请联系方小敏领取快递",
            "联系人 李小青 请核实" to "联系人 李小清 请核实",
            "代理商唐小红寄来发票" to "代理商唐小虹寄来发票",
            "本行名称 房小敏 请核实" to "本行名称 方小敏 请核实",
            "请联系 Jane Sael 明天领取" to "请联系 Jane、 Sael 明天领取",
            "商品型号 Apple Watch X" to "商品型号 Apple、 Watch X",
            "固件版本 Build Release: 2.0.1" to "固件版本 Build、 Release: 2.0.1",
            "现有代码 SET MODE = 0" to "现有代码 SET、 MODE = 0",
            "商品型号 Smart Band、Pro" to "商品型号 Smart、 Band、Pro",
            "请核对 SET MODE、STATUS＝ON" to "请核对 SET、 MODE、STATUS＝ON",
            "技术文档 Build Release、Stable 2.0" to "技术文档 Build、 Release、Stable 2.0",
            "报告标题 Solar System 概述" to "报告标题 Solar、 System 概述"
        )) {
            assertNull(from, automaticProposal(from, score(to)))
            assertNull(from, automaticProposal(from, score(to.filterNot(Char::isWhitespace))))
        }
    }

    @Test fun generousArticleLeadingIsNotABlankParagraph() {
        val input = listOf(
            Line("图书馆开放日", Box(50, 0, 360, 44)),
            Line("读者跟着志愿者进入阅览室参", Box(50, 128, 719, 160)),
            Line("观，浏览馆藏目录。", Box(51, 190, 398, 220)),
            Line("校外读者持有效证件进入。", Box(50, 310, 686, 344)),
            Line("1. 携带证件", Box(50, 373, 324, 405))
        )
        val r = Reflow.build(input)
        assertEquals("图书馆开放日\n\n读者跟着志愿者进入阅览室参观，浏览馆藏目录。\n\n校外读者持有效证件进入。\n\n1. 携带证件", r.smart)
        assertEquals(input.joinToString("\n") { it.text }, r.raw)
        assertEquals("读者跟着志愿者进入阅览室参\n\n校外读者持有效证件进入。", r.text(setOf(1,3),true))
    }

    @Test fun candidatesStayBoundedSkipMarginsAndPreferMixedScript() {
        val rows = List(45) {
            Line(if (it == 44) "色彩管理的 RGB 颜色空间" else "色彩管理中的颜色空间", Box(0, it * 42, 320, it * 42 + 24),
                clipped = it == 2)
        }
        val ids = autoRows(Reading(rows, setOf(0), chrome = setOf(1)))
        assertEquals(20, ids.size)
        assertEquals(44, ids.first())
        assertFalse(1 in ids || 2 in ids)
        assertTrue(autoRows(reading("姓名", "11.66 万", "ABC-12345")).isEmpty())
    }

    private fun inArticle(input: String, result: String, confidence: Float = .999f,
        nextTop: Int = 124): String? {
        val page = Reflow.build(listOf(
            Line("图书馆将在新学期开设更多讲座", Box(30,0,720,32)),
            Line(input, Box(30,62,720,94)),
            Line("开展读书分享活动，欢迎预约。", Box(30,nextTop,720,nextTop+32))
        ))
        return lineProposal(input, score(result, confidence), page, 1)
    }

    @Test fun alignedProseAllowsPunctuationNeighborsTwoErrorsAndUniqueGaps() {
        for ((from,to) in listOf(
            "周末举办的科普展览，苞括系列主题活动。" to "周末举办的科普展览，包括系列主题活动。",
            "参观天文台、观测星卒变化，认识银河与宇宙。" to "参观天文台、观测星空变化，认识银河与宇宙。",
            "杏花盛幵的季节里，湖畔的柳树抽出嫩芽。" to "杏花盛开的季节里，湖畔的柳树抽出嫩芽。",
            "杏花盛幵的季节里，湖畔的柳树抽出嫰芽。" to "杏花盛开的季节里，湖畔的柳树抽出嫩芽。",
            "在凉爽的春风里，行人们欣沿途的美景。" to "在凉爽的春风里，行人们欣赏沿途的美景。",
            "在凉爽的春风里，行人们欣享赏沿途的美景。" to "在凉爽的春风里，行人们欣赏沿途的美景。",
            "清晨校园里的运动员努力训练，为比赛做好准" to "清晨校园里的运动员努力训练，为比赛做好准备",
            "NX-012 在日光下的辨识能カ有所增曾强。" to "NX-012 在日光下的辨识能力有所增强。"
        )) {
            assertEquals(from, to, inArticle(from, to))
            assertNull(from, inArticle(from, to, .90f))
        }
    }

    @Test fun widerProseGateStillRejectsProtectedFieldsAndAmbiguousGaps() {
        for ((from,to) in listOf(
            "本次展览由蔣彥文主持，欢迎各位朋友参观。" to "本次展览由蔣彦文主持，欢迎各位朋友参观。",
            "来访人员名单及联系电话，收件人 许小青 已确认。" to "来访人员名单及联系电话，收件人 许小清 已确认。",
            "图书馆本周的借阅编号为 ZX-0134，欢迎查询。" to "图书馆本周的借阅编号为 ZX-0135，欢迎查询。",
            "社团需要购买的礼品共三千五百元，请及时报销。" to "社团需要购买的礼品共三千五佰元，请及时报销。",
            "新设备支持 Photo Studio 高清输出，保留已有格式。" to "新设备支持 Photo、 Studio 高清输出，保留已有格式。",
            "在凉爽的春风里，行人们欣赏赏沿途的美景。" to "在凉爽的春风里，行人们欣赏沿途的美景。"
        )) assertNull(from, inArticle(from,to))
        val left = "清晨校园里的运动员努力训练，为比赛做好准"
        assertNull(inArticle(left, left + "备", nextTop = 440))
    }

    @Test fun mixedWordHeightAloneDoesNotSplitAnArticleOrEraseMargins() {
        val input = listOf(
            Line("适用于本次会展的报名渠道包括", Box(50, 10, 755, 42)),
            Line("Web、App、Mobile 等入口，", Box(48, 63, 759, 108)),
            Line("也可现场办理。", Box(50, 127, 307, 160)),
            Line("第二节 报名须知", Box(50, 247, 350, 280))
        )
        val r = Reflow.build(input)
        assertTrue(1 !in r.breaks)
        assertTrue(3 in r.breaks)
        assertEquals(input.joinToString("\n") { it.text }, r.raw)
        val right = input.map { it.copy(box = it.box.copy(l = it.box.l + 910, r = it.box.r + 910)) }
        assertTrue(4 in Reflow.build(input + right).breaks)
    }

    @Test fun isolatedCheckboxesDoNotCountAsCommentIcons() {
        val w = 48
        val h = 40
        assertNull(commentPrefix("□"))
        assertNull(commentPrefix("口"))
        assertNull(commentPrefix("选择送货时间 □"))
        assertNull(commentPrefix("前方左转到达出口"))
        val trailing = "已提交报名信息。 口"
        val short = checkNotNull(commentPrefix(trailing))
        assertEquals("已提交报名信息。", short)
        val first = reading(trailing).combine(mapOf(0 to short))
        assertEquals(trailing, first.raw)
        assertEquals(short, first.smart)
        val green = 0x208a40
        val image = IntArray(w * h) { 0xffffff }
        for (x in 10..31) for (y in 11..25) {
            if (x == 10 || x == 31 || y == 11 || y == 25) image[y * w + x] = green
        }
        assertFalse(commentOutline(w, h, image))
        for (y in 26..28) image[y * w + 15] = green
        assertTrue(commentOutline(w, h, image))
        image[18 * w + 21] = green
        assertFalse(commentOutline(w, h, image))
        assertFalse(commentOutline(w, h, IntArray(w * h)))
    }
}
