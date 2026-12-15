package app.umi.folio

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Real app, public intents, on-device models. No fake text recognizer in this class. */
class JourneyTest {
    private val inst: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = inst.targetContext
    private val desk get() = (target.applicationContext as Folio).desk
    private lateinit var activity: DeskActivity
    private val owned = mutableListOf<Uri>()
    private val evidence = File(target.cacheDir, "proof")
    private val base get() = Intent(target, DeskActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun ui(f: () -> Unit) = inst.runOnMainSync(f)
    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < until) {
            var done = false
            ui { done = condition() }
            if (done) return
            SystemClock.sleep(100)
        }
        fail("Timed out: $what; status=${desk.status}; issue=${desk.leaf?.issue}")
    }

    private fun shot(name: String) {
        inst.waitForIdleSync()
        SystemClock.sleep(550)
        val screen = checkNotNull(inst.uiAutomation.takeScreenshot())
        File(evidence, "$name.png").outputStream().use {
            assertTrue(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screen.recycle()
    }

    private fun find(v: View, predicate: (View) -> Boolean): View? {
        if (predicate(v)) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) find(v.getChildAt(i), predicate)?.let { return it }
        }
        return null
    }

    private fun tap(name: String) = ui {
        val v = find(activity.window.decorView) { it.contentDescription?.toString() == name }
        checkNotNull(v) { "No control: $name" }.performClick()
    }

    private fun readerList() =
        find(activity.window.decorView) { it is RecyclerView } as? RecyclerView

    private fun dpOnDevice(value: Int) = (target.resources.displayMetrics.density * value).toInt()

    private data class VisibleRow(val index: Int, val top: Int)

    private fun visibleRow(): VisibleRow? {
        val layout = readerList()?.layoutManager as? LinearLayoutManager ?: return null
        val index = layout.findFirstVisibleItemPosition()
        val first = layout.findViewByPosition(index) ?: return null
        return VisibleRow(index,layout.getDecoratedTop(first))
    }

    private fun readerSnapshot(): String {
        val list = readerList()
        val anchor = desk.leaf?.draftAnchor
        return "mode=" + desk.leaf?.mode +
            "; view=" + visibleRow() +
            "; stored=" + anchor +
            "; viewSize=" + list?.width + "x" + list?.height +
            "; state=" + list?.scrollState +
            "; scrollDown=" + list?.canScrollVertically(1)
    }

    /** Send a complete drag through the device input system, not a ListView setter. */
    private fun swipeDraftUp() {
        val rect = Rect()
        ui {
            check(checkNotNull(readerList()).getGlobalVisibleRect(rect))
            check(rect.height() > 200)
        }
        val x = rect.left + rect.width() * .41f
        val start = rect.top + rect.height() * .84f
        val end = rect.top + rect.height() * .26f
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, y: Float) {
            val e = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
            try {
                e.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("touch event $action rejected",inst.uiAutomation.injectInputEvent(e,true))
            } finally { e.recycle() }
        }
        event(MotionEvent.ACTION_DOWN,start)
        for (i in 1..22) {
            SystemClock.sleep(18)
            event(MotionEvent.ACTION_MOVE,start + (end-start)*i/22)
        }
        // Let the finger come to rest, so fling does not pollute the measured anchor.
        SystemClock.sleep(145)
        event(MotionEvent.ACTION_UP,end)
    }

    private fun saveFixture(name: String, type: String, write: (java.io.OutputStream) -> Unit): Uri {
        val resolver = target.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
        }
        val collection = when {
            type == "image/png" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            android.os.Build.VERSION.SDK_INT >= 29 -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else -> MediaStore.Files.getContentUri("external")
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        owned.add(uri)
        checkNotNull(resolver.openOutputStream(uri)).use(write)
        return uri
    }

    private fun picture(dark: Boolean = false, tall: Boolean = false): Uri {
        val pic = Bitmap.createBitmap(1080, if (tall) 7200 else 1420, Bitmap.Config.ARGB_8888)
        val c = Canvas(pic)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val bg = if (dark) Color.rgb(27,38,42) else Color.rgb(253,250,241)
        val ink = if (dark) Color.WHITE else Color.rgb(20,46,45)
        c.drawColor(bg)
        p.color = Color.rgb(205,61,38)
        c.drawRect(880f,85f,985f,150f,p)
        fun line(text: String, y: Int, size: Float = 50f) {
            p.color = ink
            p.textSize = size
            c.drawText(text, 80f,y.toFloat(),p)
        }
        p.typeface = Typeface.DEFAULT_BOLD
        line("UMI 2026", 194,77f)
        p.typeface = Typeface.DEFAULT
        line("离线识别  繁體中文", 318,64f)
        line("海边书店的夏日来信", 484,68f)
        line("The summer reading room", 569)
        line("把没来得及寄出的明信片，", 762)
        line("夹进第二章的最后一页。", 850)
        line("周日  10:30   南山", 1116)
        if (tall) {
            line("MIDDLE",3000,76f)
            line("ENDPOINT",7020,76f)
        }
        return try {
            saveFixture("umi-sample.png","image/png") {
                assertTrue(pic.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        } finally { pic.recycle() }
    }

    private fun share(uri: Uri, type: String = "image/png") {
        val then = SystemClock.elapsedRealtime()
        val old = desk.leaf
        target.startActivity(base.setAction(Intent.ACTION_SEND).setType(type)
            .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        waitFor("public SEND completion") {
            desk.room == Room.READER && desk.leaf !== old && !desk.busy
        }
        val elapsed = SystemClock.elapsedRealtime() - then
        val result = requireNotNull(desk.leaf)
        File(evidence, "ocr.log").appendText(
            "SEND $type ${elapsed}ms; issue=${result.issue}; text=${result.body}\n"
        )
        assertNull(result.issue)
    }

    @Before fun start() {
        evidence.mkdirs()
        activity = inst.startActivitySync(base.setAction(Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)) as DeskActivity
        ui { if (desk.room != Room.HOME) desk.home() }
    }

    @After fun close() {
        ui { desk.home(); activity.finish() }
        owned.forEach { target.contentResolver.delete(it,null,null) }
    }

    @Test fun offline() {
        shot("01-home")
        val sample = picture()
        share(sample)
        shot("02-origin")
        val body = checkNotNull(desk.leaf).body.filterNot(Char::isWhitespace)
        assertTrue(body, body.contains("2026") && body.contains("识别") && body.contains("體"))
        fun tapFixture(sourceX: Float, sourceY: Float) {
            val loc = IntArray(2)
            ui {
                val surface = find(activity.window.decorView) { it is PageSurface } as PageSurface
                val page = checkNotNull(desk.leaf)
                surface.getLocationOnScreen(loc)
                loc[0] += (sourceX * surface.width / 1080 + page.position.x).toInt()
                loc[1] += (sourceY * surface.width / 1080 + page.position.y).toInt()
            }
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,
                    loc[0].toFloat(),loc[1].toFloat(),0)
                try {
                    e.source = InputDevice.SOURCE_TOUCHSCREEN
                    assertTrue(inst.uiAutomation.injectInputEvent(e,true))
                } finally { e.recycle() }
                SystemClock.sleep(44)
            }
        }
        // Ground truth from picture(): stroked center-left of the first U, not
        // derived from SDK geometry. Before the fix this is outside the OCR box.
        tapFixture(91f,170f)
        waitFor("first character touch selects its real line") { desk.leaf?.picked?.size == 1 }
        val heading = checkNotNull(desk.leaf)
        val selected = checkNotNull(heading.reading).lines[heading.picked.single()]
        assertEquals("UMI2026",selected.text.filterNot(Char::isWhitespace))
        assertTrue("first glyph outside geometry: " + selected.box, selected.box.includes(91f,170f))
        File(evidence,"heading-geometry.log").writeText("touch source=(91,170); selected=" + selected +
            "; blank touch checked at (55,170)\n")
        shot("03-selected")
        tap("复制所选原文 · 1 行")
        val copied = target.getSystemService(ClipboardManager::class.java)
            .primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals(checkNotNull(desk.leaf).output, copied)
        shot("03b-system-copy")
        SystemClock.sleep(6500) // Allow SystemUI's clipboard preview to disappear on its own.
        tap("清除")
        tapFixture(55f,170f)
        SystemClock.sleep(400) // GestureDetector confirms a single tap after its double-tap interval.
        assertTrue(checkNotNull(desk.leaf).picked.isEmpty())
        tap("排版")
        shot("04-type")
        tap("逐行选")
        shot("05-lines")
        tap("返回")
        tap("先裁剪")
        // Only the system picker callback is injected; the crop and recognition paths are real.
        ui { desk.start(listOf(sample), desk.cropFirst) }
        waitFor("crop") { desk.room == Room.CROP && !desk.busy }
        tap("去顶栏")
        shot("06-crop")
        tap("取字")
        waitFor("crop OCR") { !desk.busy }
        assertTrue(desk.leaf?.body.orEmpty().contains("2026"))
        tap("返回")
        tap("二维码")
        val message = "Umi 本机 · 456"
        ui {
            val v = find(activity.window.decorView) { it is EditText } as EditText
            v.setText(message)
        }
        tap("生成二维码")
        waitFor("generate QR") { desk.qrImage != null && !desk.qrBusy }
        shot("07-qr")
        val uri = saveFixture("umi-code.png","image/png") {
            assertTrue(checkNotNull(desk.qrImage).compress(Bitmap.CompressFormat.PNG,100,it))
        }
        ui {
            desk.qrText = ""
            desk.qr(uri)
        }
        waitFor("read QR") { !desk.qrBusy }
        assertEquals(message,desk.qrText)
        SystemClock.sleep(2800) // Capture the later crop without the genuine QR Toast over it.
        tap("返回")
        val tall = picture(tall = true)
        ui { desk.start(listOf(tall), true) }
        waitFor("tall crop") { desk.room == Room.CROP && !desk.busy }
        tap("底部")
        shot("07a-tall-bottom")
        tap("顶部")
        shot("07b-tall-top")
        tap("返回")
        share(tall)
        val longResult = checkNotNull(desk.leaf).body.uppercase().filterNot(Char::isWhitespace)
        assertEquals(1,"MIDDLE".toRegex().findAll(longResult).count())
        assertEquals(1,"ENDPOINT".toRegex().findAll(longResult).count())
        val pdf = saveFixture("umi-proof.pdf","application/pdf") { stream ->
            val doc = PdfDocument()
            try {
                repeat(3) { n ->
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(480, 1650, n+1).create())
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 34f }
                    page.canvas.drawText("TOP", 40f, 150f, paint)
                    page.canvas.drawText("CENTER", 40f, 840f, paint)
                    page.canvas.drawText("BOTTOM", 40f, 1550f, paint)
                    doc.finishPage(page)
                }
                doc.writeTo(stream)
            } finally { doc.close() }
        }
        val local = File.createTempFile("invalid-index-", ".pdf", target.cacheDir)
        try {
            checkNotNull(target.contentResolver.openInputStream(pdf)).use { input ->
                local.outputStream().use { input.copyTo(it) }
            }
            assertEquals(3, Source.pages(local))
            for (index in listOf(-1, 3)) {
                val failure = runCatching { Source.open(local, index) }.exceptionOrNull()
                assertTrue("Invalid page $index must fail as a handled InputProblem", failure is InputProblem)
            }
        } finally { local.delete() }
        val collecting = AtomicBoolean(true)
        val pss = mutableListOf<Long>()
        val sampler = Thread {
            while (collecting.get()) {
                pss += Debug.getPss()
                SystemClock.sleep(120)
            }
        }
        sampler.start()
        try {
            share(pdf,"application/pdf")
        } finally {
            collecting.set(false)
            sampler.join(5000)
            check(!sampler.isAlive && pss.isNotEmpty())
            File(evidence,"pdf-pss-kib.log").writeText(
                "process PSS sampled every ~120ms; max=" + pss.maxOrNull() + " KiB; samples=" + pss
            )
        }
        assertEquals(3,desk.leaves.size)
        for (p in desk.leaves) {
            for (name in listOf("TOP","CENTER","BOTTOM")) {
                assertEquals(p.body,1,name.toRegex().findAll(p.body.uppercase()).count())
            }
        }
        shot("08-pdf")
        tap("编辑")
        ui {
            val v = find(activity.window.decorView) { it is EditText } as EditText
            v.setText((1..160).joinToString("\n") { "第 $it 行  ·  本机校对" })
            v.setSelection(v.length())
        }
        waitFor("manuscript scroll") {
            (find(activity.window.decorView) { it is EditText } as EditText).scrollY > 0
        }
        shot("09-long-edit")
        tap("完成")
        assertTrue(desk.leaf?.body.orEmpty().contains("第 160 行"))
        waitFor("reader viewport after editor") {
            val list = readerList()
            val keyboardVisible = android.os.Build.VERSION.SDK_INT >= 30 &&
                list?.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            !keyboardVisible && list?.canScrollVertically(1) == true && visibleRow() == VisibleRow(0,0)
        }
        val timeline = File(evidence,"reader-scroll.log")
        val epoch = SystemClock.elapsedRealtime()
        fun trace(stage: String, snapshot: String) {
            timeline.appendText((SystemClock.elapsedRealtime()-epoch).toString() +
                "ms " + stage + " " + snapshot + "\n")
        }
        ui { trace("before-swipe",readerSnapshot()) }
        swipeDraftUp()
        waitFor("completed idle touch scroll") {
            val row = visibleRow()
            row != null && (row.index > 0 || row.top < -dpOnDevice(100)) &&
                readerList()?.scrollState == RecyclerView.SCROLL_STATE_IDLE
        }
        shot("09a-swiped")
        lateinit var before: VisibleRow
        ui {
            before = checkNotNull(visibleRow())
            trace("before-switch",readerSnapshot())
            val anchor = checkNotNull(desk.leaf).draftAnchor
            assertEquals("stored anchor must reflect visible viewport",before,VisibleRow(anchor.row,anchor.top))
        }
        tap("原图")
        ui { trace("photo-open",readerSnapshot()) }
        tap("排版")
        var previous = ""
        try {
            waitFor("actual restored reader viewport; expected $before") {
                val current = visibleRow()
                val snapshot = readerSnapshot()
                if (previous != snapshot) {
                    trace("restoring",snapshot)
                    previous = snapshot
                }
                current?.index == before.index && abs(current.top-before.top) <= 2
            }
        } catch (failure: AssertionError) {
            shot("09b-return-failed")
            throw failure
        }
        inst.waitForIdleSync()
        var after: VisibleRow? = null
        ui {
            after = visibleRow()
            trace("final-after",readerSnapshot())
        }
        assertEquals(before.index,after?.index)
        assertTrue("expected $before, got $after",abs(checkNotNull(after).top-before.top) <= 2)
        shot("09b-return")
        val bad = saveFixture("unreadable.png", "image/png") { it.write(byteArrayOf(1,2,3)) }
        ui { desk.start(listOf(sample,bad)) }
        waitFor("partial failure") { !desk.busy }
        assertTrue(desk.leaves[0].done)
        assertNotNull(desk.leaves[1].issue)
        ui { desk.index = 1; activity.showRoom() }
        shot("10-recover")
    }

    @Test fun night() {
        assertTrue(activity.night())
        shot("11-dark-home")
        share(picture(dark = true))
        shot("12-dark")
        val point = IntArray(2)
        ui {
            val v = find(activity.window.decorView) { it is PageSurface } as PageSurface
            v.getLocationOnScreen(point)
            val pos = checkNotNull(desk.leaf).position
            point[0] += (932 * v.width / 1080f + pos.x).toInt()
            point[1] += (110 * v.width / 1080f + pos.y).toInt()
        }
        val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
        val color = bitmap.getPixel(point[0],point[1])
        bitmap.recycle()
        assertTrue("original red swatch changed: $color", abs(Color.red(color)-205) < 10 &&
            abs(Color.green(color)-61) < 10 && abs(Color.blue(color)-38) < 10)
        tap("排版")
        shot("13-dark-type")
    }

    @Test fun narrow() {
        shot("14-narrow")
        share(picture())
        shot("15-narrow-reader")
    }
}
