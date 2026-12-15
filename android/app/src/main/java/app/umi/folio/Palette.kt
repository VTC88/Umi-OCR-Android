package app.umi.folio

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.math.roundToInt

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
fun Context.sp(n: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, n, resources.displayMetrics)
fun Context.night() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
    Configuration.UI_MODE_NIGHT_YES
fun View.pad(x: Int, y: Int = x) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))
fun LinearLayout.put(v: View, w: Int = MATCH, h: Int = WRAP, weight: Float = 0f, top: Int = 0) {
    addView(v, LinearLayout.LayoutParams(w, h, weight).apply { topMargin = context.dp(top) })
}
fun LinearLayout.gap(n: Int) {
    if (orientation == LinearLayout.HORIZONTAL) put(Space(context), context.dp(n), 1)
    else put(Space(context), 1, context.dp(n))
}
fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.round(color: Int, r: Int = 22, stroke: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(r).toFloat()
    if (stroke != 0) setStroke(dp(1), stroke)
}
fun Context.ripple(color: Int, r: Int = 26) = RippleDrawable(
    ColorStateList.valueOf(0x3383B09F), round(color, r), round(Color.WHITE, r)
)

class Ink(val dark: Boolean) {
    val desk = Color.parseColor(if (dark) "#101D1D" else "#F5F4ED")
    val paper = Color.parseColor(if (dark) "#1C3030" else "#FFFEFA")
    val type = Color.parseColor(if (dark) "#EDF6EF" else "#102F30")
    val note = Color.parseColor(if (dark) "#AAC0BA" else "#48625F")
    val tea = Color.parseColor(if (dark) "#29423F" else "#E2EBE2")
    val green = Color.parseColor(if (dark) "#93EBCE" else "#126252")
    val band = Color.parseColor(if (dark) "#205B50" else "#A7F0D6")
    val seal = Color.parseColor(if (dark) "#FA956C" else "#CB4928")
    val warn = Color.parseColor(if (dark) "#FFA887" else "#A6391F")
    val cta = Color.parseColor(if (dark) "#99E8CE" else "#102F30")
    val over = Color.parseColor(if (dark) "#0D2824" else "#FCFFFA")
}

enum class Mark { PHOTO, CAMERA, SCAN, PDF, CLOCK, BACK, MORE, COPY, CLIP, ADD, CROSS, ARROW }

class Symbol(context: Context, private val kind: Mark, private val ink: Int) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }
    override fun onDraw(c: Canvas) {
        c.scale(width / 24f, height / 24f)
        fun line(vararg v: Int) {
            val path = Path()
            path.moveTo(v[0].toFloat(), v[1].toFloat())
            for (i in 2 until v.size step 2) path.lineTo(v[i].toFloat(), v[i+1].toFloat())
            c.drawPath(path, p)
        }
        when (kind) {
            Mark.PHOTO -> {
                c.drawRoundRect(2f, 3f, 22f, 21f, 4f, 4f, p)
                c.drawCircle(8f, 9f, 1.6f, p)
                line(3,18,9,13,12,16,17,10,22,15)
            }
            Mark.CAMERA -> {
                line(4,7,8,7,10,4,14,4,16,7,20,7,22,9,22,18,20,20,4,20,2,18,2,9,4,7)
                c.drawCircle(12f, 13f, 4f, p)
            }
            Mark.SCAN -> {
                repeat(4) {
                    line(3,8,3,3,8,3)
                    c.rotate(90f,12f,12f)
                }
                line(6,12,18,12)
                line(8,9,12,9)
                line(12,15,16,15)
            }
            Mark.PDF -> {
                line(5,21,5,3,14,3,20,9,20,21,5,21)
                line(14,3,14,9,20,9)
                line(9,13,15,13)
                line(9,17,13,17)
            }
            Mark.CLOCK -> {
                c.drawArc(3f,3f,21f,21f,209f,303f,false,p)
                line(3,4,3,9,8,9)
                line(12,7,12,12,15,14)
            }
            Mark.BACK -> line(15,5,8,12,15,19)
            Mark.MORE -> for (x in listOf(5f,12f,19f)) c.drawCircle(x,12f,1f,p)
            Mark.COPY -> {
                c.drawRoundRect(8f,7f,21f,21f,3f,3f,p)
                line(4,16,3,16,3,3,16,3)
            }
            Mark.CLIP -> {
                line(1,6,18,6,18,23)
                line(6,1,6,18,23,18)
            }
            Mark.ADD -> { line(5,12,19,12); line(12,5,12,19) }
            Mark.CROSS -> { line(6,6,18,18); line(6,18,18,6) }
            Mark.ARROW -> { line(5,19,19,5); line(7,5,19,5,19,17) }
        }
    }
}

/** A physical paper stack. No draggable-looking affordance until the real page arrives. */
class Cover(context: Context, private val ink: Ink) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val mono = Typeface.MONOSPACE
    private val d = resources.displayMetrics.density
    override fun onDraw(c: Canvas) {
        val w = width / d
        val h = height / d
        c.scale(d, d)
        fun sheet(turn: Float, color: Int, dy: Float) {
            c.save()
            c.rotate(turn, w / 2, h / 2)
            p.color = color
            c.drawRoundRect(14f, 14f + dy, w - 14, h - 12 + dy, 13f, 13f, p)
            c.restore()
        }
        sheet(-4f, ink.tea, 2f)
        sheet(3.4f, if (ink.dark) 0xff2d544d.toInt() else 0xffcbe8d9.toInt(), -2f)
        sheet(0f, 0x16052626, 3f)
        sheet(0f, ink.paper, 0f)
        val margin = 36f
        p.typeface = mono
        p.textSize = 10.5f
        p.color = ink.note
        p.letterSpacing = .10f
        c.drawText("UMI  /  OCR", margin, 48f, p)
        p.letterSpacing = 0f
        c.drawText("01", w - 56, 48f, p)
        val size = minOf(context.sp(47f)/d, (w - margin * 2 - 8) / 4.2f, (h - 108) / 2.5f)
        val base = h / 2 + 6
        p.typeface = bold
        p.textSize = size
        p.color = ink.type
        c.drawText("从图里", margin, base, p)
        val second = base + size * 1.16f
        val end = margin + p.measureText("取一段字")
        val stroke = Path().apply {
            moveTo(margin-5, second-size*.54f)
            lineTo(end+7, second-size*.61f)
            lineTo(end+2, second+size*.12f)
            lineTo(margin-8, second+size*.20f)
            close()
        }
        p.color = ink.band
        c.drawPath(stroke, p)
        p.color = ink.type
        c.drawText("取一段字", margin, second, p)
        p.color = ink.seal
        c.drawCircle(end+10f, second-1, 4.2f, p)
        p.typeface = Typeface.DEFAULT
        p.color = ink.note
        p.textSize = minOf(context.sp(13f)/d, (w - 98)/13.2f)
        c.drawText("离线识别  ·  可一次选多张", margin, h - 36, p)
        p.color = ink.seal
        p.strokeWidth = 2.2f
        c.drawLine(w-50, h-37, w-38, h-49, p)
        c.drawLine(w-49, h-49, w-38, h-49, p)
        c.drawLine(w-38, h-49, w-38, h-38, p)
    }
}
