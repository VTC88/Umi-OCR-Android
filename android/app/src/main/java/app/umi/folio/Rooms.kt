package app.umi.folio

import android.graphics.*
import android.text.InputFilter
import android.text.TextUtils
import android.view.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun DeskActivity.home(): View {
    val stack = column().apply { pad(if (narrow) 16 else 22, 12) }
    val recent = desk.history.firstOrNull()
    stack.put(row().apply {
        put(ImageView(context).apply { setImageResource(R.drawable.umi) }, dp(38), dp(38))
        gap(10)
        put(text("Umi", 25f, bold = true), 0, WRAP, 1f)
        put(chip("记录", fg = ink.note, icon = Mark.CLOCK) {
            desk.room = Room.HISTORY; desk.refresh(); showRoom()
        }, WRAP)
    })
    stack.gap(16)
    val art = Cover(this, ink).apply {
        contentDescription = "从图里取一段字。离线识别，可一次选多张。选取图片"
        isFocusable = true
        setOnClickListener { pick() }
        minimumHeight = dp(258)
    }
    stack.put(art, MATCH, dp(260), 1f)
    stack.gap(12)
    if (recent != null) stack.put(noteView(recent, true))
    stack.put(row().apply {
        put(chip(if (desk.cropFirst) "先裁剪 ✓" else "先裁剪",
            if (desk.cropFirst) ink.band else Color.TRANSPARENT,
            ink.green, Mark.CLIP, 14f) {
            desk.cropFirst = !desk.cropFirst
            showRoom(false)
        }, 0, WRAP, 1f)
        gap(4)
        put(chip(if (desk.onlyLatin) "仅拉丁文字" else "中英混排",
            fg = ink.note, size = 14f) {
            drawer("离线识别") {
                put(chip("中英混排 · 简体与繁体", if (!desk.onlyLatin) ink.band else ink.tea) {
                    dismiss(); desk.onlyLatin = false; showRoom(false)
                })
                gap(8)
                put(chip("仅拉丁文字", if (desk.onlyLatin) ink.band else ink.tea) {
                    dismiss(); desk.onlyLatin = true; showRoom(false)
                })
                put(text("两个模型均已随应用安装。遇到设备不兼容时，可以单独尝试拉丁文字。", 14f, ink.note)
                    .apply { pad(12) })
            }
        }, 0, WRAP, 1f)
    }, top = 12)
    stack.put(chip(if (desk.cropFirst) "选一张图片裁剪" else "选取图片",
        ink.cta, ink.over, Mark.PHOTO, 18f, ::pick).apply { minimumHeight = dp(62) }, top = 8)
    stack.put(row().apply {
        fun option(name: String, img: Mark, go: () -> Unit) {
            val holder = column().apply {
                gravity = Gravity.CENTER
                pad(5, 10)
                background = ripple(ink.paper, 19)
                contentDescription = name
                isFocusable = true
                setOnClickListener { go() }
                put(Symbol(context, img, ink.type), dp(25), dp(25))
                put(text(name, 14f, ink.type, true), WRAP, top = 6)
            }
            put(holder, 0, WRAP, 1f)
        }
        option("拍照", Mark.CAMERA) { snap(false) }
        gap(10)
        option("PDF", Mark.PDF, ::pickPdf)
        gap(10)
        option("二维码", Mark.SCAN) { desk.room = Room.QR; showRoom() }
    }, top = 14)
    return scroll(stack)
}

private fun DeskActivity.noteView(n: Note, latest: Boolean) = row().apply {
    pad(14, 12)
    minimumHeight = dp(64)
    background = ripple(if (latest) ink.tea else ink.paper, 16)
    val stamp = SimpleDateFormat("MM.dd  HH:mm", Locale.CHINA).format(Date(n.time))
    val label = if (latest) "上次取字" else if (n.edited) "编辑稿" else "识别稿"
    put(column().apply {
        put(text("$label    /    $stamp", 12f, ink.green, true))
        put(text(n.text.replace('\n', ' ').ifEmpty { "空白编辑稿" }, 15f).apply {
            maxLines = if (latest) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
        }, top = 5)
    }, 0, WRAP, 1f)
    put(Symbol(context, Mark.ARROW, ink.note), dp(20), dp(20))
    isFocusable = true
    setOnClickListener { desk.openNote(n.key) }
}

fun DeskActivity.history(): View = column().apply {
    pad(12, 10)
    put(header("本机记录", chip("清空", fg = ink.warn) {
        if (!desk.clearing && desk.history.isNotEmpty()) {
            confirm("清空所有记录？", "本机保存的识别稿和编辑稿都会删除，无法撤销。", "确认清空") {
                desk.clear()
            }
        }
    }))
    put(text("仅保存最近 $MAX_PAGES 份文字，不保留原图。", 14f, ink.note).apply { pad(12) })
    put(scroll(column().apply {
        desk.history.forEach { put(noteView(it, false), top = 8) }
        if (desk.history.isEmpty()) put(text("还没有记录", 20f, ink.note).apply {
            pad(12, 60)
            gravity = Gravity.CENTER
        })
    }), MATCH, 0, 1f)
}

fun DeskActivity.crop(): View {
    val leaf = requireNotNull(desk.leaf)
    val full = requireNotNull(leaf.source).full
    val surface = PageSurface(this, desk, leaf, true) {}
    return column().apply {
        pad(12, 8)
        put(header("取字范围"))
        if (full.h >= full.w * 2.5) put(row().apply {
            put(text("拖边裁剪 · 图内平移", 13f, ink.note), 0, WRAP, 1f)
            put(chip("顶部", fg = ink.green) { surface.jumpToCut(false) }, WRAP)
            put(chip("底部", fg = ink.green) { surface.jumpToCut(true) }, WRAP)
        }) else put(text("拖边裁剪 · 图内平移 · 双指放大", 14f, ink.note).apply { pad(12, 6) })
        put(surface, MATCH, 0, 1f)
        put(row().apply {
            put(chip("去顶栏", ink.tea, ink.green) {
                val box = desk.cropBox ?: full
                val t = (box.t + (full.w * .09).toInt()).coerceAtMost(box.b - minOf(48, box.h))
                desk.cropBox = box.copy(t = t)
                surface.jumpToCut(false)
            }, 0, WRAP, 1f)
            gap(6)
            put(chip("还原") { desk.cropBox = full; surface.jumpToCut(false) }, 0, WRAP, 1f)
            gap(6)
            put(chip("取字", ink.cta, ink.over) {
                desk.resume(desk.cropBox ?: full, desk.onlyLatin)
            }, 0, WRAP, 1.2f)
        }, top = 12)
    }
}

fun DeskActivity.input(hintText: String, initial: String) = EditText(this).apply {
    setTextColor(ink.type)
    setHintTextColor(ink.note)
    textSize = 18f
    setLineSpacing(dp(5).toFloat(), 1f)
    background = round(ink.paper, 16)
    gravity = Gravity.TOP or Gravity.START
    isVerticalScrollBarEnabled = true
    setHorizontallyScrolling(false)
    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
    isSaveEnabled = false
    hint = hintText
    pad(16)
    setText(initial)
}

fun DeskActivity.qrRoom(): View {
    val content = column().apply { pad(18, 10) }
    val edit = input("要分享的文字或链接", desk.qrText).apply {
        minLines = 3
        maxLines = 7
        filters = arrayOf(InputFilter.LengthFilter(4000))
        setOnTouchListener { v, e ->
            if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
                v.parent.requestDisallowInterceptTouchEvent(e.action != MotionEvent.ACTION_UP)
            }
            false
        }
    }
    val result = column()
    val make = chip("生成二维码", ink.cta, ink.over) { if (!desk.qrBusy) desk.qr() }
    content.put(header("二维码"))
    content.put(text("离线读取，不会自动打开链接。", 14f, ink.note).apply { pad(12, 10) })
    content.put(row().apply {
        put(chip("从图片读", ink.tea, ink.green, Mark.PHOTO) { pickCode() }, 0, WRAP, 1f)
        gap(8)
        put(chip("拍照读", ink.tea, ink.green, Mark.CAMERA) { snap(true) }, 0, WRAP, 1f)
    })
    content.put(edit, top = 22)
    content.put(row().apply {
        put(chip("复制", ink.paper, ink.type) { copyText(desk.qrText) }, 0, WRAP, 1f)
        gap(8)
        put(make, 0, WRAP, 1.6f)
    }, top = 12)
    desk.qrImage?.let { image ->
        result.put(ImageView(this).apply {
            setImageBitmap(image)
            contentDescription = "生成的二维码"
        }, MATCH, dp(245))
        result.put(chip("保存 PNG", ink.tea) { saveImage(image) }, top = 12)
    }
    content.put(result, top = 16)
    edit.doAfterTextChanged {
        desk.qrText = it.toString()
        desk.qrImage = null
        result.removeAllViews()
    }
    controls = {
        edit.isEnabled = !desk.qrBusy
        make.alpha = if (desk.qrBusy) .55f else 1f
    }
    controls?.invoke()
    return scroll(content)
}
