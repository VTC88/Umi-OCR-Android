package app.umi.folio

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Fresh emulator only. The app's real launcher, SQLite, touch dispatch and
 * dialogs are exercised with invented notes, not private images or OCR. */
class HomeDeleteTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val desk = (app.applicationContext as Folio).desk
    private val proof = File(app.cacheDir, "proof").apply { mkdirs() }

    private fun ui(block: () -> Unit) = inst.runOnMainSync(block)
    private fun waitFor(name: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 20_000
        do {
            if (condition()) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < until)
        fail("Timed out: $name")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        SystemClock.sleep(500)
        val image = checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            File(proof, "$name.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
    }

    private fun find(node: AccessibilityNodeInfo?, label: String, sample: String): Rect? {
        if (node == null) return null
        val description = node.contentDescription?.toString().orEmpty()
        val match = if (sample.isNotEmpty()) description.startsWith(label) && sample in description
            else description == label || node.text?.toString() == label
        if (match && node.isVisibleToUser && node.isEnabled) {
            return Rect().apply { node.getBoundsInScreen(this) }
        }
        for (i in 0 until node.childCount) find(node.getChild(i), label, sample)?.let { return it }
        return null
    }

    private fun visible(label: String, sample: String = ""): Rect {
        var box: Rect? = null
        waitFor("visible $label") {
            box = find(inst.uiAutomation.rootInActiveWindow, label, sample)
            box?.isEmpty == false
        }
        return checkNotNull(box)
    }

    private fun tap(label: String, sample: String = "") {
        inst.waitForIdleSync()
        SystemClock.sleep(350)
        val rect = visible(label, sample)
        if (label == "删除记录") {
            assertTrue(rect.width() >= app.dp(47))
            assertTrue(rect.height() >= app.dp(47))
        }
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                rect.exactCenterX(), rect.exactCenterY(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(inst.uiAutomation.injectInputEvent(event, true))
            } finally { event.recycle() }
            SystemClock.sleep(70)
        }
    }

    private fun diskKeys(): List<String> {
        val latch = CountDownLatch(1)
        lateinit var keys: List<String>
        desk.journal.list { notes -> keys = notes.map { it.key }; latch.countDown() }
        assertTrue(latch.await(20, TimeUnit.SECONDS))
        return keys
    }

    private fun launch(): DeskActivity {
        val intent = checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return inst.startActivitySync(intent) as DeskActivity
    }

    @Test fun cancelDeleteReopenAndRemoveLastRecord() {
        assertTrue("Use a fresh test install with no existing notes", diskKeys().isEmpty())
        assertEquals("轻描", app.applicationInfo.loadLabel(app.packageManager).toString())
        var activity = launch()
        try {
            visible("轻描")
            visible("选取图片")
            visible("拍照")
            visible("二维码")
            visible("导入 PDF")
            visible("还没有取词记录")
            shot("qing-home-empty")
            tap("先裁剪")
            visible("选图裁剪")
            visible("拍照裁剪")
            tap("先裁剪")
            visible("选取图片")
            tap("中英混排")
            tap("仅拉丁文字")
            visible("仅拉丁文字")
            tap("仅拉丁文字")
            tap("中英混排 · 简体与繁体")
            visible("中英混排")

            val now = System.currentTimeMillis()
            val first = Note(UUID.randomUUID().toString(), now, "周末骑行路线：深圳湾公园至人才公园，沿海边绿道骑行。", false)
            val other = Note(UUID.randomUUID().toString(), now - 7_200_000, "读书会 · 周六下午三点，二楼阅览室", true)
            ui {
                desk.journal.save(desk.journal.stamp, other)
                desk.journal.save(desk.journal.stamp, first)
                desk.refresh()
            }
            visible("删除记录", first.text)
            shot("qing-home-recent")
            tap("删除记录", first.text)
            visible("删除这条记录？")
            shot("qing-confirm")
            tap("取消")
            visible("最近取词")
            assertEquals(listOf(first.key, other.key), diskKeys())
            tap("删除记录", first.text)
            tap("确认删除")
            visible("删除记录", other.text)
            assertEquals(listOf(other.key), diskKeys())
            shot("qing-home-after")
            tap(other.text)
            visible("返回")
            ui { assertEquals(other.key, desk.leaf?.key); assertEquals(other.text, desk.leaf?.draft) }
            tap("返回")
            visible("最近取词")
            ui { activity.finish() }
            inst.waitForIdleSync()
            val old = activity
            activity = launch()
            assertNotSame(old, activity)
            visible("删除记录", other.text)
            ui { assertEquals(listOf(other.key), desk.history.map { it.key }) }
            tap("全部记录")
            visible("清空")
            shot("qing-history")
            tap("删除记录", other.text)
            tap("确认删除")
            try {
                visible("还没有取词记录")
            } catch (failure: AssertionError) {
                runCatching { shot("qing-history-delete-failed") }
                runCatching {
                    ui { Log.w("FolioHomeDelete", "room=${desk.room}; visibleIndexCount=${desk.history.size}") }
                    Log.w("FolioHomeDelete", "durableIndexCount=${diskKeys().size}")
                }
                throw failure
            }
            assertTrue(diskKeys().isEmpty())
            shot("qing-history-empty")
            tap("返回")
            visible("还没有取词记录")
            ui { assertTrue(desk.history.isEmpty()) }
        } finally { ui { activity.finish() } }
    }
}
