package app.umi.folio

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.view.*
import kotlin.math.*

/**
 * The paper stays in source pixels. Only the currently visible crop is decoded;
 * there is at most one pending preview per surface and one worker in flight.
 */
class PageSurface(
    context: Context, private val desk: Desk, private val leaf: Leaf,
    private val trimming: Boolean, private val compare: Boolean = false,
    private val selectionChanged: () -> Unit
) : View(context) {
    private val src = requireNotNull(leaf.source)
    private val area = if (trimming) src.full else requireNotNull(leaf.crop)
    private val view = if (trimming || compare) Viewport() else leaf.position
    private var focusBox: Box? = null
    private val plain = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawRect = RectF()
    private val paperRect = RectF()
    private val d = resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private var tile: Bitmap? = null
    private var tileArea: Box? = null
    private var awaiting = false
    private var failed = false
    private var selection: RectF? = null
    private var grab = 0
    private var multi = false
    private var lastX = 0f
    private var lastY = 0f
    private val initial get() = if (trimming && area.h < area.w * 2.5)
        min(width.toFloat()/area.w, height.toFloat()/area.h) else width.toFloat()/area.w
    private val scale get() = initial * view.zoom
    private fun x(px: Float) = view.sourceX(px, scale, area)
    private fun y(py: Float) = view.sourceY(py, scale, area)
    private fun rect(b: Box, out: RectF = drawRect): RectF {
        val ratio = scale
        out.set(
            (b.l-area.l)*ratio + view.x, (b.t-area.t)*ratio + view.y,
            (b.r-area.l)*ratio + view.x, (b.b-area.t)*ratio + view.y
        )
        return out
    }
    private fun clamp() {
        fun align(offset: Float, space: Float) =
            if (space > 0) space/2f else offset.coerceIn(space, 0f)
        view.x = align(view.x, width - area.w*scale)
        view.y = align(view.y, height - area.h*scale)
    }

    private val refresh = Runnable { updateTile() }

    private fun updateTile() {
        if (!isAttachedToWindow || width == 0 || height == 0 || awaiting || failed) return
        val margin = min(300f*d, height*.35f)
        val crop = Box(
            floor(x(-margin)).toInt(), floor(y(-margin)).toInt(),
            ceil(x(width+margin)).toInt(), ceil(y(height+margin)).toInt()
        ).clip(area)
        if (!crop.valid() || tileArea == crop) return
        val step = sampling(crop, 2048, previewBudget)
        awaiting = true
        desk.files.execute {
            val output = runCatching { src.decode(crop, step) }
            main.post {
                awaiting = false
                if (!isAttachedToWindow) {
                    output.getOrNull()?.recycle()
                    return@post
                }
                output.onSuccess {
                    tile = it
                    tileArea = crop
                    invalidate()
                    updateTile()
                }.onFailure {
                    failed = true
                    desk.tell?.invoke(it.explanation())
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(refresh)
        tile = null
        tileArea = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (compare) centerProof()
        clamp()
        post(refresh)
    }

    // Proof view has its own camera. A tap, zoom, or long press must never
    // affect picked lines, the source view's viewport or clipboard scope.
    fun focusLine(box: Box?) {
        focusBox = box
        centerProof()
        moved()
    }

    private fun centerProof() {
        val b = focusBox ?: return
        if (width == 0 || height == 0) return
        view.zoom = min(24*d / b.h, width*.92f / b.w).div(initial).coerceIn(1f, 7f)
        view.x = width/2f - ((b.l + b.r)/2f - area.l)*scale
        view.y = height/2f - (b.cy - area.t)*scale
    }

    private fun moved() {
        clamp()
        invalidate()
        removeCallbacks(refresh)
        postDelayed(refresh, 36)
    }

    fun jumpToCut(bottom: Boolean) {
        val cut = desk.cropBox ?: area
        view.zoom = 1f
        view.x = 0f
        view.y = if (bottom) height - (cut.b - area.t)*scale - height*.08f
            else -(cut.t-area.t)*scale + height*.08f
        moved()
    }

    private fun zoom(factor: Float, fx: Float, fy: Float) {
        if (compare) focusBox = null
        val before = view.zoom
        view.zoom = (before * factor).coerceIn(1f, 7f)
        view.x = fx - (fx - view.x) * view.zoom / before
        view.y = fy - (fy - view.y) * view.zoom / before
        moved()
    }

    private val pinch = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!multi) zoom(if (view.zoom > 1.2f) 1/view.zoom else 2.4f, e.x, e.y)
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (compare || multi || trimming || !isAttachedToWindow) return true
            val rows = leaf.reading?.lines ?: return true
            val hit = rows.indices.filter { rows[it].box.includes(x(e.x), y(e.y)) }
                .minByOrNull { abs(rows[it].box.cy - y(e.y)) } ?: return true
            if (!leaf.picked.remove(hit)) leaf.picked.add(hit)
            performClick()
            changed()
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (compare || multi || trimming || leaf.reading == null || !isAttachedToWindow) return
            selection = RectF(e.x, e.y, e.x, e.y)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if ((!trimming || grab == 0) && selection == null && !multi) {
                if (compare) focusBox = null
                view.x -= dx
                view.y -= dy
                moved()
            }
            return true
        }
    })

    private fun changed() {
        if (leaf.picked.isNotEmpty()) leaf.hasSelected = true
        invalidate()
        selectionChanged()
    }

    override fun performClick(): Boolean {
        // Emit the standard accessibility click event for an actual confirmed line tap.
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (scale <= 0) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            multi = false
            selection = null
            lastX = event.x
            lastY = event.y
            if (trimming) {
                val r = rect(desk.cropBox ?: area)
                val distances = listOf(abs(r.top-lastY), abs(r.bottom-lastY),
                    abs(r.left-lastX), abs(r.right-lastX))
                val nearest = distances.minOrNull() ?: Float.MAX_VALUE
                // In the body, a drag pans. Only grabs close to one of the edges trim it.
                grab = if (nearest <= 28*d) distances.indexOf(nearest) + 1 else 0
            }
        }
        if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            multi = true
            selection = null
            invalidate()
        }
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if (multi) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (trimming && grab != 0) {
                    val c = desk.cropBox ?: area
                    val px = x(event.x).roundToInt()
                    val py = y(event.y).roundToInt()
                    val minW = min(48, area.w)
                    val minH = min(48, area.h)
                    desk.cropBox = when (grab) {
                        1 -> c.copy(t = py.coerceIn(area.t, c.b - minH))
                        2 -> c.copy(b = py.coerceIn(c.t + minH, area.b))
                        3 -> c.copy(l = px.coerceIn(area.l, c.r - minW))
                        else -> c.copy(r = px.coerceIn(c.l + minW, area.r))
                    }
                    invalidate()
                }
                selection?.let {
                    it.right = event.x; it.bottom = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> selection?.let { drag ->
                drag.sort()
                leaf.reading?.lines?.forEachIndexed { i, row ->
                    if (RectF.intersects(rect(row.box), drag)) leaf.picked.add(i)
                }
                selection = null
                changed()
            }
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (view.zoom < 7f) info.addAction(
            android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(zoomIn, "放大图片"))
        if (view.zoom > 1f) info.addAction(
            android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(zoomOut, "恢复原始比例"))
    }

    private val zoomIn = generateViewId()
    private val zoomOut = generateViewId()

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action != zoomIn && action != zoomOut) return super.performAccessibilityAction(action, arguments)
        zoom(if (action == zoomIn) 2f else 1/view.zoom, width/2f, height/2f)
        return true
    }

    private fun edge(c: Canvas, r: RectF, color: Int, thickness: Float) {
        marker.style = Paint.Style.STROKE
        marker.color = color
        marker.strokeWidth = d*thickness
        c.drawRoundRect(r, d*2, d*2, marker)
        marker.style = Paint.Style.FILL
    }

    override fun onDraw(c: Canvas) {
        if (scale <= 0) return
        val surface = rect(area, paperRect)
        marker.color = Color.WHITE
        c.drawRect(surface, marker)
        tileArea?.let { loc -> tile?.let { c.drawBitmap(it, null, rect(loc), plain) } }
        if (compare) return
        if (trimming) {
            val frame = rect(desk.cropBox ?: area)
            c.save()
            c.clipOutRect(frame)
            c.drawColor(0x98102F30.toInt())
            c.restore()
            edge(c, frame, 0xff0E6953.toInt(), 3f)
            marker.color = 0xffF86239.toInt()
            for (a in listOf(frame.left,frame.right)) {
                for (b in listOf(frame.top,frame.bottom)) c.drawCircle(a,b,7*d,marker)
            }
            return
        }
        leaf.reading?.lines?.forEachIndexed { i, row ->
            val r = rect(row.box)
            if (r.bottom < 0 || r.top > height || r.right < 0 || r.left > width) return@forEachIndexed
            if (i in leaf.picked) {
                marker.color = 0x6074EDBD
                c.drawRoundRect(r,d*2,d*2,marker)
                edge(c, r, Color.WHITE, 2.8f)
                edge(c, r, 0xff106856.toInt(), 1.8f)
                marker.color = 0xffE05732.toInt()
                c.drawCircle(r.right,r.bottom,3.5f*d,marker)
            } else {
                marker.color = 0x2670E9BB
                c.drawRect(r, marker)
                marker.color = 0xBA28AC88.toInt()
                c.drawRect(r.left,r.bottom-d,r.right,r.bottom,marker)
            }
        }
        selection?.let {
            val r = drawRect.apply { set(it); sort() }
            marker.color = 0x307DEAD0
            c.drawRect(r,marker)
            edge(c,r,0xffF06840.toInt(),2f)
        }
    }
}
