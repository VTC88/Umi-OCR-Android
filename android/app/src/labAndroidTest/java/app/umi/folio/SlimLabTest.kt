package app.umi.folio

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Test

/** Offline test-only build. Exercises secondary engines as well as the
 * APK's extracted native libraries, without a network request or personal image. */
class SlimLabTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext

    @Test fun releaseContract() {
        check(app.packageName == "app.umi.qingmiao.lab")
        val pkg = app.packageManager.getPackageInfo(app.packageName, 0)
        check(pkg.versionName == "2.1.0")
        @Suppress("DEPRECATION")
        check(pkg.versionCode == 20100)
        check(Process.is64Bit())
        check(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0)
        check(app.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
        for (lib in listOf("libmlkit_google_ocr_pipeline.so", "libonnxruntime.so", "libonnxruntime4j_jni.so")) {
            val f = File(app.applicationInfo.nativeLibraryDir, lib)
            check(f.canRead() && f.length() > 0) { lib }
            Log.i("SlimLab", "$lib: ${f.length()}")
        }
    }

    @Test fun originalQrRoundTrip() {
        val payload = "青山 12.4 ABC"
        val image = Qr.make(payload)
        try { check(Qr.find(image) == payload) } finally { image.recycle() }
    }

    @Test fun bundledLatin() {
        val image = Bitmap.createBitmap(640, 160, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.WHITE)
            Canvas(image).drawText("HELLO 1234", 24f, 112f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 88f
            })
            val text = installedEngine(app).read(image, true).joinToString("") { it.text }
            Log.i("SlimLab", "Latin=$text")
            check(text.filterNot(Char::isWhitespace) == "HELLO1234")
        } finally { image.recycle() }
    }

    @Test fun proofLoadsAndKeepsUserText() {
        val f = File.createTempFile("proof-", ".png", app.cacheDir)
        try {
            inst.context.assets.open("v6-smoke.png").use { png ->
                f.outputStream().use { png.copyTo(it) }
            }
            val source = Source.open(f, 0)
            val start = "库存12.4万元"
            val read = Reading(listOf(Line(start, source.full)), setOf(0))
            var checked = 0
            val changes = proofread(app, source, source.full, read, {}) { n, total ->
                check(n == 1 && total == 1)
                checked++
            }
            Log.i("SlimLab", "v4 rows=$checked, proposals=${changes.size}")
            check(checked == 1 && read.raw == start)
        } finally { f.delete() }
    }
}
