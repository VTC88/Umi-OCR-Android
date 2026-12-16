package app.umi.folio

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import org.junit.Test

/** Run only from the compatibility test APK on disposable CI. The R8 lab APK
 * is the separate, uninstrumented recipient of a real, temporary URI grant. */
class V6ExternalSmokeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val senderContext = inst.targetContext
    private val lab = "app.umi.qingmiao.lab"
    private val proof = File(senderContext.cacheDir, "proof").apply { mkdirs() }

    private fun capture(name: String) {
        val screenshot = checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            File(proof, name).outputStream().use {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { screenshot.recycle() }
    }

    private fun resultVisible(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        if (node.packageName?.toString() == lab && node.isVisibleToUser &&
            node.text?.filterNot { it.isWhitespace() }?.toString() == "库存12.4万元") {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            return !bounds.isEmpty
        }
        return (0 until node.childCount).any { resultVisible(node.getChild(it)) }
    }

    @Test fun shareSyntheticImageToShrunkStandaloneV6() {
        check(senderContext.packageName == "app.umi.folio")
        check(Build.VERSION.SDK_INT == 35)
        val fixture = Base64.decode(checkNotNull(InstrumentationRegistry.getArguments()
            .getString("syntheticPng")), Base64.NO_WRAP)
        val hash = MessageDigest.getInstance("SHA-256").digest(fixture)
            .joinToString("") { "%02x".format(it) }
        check(hash == "dee71eeee6d26d1965ccff1b8a3e5ac92e42c1c5bbed60a2869cf7caa69d2069")
        val chooser = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val resolver = senderContext.contentResolver
        val uri = checkNotNull(resolver.insert(chooser, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "qingmiao-v6-ci-fixture.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(fixture) }
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            // Put the sender in the foreground before requesting the external activity.
            val sender = inst.startActivitySync(Intent(senderContext, DeskActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            inst.runOnMainSync {
                sender.startActivity(Intent(Intent.ACTION_SEND).setType("image/png")
                    .setComponent(ComponentName(lab, "app.umi.folio.DeskActivity"))
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .apply { clipData = ClipData.newRawUri("synthetic OCR fixture", uri) }
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
            val until = SystemClock.elapsedRealtime() + 90_000L
            while (SystemClock.elapsedRealtime() < until) {
                val root = inst.uiAutomation.rootInActiveWindow
                if (root?.packageName?.toString() == lab && resultVisible(root)) {
                    capture("qingmiao-v6-lab-result.png")
                    Log.i("FolioExternalV6", "VISIBLE_RESULT 库存12.4万元 package=$lab")
                    return
                }
                SystemClock.sleep(350L)
            }
            error("No visible OCR result from $lab in 90 s")
        } catch (failure: Throwable) {
            runCatching { capture("qingmiao-v6-lab-failure.png") }
            throw failure
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
