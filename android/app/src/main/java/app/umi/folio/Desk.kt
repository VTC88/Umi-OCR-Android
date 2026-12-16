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

private val Reading.lengthBudget get() = maxOf(raw.length, aligned.length)

enum class Room { HOME, READER, CROP, HISTORY, QR }
enum class Mode { PHOTO, TYPE, LINES, EDIT, PROOF, ORIGINAL }
enum class Change { SCREEN, PROGRESS, INDEX, QR }

internal class DeskObservers {
    private class Binding(val changed: (Change) -> Unit, val tell: (String) -> Unit)
    private var active: Binding? = null
    val changed get() = active?.changed
    val tell get() = active?.tell

    fun attach(changed: (Change) -> Unit, tell: (String) -> Unit): () -> Unit {
        val binding = Binding(changed, tell)
        active = binding
        // The incoming Activity can start before the outgoing one stops.
        // A late stop must not disconnect the current window.
        return { if (active === binding) active = null }
    }
}

class Leaf(val mark: Long, val key: String = UUID.randomUUID().toString()) {
    var source: Source? = null
    var crop: Box? = null
    var reading: Reading? = null
    var issue: String? = null
    var latin = false
    var smart = true
    var mode = Mode.TYPE
    var showAll = false
    var compare = true
    var compareBox: Box? = null
    var previous: Leaf? = null
    var proposed: Map<Int, String> = emptyMap()
    val accepted = mutableSetOf<Int>()
    var reviewIndex = 0
    var draft: String? = null
    private var legacyText: String? = null
    var position = Viewport()
    data class Anchor(var row: Int = 0, var top: Int = 0)
    val smartAnchor = Anchor()
    val rawAnchor = Anchor()
    val allSmartAnchor = Anchor()
    val allRawAnchor = Anchor()
    val draftAnchor = Anchor()
    val originalAnchor = Anchor()
    var hasSelected = false
    var cursor = -1
    var editScroll = 0
    var lineScroll = 0
    val picked = sortedSetOf<Int>()
    val clean get() = !showAll && reading?.chrome?.isNotEmpty() == true
    fun formatted(r: Reading): String = when {
        clean -> r.body(smart)
        smart -> r.smart
        else -> r.aligned
    }
    val raw get() = reading?.let(::formatted).orEmpty()
    fun reviewedBody(): String? {
        val r = reading ?: return null
        if (draft != null) return null
        val changes = proposed.filterKeys { it in accepted && it in r.lines.indices && (!clean || it !in r.chrome) }
        if (changes.isEmpty()) return null
        val revised = r.copy(lines = r.lines.mapIndexed { i, row ->
            changes[i]?.let { row.copy(text = it) } ?: row
        })
        return formatted(revised)
    }
    val body get() = draft ?: legacyText ?: raw
    // The complete page follows the explicitly requested original view, even
    // if its draft was emptied. Selection narrows single-page actions only.
    val wholePage get() = if (mode == Mode.ORIGINAL) reading?.raw.orEmpty() else body
    val output get() = if (mode != Mode.ORIGINAL && picked.isNotEmpty())
        reading?.text(picked, smart).orEmpty() else wholePage
    val label get() = when {
        mode == Mode.ORIGINAL -> "识别原文"
        picked.isNotEmpty() -> {
            val changed = picked.any { reading?.lines?.getOrNull(it)?.refined == true }
            (if (changed) "所选文字 · " else "所选原文 · ") + picked.size + " 行"
        }
        draft != null -> "编辑稿"
        clean -> "正文"
        else -> "全文"
    }
    val done get() = reading != null || draft != null || legacyText != null
    val available get() = done && body.isNotBlank()
    fun note() = Note(key, System.currentTimeMillis(), body, draft != null, reading, smart, showAll)

    companion object {
        fun reopen(mark: Long, note: Note) = Leaf(mark, note.key).apply {
            reading = note.original
            smart = note.smart
            showAll = note.showAll
            if (note.edited) draft = note.text
            else if (note.original == null) legacyText = note.text
        }
    }
}

/** Snapshot labels and immutable bodies together; later page completions or
 * selection changes cannot alter what a user already agreed to merge. */
class Batch(leaves: List<Leaf>) {
    val pages = leaves.map { it.wholePage }.filter { it.isNotBlank() }
    val originals = leaves.count { it.mode == Mode.ORIGINAL && it.wholePage.isNotBlank() }
    val skipped = leaves.size - pages.size
    fun clipboardText(): String? {
        var bytes = maxOf(0, pages.size - 1) * 2
        for (text in pages) {
            bytes += text.toByteArray(Charsets.UTF_8).size
            if (bytes > MAX_CLIP_BYTES) return null
        }
        return pages.joinToString("\n\n")
    }
}

const val MAX_CLIP_BYTES = 240_000

fun writePages(pages: List<String>, dest: java.io.OutputStream) {
    pages.forEachIndexed { i, text ->
        if (i != 0) { dest.write(10); dest.write(10) }
        dest.write(text.toByteArray(Charsets.UTF_8))
    }
}

class Folio : Application() {
    lateinit var desk: Desk
        private set
    override fun onCreate() {
        super.onCreate()
        desk = Desk(this, installedEngine(this))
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
    private val observers = DeskObservers()
    private val changed get() = observers.changed
    internal val tell get() = observers.tell
    internal fun observe(changed: (Change) -> Unit, tell: (String) -> Unit) =
        observers.attach(changed, tell)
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
    var pendingTxt: List<String>? = null
    var pendingPng: Bitmap? = null
    var cropBox: Box? = null
    private val writes = mutableMapOf<Leaf, Runnable>()
    // Only the in-flight retake owns its predecessor. Never overwrite the live
    // page (or its journal key) to try a new crop or a different language.
    private var retake: Pair<Leaf, Leaf>? = null
    private var checking: Leaf? = null
    val retaking get() = retake != null
    private var fromReader = false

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

    // A tap to open a row can still be waiting on SQLite when the user
    // chooses deletion instead. Invalidate it before displaying a modal.
    fun cancelOpening() {
        if (room == Room.HOME || room == Room.HISTORY) serial++
    }

    fun deleteNote(key: String) {
        if (clearing || (room != Room.HOME && room != Room.HISTORY) || history.none { it.key == key }) return
        cancelOpening()
        journal.delete(key) { removed ->
            history = history.filterNot { it.key == key }
            changed?.invoke(Change.INDEX)
            tell?.invoke(if (removed) "已删除这条记录" else "这条记录已不存在")
        }
    }

    fun openNote(key: String) {
        if (clearing) return
        val from = room
        val ticket = serial
        journal.load(key) { note ->
            if (note == null || from != room || serial != ticket) return@load
            releaseBook()
            leaves += Leaf.reopen(journal.stamp, note)
            room = Room.READER
            screen()
        }
    }

    private fun releaseBook() {
        serial++
        busy = false
        flush()
        retake = null
        checking = null
        fromReader = false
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
        checking?.let {
            it.mode = Mode.TYPE
            checking = null
            status = ""
            screen()
            return
        }
        retake?.let {
            restoreRetake("已停止重新识别")
            return
        }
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
        if (retake?.second === p) {
            restoreRetake(e.explanation())
            return@deliver
        }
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
        if (result.lengthBudget > allowance) throw InputProblem("整批文字过多，请拆成多次导入")
        deliver(token) {
            retake?.takeIf { it.second === p }?.let { (original, _) ->
                if (result.lines.isEmpty()) {
                    restoreRetake("未发现文字")
                    return@deliver
                }
                // A single undo slot per page. Older versions are still subject
                // to the normal 300-note journal retention policy.
                if (original.draft != null || original.reading?.lines?.isNotEmpty() == true) {
                    original.previous = null
                    p.previous = original
                }
                retake = null
            }
            p.reading = result
            p.latin = latin
            p.issue = if (result.lines.isEmpty()) "未发现文字，请试试裁剪或更清晰的图片" else null
            if (result.lines.isNotEmpty() && p.draft == null) save(p)
            if (leaf === p && p.mode != Mode.EDIT) screen() else changed?.invoke(Change.PROGRESS)
        }
        return result.lengthBudget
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
                        val p = Leaf(stamp).apply { this.latin = latin }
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

    fun format(p: Leaf, smart: Boolean = p.smart, showAll: Boolean = p.showAll) {
        if (p !== leaf || p.draft != null || p.reading == null) return
        p.smart = smart
        p.showAll = showAll
        p.cursor = -1
        p.accepted.clear()
        p.reviewIndex = 0
        save(p)
        screen()
    }

    fun recrop() {
        val p = leaf ?: return
        if (busy || p.source == null) return
        cropBox = p.crop
        fromReader = true
        room = Room.CROP
        screen()
    }

    fun abortCrop() {
        if (!fromReader) return home()
        fromReader = false
        cropBox = null
        room = Room.READER
        screen()
    }

    private fun restoreRetake(reason: String) {
        val (old, candidate) = retake ?: return
        retake = null
        val slot = leaves.indexOf(candidate)
        if (slot < 0) return
        leaves[slot] = old
        busy = false
        status = ""
        tell?.invoke(if (old.available || old.draft != null) "$reason，已保留原稿" else reason)
        screen()
    }

    fun swapVersion() {
        val p = leaf ?: return
        val old = p.previous ?: return
        if (busy) return
        flush()
        p.previous = null
        old.previous = p
        leaves[index] = old
        screen()
    }

    fun resume(c: Box, latin: Boolean) {
        val original = leaf ?: return
        val src = original.source ?: return
        if (busy || !c.valid() || c.clip(src.full) != c) return
        flush()
        val isRetry = fromReader || original.done || original.issue != null
        fromReader = false
        val p = if (!isRetry) original else Leaf(journal.stamp).apply {
            source = src
            smart = original.smart
            retake = original to this
            leaves[index] = this
        }
        // Include retained versions in the memory budget. The predecessor of
        // the old page is dropped only on successful recognition.
        val held = leaves.sumOf { item ->
            (item.reading?.lengthBudget ?: 0) + (item.previous?.reading?.lengthBudget ?: 0)
        } + (if (isRetry) original.reading?.lengthBudget ?: 0 else 0)
        val allowance = minOf(MAX_PAGE_TEXT, MAX_SESSION_TEXT - held)
        p.crop = c
        p.latin = latin
        room = Room.READER
        busy = true
        val title = if (isRetry) "正在重新识别" else "正在取字"
        status = title
        val token = ++serial
        screen()
        worker.execute {
            try {
                recognize(token, p, src, c, latin, title, allowance)
            } catch (e: Throwable) {
                failed(token, p, e)
            } finally { finish(token) }
        }
    }

    /** A second reading is evidence, never a silent correction. */
    fun review() {
        val p = leaf ?: return
        val reading = p.reading ?: return
        val source = p.source ?: return
        val crop = p.crop ?: return
        if (busy || p.latin || p.draft != null || !p.available || p.picked.isNotEmpty()) return
        p.mode = Mode.PROOF
        val input = reading.copy(chrome = emptySet())
        val eligible = reading.lines.indices.filter { !p.clean || it !in reading.chrome }
        if (eligible.any { it in p.proposed }) {
            screen()
            return
        }
        busy = true
        checking = p
        status = "正在精校"
        val token = ++serial
        screen()
        worker.execute {
            val result = runCatching {
                proofread(app, source, crop, input, { guard(token) }) { i, n ->
                    progress(token, "正在精校 · $i / $n")
                }
            }
            deliver(token) {
                busy = false
                checking = null
                status = ""
                p.proposed = result.getOrNull().orEmpty()
                if (eligible.none { it in p.proposed }) {
                    p.mode = Mode.TYPE
                    tell?.invoke(result.exceptionOrNull()?.explanation() ?: "未发现可供核对的差异")
                }
                screen()
            }
        }
    }

    fun applyReviewed() {
        val p = leaf ?: return
        if (busy || p.mode != Mode.PROOF) return
        val text = p.reviewedBody() ?: return
        if (text.length > MAX_PAGE_TEXT) {
            tell?.invoke("校对后的文字过多，请分段识别")
            return
        }
        p.picked.clear()
        p.accepted.clear()
        p.proposed = emptyMap()
        edit(p, text)
        flush()
        p.mode = Mode.TYPE
        screen()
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
