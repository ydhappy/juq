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
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * v3.4 first-run 사용 팁.
 *
 * A modal card shown on top of the protractor the first time the overlay starts, and again whenever
 * the settings screen asks for it. The four gestures are drawn with [Canvas] (dial + finger, pinch,
 * the 1·2·3 chips, the draggable menu bar) instead of being described in prose, so the whole thing is
 * understood at a glance.
 *
 * The card fills the screen with a dim scrim that swallows touches, so nothing underneath (the
 * dial, the map) can be operated while the tip is up. "다시 보지 않기" starts from the saved state
 * ([OverlayPrefs.KEY_TIP_DISMISSED], passed in as [initialDontShowAgain]) and 확인 writes the
 * checkbox back exactly as it is, so ticking or clearing it both take effect on the next run.
 */
class OverlayTipView(
    context: Context,
    initialDontShowAgain: Boolean = false,
) : FrameLayout(context) {

    /** Called with the checkbox state when "확인 · 시작하기" is pressed. */
    var onDismiss: ((Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val dontShowAgain = CheckBox(context)
    private val dontShowRow = LinearLayout(context)
    private val dontShowLabel = TextView(context)
    private val rowBackground = GradientDrawable().apply {
        cornerRadius = dp(12f).toFloat()
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    init {
        setBackgroundColor(Color.argb(176, 4, 10, 18))
        isClickable = true
        // Taps on the scrim are swallowed here so they never reach the dial or the map below.
        setOnClickListener { }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(18f), dp(20f), dp(16f))
            background = GradientDrawable().apply {
                cornerRadius = dp(24f).toFloat()
                setColor(Color.parseColor("#F7FAFC"))
                setStroke(dp(1.5f), Color.parseColor("#22D3EE"))
            }
        }

        card.addView(
            TextView(context).apply {
                text = "360도 사용 팁"
                setTextColor(Color.parseColor("#0D1B2A"))
                textSize = 21f
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = -0.01f
            },
        )
        card.addView(
            TextView(context).apply {
                text = "손가락 세 가지만 익히면 바로 씁니다"
                setTextColor(Color.parseColor("#5A6B7A"))
                textSize = 12f
                setPadding(0, dp(3f), 0, dp(10f))
            },
        )
        card.addView(
            TipIllustration(context),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(248f),
            ),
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
        card.addView(
            dontShowRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12f) },
        )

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

        val cardWidth = minOf((resources.displayMetrics.widthPixels * 0.78f).toInt(), dp(296f))
        val cardParams = LayoutParams(cardWidth, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        }
        addView(card, cardParams)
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
            super.onDraw(canvas)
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
                title.textSize = dp(9f)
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
