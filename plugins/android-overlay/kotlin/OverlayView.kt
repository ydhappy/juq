package __PACKAGE__.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.math.abs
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
 * v3 behaviour
 * - The 120° three-sector guide is always drawn (the old 120° toggle is gone).
 * - Three reading slots (1 · 2 · 3). The floating bar of [OverlayService] switches the active slot
 *   and deletes a slot by pressing the same number twice; [toggleSlot] holds that logic.
 * - A touch or a drag on the dial sets the angle of the active slot, so any reading can be moved
 *   freely. Dragging the centre hub moves the window, and a two finger pinch zooms and pans it.
 * - Ring, ticks, numbers, 120° guides and the reading lines all use one accent colour and one text
 *   scale, both read from [OverlayPrefs] and pushed in by the service.
 */
class OverlayView(context: Context) : View(context) {

    interface Listener {
        /** A drag on the centre hub started; rawX/rawY are absolute screen pixels. */
        fun onDragStart(rawX: Float, rawY: Float)

        /** Absolute screen position of the dragging finger. */
        fun onDrag(rawX: Float, rawY: Float)

        fun onDragEnd()

        /**
         * A pinch asks for a window of [sizePx] kept centred on the fixed screen point
         * ([centerRawX], [centerRawY]) — the raw midpoint of the two fingers. Raw screen coordinates
         * never depend on the window position, so resizing the window cannot feed back into the
         * next gesture event and make the dial shake.
         */
        fun onScaleRequested(centerRawX: Float, centerRawY: Float, sizePx: Int)

        /** Slot values in fixed order 1·2·3 (`null` = slot off) plus the active slot index (-1 none). */
        fun onReadingsChanged(slots: Array<Float?>, activeSlot: Int)
    }

    companion object {
        const val MAX_READINGS = 3

        /** Slot colours are only used by the in-app preview; the overlay itself draws in one colour. */
        val READING_COLORS = intArrayOf(
            Color.parseColor("#FF4D4F"),
            Color.parseColor("#2E7CF6"),
            Color.parseColor("#22C55E"),
        )

        private val INK = Color.parseColor("#0D1B2A")
        private val PAPER = Color.parseColor("#F7FAFC")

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

    var locked: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** Unified colour of ring, ticks, numbers, 120° guides and reading lines. */
    var accentColor: Int = OverlayPrefs.DEFAULT_ACCENT_COLOR
        set(value) {
            field = value
            invalidate()
        }

    /** Multiplier applied to every text size drawn on the dial. */
    var textScale: Float = OverlayPrefs.DEFAULT_TEXT_SCALE
        set(value) {
            field = value.coerceIn(OverlayPrefs.MIN_TEXT_SCALE, OverlayPrefs.MAX_TEXT_SCALE)
            invalidate()
        }

    /** Slot 0 = 1st reading, 1 = 2nd, 2 = 3rd. -1 means "no slot selected yet". */
    var activeSlot: Int = -1
        private set

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val dragThreshold = 10f * density
    private val hubRadius = 44f * density

    private val readings = arrayOfNulls<Float>(MAX_READINGS)

    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false
    private var draggingFromHub = false
    private var measuring = false
    private var pinching = false
    private var suppressTouch = false

    // Pinch bookkeeping: everything below is measured in raw screen pixels at the moment the second
    // finger lands, and the window is only ever placed from those fixed values.
    private var pinchStartSpan = 0f
    private var pinchStartSize = 0f
    private var preTouchReadings: Array<Float?>? = null
    private var preTouchActiveSlot: Int = -1
    private var lastPinchSize = 0f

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
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val capRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(9f), dp(7f)), 0f)
    }
    private val centrePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        contentDescription = "360도 각도기 오버레이"
    }

    private fun dp(value: Float) = value * density

    private fun sp(value: Float) = value * scaledDensity

    private fun alphaColor(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun slotColor(slot: Int): Int = READING_COLORS.getOrElse(slot) { accentColor }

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

    fun slotValues(): Array<Float?> = readings.copyOf()

    fun isSlotOn(slot: Int): Boolean = readings.getOrNull(slot) != null

    /**
     * Behaviour of the `1` · `2` · `3` chips:
     * - slot off → switch it on at 0° and make it the active slot
     * - slot on but the active slot is another one → just select it
     * - slot on and already active → switch it off again
     */
    fun toggleSlot(slot: Int) {
        if (slot < 0 || slot >= MAX_READINGS) return
        val current = readings[slot]
        when {
            current == null -> {
                readings[slot] = 0f
                activeSlot = slot
            }

            activeSlot != slot -> activeSlot = slot

            else -> {
                readings[slot] = null
                activeSlot = firstActiveSlot(excluding = slot)
            }
        }
        invalidate()
        notifyReadings()
    }

    fun clearReadings() {
        for (index in readings.indices) readings[index] = null
        activeSlot = -1
        invalidate()
        notifyReadings()
    }

    /** Sets the angle of the active slot; falls back to the first empty slot, then to slot 1. */
    fun setActiveAngle(angle: Float) {
        setAngle(angle, notify = true)
    }

    /** Live updates while a finger drags get notify = false; the release sends the final value. */
    private fun setAngle(angle: Float, notify: Boolean) {
        val slot = resolveTargetSlot()
        val normalized = ((angle % 360f) + 360f) % 360f
        val changed = readings[slot] != normalized
        readings[slot] = normalized
        activeSlot = slot
        if (changed) invalidate()
        if (notify) notifyReadings()
    }

    private fun resolveTargetSlot(): Int {
        if (activeSlot in 0 until MAX_READINGS) return activeSlot
        for (index in readings.indices) {
            if (readings[index] == null) return index
        }
        return 0
    }

    private fun firstActiveSlot(excluding: Int): Int {
        for (index in readings.indices) {
            if (index != excluding && readings[index] != null) return index
        }
        return -1
    }

    private fun notifyReadings() {
        listener?.onReadingsChanged(readings.copyOf(), activeSlot)
    }

    // ---------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - dp(6f)
        if (radius <= dp(20f)) return

        drawRing(canvas, cx, cy, radius)
        drawSectors(canvas, cx, cy, radius)
        drawTicks(canvas, cx, cy, radius)
        drawCentre(canvas, cx, cy)
        drawSweep(canvas, cx, cy, radius)
        drawHeadings(canvas, cx, cy, radius)
        drawBadge(canvas, cx)
    }

    private fun drawRing(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        ringPaint.strokeWidth = dp(6f)
        ringPaint.color = Color.argb(80, 13, 27, 42)
        canvas.drawCircle(cx, cy, radius, ringPaint)
        ringPaint.strokeWidth = dp(2.2f)
        ringPaint.color = alphaColor(accentColor, 225)
        canvas.drawCircle(cx, cy, radius, ringPaint)
    }

    /** The 120° three-sector guide is always on in v3. */
    private fun drawSectors(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        sectorPaint.strokeWidth = dp(3.2f)
        sectorPaint.color = Color.argb(70, 13, 27, 42)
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

        sectorPaint.strokeWidth = dp(1.6f)
        sectorPaint.color = alphaColor(accentColor, 170)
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

            // Dark backing keeps the ticks readable on a bright map.
            tickPaint.strokeWidth = dp(if (isCardinal) 5f else 3.4f)
            tickPaint.color = Color.argb(if (isCardinal || isMajor) 105 else 55, 13, 27, 42)
            canvas.drawLine(startX, startY, endX, endY, tickPaint)

            tickPaint.strokeWidth = when {
                isCardinal -> dp(2.4f)
                isMajor -> dp(1.9f)
                isMedium -> dp(1.1f)
                else -> dp(0.8f)
            }
            tickPaint.color = alphaColor(
                accentColor,
                when {
                    isCardinal -> 250
                    isMajor -> 215
                    isMedium -> 170
                    else -> 110
                },
            )
            canvas.drawLine(startX, startY, endX, endY, tickPaint)

            if (isMajor) {
                val label = if (degree == 0) "N·0" else degree.toString()
                textPaint.textSize = sp((if (isCardinal) 11f else 9.5f) * textScale)
                val labelRadius = radius - dp(if (isCardinal) 30f else 26f)
                val labelX = cx + labelRadius * sinValue
                val labelY = cy - labelRadius * cosValue + textPaint.textSize / 3f
                drawOutlinedText(
                    canvas,
                    label,
                    labelX,
                    labelY,
                    alphaColor(accentColor, if (isCardinal) 255 else 235),
                )
            }
        }
    }

    private fun drawCentre(canvas: Canvas, cx: Float, cy: Float) {
        // The hub doubles as the window drag handle.
        centrePaint.color = Color.argb(115, 13, 27, 42)
        canvas.drawCircle(cx, cy, dp(19f), centrePaint)
        centrePaint.color = alphaColor(accentColor, if (locked) 160 else 225)
        canvas.drawCircle(cx, cy, dp(17f), centrePaint)
        centrePaint.color = Color.argb(235, 13, 27, 42)
        canvas.drawCircle(cx, cy, dp(5.5f), centrePaint)
        centrePaint.color = alphaColor(accentColor, 255)
        canvas.drawCircle(cx, cy, dp(3f), centrePaint)
    }

    /** Only the newest reading gets the wide sweep arc so three readings stay readable. */
    private fun drawSweep(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val newestIndex = readings.indices.lastOrNull { readings[it] != null } ?: return
        val angle = readings[newestIndex] ?: return
        sweepPaint.strokeWidth = dp(2f)
        sweepPaint.color = alphaColor(slotColor(newestIndex), 115)
        val sweepRect = RectF(
            cx - radius * 0.35f,
            cy - radius * 0.35f,
            cx + radius * 0.35f,
            cy + radius * 0.35f,
        )
        canvas.drawArc(sweepRect, -90f, angle, false, sweepPaint)
    }

    private fun drawHeadings(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        readings.forEachIndexed { index, value ->
            val angle = value ?: return@forEachIndexed
            val isActive = index == activeSlot
            val color = slotColor(index)
            val radians = Math.toRadians(angle.toDouble())
            val sinValue = sin(radians).toFloat()
            val cosValue = cos(radians).toFloat()
            val endX = cx + radius * 0.94f * sinValue
            val endY = cy - radius * 0.94f * cosValue

            headingPaint.strokeWidth = dp(if (isActive) 9f else 7f)
            headingPaint.color = Color.argb(if (isActive) 110 else 80, 13, 27, 42)
            canvas.drawLine(cx, cy, endX, endY, headingPaint)

            headingPaint.strokeWidth = dp(if (isActive) 4.6f else 2.8f)
            headingPaint.color = alphaColor(color, if (isActive) 255 else 210)
            canvas.drawLine(cx, cy, endX, endY, headingPaint)

            val capRadius = dp(if (isActive) 10.5f else 9f)
            capPaint.color = alphaColor(color, if (isActive) 255 else 230)
            canvas.drawCircle(endX, endY, capRadius, capPaint)
            capRingPaint.strokeWidth = dp(1.8f)
            capRingPaint.color = Color.argb(150, 13, 27, 42)
            canvas.drawCircle(endX, endY, capRadius, capRingPaint)

            val previousAlign = textPaint.textAlign
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = sp((if (isActive) 10.5f else 9.5f) * textScale)
            textPaint.color = PAPER
            canvas.drawText(
                "${index + 1}",
                endX,
                endY + textPaint.textSize / 3f,
                textPaint,
            )
            textPaint.textAlign = previousAlign

            if (isActive) {
                capRingPaint.strokeWidth = dp(1.4f)
                capRingPaint.color = alphaColor(color, 235)
                canvas.drawCircle(endX, endY, capRadius + dp(3.4f), capRingPaint)
            }
        }
    }

    private fun drawBadge(canvas: Canvas, cx: Float) {
        val active = activeReadings()
        val maxTextWidth = width.toFloat() - dp(58f)

        if (active.isEmpty()) {
            val label = "터치: 각도 · 허브/두손가락: 이동"
            badgeTextPaint.textAlign = Paint.Align.CENTER
            badgeTextPaint.textSize = sp(11.5f * textScale)
            badgeTextPaint.color = alphaColor(PAPER, 240)
            var textWidth = badgeTextPaint.measureText(label)
            var guard = 0
            while (textWidth > maxTextWidth && badgeTextPaint.textSize > sp(7.5f) && guard < 20) {
                badgeTextPaint.textSize -= sp(0.4f)
                textWidth = badgeTextPaint.measureText(label)
                guard += 1
            }
            val badgeWidth = min(width.toFloat() - dp(6f), textWidth + dp(24f))
            val badgeHeight = sp(11.5f * textScale) + dp(16f)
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

        badgeTextPaint.textAlign = Paint.Align.LEFT
        badgeTextPaint.textSize = sp((if (labels.size >= 3) 11.5f else 12.5f) * textScale)
        var textWidth = 0f
        labels.forEach { label -> textWidth = max(textWidth, badgeTextPaint.measureText(label)) }
        var guard = 0
        while (textWidth > maxTextWidth && badgeTextPaint.textSize > sp(7.5f) && guard < 24) {
            badgeTextPaint.textSize -= sp(0.4f)
            textWidth = 0f
            labels.forEach { label -> textWidth = max(textWidth, badgeTextPaint.measureText(label)) }
            guard += 1
        }

        val lineHeight = badgeTextPaint.textSize * 1.42f
        val dotRadius = badgeTextPaint.textSize * 0.22f
        val padding = dp(9f)
        val dotSpace = dotRadius * 2f + dp(5f)
        val badgeWidth = min(width.toFloat() - dp(6f), textWidth + dotSpace + padding * 2f)
        val badgeHeight = lineHeight * labels.size + dp(8f)
        val top = dp(2f)
        val rect = RectF(cx - badgeWidth / 2f, top, cx + badgeWidth / 2f, top + badgeHeight)

        badgePaint.color = Color.argb(232, 13, 27, 42)
        canvas.drawRoundRect(rect, dp(11f), dp(11f), badgePaint)

        var row = 0
        readings.forEachIndexed { index, value ->
            if (value == null) return@forEachIndexed
            val centerY = top + dp(4f) + lineHeight * row + lineHeight / 2f
            val isActive = index == activeSlot
            val color = slotColor(index)
            if (isActive) {
                badgePaint.color = alphaColor(color, 56)
                val highlight = RectF(
                    rect.left + dp(3f),
                    centerY - lineHeight / 2f,
                    rect.right - dp(3f),
                    centerY + lineHeight / 2f,
                )
                canvas.drawRoundRect(highlight, dp(7f), dp(7f), badgePaint)
            }
            badgeDotPaint.color = alphaColor(color, if (isActive) 255 else 210)
            canvas.drawCircle(rect.left + padding + dotRadius, centerY, dotRadius, badgeDotPaint)
            badgeTextPaint.color = if (isActive) alphaColor(PAPER, 255) else alphaColor(PAPER, 205)
            canvas.drawText(
                labels[row],
                rect.left + padding + dotSpace,
                centerY + badgeTextPaint.textSize / 2.9f,
                badgeTextPaint,
            )
            row += 1
        }

        if (locked) {
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = sp(8.5f * textScale)
            textPaint.color = Color.argb(235, 255, 184, 77)
            canvas.drawText("잠금", cx, rect.bottom + sp(10f), textPaint)
        }
    }

    /** Draws text with a thin dark outline so a light accent stays readable on a light map. */
    private fun drawOutlinedText(canvas: Canvas, text: String, x: Float, y: Float, color: Int) {
        val previousColor = textPaint.color
        textPaint.color = Color.argb(120, 13, 27, 42)
        val offset = dp(1.1f)
        canvas.drawText(text, x - offset, y, textPaint)
        canvas.drawText(text, x + offset, y, textPaint)
        canvas.drawText(text, x, y - offset, textPaint)
        canvas.drawText(text, x, y + offset, textPaint)
        textPaint.color = color
        canvas.drawText(text, x, y, textPaint)
        textPaint.color = previousColor
    }

    // ---------------------------------------------------------------- touch

    private fun angleAt(x: Float, y: Float): Float {
        val radians = atan2(x - width / 2f, height / 2f - y)
        var degrees = Math.toDegrees(radians.toDouble()).toFloat()
        degrees = ((degrees % 360f) + 360f) % 360f
        return degrees
    }

    private fun isOnHub(x: Float, y: Float): Boolean =
        hypot(x - width / 2f, y - height / 2f) <= hubRadius

    private fun endDrag() {
        if (dragging) {
            dragging = false
            listener?.onDragEnd()
        }
        draggingFromHub = false
    }

    // ---------------------------------------------------------------- pinch (zoom)

    private fun spanOf(event: MotionEvent): Float =
        if (event.pointerCount < 2) {
            0f
        } else {
            hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))
        }

    /** Raw screen midpoint of the fingers; independent of where the window currently is. */
    private fun rawMidpoint(event: MotionEvent): Pair<Float, Float> {
        val count = event.pointerCount.coerceAtLeast(1)
        var x = 0f
        var y = 0f
        for (index in 0 until count) {
            x += event.getRawX(index)
            y += event.getRawY(index)
        }
        return Pair(x / count, y / count)
    }

    /**
     * Locks the zoom to the values at the moment the second finger lands: the span between the
     * fingers and the window size then in use. Every later frame is computed from these, never from
     * the window that the previous frame just moved.
     */
    private fun beginPinch(event: MotionEvent) {
        pinching = true
        suppressTouch = true
        measuring = false
        endDrag()
        val saved = preTouchReadings
        if (saved != null) {
            for (i in readings.indices) readings[i] = saved[i]
            activeSlot = preTouchActiveSlot
            preTouchReadings = null
            invalidate()
            notifyReadings()
        }
        if (event.pointerCount < 2) return
        pinchStartSpan = spanOf(event).coerceAtLeast(dp(16f))
        pinchStartSize = width.toFloat().coerceAtLeast(1f)
        lastPinchSize = pinchStartSize
    }

    private fun updatePinch(event: MotionEvent) {
        if (event.pointerCount < 2 || pinchStartSpan <= 0f) return
        val midpoint = rawMidpoint(event)
        val target = pinchStartSize * (spanOf(event) / pinchStartSpan)
        // Deadband against finger tremor, then follow only half of each remaining gap so a single
        // noisy frame cannot jump the window.
        val minimumStep = max(2f, pinchStartSize * 0.008f)
        val next = if (abs(target - lastPinchSize) >= minimumStep) {
            lastPinchSize + (target - lastPinchSize) * 0.5f
        } else {
            lastPinchSize
        }
        lastPinchSize = next
        listener?.onScaleRequested(midpoint.first, midpoint.second, next.roundToInt())
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.pointerCount > 1) {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> if (!pinching) {
                    beginPinch(event)
                    return true
                }

                MotionEvent.ACTION_MOVE -> if (pinching) {
                    updatePinch(event)
                    return true
                }
            }
            // Any other multi-touch event belongs to the zoom gesture and must not measure or drag.
            suppressTouch = true
            measuring = false
            endDrag()
            return true
        }
        if (pinching) {
            // One finger is left after a zoom: ignore it until the whole gesture ends, so the angle
            // does not jump when the second finger lifts.
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pinching = false
                    suppressTouch = false
                    measuring = false
                    endDrag()
                }

                else -> Unit
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                dragging = false
                suppressTouch = false
                isPressed = true

                if (isOnHub(event.x, event.y)) {
                    measuring = false
                    draggingFromHub = true
                    preTouchReadings = null
                } else {
                    draggingFromHub = false
                    measuring = true
                    preTouchReadings = readings.copyOf()
                    preTouchActiveSlot = activeSlot
                    setActiveAngle(angleAt(event.x, event.y))
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (suppressTouch) return true
                if (draggingFromHub) {
                    if (!dragging) {
                        val travel = hypot(event.rawX - downRawX, event.rawY - downRawY)
                        if (travel > dragThreshold) {
                            dragging = true
                            listener?.onDragStart(downRawX, downRawY)
                        }
                    }
                    if (dragging) listener?.onDrag(event.rawX, event.rawY)
                } else if (measuring) {
                    setAngle(angleAt(event.x, event.y), notify = false)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                isPressed = false
                val wasDragging = dragging
                endDrag()
                if (!wasDragging && !pinching && !suppressTouch && measuring) {
                    setActiveAngle(angleAt(event.x, event.y))
                }
                measuring = false
                suppressTouch = false
                preTouchReadings = null
                performClick()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                measuring = false
                suppressTouch = false
                preTouchReadings = null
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
        listener = null
        super.onDetachedFromWindow()
    }
}
