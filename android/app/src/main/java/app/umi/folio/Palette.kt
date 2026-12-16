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
    val paper = Color.parseColor(if (dark) "#152425" else "#FFFEFB")
    val type = Color.parseColor(if (dark) "#E5EDE9" else "#172E30")
    val note = Color.parseColor(if (dark) "#B2C5BE" else "#566866")
    val tea = Color.parseColor(if (dark) "#29423F" else "#E2EBE2")
    val green = Color.parseColor(if (dark) "#91E7CC" else "#126555")
    val band = Color.parseColor(if (dark) "#205B50" else "#A7F0D6")
    val rule = Color.parseColor(if (dark) "#304140" else "#E2E7E2")
    val seal = Color.parseColor(if (dark) "#FA956C" else "#CB4928")
    val warn = Color.parseColor(if (dark) "#FFA887" else "#A6391F")
    val cta = Color.parseColor(if (dark) "#9DE6CE" else "#103C39")
    val over = Color.parseColor(if (dark) "#0D2824" else "#FCFFFA")
}

enum class Mark { PHOTO, CAMERA, SCAN, PDF, CLOCK, BACK, MORE, COPY, CLIP, ADD, CROSS, ARROW, PEN, SHARE, SELECT, EYE_OFF, DOWN, CLOSE, TRASH, QR }

class Symbol(context: Context, private val kind: Mark, private val ink: Int) : View(context) {
    private val path = Path()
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
            path.reset()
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
            Mark.TRASH -> {
                line(3,6,21,6)
                line(9,6,9,3,15,3,15,6)
                line(5,6,6,20,7,21,17,21,18,20,19,6)
                line(10,10,10,17)
                line(14,10,14,17)
            }
            Mark.QR -> {
                c.drawRoundRect(3f,3f,10f,10f,1f,1f,p)
                c.drawRoundRect(14f,3f,21f,10f,1f,1f,p)
                c.drawRoundRect(3f,14f,10f,21f,1f,1f,p)
                line(14,14,17,14,17,17,21,17)
                line(14,18,14,21,17,21)
                line(21,13,21,14)
                line(21,20,21,21)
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
            Mark.PEN -> {
                line(4,20,5,15,17,3,21,7,9,19,4,20)
                line(14,6,18,10)
            }
            Mark.SHARE -> {
                for ((x,y) in listOf(5 to 12, 18 to 5, 18 to 19)) c.drawCircle(x.toFloat(), y.toFloat(), 3f, p)
                line(8,11,15,6)
                line(8,13,15,18)
            }
            Mark.SELECT -> {
                line(3,6,5,8,8,4)
                line(12,6,21,6)
                line(3,12,5,14,8,10)
                line(12,12,21,12)
                line(3,18,5,20,8,16)
                line(12,18,21,18)
            }
            Mark.EYE_OFF -> {
                line(3,3,21,21)
                c.drawPath(path.apply {
                    reset()
                    moveTo(6.5f,6.5f)
                    quadTo(4f,8f,1.5f,12f)
                    quadTo(8f,22f,16.5f,18f)
                    moveTo(10f,5f)
                    quadTo(17f,4f,22.5f,12f)
                    quadTo(21f,14f,20f,15f)
                }, p)
                c.drawArc(9f,9f,15f,15f,45f,180f,false,p)
            }
            Mark.DOWN -> line(6,9,12,15,18,9)
            Mark.CLOSE -> { c.drawCircle(12f,12f,9f,p); line(9,9,15,15); line(9,15,15,9) }
            Mark.ADD -> { line(5,12,19,12); line(12,5,12,19) }
            Mark.CROSS -> { line(6,6,18,18); line(6,18,18,6) }
            Mark.ARROW -> { line(5,19,19,5); line(7,5,19,5,19,17) }
        }
    }
}
