package app.umi.folio

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Latches, not timing guesses. Unlike JourneyTest, ML is deliberately held in flight. */
class BarriersTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Application
    private fun ui(f: () -> Unit) = inst.runOnMainSync(f)
    private fun waitFor(latch: CountDownLatch) = assertTrue(latch.await(15,TimeUnit.SECONDS))

    @Test fun cancelEditWipeAndReopen() {
        val dir = File(app.cacheDir, "captures").apply { mkdirs() }
        val f = File.createTempFile("fixture-", ".png", dir)
        val image = Bitmap.createBitmap(256,256, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.WHITE)
        f.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
        image.recycle()
        val uri = FileProvider.getUriForFile(app, app.packageName + ".captures", f)
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val engine = object : OcrEngine {
            val count = AtomicInteger()
            override fun warm() = Unit
            override fun read(image: Bitmap, latinOnly: Boolean): List<Line> {
                if (count.incrementAndGet() == 2) {
                    started.countDown()
                    waitFor(resume)
                    check(!image.isRecycled)
                }
                return listOf(Line("page " + count.get(), Box(20,20,180,50)))
            }
        }
        lateinit var d: Desk
        val empty = CountDownLatch(1)
        ui { d = Desk(app,engine); d.journal.clear { empty.countDown() } }
        waitFor(empty)
        ui { d.start(listOf(uri,uri)) }
        waitFor(started)
        lateinit var old: Leaf
        ui {
            old = d.leaves.first()
            assertEquals("page 1",old.body)
            d.edit(old,"")
            assertEquals("",old.output)
            d.edit(old,"已改")
            d.cancel()
            d.flush()
            resume.countDown()
        }
        val disk = CountDownLatch(1)
        ui {
            d.journal.list {
                assertEquals(listOf("已改"), it.map { item -> item.text })
                disk.countDown()
            }
        }
        waitFor(disk)
        val next = CountDownLatch(1)
        lateinit var detach: () -> Unit
        ui {
            assertFalse(d.leaves[1].done)
            assertEquals("已改",old.output)
            d.edit(old,"迟到防抖")
            detach = d.observe({ if (!d.clearing && it == Change.INDEX) next.countDown() }, {})
            d.clear()
            d.journal.save(old.mark,old.note())
            d.edit(old,"旧页")
        }
        waitFor(next)
        val closed = CountDownLatch(1)
        ui { detach(); d.journal.closeAfterWrites { closed.countDown() } }
        waitFor(closed)
        val reopened = Journal(app)
        val verified = CountDownLatch(1)
        reopened.list { records ->
            assertTrue(records.isEmpty())
            reopened.save(reopened.stamp, Note("new", 1L,"重新导入",false)) {
                reopened.load("new") {
                    assertEquals("重新导入",it?.text)
                    reopened.clear { reopened.closeAfterWrites { verified.countDown() } }
                }
            }
        }
        waitFor(verified)
        f.delete()
    }

    @Test fun retainAnEntireCompletedBatchAcrossJournalReopen() {
        val journal = Journal(app)
        val written = CountDownLatch(1)
        journal.clear {
            for (i in 1..MAX_PAGES) {
                journal.save(journal.stamp,Note("page-$i",i.toLong(),"第 $i 页",false))
            }
            journal.closeAfterWrites { written.countDown() }
        }
        waitFor(written)
        val ready = CountDownLatch(1)
        val next = Journal(app)
        next.list { records ->
            assertEquals(MAX_PAGES, records.size)
            assertEquals("第 1 页",records.last().text)
            assertEquals("第 $MAX_PAGES 页",records.first().text)
            next.clear { next.closeAfterWrites { ready.countDown() } }
        }
        waitFor(ready)
    }

    @Test fun actualExifDecodeAllEightCorners() {
        val f = File.createTempFile("corners-", ".png", app.cacheDir)
        val image = Bitmap.createBitmap(37,21,Bitmap.Config.ARGB_8888)
        val marks = listOf(Color.RED,Color.GREEN,Color.BLUE,Color.YELLOW)
        image.setPixel(0,0,marks[0])
        image.setPixel(36,0,marks[1])
        image.setPixel(0,20,marks[2])
        image.setPixel(36,20,marks[3])
        f.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
        image.recycle()
        val layouts = listOf("0123","1032","3210","2301","0213","2031","3120","1302")
        for (tag in 1..8) {
            val source = Source(f,Orientation(37,21,tag))
            val display = source.decode(source.full,1)
            val x = display.width-1
            val y = display.height-1
            val points = listOf(0 to 0,x to 0,0 to y,x to y)
            for ((i,xy) in points.withIndex()) {
                val expected = marks[layouts[tag-1][i].digitToInt()]
                assertEquals("orientation: $tag",expected,display.getPixel(xy.first,xy.second))
            }
            display.recycle()
        }
        f.delete()
    }
}
