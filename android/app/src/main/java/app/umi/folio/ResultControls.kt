package app.umi.folio

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout

/** The two reading surfaces share the title bar, not another row of tools. */
internal fun DeskActivity.pageTab(
    label: String, active: Boolean, spoken: String = label, go: () -> Unit
) = FrameLayout(this).apply {
    minimumWidth = dp(if (narrow) 52 else 62)
    minimumHeight = dp(52)
    isFocusable = true
    isSelected = active
    contentDescription = spoken
    setOnClickListener { go() }
    background = ripple(Color.TRANSPARENT, 12)
    addView(text(label, 17f, if (active) ink.type else ink.note, active).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        pad(if (narrow) 6 else 10, 5)
    }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
    if (active) addView(View(context).apply {
        background = round(ink.green, 2)
    }, FrameLayout.LayoutParams(dp(24), dp(3), Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply {
        bottomMargin = dp(3)
    })
}

/** Secondary actions are quiet, but still labelled and at least 48dp square. */
internal fun DeskActivity.penTool(
    name: String, label: String, mark: Mark, active: Boolean = false, go: () -> Unit
) = column().apply {
    gravity = Gravity.CENTER
    minimumHeight = dp(52)
    minimumWidth = dp(if (narrow) 54 else 63)
    isSelected = active
    isFocusable = true
    contentDescription = name
    background = ripple(Color.TRANSPARENT, 12)
    setOnClickListener { go() }
    val color = if (active) ink.green else ink.type
    put(Symbol(context, mark, color), dp(21), dp(21))
    put(text(label, 12f, color, active).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        gravity = Gravity.CENTER
    }, WRAP, top = 3)
}

/** Keep exact scope in accessibility and use a shorter, unambiguous caption
 * when the same information is already in the title. No autosizing or clipping. */
internal fun DeskActivity.copyAction(
    scope: String, compact: String = scope, copy: () -> Unit
) = chip(if (narrow || scope.length > 7) compact else scope, ink.cta, ink.over,
    if (narrow || scope.length > 7) null else Mark.COPY,
    if (narrow) 14f else 16f, copy
).apply {
    contentDescription = scope
    minimumHeight = dp(52)
}

internal fun DeskActivity.hairline() = View(this).apply { setBackgroundColor(ink.rule) }
