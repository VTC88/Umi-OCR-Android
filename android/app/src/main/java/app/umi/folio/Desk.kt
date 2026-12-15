package app.umi.folio

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

enum class Room { HOME, READER, CROP, HISTORY, QR }
enum class Mode { PHOTO, TYPE, LINES, EDIT }
enum class Change { SCREEN, PROGRESS, INDEX, QR }

class Leaf(val mark: Long, val key: String = UUID.randomUUID().toString()) {
    var source: Source? = null
    var crop: Box? = null
    var reading: Reading? = null
    var issue: String? = null
    var latin = false
    var smart = true
    var mode = Mode.PHOTO
    var draft: String? = null
    var position = Viewport()
    data class Anchor(var row: Int = 0, var top: Int = 0)
    val smartAnchor = Anchor()
    val rawAnchor = Anchor()
    val draftAnchor = Anchor()
    var hasSelected = false
    var cursor = -1
    var editScroll = 0
    var lineScroll = 0
    val picked = sortedSetOf<Int>()
    val raw get() = reading?.let { if (smart) it.smart else it.raw }.orEmpty()
    val body get() = draft ?: raw
    val output get() = if (picked.isNotEmpty()) reading?.text(picked, smart).orEmpty() else body
    val label get() = when {
        picked.isNotEmpty() -> "所选原文 · " + picked.size + " 行"
        draft != null -> "编辑稿"
        else -> "全文"
    }
    val done get() = reading != null || draft != null
    fun note() = Note(key, System.currentTimeMillis(), body, draft != null)
}

class Folio : Application() {
    lateinit var desk: Desk
        private set
    override fun onCreate() {
        super.onCreate()
        desk = Desk(this, BundledText())
    }
}

/** Main-thread single writer. Decoders and ML never own a View or mutate page state.
 * A ticket is invalidated synchronously before cancel/clear, before any queued UI event. */
class Desk(private val app: Application, private val engine: OcrEngine) {
    val journal = Journal(app)
    private val worker = Executors.newSingleThreadExecutor()
    val files = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val root = File(app.cacheDir, "sessions")
    private var folder: File? = null
    @Volatile private var serial = 0L
    var changed: ((Change) -> Unit)? = null
    var tell: ((String) -> Unit)? = null
    var room = Room.HOME
    val leaves = mutableListOf<Leaf>()
    var index = 0
    val leaf get() = leaves.getOrNull(index)
    var busy = false
        private set
    var status = ""
    var history = emptyList<Note>()
    var clearing = false
    var cropFirst = false
    var onlyLatin = false
    var pendingCamera: Uri? = null
    var cameraFile: File? = null
    var cameraQr = false
    var cameraCrop = false
    var qrText = ""
    var qrImage: Bitmap? = null
    var qrBusy = false
    private var qrJob = 0L
    var pendingTxt: String? = null
    var pendingPng: Bitmap? = null
    var cropBox: Box? = null
    private val writes = mutableMapOf<Leaf, Runnable>()

    init {
        journal.failure = {
            clearing = false
            tell?.invoke("无法写入或读取本机记录，请检查存储空间")
            changed?.invoke(Change.INDEX)
        }
        worker.execute {
            root.deleteRecursively()
            val expiry = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            for (name in listOf("captures", "qr")) {
                File(app.cacheDir,name).listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.delete() }
            }
            runCatching { engine.warm() }
        }
        refresh()
    }

    private fun screen() = changed?.invoke(Change.SCREEN)

    fun refresh() = journal.list {
        history = it
        changed?.invoke(Change.INDEX)
    }

    private fun save(p: Leaf) {
        if (p.mark != journal.stamp || !p.done) return
        journal.save(p.mark, p.note()) {
            if (room == Room.HOME || room == Room.HISTORY) refresh()
        }
    }

    fun edit(p: Leaf, text: String) {
        if (p.mark != journal.stamp || p !in leaves) return
        p.draft = text
        writes.remove(p)?.let(main::removeCallbacks)
        val task = Runnable { writes.remove(p); save(p) }
        writes[p] = task
        main.postDelayed(task, 350)
    }

    fun flush() {
        writes.forEach { (p, runnable) ->
            main.removeCallbacks(runnable)
            save(p)
        }
        writes.clear()
    }

    fun clear() {
        if (clearing) return
        clearing = true
        for (task in writes.values) main.removeCallbacks(task)
        writes.clear()
        releaseBook()
        journal.clear {
            history = emptyList()
            clearing = false
            tell?.invoke("本机记录已清空")
            changed?.invoke(Change.INDEX)
            refresh()
        }
    }

    fun openNote(key: String) {
        val from = room
        val ticket = serial
        journal.load(key) { note ->
            if (note == null || from != room || serial != ticket) return@load
            releaseBook()
            leaves += Leaf(journal.stamp, key).apply {
                draft = note.text
                mode = Mode.TYPE
            }
            room = Room.READER
            screen()
        }
    }

    private fun releaseBook() {
        serial++
        busy = false
        flush()
        leaves.clear()
        index = 0
        cropBox = null
        status = ""
        val old = folder
        folder = null
        if (old != null) worker.execute { old.deleteRecursively() }
    }

    fun home() {
        releaseBook()
        qrJob++
        qrBusy = false
        qrImage = null
        qrText = ""
        room = Room.HOME
        refresh()
        screen()
    }

    fun cancel() {
        serial++
        busy = false
        status = "已停止 · 已完成的页面仍可使用"
        leaves.forEach { if (!it.done && it.issue == null) it.issue = "已取消" }
        if (leaves.isEmpty()) leaves.add(Leaf(journal.stamp).apply { issue = "已取消" })
        changed?.invoke(if (leaf?.done == true) Change.PROGRESS else Change.SCREEN)
    }

    private fun deliver(token: Long, operation: () -> Unit) {
        main.post { if (serial == token) operation() }
    }

    private fun guard(token: Long) {
        if (serial != token) throw CancellationException()
    }

    private fun progress(token: Long, message: String) = deliver(token) {
        status = message
        changed?.invoke(Change.PROGRESS)
    }

    private fun finish(token: Long) = deliver(token) {
        busy = false
        status = ""
        changed?.invoke(Change.PROGRESS)
    }

    private fun attach(token: Long, p: Leaf, src: Source?, crop: Box?) = deliver(token) {
        p.source = src
        p.crop = crop
        leaves.add(p)
        if (leaf === p) screen() else changed?.invoke(Change.PROGRESS)
    }

    private fun failed(token: Long, p: Leaf, e: Throwable) = deliver(token) {
        p.issue = e.explanation()
        if (p.source == null) p.mode = Mode.TYPE
        if (leaf === p) screen() else changed?.invoke(Change.PROGRESS)
    }

    private fun recognize(
        token: Long, p: Leaf, src: Source, c: Box, latin: Boolean, title: String, allowance: Int
    ): Int {
        val result = readPage(engine, src, c, latin, { guard(token) }) { part, total ->
            progress(token, if (total == 1) title else "$title  ·  $part / $total 段")
        }
        guard(token)
        if (result.raw.length > allowance) throw InputProblem("整批文字过多，请拆成多次导入")
        deliver(token) {
            p.reading = result
            p.latin = latin
            p.issue = if (result.lines.isEmpty()) "未发现文字，请试试裁剪或更清晰的图片" else null
            if (result.lines.isNotEmpty() && p.draft == null) save(p)
            if (leaf === p && p.mode != Mode.EDIT) screen() else changed?.invoke(Change.PROGRESS)
        }
        return result.raw.length
    }

    fun start(uris: List<Uri>, crop: Boolean = false, capture: File? = null) {
        if (uris.isEmpty() || clearing) return
        if (uris.size > MAX_ITEMS) {
            tell?.invoke("一次最多导入 100 个文件")
            return
        }
        releaseBook()
        val dir = File(root, UUID.randomUUID().toString())
        folder = dir
        room = Room.READER
        busy = true
        status = "正在读取"
        val token = serial
        val stamp = journal.stamp
        val latin = onlyLatin
        screen()
        worker.execute {
            val incoming = Incoming(app.contentResolver, dir)
            var count = 0
            var remaining = MAX_SESSION_TEXT
            try {
                for (uri in uris) {
                    guard(token)
                    var f: File
                    var pages: Int
                    try {
                        f = incoming.copy(uri) { guard(token) }
                        pages = Source.pages(f)
                        if (count + pages > MAX_PAGES) throw InputProblem("每批至多 300 页，请分次导入")
                    } catch (e: Exception) {
                        val p = Leaf(stamp)
                        attach(token, p, null, null)
                        failed(token, p, e)
                        continue
                    }
                    for (i in 0 until pages) {
                        guard(token)
                        count++
                        val p = Leaf(stamp)
                        var attached = false
                        try {
                            val src = Source.open(f, i)
                            attach(token, p, src, src.full)
                            attached = true
                            if (crop && uris.size == 1 && pages == 1 && !src.isPdf) {
                                deliver(token) {
                                    busy = false
                                    room = Room.CROP
                                    cropBox = src.full
                                    screen()
                                }
                                return@execute
                            }
                            val title = if (pages > 1) "第 ${i + 1} / $pages 页"
                                else if (uris.size > 1) "第 $count 项" else "正在取字"
                            remaining -= recognize(token, p, src, src.full, latin, title, remaining)
                        } catch (e: Throwable) {
                            if (e is CancellationException) throw e
                            if (!attached) attach(token, p, null, null)
                            failed(token, p, e)
                            if (e is OutOfMemoryError) return@execute
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Intentionally drop pending items. All committed leaves survive.
            } catch (e: Throwable) {
                val p = Leaf(stamp)
                attach(token, p, null, null)
                failed(token, p, e)
            } finally {
                capture?.delete()
                finish(token)
            }
        }
    }

    fun resume(c: Box, latin: Boolean) {
        val p = leaf ?: return
        val src = p.source ?: return
        if (busy || p.draft != null) return
        p.crop = c
        p.position = Viewport()
        p.mode = Mode.PHOTO
        p.issue = null
        p.reading = null
        p.picked.clear()
        room = Room.READER
        busy = true
        status = "正在取字"
        val token = ++serial
        screen()
        worker.execute {
            try {
                recognize(token, p, src, c, latin, status, MAX_PAGE_TEXT)
            } catch (e: Throwable) {
                failed(token, p, e)
            } finally { finish(token) }
        }
    }

    fun qr(uri: Uri? = null, capture: File? = null) {
        val value = qrText
        val ticket = ++qrJob
        qrBusy = true
        changed?.invoke(Change.QR)
        files.execute {
            val out = runCatching {
                if (uri == null) value to Qr.make(value)
                else {
                    val f = Incoming(app.contentResolver, File(app.cacheDir, "qr")).copy(uri) {}
                    try {
                        val src = Source.open(f, 0)
                        val bmp = src.decode(src.full, sampling(src.full, 2048, previewBudget))
                        try { Qr.find(bmp) to null } finally { bmp.recycle() }
                    } finally { f.delete() }
                }
            }
            capture?.delete()
            main.post {
                if (ticket != qrJob || room != Room.QR) return@post
                qrBusy = false
                out.onSuccess { (text, bitmap) ->
                    qrText = text
                    qrImage = bitmap
                    if (bitmap == null) tell?.invoke("已读取内容，不会自动打开链接")
                    screen()
                }.onFailure {
                    tell?.invoke(it.explanation())
                    changed?.invoke(Change.QR)
                }
            }
        }
    }
}
