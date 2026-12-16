package app.umi.folio

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.Switch

/** One scroll surface, including on short screens. The three entry points
 * below the album and both settings stay in the same place with zero or
 * hundreds of notes. Refresh only the recent rows, not the scroll position. */
fun DeskActivity.home(): View {
    val config = resources.configuration
    val stacked = config.fontScale > 1.5f || config.screenWidthDp < 320 ||
        (config.fontScale > 1.35f && config.screenWidthDp < 350)
    val page = column().apply { pad(if (narrow) 16 else 20, 16) }
    page.put(row().apply {
        minimumHeight = dp(44)
        put(ImageView(context).apply { setImageResource(R.drawable.umi) }, dp(34), dp(34))
        gap(10)
        put(text(getString(R.string.app_name), 24f, bold = true), 0, WRAP, 1f)
        if (!stacked) {
            put(View(context).apply { background = round(ink.green, 5) }, dp(6), dp(6))
            gap(6)
            put(text("离线取词", 13f, ink.note), WRAP)
        }
    })
    page.put(album(), top = 16)
    page.put(column().apply {
        background = round(ink.paper, 20)
        pad(6, 6)
        val sources = if (stacked) column() else row()
        fun source(label: String, mark: Mark, run: () -> Unit) {
            val tile = if (stacked) chip(label, icon = mark, run = run) else column().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(80)
                background = ripple(Color.TRANSPARENT, 14)
                put(Symbol(context, mark, ink.green), dp(26), dp(26))
                put(text(label, 14f, bold = true).apply {
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, top = 8)
                contentDescription = label
                isFocusable = true
                setOnClickListener { run() }
            }
            if (stacked) sources.put(tile) else sources.put(tile, 0, WRAP, 1f)
        }
        source(if (desk.cropFirst) "拍照裁剪" else "拍照", Mark.CAMERA) { snap(false) }
        source("导入 PDF", Mark.PDF, ::pickPdf)
        source("二维码", Mark.QR) { desk.room = Room.QR; showRoom() }
        put(sources)
        put(hairline(), MATCH, 1, top = 4)
        val crop = Switch(context).apply {
            text = "先裁剪"
            textSize = 14f
            contentDescription = text
            setTextColor(ink.type)
            switchPadding = dp(10)
            isChecked = desk.cropFirst
            minimumHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setOnCheckedChangeListener { _, checked ->
                desk.cropFirst = checked
                showRoom(false)
            }
        }
        val language = chip(if (desk.onlyLatin) "仅拉丁文字" else "中英混排", size = 14f) {
            chooseLanguage()
        }.apply {
            gap(3)
            put(Symbol(context, Mark.DOWN, ink.note), dp(18), dp(18))
        }
        if (stacked) {
            put(crop.apply { pad(12, 0) })
            put(language)
        } else put(row().apply {
            gap(if (narrow) 8 else 14)
            put(crop, WRAP)
            put(View(context), 0, 1, 1f)
            put(language, WRAP)
        }, top = 4)
    }, top = 12)
    page.put(row().apply {
        put(text("最近取词", 19f, bold = true), 0, WRAP, 1f)
        put(chip(if (stacked) "全部" else "全部记录", fg = ink.green, size = 14f) {
            desk.room = Room.HISTORY
            desk.refresh()
            showRoom()
        }.apply {
            put(Symbol(context, Mark.BACK, ink.green).apply { rotation = 180f }, dp(17), dp(17))
            contentDescription = "全部记录"
        }, WRAP)
    }, top = 16)
    val recent = column()
    page.put(recent, top = 4)
    var visible: List<Note>? = null
    controls = {
        val notes = desk.history.take(5)
        if (notes != visible) {
            visible = notes
            recent.removeAllViews()
            if (notes.isEmpty()) recent.put(emptyNotes(true))
            else notes.forEachIndexed { index, note ->
                recent.put(NoteRow(this).apply { bind(note) }, top = if (index == 0) 0 else 10)
            }
        }
    }
    controls?.invoke()
    return scroll(page)
}

private fun DeskActivity.album(): View = row().apply {
    val config = resources.configuration
    val showArt = (config.screenWidthDp - 84) / config.fontScale >= 194
    val title = if (desk.cropFirst) "选图裁剪" else "选取图片"
    val hint = if (desk.cropFirst) "框选要识别的区域" else "支持多张图片"
    minimumHeight = dp(if (narrow) 118 else 136)
    setPadding(dp(if (narrow) 18 else 22), dp(10), dp(12), dp(10))
    val wash = GradientDrawable(GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFF103C39.toInt(), 0xFF1A5E51.toInt())).apply {
        cornerRadius = dp(22).toFloat()
    }
    background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x348EDDBA),
        wash, round(Color.WHITE, 22))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    contentDescription = title
    isFocusable = true
    setOnClickListener { pick() }
    put(column().apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        put(row().apply {
            put(text(title, if (narrow) 21f else 24f, Color.WHITE, true), WRAP)
            if (showArt) {
                gap(6)
                put(Symbol(context, Mark.ARROW, Color.WHITE), dp(21), dp(21))
            }
        })
        put(text(hint, 14f, 0xFFC0E8D9.toInt()), top = 9)
    }, 0, WRAP, 1f)
    if (showArt) {
        val width = when {
            narrow -> 82
            config.screenWidthDp < 390 -> 114
            else -> 132
        }
        put(ImageView(context).apply { setImageResource(R.drawable.sheets) }, dp(width), dp(width * 7 / 8))
    }
}

private fun DeskActivity.chooseLanguage() {
    drawer("离线识别") {
        put(chip("中英混排 · 简体与繁体", if (!desk.onlyLatin) ink.band else ink.tea) {
            dismiss(); desk.onlyLatin = false; showRoom(false)
        })
        gap(8)
        put(chip("仅拉丁文字", if (desk.onlyLatin) ink.band else ink.tea) {
            dismiss(); desk.onlyLatin = true; showRoom(false)
        })
        put(text(MODEL_NOTE, 14f, ink.note)
            .apply { pad(12) })
    }
}
