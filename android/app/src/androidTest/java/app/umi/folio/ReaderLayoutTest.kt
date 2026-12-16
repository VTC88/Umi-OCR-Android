package app.umi.folio

import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Deterministic visual fixture. Real Activity and Android rendering, NOT an OCR benchmark.
 * Use a fresh test emulator. A stale record stamp prevents writing the synthetic page. */
class ReaderLayoutTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val proof = File(app.cacheDir, "proof").apply { mkdirs() }
    private lateinit var activity: DeskActivity
    private val desk get() = activity.desk
    private val density get() = activity.resources.displayMetrics.density
    private fun ui(action: () -> Unit) = inst.runOnMainSync(action)

    private fun visit(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(visit(v.getChildAt(i)))
    }

    private fun views() = visit(activity.window.decorView)
    private fun control(label: String) = views().first {
        it.contentDescription?.toString() == label && it.isShown
    }
    private fun bounds(v: View) = Rect().also { assertTrue(v.getGlobalVisibleRect(it)) }
    private fun settle() {
        inst.waitForIdleSync()
        SystemClock.sleep(400)
        inst.waitForIdleSync()
    }
    private fun capture(file: String) {
        settle()
        val image = checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            File(proof, "$file.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
    }

    private fun withPage(test: (Leaf) -> Unit) {
        val rows = listOf("10:36", "海边的自习室", "关注",
            "周末去南山的旧书店，想找一册纸质地图。",
            "店主递来一张旧车票，说上面画的是十年前的",
            "海岸线。当时从地铁口走到海边，只有一条路。",
            "地图上有一行英文：Walk slowly, take notes.",
            "旁边写着「晴天，14:30 出发」。",
            "下次再来时，不妨把今天的路线也画在背面。",
            "评论", "收藏", "转发", "返回")
        val srcFile = File.createTempFile("layout-", ".png", app.cacheDir)
        val image = Bitmap.createBitmap(900, 1600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 32f }
        val lines = rows.mapIndexed { i, text ->
            val y = 85 + i * 110
            canvas.drawText(text, 32f, y.toFloat(), pen)
            Line(text, Box(32, y - 30, 32 + pen.measureText(text).toInt(), y + 8))
        }
        srcFile.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        image.recycle()
        activity = inst.startActivitySync(Intent(app, DeskActivity::class.java)
            .setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK)) as DeskActivity
        val p = Leaf(Long.MIN_VALUE).apply {
            source = Source(srcFile, Orientation(900, 1600, 1))
            crop = checkNotNull(source).full
            reading = Reading(lines, setOf(0,1,2,3,4,6,8,9,10,11,12),
                chrome = setOf(0,1,2,9,10,11,12))
        }
        try {
            ui {
                if (desk.room != Room.HOME) desk.home()
                desk.leaves.add(p)
                desk.index = 0
                desk.room = Room.READER
                activity.showRoom(false)
            }
            settle()
            test(p)
        } finally {
            ui { desk.home(); activity.finish() }
            srcFile.delete()
        }
    }

    @Test fun snapshot() = withPage { p ->
        capture("layout-text")
        ui {
            val body = views().filterIsInstance<TextView>().first { it.isTextSelectable }
            assertTrue(body.text.contains("旧书店"))
            assertFalse(p.output.contains("关注"))
            val first = bounds(body).top + body.totalPaddingTop - bounds(control("返回")).top
            val log = "firstFromBackDp=${first / density}, density=$density, " +
                "fontScale=${activity.resources.configuration.fontScale}, " +
                "copy=${bounds(control("复制正文"))}, edit=${bounds(control("编辑"))}"
            File(proof, "layout.txt").writeText(log)
        }
    }

    @Test fun continuousTextAndActions() = withPage { p ->
        ui {
            val body = views().filterIsInstance<TextView>().single { it.isTextSelectable }
            assertEquals(p.output, body.text.toString())
            assertTrue(body.text.contains("十年前的海岸线"))
            assertFalse(body.text.contains("关注"))
            val labels = listOf("返回", "文字", "原图", "裁剪", "分享和导出", "显示全部", "精校", "逐行选", "编辑", "复制正文")
            val controls = labels.associateWith { bounds(control(it)) }
            for ((name, rect) in controls) {
                assertTrue("$name: $rect", rect.width() + 1 >= density * 48 && rect.height() + 1 >= density * 48)
                for ((other, area) in controls) if (name != other) {
                    assertFalse("$name overlaps $other", Rect.intersects(rect, area))
                }
            }
            val top = bounds(body).top + body.totalPaddingTop - controls.getValue("返回").top
            if (activity.resources.configuration.fontScale <= 1.1f) {
                assertTrue("first line too low: ${top / density} dp", top <= density * 120)
            }
            assertTrue(bounds(body).height() >= density * 96)
            val copy = controls.getValue("复制正文")
            assertTrue(copy.contains(copy.centerX(), controls.getValue("编辑").centerY()))
            assertTrue(copy.contains(copy.centerX(), controls.getValue("逐行选").centerY()))
            assertTrue(control("显示全部").performClick())
        }
        settle()
        // The expanded fixture contains 20 line breaks. readingSlices caps a
        // child at 16; RecyclerView does not attach the second one until a
        // scroll. The row boundary itself renders one newline, not a glyph.
        val expanded = StringBuilder()
        fun attached(list: RecyclerView, position: Int): TextView {
            val row = checkNotNull(list.layoutManager?.findViewByPosition(position))
            return visit(row).filterIsInstance<TextView>().single { it.isTextSelectable }
        }
        ui {
            assertTrue(p.output.contains("关注"))
            val list = views().filterIsInstance<RecyclerView>().single()
            assertEquals(2, list.adapter?.itemCount)
            val first = attached(list, 0)
            assertTrue(first.text.endsWith("评论\n"))
            expanded.append(first.text).append('\n')
            list.scrollBy(0, list.height * 40)
        }
        settle()
        ui {
            val tail = attached(views().filterIsInstance<RecyclerView>().single(), 1)
            assertEquals("收藏\n\n转发\n\n返回", tail.text.toString())
            val visible = Rect()
            assertTrue(tail.getLocalVisibleRect(visible))
            assertTrue("last line behind footer", visible.bottom >= tail.height - tail.totalPaddingBottom)
            expanded.append(tail.text)
            assertEquals(p.output, expanded.toString())
            assertTrue(control("复制全文").performClick())
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            assertEquals(expanded.toString(), clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(control("只看正文").performClick())
        }
        settle()
        ui {
            assertFalse(p.output.contains("关注"))
            assertTrue(control("原图").performClick())
        }
        settle()
        ui {
            assertEquals(Mode.PHOTO, p.mode)
            assertTrue(views().any { it is PageSurface && bounds(it).height() > 0 })
            assertTrue(control("文字").performClick())
        }
        settle()
        ui { assertEquals(Mode.TYPE, p.mode); assertFalse(p.output.contains("关注")) }
    }

    @Test fun archivedArticleUsesOneTitleAndCompactDetails() = withPage {
        fun row(s: String, y: Int, right: Int, h: Int, left: Int = 50) =
            Line(s, Box(left, y, right, y+h))
        val input = listOf(
            row("09:30", 40, 162, 28),
            row("带你逛遍旧城区，在小巷深处寻找", 275, 831, 47),
            row("街坊们记忆中最熟悉的家常味", 346, 768, 50),
            row("道。", 417, 118, 47),
            row("原创", 519, 112, 27), row("城市散步", 515, 355, 32, 142),
            row("2026年1月2日 09:30", 584, 415, 32),
            row("小巷里的早餐店每天早晨五点准时开", 711, 852, 34),
            row("门，一碗热粥配上一根刚出锅的油条，", 773, 852, 38),
            row("是街坊的最爱。", 836, 288, 34),
            row("第二站，顺着旧街一直往里走，街角的茶", 954, 851, 34),
            row("馆里还挂着旧招牌，玻璃柜台里摆着一排", 1017, 829, 37),
            row("点心。", 1078, 172, 38),
            row("最后到达巷尾的公园，有人在这里晨练，", 1259, 829, 35),
            row("也有人遛狗。", 1322, 421, 34),
            row("City Post", 1451, 286, 19, 143),
            row("@city", 1477, 241, 18, 144),
            row("Walk with us", 1575, 456, 19, 91),
            row("PHOTO 01", 1579, 816, 11, 710)
        )
        val reading = Reflow.build(input).copy(chrome = setOf(0))
        val archived = checkNotNull(NoteArchive.unpack(reading.raw, NoteArchive.pack(reading)))
        val note = Note("demo", 1L, reading.body(true), false, archived)
        val page = Leaf.reopen(Long.MIN_VALUE, note)
        ui {
            desk.leaves[0] = page
            activity.showRoom(false)
        }
        capture("layout-article")
        ui {
            val body = views().filterIsInstance<TextView>().single { it.isTextSelectable }
            val text = body.text as android.text.Spanned
            assertEquals(page.output, text.toString())
            val title = input.subList(1, 4).joinToString("") { it.text }
            assertTrue(text.startsWith(title + "\n\n原创 城市散步\n2026年"))
            val bold = text.getSpans(0, text.length, android.text.style.StyleSpan::class.java).single()
            assertEquals(android.graphics.Typeface.BOLD, bold.style)
            assertEquals(0, text.getSpanStart(bold))
            assertEquals(title.length, text.getSpanEnd(bold))
            val sizes = text.getSpans(0, text.length, android.text.style.RelativeSizeSpan::class.java)
            assertTrue(sizes.any { it.sizeChange > 1f })
            assertTrue(sizes.count { it.sizeChange < 1f } >= 2)
            val copy = control("复制正文")
            assertTrue(bounds(copy).height() + 1 >= 48 * density)
            assertFalse(Rect.intersects(bounds(body), bounds(copy)))
            assertTrue(copy.performClick())
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            assertEquals(page.output, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            desk.format(page, smart = false)
        }
        settle()
        ui {
            val plain = views().filterIsInstance<TextView>().first { it.isTextSelectable }
            val text = plain.text as android.text.Spanned
            assertTrue(text.startsWith(input[1].text + "\n" + input[2].text + "\n道。"))
            assertEquals(0, text.getSpans(0, text.length, android.text.style.StyleSpan::class.java).size)
        }
    }
}
