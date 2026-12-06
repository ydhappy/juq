package __PACKAGE__.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * v3.5 first-run 사용 팁.
 *
 * A modal card shown on top of the protractor the first time the overlay starts, and again whenever
 * the settings screen asks for it. The four gestures are drawn with [Canvas] (dial + finger, pinch,
 * the 1·2·3 chips, the draggable menu bar) instead of being described in prose, so the whole thing is
 * understood at a glance.
 *
 * v3.5 fixed the way this card could lock the phone (R-1):
 * - the card never grows taller than the screen: [CardLayout] clamps it to the window height and the
 *   gesture list sits in a [ScrollView], so on a short screen (landscape, split screen, foldable)
 *   the content scrolls instead of being cut off;
 * - "확인 · 시작하기" lives **outside** the scroll area at the bottom of the card, so it is always
 *   reachable even when the list has to scroll;
 * - ✕ at the top right, a tap outside the card, and the system BACK key all close the card exactly
 *   like 확인 does, so no state can leave the user stuck behind the scrim.
 *
 * The card fills the screen with a dim scrim that swallows touches, so nothing underneath (the
 * dial, the map) can be operated while the tip is up. "다시 보지 않기" starts from the saved state
 * ([OverlayPrefs.KEY_TIP_DISMISSED], passed in as [initialDontShowAgain]) and every closing path
 * writes the checkbox back exactly as it is, so ticking or clearing it both take effect.
 */
class OverlayTipView(
    context: Context,
    initialDontShowAgain: Boolean = false,
) : FrameLayout(context) {

    /** Called with the checkbox state when the card is closed by 확인 · ✕ · BACK · outside tap. */
    var onDismiss: ((Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val dontShowAgain = CheckBox(context)
    private val dontShowRow = LinearLayout(context)
    private val dontShowLabel = TextView(context)
    private val rowBackground = GradientDrawable().apply {
        cornerRadius = dp(12f).toFloat()
    }
    private val card = CardLayout(context)
    private val illustration = TipIllustration(context)

    /** Height of the gesture picture; shrinks on short screens so the card fits without scrolling. */
    private val illustrationParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(248f),
    )

    private fun dp(value: Float): Int = (value * density).toInt()

    init {
        setBackgroundColor(Color.argb(176, 4, 10, 18))
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        // A tap outside the card closes it, so the scrim can never become a dead end.
        setOnClickListener { dismiss() }

        card.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(14f), dp(20f), dp(14f))
            background = GradientDrawable().apply {
                cornerRadius = dp(24f).toFloat()
                setColor(Color.parseColor("#F7FAFC"))
                setStroke(dp(1.5f), Color.parseColor("#22D3EE"))
            }
            isClickable = true
            // Taps on the card itself must not fall through to the scrim listener above.
            setOnClickListener { }
        }

        val titleColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = "360도 사용 팁"
                    setTextColor(Color.parseColor("#0D1B2A"))
                    textSize = 21f
                    typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = -0.01f
                },
            )
            addView(
                TextView(context).apply {
                    text = "손가락 세 가지만 익히면 바로 씁니다"
                    setTextColor(Color.parseColor("#5A6B7A"))
                    textSize = 12f
                    setPadding(0, dp(3f), 0, 0)
                },
            )
        }
        val closeButton = TextView(context).apply {
            text = "✕"
            setTextColor(Color.parseColor("#0D1B2A"))
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EEF4F8"))
                setStroke(dp(1f), Color.parseColor("#D6DEE5"))
            }
            isClickable = true
            isFocusable = true
            contentDescription = "사용 팁 닫기"
            // 48dp touch target; the visible circle is smaller than that.
            minimumWidth = dp(48f)
            minimumHeight = dp(48f)
            setOnClickListener { dismiss() }
        }
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            addView(
                titleColumn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                closeButton,
                LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { marginStart = dp(8f) },
            )
        }
        card.addView(
            headerRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8f) },
        )

        dontShowAgain.apply {
            // The whole row below is the touch target; the box itself only reports the state.
            isChecked = initialDontShowAgain
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            buttonTintList = ColorStateList.valueOf(Color.parseColor("#0E7490"))
            setPadding(0, 0, 0, 0)
        }
        dontShowLabel.apply {
            text = "다시 보지 않기"
            setTextColor(Color.parseColor("#0D1B2A"))
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }
        val caption = TextView(context).apply {
            text = "다음 실행부터 이 안내를 띄우지 않습니다"
            setTextColor(Color.parseColor("#5A6B7A"))
            textSize = 10.5f
            setPadding(0, dp(2f), 0, 0)
        }
        val labelColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(dontShowLabel)
            addView(caption)
        }
        dontShowRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 48dp minimum touch height, and the label is inside the same target.
            minimumHeight = dp(48f)
            setPadding(dp(6f), dp(6f), dp(10f), dp(6f))
            isClickable = true
            isFocusable = true
            background = rowBackground
            addView(dontShowAgain)
            addView(
                labelColumn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(2f)
                },
            )
            setOnClickListener {
                dontShowAgain.isChecked = !dontShowAgain.isChecked
                updateDontShowRow()
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }
        updateDontShowRow()

        // Everything above the button scrolls when the screen is too short for the whole card.
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(illustration, illustrationParams)
            addView(
                dontShowRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(12f) },
            )
        }
        val scroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = false
            addView(
                body,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        card.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Outside the scroll area: this button is always on screen, whatever the card height is.
        card.addView(
            TextView(context).apply {
                text = "확인 · 시작하기"
                setTextColor(Color.parseColor("#06222B"))
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(15f).toFloat()
                    setColor(Color.parseColor("#22D3EE"))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { dismiss() }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(50f),
            ).apply { topMargin = dp(10f) },
        )

        addView(
            card,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                setMargins(dp(16f), dp(16f), dp(16f), dp(16f))
            },
        )
    }

    /**
     * The window is MATCH_PARENT, so its measured height is the usable screen height. The card is
     * clamped to that (minus the outer margins) and the gesture picture shrinks first, which keeps
     * the card inside the screen on landscape phones and foldables without any scrolling at all.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // v3.5.2: this runs inside the system's layout pass, outside every guard the service has.
        try {
            val available = MeasureSpec.getSize(heightMeasureSpec)
            if (available > 0) {
                val limit = (available - dp(32f)).coerceAtLeast(dp(200f))
                card.maxCardHeight = limit
                val pictureHeight = (limit - dp(300f)).coerceIn(dp(96f), dp(248f))
                if (illustrationParams.height != pictureHeight) {
                    illustrationParams.height = pictureHeight
                }
            }
        } catch (error: Throwable) {
            android.util.Log.e("JuqOverlay", "사용 팁 측정 실패", error)
            card.maxCardHeight = Int.MAX_VALUE
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The window is focusable so the system BACK key reaches this view.
        requestFocus()
    }

    /** Back closes the card just like 확인 — the system back key must never be a dead end. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) dismiss()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Fill and outline follow the checkbox, so the chosen state is visible before 확인 is pressed. */
    private fun updateDontShowRow() {
        val checked = dontShowAgain.isChecked
        rowBackground.setColor(
            if (checked) Color.parseColor("#D6F4FA") else Color.parseColor("#EEF4F8"),
        )
        rowBackground.setStroke(
            dp(if (checked) 1.5f else 1f),
            if (checked) Color.parseColor("#0E7490") else Color.parseColor("#D6DEE5"),
        )
        dontShowLabel.setTextColor(
            if (checked) Color.parseColor("#06222B") else Color.parseColor("#34495A"),
        )
        dontShowRow.contentDescription = if (checked) {
            "다시 보지 않기, 선택됨"
        } else {
            "다시 보지 않기, 선택 안 됨"
        }
    }

    private fun dismiss() {
        val result = dontShowAgain.isChecked
        onDismiss?.invoke(result)
    }

    /**
     * The card itself. A vertical [LinearLayout] that never measures taller than
     * [maxCardHeight]: first with AT_MOST so a short card still wraps its content, then exactly at
     * the limit when the content is taller, which makes the inner ScrollView shrink and scroll
     * while the 확인 button below it stays on screen.
     */
    private class CardLayout(context: Context) : LinearLayout(context) {

        var maxCardHeight: Int = Int.MAX_VALUE

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = maxCardHeight
            if (limit <= 0 || limit == Int.MAX_VALUE) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST),
            )
            if (measuredHeight > limit) {
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(limit, MeasureSpec.EXACTLY),
                )
            }
        }
    }

    /** The four gesture pictures plus their short captions, drawn by hand. */
    private class TipIllustration(context: Context) : View(context) {

        private val density = resources.displayMetrics.density
        private val scaled = resources.displayMetrics.scaledDensity

        private val ink = Color.parseColor("#0D1B2A")
        private val accent = Color.parseColor("#0E7490")
        private val mute = Color.parseColor("#5A6B7A")
        private val paper = Color.parseColor("#FFFFFF")
        private val finger = Color.parseColor("#22D3EE")
        private val dead = Color.parseColor("#D6DEE5")

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
            color = ink
        }
        private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textAlign = Paint.Align.LEFT
            color = mute
        }
        private val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(0.8f)
            color = Color.parseColor("#E1E8ED")
        }

        private fun dp(value: Float): Float = value * density

        private fun sp(value: Float): Float = value * scaled

        private data class Tip(val heading: String, val detail: String)

        private val tips = listOf(
            Tip("한 손가락 · 각도 맞추기", "원판을 끌면 5° 단위로 각도선이 따라와요"),
            Tip("두 손가락 · 확대·축소", "벌리면 커지고 오므리면 작아져요"),
            Tip("1 · 2 · 3 · 선택·복원", "짧게: 선택·복원 · 길게: 끄기"),
            Tip("메뉴바 · 끌어서 이동", "메뉴바를 끌면 통째로 옮겨져요"),
        )

        override fun onDraw(canvas: Canvas) {
            try {
                // v3.5.3: super.onDraw 는 **override 안에서만** 부른다. 다른 메서드에서 부르면
                // Lint WrongCall("should probably call draw rather than onDraw")가 되고, 2단계
                // Lint 게이트가 빨간불이 된다(동작은 같다).
                super.onDraw(canvas)
                drawTips(canvas)
            } catch (error: Throwable) {
                android.util.Log.e("JuqOverlay", "사용 팁 그림 실패", error)
            }
        }

        private fun drawTips(canvas: Canvas) {
            val rowHeight = height.toFloat() / tips.size
            val iconCenterX = dp(25f)
            val textLeft = dp(58f)

            tips.forEachIndexed { index, tip ->
                val top = rowHeight * index
                val centerY = top + rowHeight / 2f
                if (index > 0) {
                    canvas.drawLine(
                        dp(4f),
                        top,
                        width.toFloat() - dp(4f),
                        top,
                        divider,
                    )
                }
                when (index) {
                    0 -> drawAngleIcon(canvas, iconCenterX, centerY)
                    1 -> drawPinchIcon(canvas, iconCenterX, centerY)
                    2 -> drawSlotsIcon(canvas, iconCenterX, centerY)
                    else -> drawBarIcon(canvas, iconCenterX, centerY)
                }
                title.textSize = sp(13f)
                canvas.drawText(tip.heading, textLeft, centerY - dp(4f), title)
                caption.textSize = sp(10.5f)
                canvas.drawText(tip.detail, textLeft, centerY + dp(12f), caption)
            }
        }

        /** Dial with a needle, a tick ring and the fingertip that is dragging it. */
        private fun drawAngleIcon(canvas: Canvas, cx: Float, cy: Float) {
            val radius = dp(20f)
            stroke.strokeWidth = dp(2f)
            stroke.color = accent
            canvas.drawCircle(cx, cy, radius, stroke)

            stroke.strokeWidth = dp(1.1f)
            for (step in 0 until 8) {
                val angle = Math.toRadians((step * 45).toDouble())
                val sinValue = sin(angle).toFloat()
                val cosValue = cos(angle).toFloat()
                canvas.drawLine(
                    cx + (radius - dp(3.5f)) * sinValue,
                    cy - (radius - dp(3.5f)) * cosValue,
                    cx + radius * sinValue,
                    cy - radius * cosValue,
                    stroke,
                )
            }

            val needle = Math.toRadians(40.0)
            val tipX = cx + radius * 0.76f * sin(needle).toFloat()
            val tipY = cy - radius * 0.76f * cos(needle).toFloat()
            stroke.strokeWidth = dp(2.4f)
            stroke.color = ink
            canvas.drawLine(cx, cy, tipX, tipY, stroke)

            fill.color = ink
            canvas.drawCircle(cx, cy, dp(2.8f), fill)

            fill.color = finger
            canvas.drawCircle(tipX + dp(3f), tipY + dp(3.5f), dp(5f), fill)
            stroke.strokeWidth = dp(1.3f)
            stroke.color = paper
            canvas.drawCircle(tipX + dp(3f), tipY + dp(3.5f), dp(5f), stroke)
        }

        /** Two fingers spreading apart, with the dial growing between them. */
        private fun drawPinchIcon(canvas: Canvas, cx: Float, cy: Float) {
            stroke.strokeWidth = dp(1.4f)
            stroke.color = dead
            canvas.drawCircle(cx, cy - dp(3f), dp(10f), stroke)
            stroke.strokeWidth = dp(1.8f)
            stroke.color = accent
            canvas.drawCircle(cx, cy - dp(3f), dp(17f), stroke)

            drawArrow(canvas, cx - dp(3f), cy + dp(14f), cx - dp(14f), cy - dp(6f))
            drawArrow(canvas, cx + dp(3f), cy + dp(14f), cx + dp(14f), cy - dp(6f))

            fill.color = finger
            canvas.drawCircle(cx - dp(3f), cy + dp(15f), dp(4.5f), fill)
            canvas.drawCircle(cx + dp(3f), cy + dp(15f), dp(4.5f), fill)
            stroke.strokeWidth = dp(1.2f)
            stroke.color = paper
            canvas.drawCircle(cx - dp(3f), cy + dp(15f), dp(4.5f), stroke)
            canvas.drawCircle(cx + dp(3f), cy + dp(15f), dp(4.5f), stroke)
        }

        /** The 1·2·3 chips: active, on and off, so both tap states are recognisable. */
        private fun drawSlotsIcon(canvas: Canvas, cx: Float, cy: Float) {
            val chipW = dp(14f)
            val chipH = dp(16f)
            val gap = dp(3f)
            val total = chipW * 3 + gap * 2
            val top = cy - chipH / 2f
            val previousAlign = title.textAlign
            title.textAlign = Paint.Align.CENTER
            for (slot in 0 until 3) {
                val left = cx - total / 2f + (chipW + gap) * slot
                val rect = RectF(left, top, left + chipW, top + chipH)
                when (slot) {
                    0 -> {
                        // Selected and measuring.
                        fill.color = Color.parseColor("#EF4444")
                        canvas.drawRoundRect(rect, dp(4.5f), dp(4.5f), fill)
                        title.color = paper
                    }

                    1 -> {
                        // On but not selected.
                        fill.color = Color.parseColor("#B7DDE8")
                        canvas.drawRoundRect(rect, dp(4.5f), dp(4.5f), fill)
                        stroke.strokeWidth = dp(1f)
                        stroke.color = Color.parseColor("#0E7490")
                        canvas.drawRoundRect(rect, dp(4.5f), dp(4.5f), stroke)
                        title.color = Color.parseColor("#0E7490")
                    }

                    else -> {
                        // Hidden: a long press leaves it like this, angle remembered.
                        fill.color = dead
                        canvas.drawRoundRect(rect, dp(4.5f), dp(4.5f), fill)
                        stroke.strokeWidth = dp(1f)
                        stroke.color = Color.parseColor("#9AA7B2")
                        canvas.drawRoundRect(rect, dp(4.5f), dp(4.5f), stroke)
                        title.color = Color.parseColor("#7C8B98")
                    }
                }
                // v3.5 (G-10): the chip number follows the system font scale like every other label.
                title.textSize = sp(9f)
                canvas.drawText(
                    "${slot + 1}",
                    rect.centerX(),
                    rect.centerY() + dp(3.2f),
                    title,
                )
            }
            title.textAlign = previousAlign
            title.color = ink
        }

        /** The floating bar, with the finger that drags it. */
        private fun drawBarIcon(canvas: Canvas, cx: Float, cy: Float) {
            val barWidth = dp(44f)
            val barHeight = dp(17f)
            val rect = RectF(
                cx - barWidth / 2f,
                cy - barHeight - dp(1f),
                cx + barWidth / 2f,
                cy - dp(1f),
            )
            fill.color = Color.parseColor("#1F2933")
            canvas.drawRoundRect(rect, dp(7f), dp(7f), fill)

            fill.color = finger
            canvas.drawCircle(rect.left + dp(8f), rect.centerY(), dp(2.4f), fill)
            fill.color = paper
            canvas.drawCircle(rect.left + dp(15f), rect.centerY(), dp(2.4f), fill)
            canvas.drawCircle(rect.left + dp(22f), rect.centerY(), dp(2.4f), fill)

            stroke.strokeWidth = dp(1.6f)
            stroke.color = ink
            canvas.drawLine(cx - dp(17f), cy + dp(13f), cx + dp(1f), cy + dp(13f), stroke)
            drawArrowHead(canvas, cx + dp(1f), cy + dp(13f), Math.PI)
            fill.color = finger
            canvas.drawCircle(cx + dp(9f), cy + dp(13f), dp(4.5f), fill)
            stroke.strokeWidth = dp(1.2f)
            stroke.color = paper
            canvas.drawCircle(cx + dp(9f), cy + dp(13f), dp(4.5f), stroke)
        }

        private fun drawArrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
            stroke.strokeWidth = dp(1.8f)
            stroke.color = ink
            canvas.drawLine(x1, y1, x2, y2, stroke)
            drawArrowHead(canvas, x2, y2, atan2((y2 - y1).toDouble(), (x2 - x1).toDouble()))
        }

        private fun drawArrowHead(canvas: Canvas, x: Float, y: Float, radians: Double) {
            val head = dp(4.5f)
            val path = Path()
            path.moveTo(x, y)
            path.lineTo(
                x - head * cos(radians - 0.55).toFloat(),
                y - head * sin(radians - 0.55).toFloat(),
            )
            path.lineTo(
                x - head * cos(radians + 0.55).toFloat(),
                y - head * sin(radians + 0.55).toFloat(),
            )
            path.close()
            fill.color = ink
            canvas.drawPath(path, fill)
        }
    }
}
