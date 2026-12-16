package app.umi.folio

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.util.UUID

/** Isolated preview or dedicated lab package on a disposable test device only. One actual
 * shared PNG, full native OCR, display and system clipboard; no fake engine. */
class V6SmokeTest {
    @Test fun shareReadCopy() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        // Never target the user's release install, even by accident.
        when (inst.context.packageName) {
            "app.umi.qingmiao.lab.test" ->
                check(app.packageName == "app.umi.qingmiao.lab")
            "app.umi.folio.qingmiao.v6.test" ->
                check(app.packageName == "app.umi.folio.qingmiao.v6")
            else -> error("Smoke test requires a disposable preview or lab install")
        }
        check(installedEngine(app) is V6Engine)
        val desk = (app.applicationContext as Folio).desk
        val resolver = app.contentResolver
        val name = UUID.randomUUID().toString().replace("-", "") + ".png"
        val uri = if (Build.VERSION.SDK_INT >= 29) {
            checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                }))
        } else Uri.parse("content://${app.packageName}.test.journey/$name")
        var activity: DeskActivity? = null
        fun find(v: View, matches: (View) -> Boolean): View? {
            if (matches(v)) return v
            if (v is ViewGroup) for (i in 0 until v.childCount)
                find(v.getChildAt(i), matches)?.let { return it }
            return null
        }
        try {
            inst.context.assets.open("v6-smoke.png").use { png ->
                checkNotNull(resolver.openOutputStream(uri)).use { png.copyTo(it) }
            }
            val started = SystemClock.elapsedRealtime()
            val screen = inst.startActivitySync(Intent(app, DeskActivity::class.java)
                .setAction(Intent.ACTION_SEND).setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)) as DeskActivity
            activity = screen
            var success = false
            var failure: String? = null
            while (!success && failure == null && SystemClock.elapsedRealtime() - started < 600_000L) {
                inst.runOnMainSync {
                    runCatching {
                        if (desk.busy || desk.room != Room.READER) return@runCatching
                        val leaf = desk.leaf ?: return@runCatching
                        check(leaf.issue == null) { leaf.issue.orEmpty() }
                        val result = leaf.reading ?: return@runCatching
                        check(result.raw.filterNot { it.isWhitespace() } == "库存12.4万元") { result.raw }
                        check(result.refinedCount == 0 && result.lines.size == 1)
                        val box = result.lines.single().box
                        check(box.includes(30f, 48f) && box.includes(230f, 48f))
                        val view = screen.window.decorView
                        find(view) { it is TextView && it.isShown && it.isTextSelectable &&
                            it.text.toString() == result.raw } ?: return@runCatching
                        val copy = find(view) { it.isShown && it.contentDescription == "复制全文" }
                            ?: return@runCatching
                        if (!screen.hasWindowFocus()) return@runCatching
                        check(copy.performClick())
                        val clip = app.getSystemService(ClipboardManager::class.java)
                        check(clip.primaryClip?.getItemAt(0)?.text?.toString() == result.raw)
                        Log.i("FolioV6Smoke", "SEND -> raw=${result.raw}, box=$box -> displayed=clipboard; " +
                            "pid=${android.os.Process.myPid()} took=${SystemClock.elapsedRealtime() - started}ms")
                        success = true
                    }.onFailure { failure = it.toString() }
                }
                if (!success) SystemClock.sleep(400)
            }
            check(success) { failure ?: "V6 SEND/display/copy timeout: ${desk.status}" }
        } finally {
            inst.runOnMainSync { desk.home(); activity?.finish() }
            resolver.delete(uri, null, null)
        }
    }
}
