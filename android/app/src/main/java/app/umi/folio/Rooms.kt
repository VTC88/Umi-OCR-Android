package app.umi.folio

import android.graphics.*
import android.text.InputFilter
import android.view.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged

fun DeskActivity.crop(): View {
    val leaf = requireNotNull(desk.leaf)
    val full = requireNotNull(leaf.source).full
    val surface = PageSurface(this, desk, leaf, true) {}.apply {
        contentDescription = "裁剪原图。拖动四边调整范围，双指放大。"
    }
    return column().apply {
        pad(12, 8)
        val retry = leaf.done || leaf.issue != null
        put(header(if (retry) "重新裁剪" else "取字范围"))
        if (retry && (leaf.draft != null || leaf.available)) {
            put(text("重新识别会生成新稿，可切回上一稿。", 14f, ink.green).apply { pad(8, 2) })
        }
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
                desk.resume(desk.cropBox ?: full, if (retry) leaf.latin else desk.onlyLatin)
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
