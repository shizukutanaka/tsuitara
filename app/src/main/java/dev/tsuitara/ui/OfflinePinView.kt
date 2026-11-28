package dev.tsuitara.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos

class OfflinePinView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    var centerLatitude = 35.681236
    var centerLongitude = 139.767125
    var spanLatitude = 0.02
    var spanLongitude = 0.02
    var onPinChanged: ((Double, Double) -> Unit)? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(205, 214, 224)
        strokeWidth = 2f
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(110, 130, 150)
        strokeWidth = 3f
    }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(35, 100, 170)
        strokeWidth = 6f
        style = Paint.Style.STROKE
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(35, 100, 170)
        style = Paint.Style.FILL
    }
    private var lastX = 0f
    private var lastY = 0f

    init {
        adjustLongitudeSpan()
    }

    fun zoom(factor: Double) {
        spanLatitude = (spanLatitude * factor).coerceIn(0.001, 90.0)
        spanLongitude = (spanLongitude * factor).coerceIn(0.001, 180.0)
        invalidate()
        notifyChanged()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(245, 248, 250))
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 0..10) {
            val x = w * i / 10f
            val y = h * i / 10f
            canvas.drawLine(x, 0f, x, h, gridPaint)
            canvas.drawLine(0f, y, w, y, gridPaint)
        }
        canvas.drawLine(w / 2f, 0f, w / 2f, h, axisPaint)
        canvas.drawLine(0f, h / 2f, w, h / 2f, axisPaint)
        canvas.drawCircle(w / 2f, h / 2f, 24f, pinPaint)
        canvas.drawCircle(w / 2f, h / 2f, 7f, fillPaint)
        canvas.drawLine(w / 2f, h / 2f + 24f, w / 2f, h / 2f + 52f, pinPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                lastX = event.x
                lastY = event.y
                if (width > 0 && height > 0) {
                    centerLongitude = wrapLongitude(centerLongitude - dx / width * spanLongitude)
                    centerLatitude = (centerLatitude + dy / height * spanLatitude).coerceIn(-85.0, 85.0)
                    adjustLongitudeSpan()
                    invalidate()
                    notifyChanged()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                notifyChanged()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun adjustLongitudeSpan() {
        val latitudeScale = cos(Math.toRadians(centerLatitude)).coerceIn(0.2, 1.0)
        spanLongitude = spanLatitude / latitudeScale
    }

    private fun wrapLongitude(value: Double): Double {
        var result = value
        while (result > 180.0) result -= 360.0
        while (result < -180.0) result += 360.0
        return result
    }

    private fun notifyChanged() {
        onPinChanged?.invoke(centerLatitude, centerLongitude)
    }
}
