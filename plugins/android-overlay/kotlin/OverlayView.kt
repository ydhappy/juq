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
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Transparent 360 degree protractor drawn on top of other apps.
 *
 * - Short tap / long press: measure the bearing from the protractor centre and keep it as one of up
 *   to three readings (1 red, 2 blue, 3 green; a fourth measurement replaces slot 1 again).
 * - One finger drag: move the overlay window. Movement is driven by raw screen coordinates so the
 *   window follows the finger without the jitter that relative event.x/event.y produced.
 * - Two finger pinch: resize the overlay window (window movement pauses while pinching).
 */
class OverlayView(context: Context) : View(context) {

    interface Listener {
        /** A single finger drag passed the touch threshold; rawX/rawY are absolute screen pixels. */
        fun onDragStart(rawX: Float, rawY: Float)

        /** Absolute screen position of the dragging finger. */
        fun onDrag(rawX: Float, rawY: Float)

        fun onDragEnd()

        fun onScaleRequested(sizePx: Int)

        fun onMeasured(angle: Float)

        fun onReadingsChanged(angles: FloatArray)
    }

    companion object {
        const val MAX_READINGS = 3

        val READING_COLORS = intArrayOf(
            Color.parseColor("#FF4D4F"),
            Color.parseColor("#2E7CF6"),
            Color.parseColor("#22C55E"),
        )

        fun formatLabel(index: Int, angle: Float): String =
            String.format(Locale.US, "%d) %.1f° %s", index + 1, angle, compassPoint(angle))

        fun compassPoint(angle: Float): String {
            val points = arrayOf(
                "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
                "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW",
            )
            val normalized = ((angle % 360f) + 360f) % 360f
            val index = (((normalized + 11.25f) / 22.5f).toInt()) % 16
            return points[index]
        }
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
    private val dragThreshold = 10f * density

    /** Slot 0 = 1st reading (red), 1 = 2nd (blue), 2 = 3rd (green). */
    private val readings = arrayOfNulls<Float>(MAX_READINGS)
    private var nextSlot = 0

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var pinching = false
    private var suppressDrag = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinching = true
                suppressDrag = true
                endDrag()
                removeCallbacks(longPressRunnable)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = (width * detector.scaleFactor).roundToInt()
                listener?.onScaleRequested(target)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                pinching = false
            }
        },
    )

    private val longPressRunnable = Runnable {
        if (!dragging && !pinching && !suppressDrag) {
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
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val badgeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val headingDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(170, 34, 211, 238)
        pathEffect = DashPathEffect(floatArrayOf(dp(9f), dp(7f)), 0f)
    }
    private val centrePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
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

    // ---------------------------------------------------------------- readings

    fun activeReadings(): FloatArray {
        val values = ArrayList<Float>(MAX_READINGS)
        readings.forEach { value -> if (value != null) values.add(value) }
        return values.toFloatArray()
    }

    fun clearReadings() {
        for (index in readings.indices) readings[index] = null
        nextSlot = 0
        invalidate()
        listener?.onReadingsChanged(activeReadings())
    }

    private fun addReading(angle: Float) {
        readings[nextSlot] = angle
        nextSlot = (nextSlot + 1) % MAX_READINGS
        invalidate()
        listener?.onMeasured(angle)
        listener?.onReadingsChanged(activeReadings())
    }

    // ---------------------------------------------------------------- drawing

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
        drawSweep(canvas, cx, cy, radius)
        drawHeadings(canvas, cx, cy, radius)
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

    /** Only the newest reading gets the wide sweep arc so three readings stay readable. */
    private fun drawSweep(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val newestIndex = readings.indices.lastOrNull { readings[it] != null } ?: return
        val angle = readings[newestIndex] ?: return
        val color = READING_COLORS[newestIndex]
        sweepPaint.strokeWidth = dp(2f)
        sweepPaint.color = Color.argb(110, Color.red(color), Color.green(color), Color.blue(color))
        val sweepRect = RectF(cx - radius * 0.35f, cy - radius * 0.35f, cx + radius * 0.35f, cy + radius * 0.35f)
        canvas.drawArc(sweepRect, -90f, angle, false, sweepPaint)
    }

    private fun drawHeadings(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        readings.forEachIndexed { index, value ->
            val angle = value ?: return@forEachIndexed
            val color = READING_COLORS[index]
            val radians = Math.toRadians(angle.toDouble())
            val sinValue = sin(radians).toFloat()
            val cosValue = cos(radians).toFloat()
            val endX = cx + radius * 0.94f * sinValue
            val endY = cy - radius * 0.94f * cosValue

            headingPaint.strokeWidth = dp(7f)
            headingPaint.color = Color.argb(85, 13, 27, 42)
            canvas.drawLine(cx, cy, endX, endY, headingPaint)

            headingPaint.strokeWidth = dp(3f)
            headingPaint.color = color
            canvas.drawLine(cx, cy, endX, endY, headingPaint)

            headingDotPaint.color = color
            canvas.drawCircle(endX, endY, dp(5.5f), headingDotPaint)
            headingDotPaint.color = Color.parseColor("#F7FAFC")
            canvas.drawCircle(endX, endY, dp(2.2f), headingDotPaint)

            val labelX = cx + radius * 0.72f * sinValue
            val labelY = cy - radius * 0.72f * cosValue
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = sp(11f)
            textPaint.color = color
            canvas.drawText("${index + 1}", labelX, labelY + textPaint.textSize / 3f, textPaint)
            textPaint.textAlign = Paint.Align.CENTER
        }
    }

    private fun drawBadge(canvas: Canvas, cx: Float) {
        val active = activeReadings()
        badgeTextPaint.textSize = sp(if (active.size >= 3) 11.5f else 12.5f)
        val lineHeight = badgeTextPaint.textSize * 1.42f
        val dotRadius = badgeTextPaint.textSize * 0.22f

        if (active.isEmpty()) {
            val label = "터치해 각도 측정"
            badgeTextPaint.textAlign = Paint.Align.CENTER
            badgeTextPaint.color = Color.argb(235, 247, 250, 252)
            val textWidth = badgeTextPaint.measureText(label)
            val badgeWidth = min(width.toFloat() - dp(6f), textWidth + dp(24f))
            val badgeHeight = dp(26f)
            val top = dp(2f)
            val rect = RectF(cx - badgeWidth / 2f, top, cx + badgeWidth / 2f, top + badgeHeight)
            badgePaint.color = when {
                locked -> Color.argb(205, 90, 70, 20)
                else -> Color.argb(200, 13, 27, 42)
            }
            canvas.drawRoundRect(rect, badgeHeight / 2f, badgeHeight / 2f, badgePaint)
            canvas.drawText(label, cx, rect.centerY() + badgeTextPaint.textSize / 2.9f, badgeTextPaint)
            badgeTextPaint.textAlign = Paint.Align.LEFT
            return
        }

        val labels = ArrayList<String>(active.size)
        readings.forEachIndexed { index, value ->
            if (value != null) labels.add(formatLabel(index, value))
        }

        var textWidth = 0f
        labels.forEach { label -> textWidth = max(textWidth, badgeTextPaint.measureText(label)) }
        val padding = dp(9f)
        val dotSpace = dotRadius * 2f + dp(5f)
        val badgeWidth = min(width.toFloat() - dp(6f), textWidth + dotSpace + padding * 2f)
        val badgeHeight = lineHeight * labels.size + dp(8f)
        val top = dp(2f)
        val rect = RectF(cx - badgeWidth / 2f, top, cx + badgeWidth / 2f, top + badgeHeight)

        badgePaint.color = Color.argb(232, 13, 27, 42)
        canvas.drawRoundRect(rect, dp(11f), dp(11f), badgePaint)

        var slot = 0
        readings.forEachIndexed { index, value ->
            if (value == null) return@forEachIndexed
            val centerY = top + dp(4f) + lineHeight * slot + lineHeight / 2f
            badgeDotPaint.color = READING_COLORS[index]
            canvas.drawCircle(rect.left + padding + dotRadius, centerY, dotRadius, badgeDotPaint)
            badgeTextPaint.color = Color.parseColor("#F7FAFC")
            canvas.drawText(
                labels[slot],
                rect.left + padding + dotSpace,
                centerY + badgeTextPaint.textSize / 2.9f,
                badgeTextPaint,
            )
            slot += 1
        }

        if (locked) {
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = sp(8.5f)
            textPaint.color = Color.argb(235, 255, 184, 77)
            canvas.drawText("잠금", cx, rect.bottom + sp(10f), textPaint)
        }
    }

    // ---------------------------------------------------------------- touch

    private fun measureAt(x: Float, y: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val radians = atan2(x - cx, cy - y)
        var degrees = Math.toDegrees(radians.toDouble()).toFloat()
        degrees = ((degrees % 360f) + 360f) % 360f
        addReading(degrees)
    }

    private fun endDrag() {
        if (dragging) {
            dragging = false
            listener?.onDragEnd()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (pinching || event.pointerCount > 1) {
            suppressDrag = true
            removeCallbacks(longPressRunnable)
            endDrag()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastX = event.x
                lastY = event.y
                dragging = false
                suppressDrag = false
                isPressed = true
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, 420L)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (suppressDrag) return true
                if (!dragging) {
                    // Absolute screen distance: the window never moves before the threshold, so the
                    // measurement never fights the drag and small finger tremors are ignored.
                    val travel = hypot(event.rawX - downRawX, event.rawY - downRawY)
                    if (travel > dragThreshold) {
                        dragging = true
                        removeCallbacks(longPressRunnable)
                        listener?.onDragStart(downRawX, downRawY)
                    } else {
                        lastX = event.x
                        lastY = event.y
                    }
                }
                if (dragging) {
                    listener?.onDrag(event.rawX, event.rawY)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                isPressed = false
                val wasDragging = dragging
                endDrag()
                if (!wasDragging && !pinching && !suppressDrag) {
                    measureAt(event.x, event.y)
                }
                suppressDrag = false
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                isPressed = false
                endDrag()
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
