package app.umi.folio

import android.graphics.Color
import android.graphics.Typeface
import android.text.InputFilter
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.widget.doAfterTextChanged

fun DeskActivity.reader(): View {
    val p = desk.leaf
    val root = column().apply { pad(if (narrow) 10 else 14, 6) }
    val tools = column()
    val page = row()
    val strip = row()
    val title = text("取字", 19f, bold = true)
    val editing = p?.mode == Mode.EDIT
    root.put(row().apply {
        put(icon(Mark.BACK, "返回", ::back), dp(48))
        put(title, 0, WRAP, 1f)
        if (p != null && p.done && !editing) {
            put(icon(Mark.MORE, "分享和导出") { actions(p) }, dp(48))
        }
        if (editing) put(chip("完成", ink.band, ink.green) { back() }, WRAP)
    })
    root.put(page)
    val stage = FrameLayout(this).apply {
        background = round(ink.tea, 16)
        clipToOutline = true
    }
    root.put(stage, MATCH, 0, 1f, top = 5)
    root.put(strip)
    root.put(tools)
    fun updatePage() {
        title.text = when {
            editing -> "编辑稿"
            p?.source == null && p?.draft != null -> "本机存稿"
            p?.latin == true -> "拉丁文字"
            else -> "取字"
        }
        page.removeAllViews()
        if (desk.busy || desk.leaves.size > 1 || desk.status.isNotEmpty()) {
            if (desk.leaves.size > 1) {
                page.put(chip("${desk.index+1} / ${desk.leaves.size} 页", ink.tea,
                    ink.green, size = 13f, run = ::switcher), WRAP)
            }
            page.put(text(desk.status.ifEmpty { "点页码切换" }, 13f, ink.note).apply {
                pad(7,3)
                maxLines = 2
            }, 0, WRAP, 1f)
            if (desk.busy) page.put(chip("停止", fg = ink.warn) { desk.cancel() }, WRAP)
        }
        if (p?.issue != null && !desk.busy && p.source != null && p.draft == null && !editing) {
            strip.removeAllViews()
            strip.put(chip("仅重试拉丁文字", ink.tea, ink.green) {
                desk.resume(requireNotNull(p.crop), true)
            }, 0, WRAP, 1f)
        }
    }
    progress = ::updatePage
    updatePage()
    if (p == null) {
        stage.addView(text("正在铺开原稿…", 16f, ink.note).apply { gravity = Gravity.CENTER })
        return root
    }
    val status = text("", 13f, ink.note).apply {
        gravity = Gravity.CENTER
        pad(4,8)
    }
    val tabs = row()
    val pickup = row()
    fun open(mode: Mode) {
        if (p.mode == mode) return
        p.mode = mode
        showRoom()
    }
    fun updateTools() {
        pickup.removeAllViews()
        tabs.removeAllViews()
        if (editing) return
        val conflicts = p.reading?.conflicts.orEmpty()
        if (conflicts.isNotEmpty()) {
            status.setTextColor(ink.warn)
            status.minimumHeight = dp(48)
            status.background = ripple(ink.paper)
            status.setOnClickListener {
                drawer("分段核对 · 候选原文") {
                    put(text("同一位置出现不同残文，正文暂采用较长结果。点击可复制，退出工作台前请校对。", 14f, ink.note).apply { pad(12) })
                    conflicts.forEach { (a,b) ->
                        put(text("原图位置 · 纵坐标 " + a.box.t + " px", 13f, ink.green).apply { pad(12) })
                        put(chip("上片  " + a.text, ink.tea) { copyText(a.text) })
                        put(chip("下片  " + b.text, ink.tea) { copyText(b.text) }, top = 5)
                    }
                }
            }
        }
        status.text = when {
            p.issue != null -> p.issue
            conflicts.isNotEmpty() -> "分段核对 · " + conflicts.size + " 处残文有分歧，点击查看"
            p.picked.isNotEmpty() -> "已选 " + p.picked.size + " 行原文" +
                if (p.draft != null) " · 编辑稿另存" else ""
            p.reading?.lines?.any { it.clipped } == true -> "文字紧贴分段边缘 · 请核对原图"
            p.mode == Mode.PHOTO && p.hasSelected -> "原图  ·  " + p.reading?.lines.orEmpty().size + " 行"
            p.mode == Mode.PHOTO && p.reading != null -> "点行取字，长按框选 · 双指放大"
            p.mode == Mode.PHOTO -> "识别完成后可直接点选文字"
            p.mode == Mode.LINES -> "点击任意行选取原文"
            p.draft != null -> "当前为编辑稿"
            p.smart -> "智能段落"
            else -> "原文换行"
        }
        if (!p.done) return
        if (p.source != null) {
            val group = row().apply {
                background = round(ink.tea, 26)
                fun tab(name: String, type: Mode) {
                    val active = p.mode == type
                    put(chip(name, if (active) ink.paper else Color.TRANSPARENT,
                        if (active) ink.type else ink.note, size = 14f) { open(type) }
                        .apply { isSelected = active }, 0, WRAP, 1f)
                }
                tab("原图", Mode.PHOTO)
                tab("排版", Mode.TYPE)
                tab("逐行选", Mode.LINES)
            }
            tabs.put(group, 0, WRAP, 1f)
            if (p.picked.isEmpty()) {
                tabs.gap(6)
                tabs.put(chip("编辑", fg = ink.green) { open(Mode.EDIT) }, WRAP)
            }
        }
        if (p.picked.isNotEmpty()) {
            pickup.put(chip("清除", ink.tea) { p.picked.clear(); showRoom(false) }, WRAP)
            pickup.gap(8)
        } else if (p.source == null) {
            pickup.put(chip("编辑", ink.tea, ink.green) { open(Mode.EDIT) }, WRAP)
            pickup.gap(8)
        }
        pickup.put(chip("复制" + p.label, ink.cta, ink.over,
            if (narrow) null else Mark.COPY) { copyText(p.output) }.apply {
            minimumHeight = dp(54)
        }, 0, WRAP, 1f)
    }
    val inner: View = when {
        p.mode == Mode.EDIT -> editor(p)
        p.issue != null && p.source == null -> text(p.issue!!, 17f, ink.warn).apply {
            gravity = Gravity.CENTER
            pad(25)
        }
        p.mode == Mode.PHOTO && p.source != null ->
            PageSurface(this, desk, p, false, ::updateTools).apply {
                contentDescription = "原图。点击文字行或长按框选，也可使用下方逐行选。"
            }
        p.mode == Mode.LINES -> rows(p, ::updateTools)
        else -> editorial(p)
    }
    stage.addView(inner, FrameLayout.LayoutParams(MATCH, MATCH))
    if (!editing) {
        tools.put(status)
        tools.put(tabs)
        tools.put(pickup, top = 7)
        updateTools()
    }
    return root
}

private fun DeskActivity.editor(p: Leaf): View {
    val e = input("写下校对后的内容", p.body)
    e.filters = arrayOf(InputFilter.LengthFilter(MAX_PAGE_TEXT))
    e.setSelection(p.cursor.coerceIn(0, e.length()))
    e.doAfterTextChanged { desk.edit(p, it.toString()) }
    e.setOnScrollChangeListener { _, _, y, _, _ -> p.editScroll = y }
    e.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
        if (!focused) p.cursor = e.selectionStart
    }
    e.post {
        if (e.isAttachedToWindow) {
            e.requestFocus()
            e.scrollTo(0,p.editScroll)
            getSystemService(InputMethodManager::class.java).showSoftInput(e, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    return e
}

private fun DeskActivity.rows(p: Leaf, onChange: () -> Unit): View {
    val lines = p.reading?.lines.orEmpty()
    val list = ListView(this).apply {
        divider = null
        setBackgroundColor(ink.paper)
        pad(10,8)
    }
    val adapter = object : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int) = lines[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(i: Int, cached: View?, parent: ViewGroup): View {
            val selected = i in p.picked
            val item = (cached as? CheckedTextView) ?: CheckedTextView(this@rows).apply {
                minimumHeight = dp(52)
                textSize = 16f
                gravity = Gravity.CENTER_VERTICAL
                pad(15,12)
                setTextColor(ink.type)
            }
            item.text = (if (selected) "✓  " else "○  ") + lines[i].text
            item.isChecked = selected
            item.background = ripple(if (selected) ink.band else ink.paper, 10)
            return item
        }
    }
    list.adapter = adapter
    list.setSelection(p.lineScroll)
    list.setOnScrollChangeListener { _,_,_,_,_ -> p.lineScroll = list.firstVisiblePosition }
    list.setOnItemClickListener { _,_,i,_ ->
        if (!p.picked.remove(i)) p.picked.add(i)
        adapter.notifyDataSetChanged()
        onChange()
    }
    return list
}

private fun DeskActivity.editorial(p: Leaf): View {
    val stack = column().apply {
        setBackgroundColor(ink.paper)
        pad(if (narrow) 12 else 18, 10)
        put(row().apply {
            put(text("P." + (desk.index+1).toString().padStart(2,'0'), 13f, ink.green, true)
                .apply { typeface = Typeface.MONOSPACE }, 0, WRAP, 1f)
            if (p.reading != null && p.draft == null) {
                put(chip(if (p.smart) "智能段落 ✓" else "智能段落",
                    if (p.smart) ink.band else Color.TRANSPARENT, ink.type, size = 13f) {
                    p.smart = true; showRoom(false)
                }, WRAP)
                put(chip(if (!p.smart) "原行 ✓" else "原行",
                    if (!p.smart) ink.band else Color.TRANSPARENT, ink.type, size = 13f) {
                    p.smart = false; showRoom(false)
                }, WRAP)
            } else put(text("编辑稿", 14f, ink.green, true), WRAP)
        })
    }
    val natural = p.draft == null && p.smart
    val paragraphs = if (natural) p.body.split("\n\n") else listOf(p.body)
    data class Piece(val body: String, val chapter: Int?, val heading: Boolean)
    val pieces = paragraphs.flatMapIndexed { paragraphIndex, paragraph ->
        val parts = readingSlices(paragraph)
        parts.mapIndexed { i, value ->
            Piece(
                if (i < parts.lastIndex) value.removeSuffix("\n") else value,
                if (i == 0 && natural && paragraphs.size > 1) paragraphIndex + 1 else null,
                natural && paragraphIndex == 0 && paragraphs.size > 1 && paragraph.length in 1..28
            )
        }
    }
    val list = ListView(this).apply {
        divider = null
        isVerticalScrollBarEnabled = true
        setBackgroundColor(ink.paper)
    }
    list.adapter = object : BaseAdapter() {
        override fun getCount() = pieces.size
        override fun getItem(i: Int) = pieces[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, reuse: View?, parent: ViewGroup): View = column().apply {
            val part = pieces[i]
            if (part.chapter != null) put(row().apply {
                val index = part.chapter.toString().padStart(2,'0')
                put(text(index, 11f, ink.green, true).apply { typeface = Typeface.MONOSPACE }, WRAP)
                gap(8)
                put(View(context).apply { setBackgroundColor(ink.tea) }, 0, dp(1), 1f)
            }, top = 8)
            put(text(part.body.ifEmpty { "空白编辑稿" }, if (part.heading) 23f else 18f,
                if (part.body.isEmpty()) ink.note else ink.type, part.heading).apply {
                setLineSpacing(dp(6).toFloat(), 1f)
                setTextIsSelectable(true)
                pad(0, if (natural) 12 else 4)
            })
        }
    }
    val anchor = when {
        p.draft != null -> p.draftAnchor
        p.smart -> p.smartAnchor
        else -> p.rawAnchor
    }
    val saved = anchor.copy()
    var restoring = saved.row != 0 || saved.top != 0
    fun record(view: AbsListView) {
        val child = view.getChildAt(0) ?: return
        anchor.row = view.firstVisiblePosition
        anchor.top = child.top
    }
    list.setOnScrollListener(object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
            if (!restoring) record(view)
        }
    })
    if (restoring) {
        list.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (list.height == 0 || list.childCount == 0) return true
                list.viewTreeObserver.removeOnPreDrawListener(this)
                // Touch-mode ListView needs a real viewport before restoring. Do not
                // publish/draw its transient first layout at the top of the draft.
                list.setSelectionFromTop(saved.row.coerceIn(0, pieces.lastIndex), saved.top)
                list.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        list.viewTreeObserver.removeOnPreDrawListener(this)
                        restoring = false
                        record(list)
                        return true
                    }
                })
                return false
            }
        })
    }
    stack.put(list, MATCH, 0, 1f, top = 8)
    return stack
}

private fun DeskActivity.switcher() {
    drawer("本次取字") {
        desk.leaves.forEachIndexed { i, item ->
            val state = when {
                item.issue != null -> item.issue
                item.done -> item.body.take(21).replace('\n',' ').ifEmpty { "空白编辑稿" }
                else -> "取字中"
            }
            put(chip("第 ${i+1} 页   ·   $state", if (i == desk.index) ink.band else ink.paper) {
                dismiss()
                desk.flush()
                desk.index = i
                showRoom()
            }, top = 4)
        }
    }
}

private fun DeskActivity.actions(p: Leaf) {
    drawer("带走文字") {
        put(chip("分享 · " + p.label, ink.tea, ink.green) {
            dismiss(); shareText(p.output)
        })
        put(chip("导出 TXT · " + p.label, ink.paper) {
            dismiss(); saveText(p.output)
        })
        if (desk.leaves.size > 1) {
            put(chip("导出所有已完成页 · TXT", ink.paper) {
                dismiss()
                saveText(desk.leaves.filter { it.done }.joinToString("\n\n") { it.body })
            })
        }
        if (p.draft != null && p.reading != null) {
            put(chip("复制识别原文 · 保留换行", ink.paper) {
                dismiss()
                copyText(p.reading?.raw.orEmpty())
            })
            put(chip("复制识别原文 · 智能段落", ink.paper) {
                dismiss()
                copyText(p.reading?.smart.orEmpty())
            })
        }
        if (p.reading?.lines?.any { it.clipped } == true) {
            put(text("部分文字贴近分段边缘，建议在原图核对。", 14f, ink.warn).apply { pad(10) })
        }
    }
}
