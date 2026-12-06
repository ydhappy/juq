package __PACKAGE__.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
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
 * v3.4 behaviour
 * - The 120° three-sector guide is always drawn (the old 120° toggle is gone).
 * - Three reading slots (1 · 2 · 3). A short tap on a chip restores a hidden slot at the angle it
 *   last held (0° the first time) or only selects it; a long press hides the slot but keeps that
 *   angle for the next tap. [tapSlot] and [hideSlot] hold that logic.
 * - Every angle snaps to [ANGLE_STEP] (5°), which is why the 120° guide lands exactly on a tick.
 * - A touch or a drag on the dial sets the angle of the active slot, so any reading can be moved
 *   freely. Dragging the centre hub moves the window, and a two finger pinch zooms and pans it.
 * - The compass word next to a reading is Korean (북·북동·동…), eight points wide.
 * - The centre pin is drawn 70 % transparent so map labels underneath stay readable.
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
         * A pinch asks for a window of [sizePx] whose [anchorFracX]·[anchorFracY] point (0..1 inside
         * the window) sits on the raw screen point ([anchorRawX], [anchorRawY]) — the midpoint of the
         * two fingers. Because the anchor is a fraction of the window, the dial grows and shrinks
         * around the fingers instead of jumping so that its centre lands under them, and the raw
         * coordinates never depend on the window position, so resizing cannot feed back into the
         * next gesture event and make the dial shake.
         */
        fun onScaleRequested(
            anchorRawX: Float,
            anchorRawY: Float,
            anchorFracX: Float,
            anchorFracY: Float,
            sizePx: Int,
        )

        /** Slot values in fixed order 1·2·3 (`null` = slot off) plus the active slot index (-1 none). */
        fun onReadingsChanged(slots: Array<Float?>, activeSlot: Int)
    }

    companion object {
        const val MAX_READINGS = 3

        /** Every angle is snapped to this step, so 0° and 355° are the only extremes (360° → 0°). */
        const val ANGLE_STEP = 5f

        /** Eight point compass in Korean, clockwise from north. */
        private val COMPASS_POINTS = arrayOf("북", "북동", "동", "남동", "남", "남서", "서", "북서")

        /** Slot colours are only used by the in-app preview; the overlay itself draws in one colour. */
        val READING_COLORS = intArrayOf(
            Color.parseColor("#FF4D4F"),
            Color.parseColor("#2E7CF6"),
            Color.parseColor("#22C55E"),
        )

        private val INK = Color.parseColor("#0D1B2A")
        private val PAPER = Color.parseColor("#F7FAFC")

        /** The 120° guide always sits at these bearings; kept out of onDraw to avoid an allocation. */
        private val SECTOR_ANGLES = intArrayOf(0, 120, 240)

        /** 0·30·…·330 labels, built once instead of formatting a string on every frame. */
        private val MAJOR_LABELS: Array<String> = Array(12) { index ->
            val degree = index * 30
            if (degree == 0) "북·0" else degree.toString()
        }

        /** 70 % transparent: 255 × 0.3 ≈ 77. */
        private const val PIN_ALPHA = 77

        /** "1) 120° 남동" — the degree is always a multiple of [ANGLE_STEP]. */
        fun formatLabel(index: Int, angle: Float): String =
            String.format(Locale.US, "%d) %d° %s", index + 1, angle.roundToInt(), compassPoint(angle))

        /** 0° north, 45° apart: 0 북 · 45 북동 · 90 동 · 135 남동 · 180 남 · 225 남서 · 270 서 · 315 북서. */
        fun compassPoint(angle: Float): String {
            val normalized = normalize(angle)
            val index = (((normalized + 22.5f) / 45f).toInt()) % COMPASS_POINTS.size
            return COMPASS_POINTS[index]
        }

        /** Wraps any angle into 0 ≤ angle < 360. */
        fun normalize(angle: Float): Float = ((angle % 360f) + 360f) % 360f

        /**
         * Snaps to the nearest 5° and wraps 360° back to 0°. Integer arithmetic keeps the stored
         * value free of float noise, so a badge never reads "124.99998°".
         */
        fun snapAngle(angle: Float): Float {
            val steps = (normalize(angle) / ANGLE_STEP).roundToInt()
            return ((steps * ANGLE_STEP.toInt()) % 360).toFloat()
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
            dropDialCache()
            invalidate()
        }

    /** Multiplier applied to every text size drawn on the dial. */
    var textScale: Float = OverlayPrefs.DEFAULT_TEXT_SCALE
        set(value) {
            field = value.coerceIn(OverlayPrefs.MIN_TEXT_SCALE, OverlayPrefs.MAX_TEXT_SCALE)
            dropDialCache()
            invalidate()
        }

    /**
     * Transparent margin between the window edge and the dial (v3.5, M-1). The service makes the
     * window "dial + 2 × surfacePadding" square, so a pinch whose second finger lands just outside
     * the ring still reaches this view instead of panning the map. Everything is drawn centred in
     * the padded window, so the angle, hub and pinch maths stay in the same coordinate system.
     */
    var surfacePadding: Int = 0
        set(value) {
            val next = value.coerceAtLeast(0)
            if (field == next) return
            field = next
            dropDialCache()
            invalidate()
        }

    /** Slot 0 = 1st reading, 1 = 2nd, 2 = 3rd. -1 means "no slot selected yet". */
    var activeSlot: Int = -1
        private set

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val dragThreshold = 10f * density
    private val hubRadius = 44f * density

    /** Angle of each slot, or null while the slot is hidden. */
    private val readings = arrayOfNulls<Float>(MAX_READINGS)

    /**
     * Last angle each slot held before it was hidden (0° for a slot never measured). Hiding a slot
     * through a long press only clears [readings]; the angle waits here until the next short tap.
     */
    private val lastAngles = FloatArray(MAX_READINGS) { 0f }

    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false
    private var draggingFromHub = false
    private var measuring = false
    private var pinching = false
    private var suppressTouch = false

    // Pinch bookkeeping. The span and the window size of the moment the second finger lands are the
    // baseline of the whole zoom, so every frame is computed from them instead of from the window
    // that the previous frame just resized (that feedback is what used to look like shaking).
    private var pinchStartSpan = 0f
    private var pinchStartSize = 0f
    private var pinchAnchorFracX = 0.5f
    private var pinchAnchorFracY = 0.5f
    private var preTouchReadings: Array<Float?>? = null
    private var preTouchActiveSlot: Int = -1
    private var lastPinchSize = 0f

    /**
     * v3.5 (M-10): ring, 120° guide, ticks and numbers never change while the dial is dragged, so
     * they are drawn once into this bitmap and blitted per frame. It is thrown away when the size,
     * the accent colour, the text scale or the surface padding changes.
     */
    private var dialCache: Bitmap? = null

    /** "1) 120° 남동" lines of the badge, rebuilt only when the readings change. */
    private val badgeLabels = ArrayList<String>(MAX_READINGS)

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

    /** Set when the cache bitmap could not be allocated, so drawing stays on the direct path. */
    private var cacheDisabled = false

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        contentDescription = "360도 각도기 오버레이"
        // v3.4: the pins of the last run come back exactly as they were left (on/off, angle, which
        // slot was active). Only a fresh install starts with slot 1 live at 0° and slots 2·3 off.
        // v3.5.1: a damaged preferences file must not stop the overlay from being drawn.
        val restored = try {
            restorePins()
        } catch (error: Throwable) {
            Log.e("JuqOverlay", "핀 복원 실패", error)
            false
        }
        if (!restored) {
            readings[0] = 0f
            activeSlot = 0
        }
        refreshBadgeLabels()
    }

    /**
     * Reads the stored pin state. Returns true whenever a previous run stored one — even when all
     * three pins had been switched off, which is a state of its own and must not fall back to the
     * fresh-install default.
     */
    private fun restorePins(): Boolean {
        if (!OverlayPrefs.hasSavedState(context)) return false
        for (index in readings.indices) {
            lastAngles[index] = OverlayPrefs.slotAngle(context, index)
            readings[index] = if (OverlayPrefs.slotOn(context, index)) {
                snapAngle(lastAngles[index])
            } else {
                null
            }
        }
        val savedActive = OverlayPrefs.savedActiveSlot(context)
        activeSlot = if (savedActive in readings.indices && readings[savedActive] != null) {
            savedActive
        } else {
            firstActiveSlot(excluding = -1)
        }
        return true
    }

    /**
     * Stores the three pins (on/off, angle, active slot) for the next run. Interactive changes use
     * apply(); the service's exit paths pass commit = true so the file is on disk before the process
     * can go away.
     */
    fun persistPins(commit: Boolean = false) {
        val on = BooleanArray(MAX_READINGS) { readings[it] != null }
        val angles = FloatArray(MAX_READINGS) { readings[it] ?: lastAngles[it] }
        OverlayPrefs.savePins(context, on, angles, activeSlot, commit)
    }

    private fun dp(value: Float) = value * density

    private fun sp(value: Float) = value * scaledDensity

    /** Radius of the drawn dial inside the padded window. */
    private fun dialRadius(w: Int, h: Int): Float =
        (min(w, h) - surfacePadding * 2) / 2f - dp(6f)

    private fun dropDialCache() {
        // v3.5.2: the bitmap is dropped, never recycle()d. The frame that was just drawn from it is
        // still on its way through the render thread (hwui keeps its own reference until the GPU is
        // done), and recycling it there is a native crash - an interpreter-level exception that no
        // try/catch can see, which is exactly the kind of death that leaves the overlay gone with no
        // message. The garbage collector frees the pixels; a cache miss just redraws the layers.
        dialCache = null
    }

    private fun refreshBadgeLabels() {
        badgeLabels.clear()
        readings.forEachIndexed { index, value ->
            if (value != null) badgeLabels.add(formatLabel(index, value))
        }
    }

    private fun alphaColor(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun slotColor(slot: Int): Int = READING_COLORS.getOrElse(slot) { accentColor }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // v3.5.2: a measure pass runs outside every try/catch the service has, so it stays trivial.
        try {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val size = min(measuredWidth, measuredHeight)
            setMeasuredDimension(size, size)
        } catch (error: Throwable) {
            setMeasuredDimension(
                MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1),
                MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(1),
            )
        }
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
     * A short tap on the `1` · `2` · `3` chips:
     * - hidden slot → switch it on again at the angle it last held (0° the first time) and select it
     * - live slot → just make it the slot the next touch moves (a short tap never hides a pin now)
     *
     * Hiding is the long press ([hideSlot]), so the two gestures never fight each other.
     */
    fun tapSlot(slot: Int) {
        if (slot < 0 || slot >= MAX_READINGS) return
        if (readings[slot] == null) {
            readings[slot] = lastAngles[slot]
        }
        activeSlot = slot
        refreshBadgeLabels()
        invalidate()
        notifyReadings()
        persistPins()
    }

    /**
     * A long press on a live chip: hide that pin but remember its angle.
     * Returns true when a slot was actually hidden, false when it was already off.
     */
    fun hideSlot(slot: Int): Boolean {
        if (slot < 0 || slot >= MAX_READINGS) return false
        val current = readings[slot] ?: return false
        lastAngles[slot] = current
        readings[slot] = null
        if (activeSlot == slot) activeSlot = firstActiveSlot(excluding = slot)
        refreshBadgeLabels()
        invalidate()
        notifyReadings()
        persistPins()
        return true
    }

    /** `지우기`: a full reset — every pin and every remembered angle goes back to 0°. */
    fun clearReadings() {
        for (index in readings.indices) readings[index] = null
        for (index in lastAngles.indices) lastAngles[index] = 0f
        activeSlot = -1
        refreshBadgeLabels()
        invalidate()
        notifyReadings()
        persistPins()
    }

    /** Sets the angle of the active slot; falls back to the first empty slot, then to slot 1. */
    fun setActiveAngle(angle: Float) {
        setAngle(angle, notify = true)
    }

    /** Live updates while a finger drags get notify = false; the release sends the final value. */
    private fun setAngle(angle: Float, notify: Boolean) {
        val slot = resolveTargetSlot()
        val snapped = snapAngle(angle)
        // Remembered even while the pin is live, so a long press has the newest angle to restore.
        lastAngles[slot] = snapped
        val changed = readings[slot] != snapped
        readings[slot] = snapped
        activeSlot = slot
        if (changed) {
            refreshBadgeLabels()
            invalidate()
        }
        if (notify) {
            notifyReadings()
            persistPins()
        }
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
        // v3.5.1: drawing must never crash the overlay. A frame that fails is skipped and the cache
        // is turned off, so the next frame draws the layers directly.
        try {
            super.onDraw(canvas)
            drawDial(canvas)
        } catch (error: Throwable) {
            cacheDisabled = true
            dropDialCache()
            Log.e("JuqOverlay", "각도기 그리기 실패", error)
        }
    }

    private fun drawDial(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val radius = dialRadius(w, h)
        if (radius <= dp(20f)) return

        val cached = dialCache
        if (cached != null && cached.width == w && cached.height == h && !cached.isRecycled) {
            canvas.drawBitmap(cached, 0f, 0f, null)
        } else if (pinching || cacheDisabled) {
            // A pinch changes the window size every frame, so rebuilding a full size bitmap here
            // would be the expensive path; draw the static layers directly for those few frames and
            // let the next settled frame build the cache.
            drawStaticLayers(canvas, w / 2f, h / 2f, radius)
        } else {
            val fresh = try {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            } catch (error: Throwable) {
                cacheDisabled = true
                Log.e("JuqOverlay", "캐시 비트맵 생성 실패", error)
                null
            }
            if (fresh == null) {
                drawStaticLayers(canvas, w / 2f, h / 2f, radius)
            } else {
                drawStaticLayers(Canvas(fresh), w / 2f, h / 2f, radius)
                dropDialCache()
                dialCache = fresh
                canvas.drawBitmap(fresh, 0f, 0f, null)
            }
        }

        val cx = w / 2f
        val cy = h / 2f
        drawCentre(canvas, cx, cy)
        drawSweep(canvas, cx, cy, radius)
        drawHeadings(canvas, cx, cy, radius)
        drawBadge(canvas, cx, w - surfacePadding * 2f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        try {
            super.onSizeChanged(w, h, oldw, oldh)
        } catch (error: Throwable) {
            Log.e("JuqOverlay", "크기 변경 처리 실패", error)
        }
        cacheDisabled = false
        dropDialCache()
    }

    /** Ring, 120° guide, ticks and numbers: the part of the dial that only changes on resize. */
    private fun drawStaticLayers(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        drawRing(canvas, cx, cy, radius)
        drawSectors(canvas, cx, cy, radius)
        drawTicks(canvas, cx, cy, radius)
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
        for (angle in SECTOR_ANGLES) {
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
        for (angle in SECTOR_ANGLES) {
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
                val label = MAJOR_LABELS[degree / 30]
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

    /** The centre pin stays 70 % transparent (alpha 77) so place names under it are not covered. */
    private fun drawCentre(canvas: Canvas, cx: Float, cy: Float) {
        // The hub doubles as the window drag handle.
        centrePaint.color = Color.argb(PIN_ALPHA, 13, 27, 42)
        canvas.drawCircle(cx, cy, dp(19f), centrePaint)
        centrePaint.color = alphaColor(accentColor, PIN_ALPHA)
        canvas.drawCircle(cx, cy, dp(17f), centrePaint)
        centrePaint.color = Color.argb(PIN_ALPHA, 13, 27, 42)
        canvas.drawCircle(cx, cy, dp(5.5f), centrePaint)
        centrePaint.color = alphaColor(accentColor, PIN_ALPHA)
        canvas.drawCircle(cx, cy, dp(3f), centrePaint)
        // A hairline ring marks the drag handle without hiding what is underneath.
        centrePaint.style = Paint.Style.STROKE
        centrePaint.strokeWidth = dp(1.2f)
        centrePaint.color = alphaColor(accentColor, 120)
        canvas.drawCircle(cx, cy, dp(19f), centrePaint)
        centrePaint.style = Paint.Style.FILL
    }

    /** Only the newest reading gets the wide sweep arc so three readings stay readable. */
    private fun drawSweep(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        // v3.5 (G-2): the sweep follows the reading the user is working on (the active slot), and
        // falls back to the newest live slot when nothing is selected.
        val index = if (activeSlot in readings.indices && readings[activeSlot] != null) {
            activeSlot
        } else {
            readings.indices.lastOrNull { readings[it] != null } ?: return
        }
        val angle = readings[index] ?: return
        sweepPaint.strokeWidth = dp(2f)
        sweepPaint.color = alphaColor(slotColor(index), 115)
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

    private fun drawBadge(canvas: Canvas, cx: Float, contentWidth: Float) {
        val maxTextWidth = contentWidth - dp(58f)

        if (badgeLabels.isEmpty()) {
            val label = "한 손가락: 각도 · 두 손가락: 확대 · 허브 드래그: 이동"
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
            val badgeWidth = min(contentWidth - dp(6f), textWidth + dp(24f))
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

        badgeTextPaint.textAlign = Paint.Align.LEFT
        badgeTextPaint.textSize = sp((if (badgeLabels.size >= 3) 11.5f else 12.5f) * textScale)
        var textWidth = 0f
        badgeLabels.forEach { label -> textWidth = max(textWidth, badgeTextPaint.measureText(label)) }
        var guard = 0
        while (textWidth > maxTextWidth && badgeTextPaint.textSize > sp(7.5f) && guard < 24) {
            badgeTextPaint.textSize -= sp(0.4f)
            textWidth = 0f
            badgeLabels.forEach { label -> textWidth = max(textWidth, badgeTextPaint.measureText(label)) }
            guard += 1
        }

        val lineHeight = badgeTextPaint.textSize * 1.42f
        val dotRadius = badgeTextPaint.textSize * 0.22f
        val padding = dp(9f)
        val dotSpace = dotRadius * 2f + dp(5f)
        val badgeWidth = min(contentWidth - dp(6f), textWidth + dotSpace + padding * 2f)
        val badgeHeight = lineHeight * badgeLabels.size + dp(8f)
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
            // v3.5.1: never index past the cached labels, whatever state the readings are in.
            val label = badgeLabels.getOrNull(row) ?: return@forEachIndexed
            canvas.drawText(
                label,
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

    /**
     * v3.5 (M-2): a touch inside the drawn ring (with a small tolerance) may set an angle. The
     * transparent margin around the dial does not, so a tap that looks like it landed on the map
     * can never silently move the pin.
     */
    private fun isOnDial(x: Float, y: Float): Boolean {
        val radius = dialRadius(width, height)
        if (radius <= 0f) return false
        return hypot(x - width / 2f, y - height / 2f) <= radius + dp(2f)
    }

    private fun endDrag() {
        if (dragging) {
            dragging = false
            listener?.onDragEnd()
        }
        draggingFromHub = false
    }

    // ---------------------------------------------------------------- pinch (zoom)

    /**
     * The two pointer indices of the current zoom gesture, skipping [skipIndex] (the finger that is
     * lifting). Null when fewer than two fingers remain.
     */
    private fun zoomPair(event: MotionEvent, skipIndex: Int = -1): IntArray? {
        var first = -1
        var second = -1
        for (index in 0 until event.pointerCount) {
            if (index == skipIndex) continue
            if (first < 0) {
                first = index
            } else {
                second = index
                break
            }
        }
        return if (first >= 0 && second >= 0) intArrayOf(first, second) else null
    }

    private fun spanOf(event: MotionEvent, pair: IntArray): Float =
        hypot(event.getX(pair[1]) - event.getX(pair[0]), event.getY(pair[1]) - event.getY(pair[0]))

    /**
     * Locks the zoom to the values of this moment: the span between the fingers, the window size in
     * use, and the point of the window (as a 0..1 fraction) that sits between the fingers. Every
     * later frame is computed from these, so the dial zooms around the fingers instead of jumping.
     */
    private fun rebasePinch(event: MotionEvent, skipIndex: Int = -1) {
        val pair = zoomPair(event, skipIndex) ?: return
        pinchStartSpan = spanOf(event, pair).coerceAtLeast(dp(24f))
        pinchStartSize = width.toFloat().coerceAtLeast(1f)
        lastPinchSize = pinchStartSize
        val midX = (event.getX(pair[0]) + event.getX(pair[1])) / 2f
        val midY = (event.getY(pair[0]) + event.getY(pair[1])) / 2f
        pinchAnchorFracX = (midX / pinchStartSize).coerceIn(0f, 1f)
        pinchAnchorFracY = (midY / height.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    /**
     * The second (or third) finger landed: the gesture becomes a pure zoom. The angle the first
     * finger set on ACTION_DOWN is rolled back, any window drag stops, and no further event of this
     * gesture may measure or drag.
     */
    private fun beginPinch(event: MotionEvent, skipIndex: Int = -1) {
        if (!pinching) {
            pinching = true
            suppressTouch = true
            measuring = false
            endDrag()
            val saved = preTouchReadings
            if (saved != null) {
                for (index in readings.indices) readings[index] = saved[index]
                activeSlot = preTouchActiveSlot
                preTouchReadings = null
                refreshBadgeLabels()
                invalidate()
                notifyReadings()
            }
        }
        rebasePinch(event, skipIndex)
    }

    private fun updatePinch(event: MotionEvent) {
        if (pinchStartSpan <= 0f) return
        val pair = zoomPair(event) ?: return
        val target = (pinchStartSize * (spanOf(event, pair) / pinchStartSpan)).coerceAtLeast(dp(40f))
        // Deadband against finger tremor, then follow only half of each remaining gap so a single
        // noisy frame cannot jump the window.
        val minimumStep = max(dp(1.5f), pinchStartSize * 0.006f)
        val next = if (abs(target - lastPinchSize) >= minimumStep) {
            lastPinchSize + (target - lastPinchSize) * 0.5f
        } else {
            lastPinchSize
        }
        lastPinchSize = next
        val midRawX = (event.getRawX(pair[0]) + event.getRawX(pair[1])) / 2f
        val midRawY = (event.getRawY(pair[0]) + event.getRawY(pair[1])) / 2f
        listener?.onScaleRequested(
            midRawX,
            midRawY,
            pinchAnchorFracX,
            pinchAnchorFracY,
            next.roundToInt(),
        )
    }

    // ---------------------------------------------------------------- gesture state

    private fun startSingleFinger(event: MotionEvent): Boolean {
        downRawX = event.rawX
        downRawY = event.rawY
        dragging = false
        draggingFromHub = false
        measuring = false
        suppressTouch = false
        pinching = false
        preTouchReadings = null
        isPressed = true

        if (isOnHub(event.x, event.y)) {
            draggingFromHub = true
        } else if (isOnDial(event.x, event.y)) {
            // v3.3: the angle is no longer committed on the first touch. A tap sets it on release and
            // a drag sets it on the first move, so a pinch that happens to start on the dial leaves
            // the reading exactly where it was (it used to jump to the first finger and back).
            measuring = true
            preTouchReadings = readings.copyOf()
            preTouchActiveSlot = activeSlot
        }
        // A touch on the transparent margin stays inert: no measurement, no tap commit.
        return true
    }

    private fun moveSingleFinger(event: MotionEvent): Boolean {
        if (suppressTouch) return true
        if (draggingFromHub) {
            if (!dragging) {
                val travel = hypot(event.rawX - downRawX, event.rawY - downRawY)
                if (travel > dragThreshold) {
                    dragging = true
                    // Origin taken at the point the drag actually starts, so the dial never jumps by
                    // the touch slop when the movement begins.
                    listener?.onDragStart(event.rawX, event.rawY)
                }
            }
            if (dragging) listener?.onDrag(event.rawX, event.rawY)
        } else if (measuring) {
            setAngle(angleAt(event.x, event.y), notify = false)
        }
        return true
    }

    private fun finishGesture(event: MotionEvent) {
        val wasPinching = pinching
        val wasSuppressed = suppressTouch
        val wasDragging = dragging
        val wasMeasuring = measuring
        isPressed = false
        // A press that never turned into a drag is a tap on the dial: commit the angle of the finger.
        if (!wasPinching && !wasSuppressed && !wasDragging && wasMeasuring && !draggingFromHub) {
            setActiveAngle(angleAt(event.x, event.y))
        }
        // A drag saved nothing while it was moving (that would write on every frame), so the angle
        // it ended on is stored here, when the finger leaves the dial.
        if (wasMeasuring && !wasPinching && !wasSuppressed) persistPins()
        endDrag()
        resetGestureState()
        if (!wasPinching) performClick()
    }

    private fun resetGestureState() {
        dragging = false
        draggingFromHub = false
        measuring = false
        pinching = false
        suppressTouch = false
        preTouchReadings = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // v3.5.2: a gesture handler that throws runs on the UI thread outside the service's guards.
        try {
            return handleTouch(event)
        } catch (error: Throwable) {
            Log.e("JuqOverlay", "터치 처리 실패", error)
            resetGestureState()
            return true
        }
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return startSingleFinger(event)

            MotionEvent.ACTION_POINTER_DOWN -> {
                beginPinch(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (pinching) {
                    if (event.pointerCount >= 2) updatePinch(event)
                    return true
                }
                return moveSingleFinger(event)
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // One zoom finger lifted: stay in zoom mode until the last finger leaves the screen,
                // so the finger that remains can never snap the angle or drag the window.
                pinching = true
                suppressTouch = true
                measuring = false
                endDrag()
                if (event.pointerCount > 2) rebasePinch(event, event.actionIndex)
                return true
            }

            MotionEvent.ACTION_UP -> {
                finishGesture(event)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                endDrag()
                resetGestureState()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A window that comes back from the settings screen must not inherit a half-finished gesture.
        resetGestureState()
    }

    override fun onDetachedFromWindow() {
        resetGestureState()
        listener = null
        super.onDetachedFromWindow()
    }
}
