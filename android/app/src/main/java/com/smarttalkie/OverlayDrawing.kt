package com.smarttalkie

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.sin

internal class OverlayBubbleView(
    context: Context,
    private val touch: (MotionEvent) -> Boolean,
    private val invalidated: (String) -> Unit,
    private val configurationChanged: () -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var frame = OverlayFrame(OverlayMode.READY)
        set(value) {
            if (field == value) return
            field = value
            contentDescription = when (value.mode) {
                OverlayMode.READY -> "按住说话，拖动可移动"
                OverlayMode.REQUESTING -> "正在申请发言"
                OverlayMode.TALKING -> "正在发言，剩余 ${value.secondsLeft.coerceIn(0, 60)} 秒，松手结束"
                OverlayMode.RECEIVING -> "正在接收语音"
                OverlayMode.NO_LISTENERS -> "暂无其他人收听"
                OverlayMode.OFFLINE -> "离线"
            }
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "按住说话，拖动可移动"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = touch(event)
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) invalidated("OVERLAY_NOT_VISIBLE")
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) invalidated("OVERLAY_NOT_VISIBLE")
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) invalidated("OVERLAY_FOCUS_LOST")
    }
    override fun onDetachedFromWindow() {
        invalidated("OVERLAY_DETACHED")
        super.onDetachedFromWindow()
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        configurationChanged()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        val radius = size * 0.48f
        val seconds = frame.secondsLeft.coerceIn(0, 60)
        val time = SystemClock.uptimeMillis()
        val phase = (time % 1200L) / 1200f
        val color = when (frame.mode) {
            OverlayMode.READY -> Color.rgb(24, 132, 78)
            OverlayMode.REQUESTING -> Color.rgb(173, 111, 0)
            OverlayMode.TALKING -> Color.rgb(190, 40, 46)
            OverlayMode.RECEIVING -> Color.rgb(29, 103, 199)
            OverlayMode.NO_LISTENERS, OverlayMode.OFFLINE -> Color.rgb(101, 111, 123)
        }
        paint.style = Paint.Style.FILL; paint.color = color
        canvas.drawCircle(cx, cy, radius, paint)
        paint.color = Color.WHITE; paint.strokeWidth = size * 0.035f
        paint.strokeCap = Paint.Cap.ROUND; paint.style = Paint.Style.STROKE
        if (frame.mode == OverlayMode.REQUESTING) {
            val inset = size * 0.085f
            canvas.drawArc(RectF(inset, inset, width - inset, height - inset), phase * 360f, 100f, false, paint)
        }
        if (frame.mode == OverlayMode.TALKING) {
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            paint.isFakeBoldText = seconds <= 5
            paint.textSize = size * if (seconds <= 5) 0.44f else 0.37f
            canvas.drawText(seconds.toString(), cx, cy - (paint.ascent() + paint.descent()) / 2, paint)
            paint.isFakeBoldText = false
            if (seconds <= 5) {
                paint.style = Paint.Style.STROKE
                paint.alpha = (155 + 100 * sin(phase * Math.PI * 2)).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, size * 0.42f, paint)
                paint.alpha = 255
            }
        } else if (frame.mode == OverlayMode.RECEIVING) {
            // Only an anonymous blue waveform is drawn; no member data enters this view.
            for (i in -2..2) {
                val height = size * (0.12f + 0.16f * (1 + sin(phase * Math.PI * 2 + i)).toFloat())
                val x = cx + i * size * 0.12f
                canvas.drawLine(x, cy - height / 2, x, cy + height / 2, paint)
            }
        } else {
            val mic = RectF(cx - size * 0.085f, cy - size * 0.22f, cx + size * 0.085f, cy + size * 0.06f)
            canvas.drawRoundRect(mic, size * 0.085f, size * 0.085f, paint)
            canvas.drawArc(RectF(cx - size * 0.15f, cy - size * 0.08f, cx + size * 0.15f, cy + size * 0.17f), 0f, 180f, false, paint)
            canvas.drawLine(cx, cy + size * 0.17f, cx, cy + size * 0.25f, paint)
            canvas.drawLine(cx - size * 0.09f, cy + size * 0.25f, cx + size * 0.09f, cy + size * 0.25f, paint)
            if (frame.mode == OverlayMode.OFFLINE) {
                canvas.drawLine(cx - size * 0.23f, cy + size * 0.24f, cx + size * 0.23f, cy - size * 0.24f, paint)
                paint.style = Paint.Style.FILL; paint.textAlign = Paint.Align.CENTER; paint.textSize = size * 0.15f
                canvas.drawText("离线", cx, cy + size * 0.39f, paint)
            }
        }
        if (isAttachedToWindow && isShown && (frame.mode == OverlayMode.REQUESTING || frame.mode == OverlayMode.RECEIVING ||
                frame.mode == OverlayMode.TALKING && seconds <= 5)) postInvalidateOnAnimation()
    }
}

internal class OverlayCloseView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var targeted = false
        set(value) { if (field != value) { field = value; invalidate() } }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        paint.color = if (targeted) Color.rgb(180, 27, 40) else Color.argb(220, 56, 61, 69)
        paint.style = Paint.Style.FILL
        val rect = RectF(maxOf(0f, width / 2f - 110 * density), 8 * density,
            minOf(width.toFloat(), width / 2f + 110 * density), height - 8 * density)
        canvas.drawRoundRect(rect, 24 * density, 24 * density, paint)
        paint.color = Color.WHITE; paint.textSize = 16 * density; paint.textAlign = Paint.Align.CENTER
        canvas.drawText("移到此处关闭", width / 2f, height / 2f - (paint.ascent() + paint.descent()) / 2, paint)
    }
}
