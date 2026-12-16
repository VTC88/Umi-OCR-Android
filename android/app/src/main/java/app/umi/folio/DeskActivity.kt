package app.umi.folio

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.*
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File

class DeskActivity : ComponentActivity() {
    val desk get() = (application as Folio).desk
    val ink by lazy { Ink(night()) }
    private lateinit var frame: FrameLayout
    private var detachDesk: (() -> Unit)? = null
    var progress: (() -> Unit)? = null
    var controls: (() -> Unit)? = null
    private var sheet: Dialog? = null
    private var shared: List<Uri>? = null
    val narrow get() = resources.configuration.screenWidthDp < 355 ||
        resources.configuration.fontScale > 1.16f

    private val photos = registerForActivityResult(OpenMultipleDocuments()) { list ->
        if (list.isNotEmpty()) desk.start(list.distinct())
    }
    private val cut = registerForActivityResult(OpenDocument()) {
        it?.let { uri -> desk.start(listOf(uri), true) }
    }
    private val qr = registerForActivityResult(OpenDocument()) { it?.let { uri -> desk.qr(uri) } }
    private val pdf = registerForActivityResult(OpenDocument()) { it?.let { uri -> desk.start(listOf(uri)) } }
    private val camera = registerForActivityResult(TakePicture()) { ok ->
        val uri = desk.pendingCamera
        val file = desk.cameraFile
        desk.pendingCamera = null
        desk.cameraFile = null
        if (ok && uri != null) {
            if (desk.cameraQr) desk.qr(uri, file) else desk.start(listOf(uri), desk.cameraCrop, file)
        } else file?.delete()
    }
    private val txt = registerForActivityResult(CreateDocument("text/plain")) { uri ->
        val text = desk.pendingTxt
        desk.pendingTxt = null
        if (uri != null && text != null) write(uri) { writePages(text, it) }
    }
    private val png = registerForActivityResult(CreateDocument("image/png")) { uri ->
        val image = desk.pendingPng
        desk.pendingPng = null
        if (uri != null && image != null) write(uri) {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !ink.dark
            isAppearanceLightNavigationBars = !ink.dark
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        frame = FrameLayout(this).apply { setBackgroundColor(ink.desk) }
        ViewCompat.setOnApplyWindowInsetsListener(frame) { v, info ->
            val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or
                WindowInsetsCompat.Type.displayCutout()
            val insets = info.getInsets(types)
            v.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            info
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) frame.isForceDarkAllowed = false
        setContentView(frame)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        state?.getString("camera")?.let {
            if (desk.pendingCamera == null && it.matches(Regex("capture-[0-9]+\\.jpg"))) {
                val f = File(cacheDir, "captures/$it")
                desk.cameraFile = f
                desk.pendingCamera = uriFor(f)
                desk.cameraQr = state.getBoolean("qr")
                desk.cameraCrop = state.getBoolean("crop")
                if (desk.cameraQr) desk.room = Room.QR
            }
        }
        if (state == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            handle(intent)
        }
        intent = Intent(Intent.ACTION_MAIN)
    }

    override fun onNewIntent(value: Intent) {
        super.onNewIntent(value)
        handle(value)
        intent = Intent(Intent.ACTION_MAIN)
    }

    private fun handle(value: Intent) {
        if (value.action !in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val list = runCatching {
            buildSet {
                if (value.action == Intent.ACTION_SEND_MULTIPLE) {
                    value.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { addAll(it) }
                } else value.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { add(it) }
                val clip = value.clipData
                if (clip != null) {
                    for (i in 0 until minOf(clip.itemCount, MAX_ITEMS+1)) {
                        clip.getItemAt(i).uri?.let { add(it) }
                    }
                }
            }.filter { it.scheme == ContentResolver.SCHEME_CONTENT && it.authority != "$packageName.captures" }
        }.getOrDefault(emptyList())
        if (list.isEmpty()) return toast("这次分享没有可读的图片或 PDF")
        if (list.size > MAX_ITEMS) return toast("一次最多接收 100 项")
        dismiss()
        if (desk.busy || desk.room == Room.CROP) {
            shared = list
            confirm("接收新文件？", "当前任务将停止，已保存的记录仍可查看。", "接收") {
                shared?.let { desk.start(it) }
                shared = null
            }
        } else desk.start(list)
    }

    override fun onStart() {
        super.onStart()
        detachDesk = desk.observe(changed = {
            when (it) {
                Change.SCREEN -> showRoom()
                Change.PROGRESS -> progress?.invoke()
                Change.INDEX -> if (desk.room == Room.HOME || desk.room == Room.HISTORY) controls?.invoke()
                Change.QR -> controls?.invoke()
            }
        }, tell = ::toast)
        showRoom(false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("camera", desk.cameraFile?.name)
        outState.putBoolean("qr", desk.cameraQr)
        outState.putBoolean("crop", desk.cameraCrop)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        desk.flush()
        detachDesk?.invoke()
        detachDesk = null
        super.onStop()
    }

    override fun onDestroy() {
        sheet?.dismiss()
        super.onDestroy()
    }

    fun back() {
        when {
            desk.room == Room.HOME -> finish()
            desk.room == Room.CROP -> desk.abortCrop()
            desk.room == Room.READER && desk.leaf?.mode == Mode.PROOF -> {
                if (desk.busy) desk.cancel() else {
                    desk.leaf?.accepted?.clear()
                    desk.leaf?.mode = Mode.TYPE
                    showRoom(false)
                }
            }
            desk.retaking -> desk.cancel()
            desk.room == Room.READER && desk.leaf?.mode == Mode.ORIGINAL -> {
                desk.leaf?.mode = Mode.TYPE
                showRoom(false)
            }
            desk.room == Room.READER && desk.leaf?.mode == Mode.EDIT -> {
                desk.leaf?.mode = Mode.TYPE
                desk.flush()
                showRoom()
            }
            desk.busy -> confirm("停止取字？", "已完成的页面会保留在本机记录。", "停止并返回") { desk.home() }
            else -> desk.home()
        }
    }

    fun showRoom(animate: Boolean = true) {
        if (!::frame.isInitialized || isDestroyed) return
        val edit = desk.room == Room.READER && desk.leaf?.mode == Mode.EDIT
        if (currentFocus is EditText && !edit) {
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(frame.windowToken, 0)
        }
        progress = null
        controls = null
        frame.setBackgroundColor(if (desk.room == Room.READER) ink.paper else ink.desk)
        frame.removeAllViews()
        val main = when (desk.room) {
            Room.HOME -> home()
            Room.READER -> reader()
            Room.CROP -> crop()
            Room.HISTORY -> history()
            Room.QR -> qrRoom()
        }
        val maxWidth = if (desk.room == Room.READER || desk.room == Room.CROP ||
            resources.configuration.screenWidthDp < 570) MATCH else dp(570)
        frame.addView(main, FrameLayout.LayoutParams(maxWidth, MATCH, Gravity.CENTER))
        if (animate && ValueAnimator.areAnimatorsEnabled() && !edit) {
            main.alpha = .6f
            main.translationY = dp(9).toFloat()
            main.animate().translationY(0f).alpha(1f).setDuration(210).start()
        }
    }

    fun text(value: String, size: Float = 16f, color: Int = ink.type, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    fun chip(
        name: String, bg: Int = Color.TRANSPARENT, fg: Int = ink.type,
        icon: Mark? = null, size: Float = 15f, run: () -> Unit
    ) = row().apply {
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        gravity = Gravity.CENTER
        pad(if (narrow) 6 else 10, 7)
        background = ripple(bg, 14)
        if (icon != null) put(Symbol(context, icon, fg), dp(22), dp(22))
        if (name.isNotEmpty()) {
            if (icon != null) gap(7)
            put(text(name, size, fg, true).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, WRAP)
        }
        contentDescription = name
        isFocusable = true
        setOnClickListener { run() }
    }

    fun icon(mark: Mark, label: String, run: () -> Unit) =
        chip("", icon = mark, run = run).apply {
            contentDescription = label
            tooltipText = label
        }

    fun header(title: String, action: View? = null) = row().apply {
        put(icon(Mark.BACK, "返回", ::back), dp(48))
        put(text(title, 19f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, 0, WRAP, 1f)
        if (action != null) put(action, WRAP)
    }

    fun scroll(content: View) = ScrollView(this).apply {
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        isFillViewport = true
        addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    fun toast(s: String) = Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show()

    fun confirm(title: String, details: String, yes: String, action: () -> Unit) {
        drawer(title) {
            put(text(details, 15f, ink.note).apply { pad(10, 8) })
            put(chip(yes, ink.cta, ink.over) { dismiss(); action() }, top = 12)
            put(chip("取消") { dismiss() })
        }
    }

    fun dismiss() { sheet?.dismiss() }

    fun drawer(title: String, build: LinearLayout.() -> Unit) {
        dismiss()
        val container = column().apply {
            pad(18, 14)
            put(row().apply {
                put(text(title, 21f, bold = true).apply { pad(10,0) }, 0, WRAP, 1f)
                put(icon(Mark.CROSS, "关闭") { dismiss() }, dp(48))
            })
            gap(10)
            build()
        }
        sheet = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(scroll(container))
            setCanceledOnTouchOutside(true)
            show()
            window?.apply {
                setGravity(Gravity.BOTTOM)
                setLayout(MATCH, WRAP)
                setBackgroundDrawable(round(ink.paper, 24))
                navigationBarColor = ink.paper
                setDimAmount(.29f)
            }
        }
    }

    private fun safeLaunch(run: () -> Unit) {
        try { run() } catch (_: Exception) { toast("设备没有可用的应用，请从系统分享文件") }
    }

    fun pick() = safeLaunch {
        if (desk.cropFirst) cut.launch(arrayOf("image/*")) else photos.launch(arrayOf("image/*"))
    }
    fun pickPdf() = safeLaunch { pdf.launch(arrayOf("application/pdf")) }
    fun pickCode() = safeLaunch { qr.launch(arrayOf("image/*")) }
    private fun uriFor(f: File) = FileProvider.getUriForFile(this, "$packageName.captures", f)

    fun snap(code: Boolean) {
        try {
            val dir = File(cacheDir, "captures").apply { mkdirs() }
            val f = File.createTempFile("capture-", ".jpg", dir)
            val uri = uriFor(f)
            desk.cameraFile = f
            desk.cameraQr = code
            desk.cameraCrop = desk.cropFirst
            desk.pendingCamera = uri
            camera.launch(uri)
        } catch (_: Exception) {
            desk.cameraFile?.delete()
            desk.cameraFile = null
            desk.pendingCamera = null
            toast("未找到可用相机，请从相册选图")
        }
    }

    fun copyText(value: String) {
        if (value.isEmpty()) return toast("当前没有可复制的文字")
        if (value.toByteArray().size > MAX_CLIP_BYTES) return offerTxt(value)
        try {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), value))
            frame.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (android.os.Build.VERSION.SDK_INT < 33) toast("已复制")
        } catch (_: Exception) { toast("无法复制，请改用导出 TXT") }
    }

    fun shareText(value: String) {
        if (value.isEmpty()) return toast("当前没有可分享的文字")
        if (value.toByteArray().size > 180_000) return offerTxt(value)
        safeLaunch {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, value)
            }, "分享文字"))
        }
    }

    private fun offerTxt(value: String) = confirm("文字过长", "超出系统传输限制。可以将当前文字保存为 TXT 文件。", "导出 TXT") {
        saveText(value)
    }

    fun saveText(value: String) = savePages(listOf(value))

    fun savePages(pages: List<String>) = safeLaunch {
        desk.pendingTxt = pages
        txt.launch("${getString(R.string.app_name)}-${System.currentTimeMillis()}.txt")
    }

    fun saveImage(image: Bitmap) = safeLaunch {
        desk.pendingPng = image
        png.launch("${getString(R.string.app_name)}-QR.png")
    }

    private fun write(uri: Uri, action: (java.io.OutputStream) -> Unit) {
        val app = application
        desk.files.execute {
            val ok = runCatching {
                require(uri.scheme == "content")
                checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use(action)
            }.isSuccess
            runOnUiThread { toast(if (ok) "已导出" else "导出失败，请重新选择位置") }
        }
    }
}
