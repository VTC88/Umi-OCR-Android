package app.umi.folio

import android.graphics.Typeface
import android.text.InputFilter
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.Selection
import android.text.Spannable
import android.text.SpanWatcher
import android.text.Spanned
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

fun DeskActivity.reader(): View {
    val p = desk.leaf
    if (p?.mode == Mode.EDIT) return editor(p)
    if (p?.mode == Mode.PROOF && !desk.busy) return proof(p)
    val root = column().apply { setBackgroundColor(ink.paper) }
    val header = row().apply { pad(if (narrow) 4 else 8, 1) }
    val batch = row().apply { pad(10, 0) }
    val meta = row().apply { pad(if (narrow) 12 else 18, 0) }
    val stage = FrameLayout(this)
    val tools = column()
    root.put(header)
    root.put(batch)
    root.put(meta)
    root.put(stage, MATCH, 0, 1f)
    root.put(tools)
    fun open(mode: Mode) {
        if (p == null || mode == p.mode) return
        if (mode == Mode.EDIT) p.beginEdit(null) else p.mode = mode
        showRoom(false)
    }
    fun updateHeader() {
        header.removeAllViews()
        batch.removeAllViews()
        header.put(icon(Mark.BACK, "返回", ::back), dp(48))
        if (p?.source != null && p.done && p.issue == null &&
            p.mode != Mode.ORIGINAL && p.mode != Mode.PROOF) {
            val selected = p.picked.isNotEmpty()
            val showing = p.mode == Mode.TYPE
            header.put(pageTab(if (selected) "所选" else "文字", showing,
                if (!selected) "文字" else if (showing) "所选文字" else "预览所选") {
                open(Mode.TYPE)
            }, WRAP)
            header.put(pageTab("原图", p.mode == Mode.PHOTO) { open(Mode.PHOTO) }, WRAP)
            header.put(Space(this), 0, 1, 1f)
        } else {
            val title = when {
                p?.mode == Mode.PROOF -> "精校"
                p?.mode == Mode.ORIGINAL -> "识别原文"
                p?.source == null && p?.done == true -> "本机存稿"
                p?.latin == true -> "拉丁文字"
                else -> "取字"
            }
            header.put(text(title, 18f, bold = true).apply { pad(4, 4) }, 0, WRAP, 1f)
        }
        if (p != null && p.mode != Mode.PROOF && (p.done || p.issue != null)) {
            if (p.source != null && p.mode != Mode.ORIGINAL && !desk.busy) {
                header.put(icon(Mark.CLIP, "裁剪", desk::recrop), dp(48))
            }
            if (!narrow && p.output.isNotEmpty()) {
                header.put(icon(Mark.SHARE, "分享" + pageScope(p)) { shareText(p.output) }, dp(48))
            }
            val hasActions = p.available || p.reading != null || desk.leaves.size > 1 ||
                p.previous != null || (p.source != null && p.crop != null)
            if (hasActions && (!desk.busy || p.done)) {
                header.put(icon(Mark.MORE, "分享和导出") { actions(p) }, dp(48))
            }
        }
        val many = desk.leaves.size > 1
        if (many && !desk.retaking && p?.mode != Mode.PROOF) {
            batch.put(chip("${desk.index+1} / ${desk.leaves.size} 页", ink.tea,
                ink.green, size = 13f, run = ::switcher), WRAP)
        }
        if (desk.busy || (!many && desk.status.isNotEmpty())) {
            batch.put(text(desk.status, 13f, ink.note).apply {
                pad(7, 3)
                maxLines = 2
            }, 0, WRAP, 1f)
            if (desk.busy) batch.put(chip("停止", fg = ink.warn) { desk.cancel() }, WRAP)
        } else if (many) {
            val skipped = desk.leaves.count { it.wholePage.isBlank() }
            if (skipped > 0) batch.put(chip("$skipped 页无文字", fg = ink.warn, size = 13f, run = ::switcher),
                0, WRAP, 1f)
            else batch.put(text("点页码切换", 13f, ink.note).apply { pad(7, 2) }, 0, WRAP, 1f)
            batch.put(chip("合并", fg = ink.green, run = ::batchActions), WRAP)
        } else if (p?.previous != null) {
            batch.put(text("已保留另一稿", 13f, ink.note).apply { pad(10, 2) }, 0, WRAP, 1f)
            batch.put(chip("切换稿件", fg = ink.green, size = 14f, run = desk::swapVersion), WRAP)
        }
    }
    // Do not rebuild the scrolling body when a subsequent page finishes.
    progress = {
        if (p?.mode == Mode.PROOF && !desk.busy) showRoom()
        else if (p?.issue != null && !desk.busy) showRoom(false)
        else updateHeader()
    }
    updateHeader()
    if (p == null || p.mode == Mode.PROOF || (!p.done && p.issue == null)) {
        if (p?.source != null && p.mode != Mode.PROOF) {
            stage.addView(PageSurface(this, desk, p, false) {}.apply { contentDescription = "正在识别的原图" })
        } else {
            stage.addView(column().apply {
                gravity = Gravity.CENTER
                put(ProgressBar(context), dp(36), dp(36))
                put(text(if (p?.mode == Mode.PROOF) "正在对照原图，不会自动改字" else "正在打开原稿…",
                    15f, ink.note).apply { gravity = Gravity.CENTER }, top = 16)
            })
        }
        return root
    }
    if (p.issue != null && !p.available && p.draft == null) {
        stage.addView(recovery(p))
        return root
    }

    val notice = column()
    val pickup = row().apply { pad(if (narrow) 10 else 16, 10) }
    fun updateTools() {
        updateHeader()
        meta.removeAllViews()
        notice.removeAllViews()
        pickup.removeAllViews()
        val reading = p.reading
        val conflicts = reading?.conflicts.orEmpty()
        val selected = p.picked.isNotEmpty()
        val original = p.mode == Mode.ORIGINAL
        val preview = p.mode == Mode.TYPE && selected
        val choosing = p.mode == Mode.LINES
        if (conflicts.isNotEmpty() && !selected && !original) {
            notice.put(chip("分段核对 · " + conflicts.size + " 处残文有分歧，点击查看",
                fg = ink.warn, size = 13f) {
                drawer("分段核对 · 候选原文") {
                    put(text("同一位置出现不同残文，正文暂采用较长结果。点击可复制，退出工作台前请校对。", 14f, ink.note).apply { pad(12) })
                    conflicts.forEach { (a,b) ->
                        put(text("原图位置 · 纵坐标 " + a.box.t + " px", 13f, ink.green).apply { pad(12) })
                        put(chip("上片  " + a.text, ink.tea) { copyText(a.text) })
                        put(chip("下片  " + b.text, ink.tea) { copyText(b.text) }, top = 5)
                    }
                }
            })
        } else if (reading?.lines?.any { it.clipped } == true && !selected && !original) {
            notice.put(text("文字贴近分段边缘，请核对原图", 13f, ink.warn).apply {
                gravity = Gravity.CENTER
                pad(8, 6)
            })
        }
        fun hint(label: String) {
            meta.put(text(label, 13f, ink.note).apply { pad(2, 9) }, 0, WRAP, 1f)
        }
        when {
            original -> hint("按原行显示，未应用校对")
            selected -> hint("已选 ${p.picked.size} 行" + if (preview) "，将复制以下文字" else "")
            choosing -> hint("点选文字行，按原图顺序复制")
            p.mode == Mode.PHOTO -> hint("点行取字，长按框选，双指放大")
            p.draft != null || reading == null -> {
                hint(if (p.draft == null) "已存文字" else "编辑稿")
                if (reading != null) meta.put(chip("查看识别原文", fg = ink.green, size = 14f) {
                    open(Mode.ORIGINAL)
                }, WRAP)
            }
            else -> {
                val hidden = reading.chrome.size
                if (hidden > 0) {
                    val action = if (p.clean) "显示全部" else "只看正文"
                    val label = when {
                        !p.clean -> if (narrow) "只看正文" else "含 $hidden 行界面文字   只看正文"
                        resources.configuration.fontScale > 1.5f -> "隐藏 $hidden 行"
                        narrow -> "已隐藏 $hidden 行"
                        else -> "已隐藏 $hidden 行   显示全部"
                    }
                    meta.put(chip(label, fg = ink.green, size = 13f,
                        icon = if (!narrow && p.clean) Mark.EYE_OFF else null) {
                        desk.format(p, showAll = !p.showAll)
                    }.apply {
                        pad(2, 6)
                        contentDescription = action
                        tooltipText = action
                    }, WRAP)
                } else {
                    meta.put(chip(if (p.smart) "智能段落" else "保留换行", fg = ink.note, size = 13f) {
                        formatting(p)
                    }.apply {
                        pad(2, 6)
                        gap(3)
                        put(Symbol(context, Mark.DOWN, ink.note), dp(16), dp(16))
                    }, WRAP)
                }
                meta.put(Space(this), 0, 1, 1f)
                if (reading.refinedCount > 0) {
                    val label = if (resources.configuration.fontScale > 1.5f) "调整" else "已调整"
                    meta.put(chip("$label ${reading.refinedCount} 行", fg = ink.green, size = 13f) {
                        adjustments(p, reading)
                    }.apply { pad(2, 6) }, WRAP)
                } else if (canProof(p)) {
                    meta.put(chip("精校", fg = ink.green, size = 14f, run = desk::review), WRAP)
                }
            }
        }
        if (original) {
            val label = if (p.draft != null) "返回编辑稿" else "返回文字"
            pickup.put(chip(if (narrow) "返回" else label, fg = ink.green) {
                open(Mode.TYPE)
            }.apply { contentDescription = label }, WRAP)
        } else {
            if (p.source != null) {
                pickup.put(penTool(if (choosing) "完成选行" else "逐行选", if (choosing) "完成" else "选行",
                    Mark.SELECT, choosing) { open(if (choosing) Mode.TYPE else Mode.LINES) }, WRAP)
            }
            if (selected) {
                pickup.put(penTool("清除", "清除", Mark.CLOSE) {
                    p.picked.clear()
                    showRoom(false)
                }, WRAP)
            } else if (p.output.isNotEmpty()) {
                pickup.put(penTool("编辑", "编辑", Mark.PEN) { open(Mode.EDIT) }, WRAP)
            }
        }
        pickup.gap(if (narrow) 6 else 12)
        val scope = pageScope(p)
        if (p.output.isNotEmpty()) {
            val compact = when {
                selected -> "复制 ${p.picked.size} 行"
                original -> "复制原文"
                desk.leaves.size > 1 && p.label != "全文" -> "复制" + p.label
                else -> "复制$scope"
            }
            pickup.put(copyAction("复制$scope", compact) { copyText(p.output) }, 0, WRAP, 1f)
        } else {
            pickup.put(chip("编辑空稿", ink.cta, ink.over) { open(Mode.EDIT) }, 0, WRAP, 1f)
        }
    }
    val inner: View = when {
        p.mode == Mode.PHOTO && p.source != null ->
            PageSurface(this, desk, p, false, selectionChanged = ::updateTools).apply {
                contentDescription = "原图。点击文字行或长按框选，也可使用下方逐行选。"
            }
        p.mode == Mode.LINES -> rows(p, ::updateTools)
        else -> editorial(p)
    }
    stage.addView(inner, FrameLayout.LayoutParams(MATCH, MATCH))
    tools.put(notice)
    tools.put(hairline(), MATCH, 1)
    tools.put(pickup)
    var many = desk.leaves.size > 1
    var working = desk.busy
    progress = {
        if (many != (desk.leaves.size > 1) || working != desk.busy) {
            many = desk.leaves.size > 1
            working = desk.busy
            updateTools()
        } else updateHeader()
    }
    updateTools()
    return root
}

private fun DeskActivity.pageScope(p: Leaf) =
    if (desk.leaves.size < 2 || p.picked.isNotEmpty() || p.mode == Mode.ORIGINAL) p.label
    else if (p.label == "全文") "本页" else "本页" + p.label

private fun DeskActivity.recovery(p: Leaf) = scroll(column().apply {
    gravity = Gravity.CENTER
    pad(18)
    put(Symbol(context, Mark.SCAN, ink.warn), dp(36), dp(36))
    put(text(p.issue.orEmpty(), 16f, ink.type, true).apply { gravity = Gravity.CENTER }, top = 16)
    if (desk.busy) {
        put(text("其他页面仍在识别，可点页码切换。", 14f, ink.note), top = 12)
    } else if (p.source != null && p.crop != null) {
        put(chip("裁剪后重试", ink.cta, ink.over, Mark.CLIP, run = desk::recrop), top = 20)
        put(chip("重试中英混排", ink.paper, ink.green) { desk.resume(requireNotNull(p.crop), false) }, top = 10)
        put(chip("仅重试拉丁文字", fg = ink.green) { desk.resume(requireNotNull(p.crop), true) })
    }
    if (!desk.busy && desk.leaves.size == 1) {
        put(chip("重新选图", ink.paper, ink.green, Mark.PHOTO, run = ::pick), top = 12)
    } else if (!desk.busy && desk.leaves.any { it.wholePage.isNotBlank() }) {
        put(chip("查看可用页", ink.paper, ink.green) {
            desk.index = desk.leaves.indexOfFirst { it.wholePage.isNotBlank() }
            showRoom()
        }, top = 12)
    }
})

// Locate a tap in the unmodified text. Never pretend that arbitrary changes
// to a draft still have exact OCR geometry.
private fun Leaf.beginEdit(offset: Int?) {
    if (offset != null) {
        cursor = offset
        if (draft != null) compareBox = null
    }
    if (draft == null) {
        compareBox = null
        val r = reading
        val value = body
        var next = 0
        for ((i, line) in r?.lines.orEmpty().withIndex()) {
            if (clean && i in requireNotNull(r).chrome) continue
            val start = value.indexOf(line.text, next)
            if (start < 0) break
            next = start + line.text.length
            if (cursor <= next) {
                compareBox = line.box
                break
            }
        }
    }
    mode = Mode.EDIT
}

/** Watch platform selection spans without replacing EditText or its native
 * IME/selection behavior. Coalesce the start/end notifications. */
private fun EditText.watchCaret(changed: () -> Unit) {
    val notify = Runnable { if (isAttachedToWindow) changed() }
    fun newSelection(what: Any?) {
        if (what === Selection.SELECTION_START || what === Selection.SELECTION_END) {
            removeCallbacks(notify)
            post(notify)
        }
    }
    val watcher = object : SpanWatcher {
        override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) = newSelection(what)
        override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = newSelection(what)
        override fun onSpanChanged(text: Spannable, what: Any, oldStart: Int, oldEnd: Int,
            newStart: Int, newEnd: Int) = newSelection(what)
    }
    fun watch(text: Spannable) {
        if (text.getSpanStart(watcher) < 0) text.setSpan(watcher, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }
    watch(text)
    doAfterTextChanged {
        if (it != null) watch(it)
        removeCallbacks(notify)
        post(notify)
    }
}

private fun DeskActivity.editor(p: Leaf): View {
    val wide = resources.configuration.screenWidthDp > resources.configuration.screenHeightDp
    val root = column().apply { pad(10, 6) }
    val e = input("写下校对后的内容", p.body)
    e.filters = arrayOf(InputFilter.LengthFilter(maxOf(MAX_PAGE_TEXT, p.body.length)))
    e.imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
        android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
    val initialCaret = p.cursor.coerceIn(0, e.length())
    e.setSelection(initialCaret)
    e.doAfterTextChanged { desk.edit(p, it.toString()) }
    e.setOnScrollChangeListener { _, _, y, _, _ -> p.editScroll = y }
    val pair = if (wide) row() else column()
    val original = if (p.source == null) null else PageSurface(this, desk, p, false, true) {}.apply {
        contentDescription = "原图对照。双击或双指放大，拖动查看。"
        background = round(ink.tea, 14)
        clipToOutline = true
        visibility = if (p.compare) View.VISIBLE else View.GONE
        focusLine(p.compareBox)
    }
    if (original != null) {
        if (wide) pair.put(original, 0, MATCH, .42f)
        else pair.put(original, MATCH, 0, .38f)
    }
    if (wide) pair.put(e, 0, MATCH, .58f)
    else pair.put(e, MATCH, 0, .62f, top = 6)
    root.put(pair, MATCH, 0, 1f)
    val footer = row()
    val toggle = row()
    fun updateToggle() {
        if (original == null) return
        toggle.removeAllViews()
        toggle.put(chip(if (p.compare) "收图" else "原图", ink.tea, ink.green, size = 14f) {
            p.compare = !p.compare
            original.visibility = if (p.compare) View.VISIBLE else View.GONE
            updateToggle()
        }.apply {
            contentDescription = if (p.compare) "隐藏原图" else "显示原图"
        }, WRAP)
    }
    updateToggle()
    footer.put(chip("完成", fg = ink.green) { back() }, WRAP)
    if (original != null) {
        footer.put(toggle, WRAP)
        footer.gap(6)
    }
    val copy = row()
    fun updateCopy() {
        val label = if (e.hasSelection()) "复制选中文字" else "复制编辑稿"
        if (copy.getChildAt(0)?.contentDescription == label) return
        copy.removeAllViews()
        copy.put(copyAction(label, if (e.hasSelection()) "复制选区" else label) {
            val from = minOf(e.selectionStart, e.selectionEnd)
            val to = maxOf(e.selectionStart, e.selectionEnd)
            copyText(if (from >= 0 && to > from) e.text.substring(from, to) else e.text.toString())
        })
    }
    e.watchCaret {
        if (e.selectionStart >= 0) p.cursor = e.selectionStart
        updateCopy()
    }
    updateCopy()
    footer.put(copy, 0, WRAP, 1f)
    root.put(footer, top = 6)
    e.post {
        if (e.isAttachedToWindow) {
            e.requestFocus()
            if (e.text.toString() == p.body && initialCaret <= e.length()) e.setSelection(initialCaret)
            e.bringPointIntoView(e.selectionStart.coerceAtLeast(0))
            getSystemService(InputMethodManager::class.java).showSoftInput(e, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    return root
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
    val selected = p.picked.isNotEmpty()
    val original = p.mode == Mode.ORIGINAL
    // Keep actual separators inside a selectable page. The engine, not the
    // view, decides where paragraphs start. Slicing bounds long-document
    // layout work without inventing page headings, numbers or horizontal rules.
    // Offsets are meaningful only for the original smart page. User edits,
    // selections, raw OCR and line-preserving mode are always plain text.
    val runs = if (p.smart && !original && !selected && p.draft == null)
        p.reading?.runs(p.clean).orEmpty() else emptyList()
    data class Piece(val offset: Int, val body: String, val styles: List<TextRun>)
    var next = 0
    var cursor = 0
    val slices = readingSlices(displayText(p))
    val pieces = slices.mapIndexed { i, value ->
        val start = next
        next += value.length
        val body = if (i < slices.lastIndex) value.removeSuffix("\n") else value
        while (cursor < runs.size && runs[cursor].end <= start) cursor++
        var end = cursor
        while (end < runs.size && runs[end].start < start + body.length) end++
        Piece(start, body, runs.subList(cursor, end))
    }
    val anchor = when {
        original -> p.originalAnchor
        selected -> Leaf.Anchor()
        p.draft != null -> p.draftAnchor
        p.showAll && p.smart -> p.allSmartAnchor
        p.showAll -> p.allRawAnchor
        p.smart -> p.smartAnchor
        else -> p.rawAnchor
    }
    val saved = anchor.copy()
    val layout = LinearLayoutManager(this)
    val list = RecyclerView(this).apply {
        layoutManager = layout
        itemAnimator = null
        isVerticalScrollBarEnabled = true
        setBackgroundColor(ink.paper)
        addOnLayoutChangeListener { view, l, _, r, _, _, _, _, _ ->
            val extra = maxOf(0, (r - l - dp(700)) / 2)
            if (view.paddingLeft != extra) view.setPadding(extra, 0, extra, 0)
        }
    }
    class PieceView(val shell: LinearLayout) : RecyclerView.ViewHolder(shell)
    list.adapter = object : RecyclerView.Adapter<PieceView>() {
        override fun getItemCount() = pieces.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            PieceView(column().apply { layoutParams = RecyclerView.LayoutParams(MATCH, WRAP) })

        override fun onBindViewHolder(holder: PieceView, position: Int) = with(holder.shell) {
            removeAllViews()
            val part = pieces[position]
            put(text(if (pieces.size == 1 && part.body.isEmpty()) "空白编辑稿" else part.body,
                17f, if (part.body.isEmpty()) ink.note else ink.type).apply {
                if (part.styles.isNotEmpty()) {
                    val styled = SpannableString(part.body)
                    val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    for (run in part.styles) {
                        val from = maxOf(0, run.start - part.offset)
                        val to = minOf(part.body.length, run.end - part.offset)
                        if (from >= to) continue
                        when (run.face) {
                            Face.TITLE -> {
                                styled.setSpan(StyleSpan(Typeface.BOLD), from, to, flags)
                                styled.setSpan(RelativeSizeSpan(1.2f), from, to, flags)
                            }
                            Face.DETAIL -> {
                                styled.setSpan(ForegroundColorSpan(ink.note), from, to, flags)
                                styled.setSpan(RelativeSizeSpan(.88f), from, to, flags)
                            }
                            Face.BODY -> Unit
                        }
                    }
                    this.text = styled
                }
                setLineSpacing(dp(6).toFloat(), 1.03f)
                // Preserve Android’s native line breaking without adding visual hyphens.
                hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                setTextIsSelectable(true)
                highlightColor = ink.band
                val gutter = dp(if (narrow) 16 else 20)
                setPadding(gutter, dp(if (position == 0) 8 else 3),
                    gutter, dp(if (position == pieces.lastIndex) 24 else 3))
                // Keep the platform selection toolbar on long press. A list
                // drag generates ACTION_CANCEL; it must never bring up an IME.
                val touch = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(e: MotionEvent) = true
                    override fun onSingleTapUp(e: MotionEvent): Boolean {
                        if (selected || original || hasSelection()) return false
                        val offset = getOffsetForPosition(e.x, e.y).coerceIn(0, part.body.length)
                        post {
                            if (isAttachedToWindow && !hasSelection() && desk.leaf === p) {
                                p.beginEdit(part.offset + offset)
                                showRoom(false)
                            }
                        }
                        return false
                    }
                })
                setOnTouchListener { _, event -> touch.onTouchEvent(event); false }
            })
        }
    }
    // An explicit anchor belongs to the layout engine, not to list selection,
    // focus, or when the first window draw happens. Negative offsets preserve
    // a partially visible first item.
    if (saved.row != 0 || saved.top != 0) {
        layout.scrollToPositionWithOffset(saved.row.coerceIn(0,pieces.lastIndex),saved.top)
    }
    list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
            val row = layout.findFirstVisibleItemPosition()
            val first = layout.findViewByPosition(row) ?: return
            anchor.row = row
            anchor.top = layout.getDecoratedTop(first)
        }
    })
    return list
}

private fun DeskActivity.switcher() {
    drawer("本次取字") {
        desk.leaves.forEachIndexed { i, item ->
            val state = when {
                item.issue != null -> item.issue
                item.done -> item.wholePage.take(21).replace('\n',' ').ifEmpty { "空白编辑稿" }
                else -> "取字中"
            }
            put(chip("第 ${i+1} 页   ·   $state", if (i == desk.index) ink.band else ink.paper,
                if (item.issue == null) ink.type else ink.warn) {
                dismiss()
                desk.flush()
                desk.index = i
                showRoom()
            }, top = 4)
        }
    }
}

// Snapshot the exact per-page scope shown in the drawer. Do not silently
// include late completions, skip edited pages, or merge only selected lines.
private fun DeskActivity.batchActions() {
    val batch = Batch(desk.leaves)
    val skipped = batch.skipped
    drawer("合并本批文字") {
        val count = batch.pages.size
        val progress = if (desk.busy) "仅含打开此菜单时已完成的页面。" else ""
        val source = if (batch.originals > 0)
            "其中 ${batch.originals} 页使用识别原文（含界面行），其余使用当前排版或编辑稿。"
        else "使用各页当前排版或编辑稿。"
        put(text("按页序合并 $count 页，跳过 $skipped 页。$progress" +
            source + "整页合并，不限于选中行。", 15f, ink.note).apply { pad(10, 8) })
        if (count > 0) {
            put(chip("合并复制 · $count 页", ink.cta, ink.over) {
                dismiss()
                val merged = batch.clipboardText()
                if (merged != null) copyText(merged)
                else confirm("合并文字过长", "可将这 $count 页合并保存为 TXT 文件。", "导出 TXT") {
                    savePages(batch.pages)
                }
            }, top = 10)
            put(chip("合并导出 TXT · $count 页", ink.tea, ink.green) {
                dismiss()
                savePages(batch.pages)
            }, top = 8)
        }
    }
}

internal fun displayText(p: Leaf): String =
    if (p.mode == Mode.ORIGINAL || (p.mode == Mode.TYPE && p.picked.isNotEmpty())) p.output else p.body

private fun DeskActivity.canProof(p: Leaf) = !desk.busy && p.source != null && p.available &&
    !p.latin && p.draft == null && p.picked.isEmpty() && p.mode != Mode.ORIGINAL

private fun DeskActivity.formatting(p: Leaf) {
    drawer("文字排版") {
        fun option(name: String, active: Boolean, choose: () -> Unit) {
            put(chip(if (active) "✓   $name" else name,
                if (active) ink.tea else ink.paper, if (active) ink.green else ink.type) {
                dismiss()
                choose()
            }.apply { isSelected = active })
        }
        option("智能段落", p.smart) { desk.format(p, smart = true) }
        option("保留换行", !p.smart) { desk.format(p, smart = false) }
        if (p.reading?.chrome?.isNotEmpty() == true) {
            gap(8)
            put(hairline(), MATCH, 1)
            gap(8)
            option("只看正文", p.clean) { desk.format(p, showAll = false) }
            option("显示全部", !p.clean) { desk.format(p, showAll = true) }
        }
    }
}

private fun DeskActivity.adjustments(p: Leaf, reading: Reading) {
    drawer("识别对照") {
        put(text("两次识别有差异，以下对照列出本页自动调整的行。请以原图为准。", 14f, ink.note).apply { pad(8) })
        put(chip("查看识别原文", ink.tea, ink.green) {
            dismiss()
            p.mode = Mode.ORIGINAL
            showRoom(false)
        })
        if (canProof(p)) put(chip("精校", fg = ink.green) { dismiss(); desk.review() })
        // Bound work even when hundreds of lines differ. The full original
        // remains available in the dedicated, virtualized reader above.
        reading.lines.asSequence().filter { it.refined }.take(8).forEach {
            put(hairline(), MATCH, 1, top = 8)
            put(text("原  " + it.originalText, 15f, ink.note).apply { pad(8) })
            put(text("现  " + it.text, 16f).apply { pad(8, 4) })
        }
        if (reading.refinedCount > 8) put(text("这里只列前 8 行，完整内容请看识别原文。", 14f, ink.note).apply { pad(8) })
    }
}

private fun DeskActivity.actions(p: Leaf) {
    drawer("文字与工具") {
        val label = pageScope(p)
        if (p.picked.isNotEmpty() && p.mode != Mode.TYPE) {
            put(chip("预览所选文字", ink.tea, ink.green) {
                dismiss()
                p.mode = Mode.TYPE
                showRoom(false)
            })
        }
        if (p.done && p.output.isNotEmpty()) {
            put(chip("分享 · " + label, ink.tea, ink.green) {
                dismiss(); shareText(p.output)
            })
            put(chip("导出 TXT · " + label, ink.paper) {
                dismiss(); saveText(p.output)
            })
        }
        if (desk.leaves.size > 1) {
            put(chip("合并复制或导出", ink.tea, ink.green) { batchActions() }, top = 6)
        }
        if (p.previous != null && !desk.busy) {
            put(chip("切换稿件", ink.tea, ink.green) { dismiss(); desk.swapVersion() }, top = 6)
        }
        if (p.reading != null && p.mode != Mode.ORIGINAL && p.picked.isEmpty()) {
            if (p.draft == null) {
                put(chip("排版与显示范围", ink.paper) { formatting(p) })
                if ((p.reading?.refinedCount ?: 0) > 0) {
                    put(chip("查看自动调整", ink.paper) { adjustments(p, requireNotNull(p.reading)) })
                }
                if (canProof(p)) put(chip("精校", ink.paper, ink.green) {
                    dismiss(); desk.review()
                })
            }
            put(chip("查看识别原文", ink.tea, ink.green) {
                dismiss()
                p.mode = Mode.ORIGINAL
                showRoom(false)
            })
            put(chip("复制识别原文 · 保留换行", ink.paper) {
                dismiss()
                copyText(p.reading?.raw.orEmpty())
            })
            put(chip("复制识别原文 · 智能段落", ink.paper) {
                dismiss()
                copyText(p.reading?.rawSmart.orEmpty())
            })
        }
        if (p.source != null && p.crop != null && !desk.busy) {
            put(chip(if (p.latin) "以中英混排重新识别" else "仅以拉丁文字重新识别", ink.paper) {
                dismiss()
                desk.resume(requireNotNull(p.crop), !p.latin)
            })
            put(text("重新识别会生成新稿，当前稿可切回。记录保留文字，不保存图片。", 14f, ink.note).apply { pad(10) })
        }
        if (p.reading?.lines?.any { it.clipped } == true) {
            put(text("部分文字贴近分段边缘，建议在原图核对。", 14f, ink.warn).apply { pad(10) })
        }
    }
}

private fun DeskActivity.proof(p: Leaf): View {
    val reading = requireNotNull(p.reading)
    val keys = p.proposed.keys.filter { it in reading.lines.indices && (!p.clean || it !in reading.chrome) }.sorted()
    if (keys.isEmpty()) {
        p.mode = Mode.TYPE
        return reader()
    }
    p.reviewIndex = p.reviewIndex.coerceIn(0, keys.lastIndex)
    val surface = PageSurface(this, desk, p, false, true) {}.apply {
        background = round(ink.tea, 16)
        clipToOutline = true
        contentDescription = "核对行原图，可双指放大"
    }
    val root = column().apply { pad(12, 6) }
    val header = row()
    val details = column()
    val footer = row()
    root.put(header)
    root.put(surface, MATCH, 0, .36f)
    val sheet = scroll(details)
    root.put(sheet, MATCH, 0, .64f, top = 6)
    root.put(footer, top = 6)
    fun render() {
        val i = keys[p.reviewIndex]
        val row = reading.lines[i]
        val chosen = i in p.accepted
        val count = keys.count { it in p.accepted }
        header.removeAllViews()
        header.put(icon(Mark.BACK, "返回", ::back), dp(48))
        header.put(text("精校  ${p.reviewIndex+1} / ${keys.size}", 17f, bold = true), 0, WRAP, 1f)
        if (count > 0) {
            header.put(chip("应用 $count 处", ink.cta, ink.over, size = 14f, run = desk::applyReviewed), WRAP)
        } else header.put(chip("不修改", fg = ink.green, run = ::back), WRAP)
        surface.focusLine(row.box)
        details.removeAllViews()
        details.put(text("对照原图选择。只将勾选的改动写入编辑稿。", 13f, ink.note).apply { pad(6, 6) })
        fun option(label: String, value: String, active: Boolean, pick: Boolean) {
            details.put(column().apply {
                pad(14, 10)
                background = ripple(if (active) ink.band else ink.paper, 16)
                put(text((if (active) "✓  " else "") + label, 13f, ink.green, true))
                put(text(value, 18f), top = 4)
                minimumHeight = dp(48)
                isFocusable = true
                isSelected = active
                contentDescription = "$label，$value"
                setOnClickListener {
                    if (pick) p.accepted += i else p.accepted -= i
                    render()
                }
            }, top = 6)
        }
        option("保留原文", row.text, !chosen, false)
        option("采用建议", p.proposed.getValue(i), chosen, true)
        footer.removeAllViews()
        if (p.reviewIndex > 0) {
            footer.put(chip("上一处", ink.tea) {
                p.reviewIndex--; sheet.scrollTo(0,0); render()
            }, 0, WRAP, 1f)
        }
        if (p.reviewIndex < keys.lastIndex) {
            footer.gap(6)
            footer.put(chip("下一处", ink.tea) {
                p.reviewIndex++; sheet.scrollTo(0,0); render()
            }, 0, WRAP, 1f)
        }
    }
    render()
    return root
}
