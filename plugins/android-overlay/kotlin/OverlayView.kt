package __PACKAGE__.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Transparent 360 degree protractor drawn on top of other apps.
 *
 * - Short tap / long press: measure the bearing from the protractor centre and show a red heading line.
 * - One finger drag: move the overlay window.
 * - Two finger pinch: resize the overlay window.
 */
class OverlayView(context: Context) : View(context) {

    interface Listener {
        fun onMoveBy(dx: Float, dy: Float)
        fun onScaleRequested(sizePx: Int)
        fun onMeasured(angle: Float)
    }

    var listener: Listener? = null

    var showSectors: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var locked: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var measuredAngle = 0f
    private var hasMeasurement = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var pinching = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinching = true
                removeCallbacks(longPressRunnable)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = (width * detector.scaleFactor).toInt()
                listener?.onScaleRequested(target)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                pinching = false
            }
        },
    )

    private val longPressRunnable = Runnable {
        if (!dragging && !pinching) {
            measureAt(lastX, lastY)
        }
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = Color.parseColor("#F7FAFC")
    }
    private val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#FF4D4F")
    }
    private val headingDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF4D4F")
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(120, 255, 77, 79)
    }
    private val sectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(170, 34, 211, 238)
        pathEffect = DashPathEffect(floatArrayOf(dp(9f), dp(7f)), 0f)
    }
    private val centrePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F7FAFC")
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        contentDescription = "Juq 360 각도기 오버레이"
    }

    private fun dp(value: Float) = value * density

    private fun sp(value: Float) = value * scaledDensity

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val size = min(measuredWidth, measuredHeight)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - dp(6f)
        if (radius <= dp(20f)) return

        drawRing(canvas, cx, cy, radius)
        if (showSectors) {
            drawSectors(canvas, cx, cy, radius)
        }
        drawTicks(canvas, cx, cy, radius)
        drawCentre(canvas, cx, cy)
        if (hasMeasurement) {
            drawHeading(canvas, cx, cy, radius)
        }
        drawBadge(canvas, cx)
    }

    private fun drawRing(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        ringPaint.strokeWidth = dp(5f)
        ringPaint.color = Color.argb(90, 13, 27, 42)
        canvas.drawCircle(cx, cy, radius, ringPaint)
        ringPaint.strokeWidth = dp(1.6f)
        ringPaint.color = Color.argb(215, 247, 250, 252)
        canvas.drawCircle(cx, cy, radius, ringPaint)
    }

    private fun drawSectors(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        sectorPaint.strokeWidth = dp(1.6f)
        val rect = RectF(cx - radius * 0.9f, cy - radius * 0.9f, cx + radius * 0.9f, cy + radius * 0.9f)
        for (sector in 0 until 3) {
            canvas.drawArc(rect, -90f + sector * 120f, 120f, false, sectorPaint)
        }
        for (angle in intArrayOf(0, 120, 240)) {
            val radians = Math.toRadians(angle.toDouble())
            val x = cx + radius * sin(radians).toFloat()
            val y = cy - radius * cos(radians).toFloat()
            canvas.drawLine(cx, cy, x, y, sectorPaint)
        }
    }

    private fun drawTicks(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        for (degree in 0 until 360) {
            val isCardinal = degree % 90 == 0
            val isMajor = degree % 30 == 0
            val isMedium = degree % 10 == 0
            val length = when {
                isCardinal -> dp(18f)
                isMajor -> dp(14f)
                isMedium -> dp(9f)
                else -> dp(5f)
            }
            val radians = Math.toRadians(degree.toDouble())
            val sinValue = sin(radians).toFloat()
            val cosValue = cos(radians).toFloat()
            val startRadius = radius - length
            val startX = cx + startRadius * sinValue
            val startY = cy - startRadius * cosValue
            val endX = cx + radius * sinValue
            val endY = cy - radius * cosValue

            tickPaint.strokeWidth = dp(if (isCardinal) 5f else 3.4f)
            tickPaint.color = Color.argb(if (isCardinal || isMajor) 110 else 70, 13, 27, 42)
            canvas.drawLine(startX, startY, endX, endY, tickPaint)

            tickPaint.strokeWidth = when {
                isCardinal -> dp(2.4f)
                isMajor -> dp(1.9f)
                isMedium -> dp(1.1f)
                else -> dp(0.8f)
            }
            tickPaint.color = when {
                isCardinal -> Color.parseColor("#FFB84D")
                isMajor -> Color.argb(240, 247, 250, 252)
                isMedium -> Color.argb(200, 247, 250, 252)
                else -> Color.argb(120, 247, 250, 252)
            }
            canvas.drawLine(startX, startY, endX, endY, tickPaint)

            if (isMajor) {
                val label = if (degree == 0) "N·0" else degree.toString()
                textPaint.textSize = sp(if (isCardinal) 11f else 9.5f)
                textPaint.color = if (degree == 0) {
                    Color.parseColor("#FFB84D")
                } else {
                    Color.argb(235, 247, 250, 252)
                }
                val labelRadius = radius - dp(if (isCardinal) 30f else 26f)
                val labelX = cx + labelRadius * sinValue
                val labelY = cy - labelRadius * cosValue + textPaint.textSize / 3f
                canvas.drawText(label, labelX, labelY, textPaint)
            }
        }
    }

    private fun drawCentre(canvas: Canvas, cx: Float, cy: Float) {
        centrePaint.color = Color.argb(120, 13, 27, 42)
        canvas.drawCircle(cx, cy, dp(5.5f), centrePaint)
        centrePaint.color = Color.parseColor("#F7FAFC")
        canvas.drawCircle(cx, cy, dp(3.2f), centrePaint)
        centrePaint.color = Color.parseColor("#00AABE")
        canvas.drawCircle(cx, cy, dp(1.6f), centrePaint)
    }

    private fun drawHeading(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val radians = Math.toRadians(measuredAngle.toDouble())
        val sinValue = sin(radians).toFloat()
        val cosValue = cos(radians).toFloat()
        val endX = cx + radius * 0.94f * sinValue
        val endY = cy - radius * 0.94f * cosValue

        headingPaint.strokeWidth = dp(7f)
        headingPaint.color = Color.argb(90, 13, 27, 42)
        canvas.drawLine(cx, cy, endX, endY, headingPaint)

        headingPaint.strokeWidth = dp(3f)
        headingPaint.color = Color.parseColor("#FF4D4F")
        canvas.drawLine(cx, cy, endX, endY, headingPaint)

        headingDotPaint.color = Color.parseColor("#FF4D4F")
        canvas.drawCircle(endX, endY, dp(5.5f), headingDotPaint)
        headingDotPaint.color = Color.parseColor("#F7FAFC")
        canvas.drawCircle(endX, endY, dp(2.2f), headingDotPaint)

        sweepPaint.strokeWidth = dp(2f)
        val sweepRect = RectF(cx - radius * 0.35f, cy - radius * 0.35f, cx + radius * 0.35f, cy + radius * 0.35f)
        canvas.drawArc(sweepRect, -90f, measuredAngle, false, sweepPaint)
    }

    private fun drawBadge(canvas: Canvas, cx: Float) {
        val label = String.format(Locale.US, "%.1f°  %s", measuredAngle, compassPoint(measuredAngle))
        badgeTextPaint.textSize = sp(13f)
        val textWidth = badgeTextPaint.measureText(label)
        val badgeWidth = min(width.toFloat() - dp(4f), textWidth + dp(26f))
        val badgeHeight = dp(30f)
        val top = dp(2f)
        val rect = RectF(cx - badgeWidth / 2f, top, cx + badgeWidth / 2f, top + badgeHeight)

        badgePaint.color = when {
            hasMeasurement -> Color.argb(225, 200, 62, 55)
            locked -> Color.argb(205, 90, 70, 20)
            else -> Color.argb(215, 13, 27, 42)
        }
        canvas.drawRoundRect(rect, badgeHeight / 2f, badgeHeight / 2f, badgePaint)

        val baseline = rect.centerY() + badgeTextPaint.textSize / 2.9f
        canvas.drawText(label, cx, baseline, badgeTextPaint)

        if (locked) {
            textPaint.textSize = sp(9f)
            textPaint.color = Color.argb(235, 255, 184, 77)
            canvas.drawText("잠금", cx + badgeWidth / 2f - dp(15f), rect.centerY() - dp(1f), textPaint)
        }
    }

    private fun compassPoint(angle: Float): String {
        val points = arrayOf(
            "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
            "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW",
        )
        val normalized = ((angle % 360f) + 360f) % 360f
        val index = (((normalized + 11.25f) / 22.5f).toInt()) % 16
        return points[index]
    }

    private fun measureAt(x: Float, y: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val radians = atan2(x - cx, cy - y)
        var degrees = Math.toDegrees(radians.toDouble()).toFloat()
        degrees = ((degrees % 360f) + 360f) % 360f
        measuredAngle = degrees
        hasMeasurement = true
        invalidate()
        listener?.onMeasured(degrees)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (pinching || event.pointerCount > 1) {
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                dragging = false
                isPressed = true
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, 420L)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (!dragging && hypot(event.x - downX, event.y - downY) > touchSlop) {
                    dragging = true
                    removeCallbacks(longPressRunnable)
                }
                if (dragging) {
                    listener?.onMoveBy(dx, dy)
                    lastX = event.x
                    lastY = event.y
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                isPressed = false
                if (!dragging && !pinching) {
                    measureAt(event.x, event.y)
                }
                dragging = false
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                isPressed = false
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }
}
