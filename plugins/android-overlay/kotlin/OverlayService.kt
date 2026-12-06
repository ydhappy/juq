package __PACKAGE__.overlay

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foreground service that owns the system overlay windows of the 360° protractor.
 *
 * The protractor itself is one TYPE_APPLICATION_OVERLAY window. A second, small window holds the
 * floating control bar:
 *
 *   1 · 2 · 3 · 지우기 · 잠금 · ⚙️ · ✕
 *
 * v3.4: the "360도" name is gone from the bar, so it is one compact row of chips. The bar is half
 * transparent, the whole bar drags the window with one finger, and every chip is a comfortable touch
 * target. A third window, [OverlayTipView], shows the use tips on the first run and whenever the
 * settings screen asks for them again.
 *
 * `1` · `2` · `3`: a short tap brings a hidden pin back at the angle it last held (or just selects a
 * live one), a long press hides the pin but keeps its angle ([OverlayView.tapSlot],
 * [OverlayView.hideSlot]). `지우기` is the full reset: every pin and every remembered angle. The whole
 * bar is a drag handle: a press that moves further than the system touch slop moves the window, a
 * shorter press is still a button tap. ⚙️ opens the app's settings screen, which is the only path to
 * the app UI; the windows are taken off the screen for as long as that screen is in front
 * ([ACTION_SUSPEND]) so nothing covers it, and the readings survive the visit. ✕ closes the overlay
 * and the app task together. Locking the protractor adds FLAG_NOT_TOUCHABLE so the map underneath
 * receives every touch.
 */
class OverlayService : Service(), OverlayView.Listener {

    companion object {
        const val ACTION_START = "app.juq.overlay.START"
        const val ACTION_STOP = "app.juq.overlay.STOP"
        const val ACTION_TOGGLE_LOCK = "app.juq.overlay.TOGGLE_LOCK"
        const val ACTION_CLEAR_ANGLES = "app.juq.overlay.CLEAR_ANGLES"
        const val ACTION_SELECT_SLOT = "app.juq.overlay.SELECT_SLOT"
        const val ACTION_APPLY_SETTINGS = "app.juq.overlay.APPLY_SETTINGS"

        /** Settings screen: show the 사용 팁 again, right away when the overlay is running. */
        const val ACTION_SHOW_TIPS = "app.juq.overlay.SHOW_TIPS"

        /** Hide both windows while the settings screen is in front, keeping the service and readings. */
        const val ACTION_SUSPEND = "app.juq.overlay.SUSPEND"
        const val EXTRA_SLOT = "slot"

        const val CHANNEL_ID = "juq_overlay_channel"
        const val NOTIFICATION_ID = 4201

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isLocked: Boolean = false
            private set

        /** Windows are hidden because the app's settings screen is in front; the service stays up. */
        @Volatile
        var isSuspended: Boolean = false
            private set

        /** Active readings as "45.2|165.0", empty when nothing is measured. */
        @Volatile
        var activeReadings: String = ""
            private set

        /** All three slots as "45.2|_|165.0" ("_" = slot off). */
        @Volatile
        var slotReadings: String = "_|_|_"
            private set

        @Volatile
        var activeSlotIndex: Int = -1
            private set

        /**
         * Called by MainActivity when the settings screen comes to the front: take the protractor off
         * the screen at once so it never covers the settings UI. The service keeps running, so the
         * measured angles are still there when the settings screen closes.
         */
        fun suspendIfRunning(context: Context) {
            if (!isRunning || isSuspended) return
            try {
                val intent = Intent(context.applicationContext, OverlayService::class.java)
                    .setAction(ACTION_SUSPEND)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }
    }

    private val windowManager: WindowManager by lazy {
        getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    private var protractorView: OverlayView? = null
    private var protractorParams: WindowManager.LayoutParams? = null
    private var chipsView: ControlBar? = null
    private var chipsParams: WindowManager.LayoutParams? = null
    private var tipView: OverlayTipView? = null
    private var tipParams: WindowManager.LayoutParams? = null
    private var protractorAttached: Boolean = false
    private var chipsAttached: Boolean = false
    private var tipAttached: Boolean = false
    private var tipOffered: Boolean = false
    private var lockChip: TextView? = null
    private var clearChip: TextView? = null
    private val slotChips = arrayOfNulls<TextView>(OverlayView.MAX_READINGS)

    private var sizePx: Int = 0
    private var screenWidth: Int = 0
    private var screenHeight: Int = 0

    private val launcherWatchHandler = Handler(Looper.getMainLooper())
    private var launcherWatchActive: Boolean = false
    private var cachedLauncherPackage: String? = null
    private val launcherWatchRunnable = object : Runnable {
        override fun run() {
            if (!launcherWatchActive || isSuspended) return
            if (isLauncherOrRecentsForeground()) {
                hideOverlayWindows()
                return
            }
            launcherWatchHandler.postDelayed(this, 600L)
        }
    }

    private var accentColor: Int = OverlayPrefs.DEFAULT_ACCENT_COLOR
    private var textScale: Float = OverlayPrefs.DEFAULT_TEXT_SCALE

    private val slotValues = arrayOfNulls<Float>(OverlayView.MAX_READINGS)
    private var activeSlot: Int = -1

    // Drag bookkeeping for the protractor window: origin captured at drag start.
    private var dragStartWinX: Int = 0
    private var dragStartWinY: Int = 0
    private var dragStartRawX: Float = 0f
    private var dragStartRawY: Float = 0f

    // Drag bookkeeping for the floating control bar.
    private var chipsDragStartX: Int = 0
    private var chipsDragStartY: Int = 0
    private var chipsDragStartRawX: Float = 0f
    private var chipsDragStartRawY: Float = 0f

    private val density: Float
        get() = resources.displayMetrics.density

    private fun dp(value: Float): Int = (value * density).toInt()

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        isSuspended = false
        accentColor = OverlayPrefs.accentColor(this)
        textScale = OverlayPrefs.textScale(this)
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        notifyState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_LOCK -> toggleLock()
            ACTION_CLEAR_ANGLES -> clearReadings()
            ACTION_SELECT_SLOT -> selectSlot(intent.getIntExtra(EXTRA_SLOT, -1))
            ACTION_APPLY_SETTINGS -> applySettings()
            ACTION_SUSPEND -> hideOverlayWindows()
            ACTION_SHOW_TIPS -> showTipsNow()
            // ACTION_START (and a plain service start): show 사용 팁 first if not dismissed;
            // once closed, showOverlay() runs automatically.
            else -> launchInitialFlow()
        }
        return START_NOT_STICKY
    }

    private fun launchInitialFlow() {
        if (!tipOffered && !OverlayPrefs.tipDismissed(this)) {
            tipOffered = true
            showTip()
            refreshNotification()
            notifyState()
            return
        }
        showOverlay()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshScreenSize()
        normalizeProtractorSize()
        clampProtractorPosition()
        clampChipsPosition()
        persistWindowGeometry()
    }

    override fun onDestroy() {
        // The ✕ exit, the notification's "오버레이 끄기" and a system stop all pass here: store the
        // pins and the window geometry synchronously so the next run opens exactly on this state.
        stopLauncherWatch()
        persistState(commit = true)
        isRunning = false
        isSuspended = false
        protractorAttached = false
        chipsAttached = false
        hideTip()
        activeReadings = ""
        slotReadings = "_|_|_"
        activeSlotIndex = -1
        protractorView?.let { view ->
            view.listener = null
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {
            }
        }
        chipsView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {
            }
        }
        protractorView = null
        chipsView = null
        notifyState()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- overlay windows

    private fun showOverlay() {
        refreshScreenSize()
        isSuspended = false
        val protractor = protractorView ?: createProtractorView()
        val protractorWindowParams = protractorParams
        if (!protractorAttached && protractor.parent == null && protractorWindowParams != null) {
            // Fresh windows and windows coming back from the settings screen both pass here; the
            // view keeps its measured angles and window position while it is detached.
            // Detaching clears the view's listener, so it is restored before it goes back on screen.
            protractor.listener = this
            protractor.accentColor = accentColor
            protractor.textScale = textScale
            protractor.locked = isLocked
            protractor.alpha = if (isLocked) 0.92f else 1f
            try {
                windowManager.addView(protractor, protractorWindowParams)
                protractorAttached = true
            } catch (_: Exception) {
            }
        } else if (protractor.parent != null) {
            protractorAttached = true
        }
        if (chipsView == null) createChips()
        val chips = chipsView
        val chipsWindowParams = chipsParams
        if (!chipsAttached && chips != null && chips.parent == null && chipsWindowParams != null) {
            try {
                windowManager.addView(chips, chipsWindowParams)
                chipsAttached = true
            } catch (_: Exception) {
            }
        } else if (chips?.parent != null) {
            chipsAttached = true
        }
        // The dial owns the three slots; push them into the chips so a window that came back from
        // the settings screen shows exactly the angles that are still on it.
        onReadingsChanged(protractor.slotValues(), protractor.activeSlot)
        updateChips()
        refreshNotification()
        notifyState()
        startLauncherWatch()
    }

    /** Builds the dial window (not attached yet) and its starting position. */
    private fun createProtractorView(): OverlayView {
        val view = OverlayView(this)
        view.listener = this
        view.locked = isLocked
        view.accentColor = accentColor
        view.textScale = textScale
        view.alpha = if (isLocked) 0.92f else 1f

        val defaultSize = min((min(screenWidth, screenHeight) * 0.78f).toInt(), dp(460f))
            .coerceAtLeast(dp(200f))
        // v3.4: the dial opens at the size and place it was left at, so the pins land on the same
        // spot of the map they were measured on. A saved size that no longer fits is clamped.
        val saved = OverlayPrefs.savedDial(this)
        val maximum = max(dp(180f), min(screenWidth, screenHeight) - dp(8f))
        sizePx = saved?.size?.coerceIn(dp(180f), maximum) ?: defaultSize
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            baseWindowFlags(),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (saved?.x ?: (screenWidth - sizePx) / 2)
                .coerceIn(0, max(0, screenWidth - sizePx))
            y = (saved?.y ?: (screenHeight - sizePx) / 2)
                .coerceIn(0, max(0, screenHeight - sizePx))
        }
        if (isLocked) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        protractorView = view
        protractorParams = params
        protractorAttached = false
        return view
    }

    /**
     * Takes both windows off the screen without stopping the service, so the settings screen and the
     * Android launcher are never covered. Readings, lock state and window positions are kept.
     */
    private fun hideOverlayWindows() {
        stopLauncherWatch()
        isSuspended = true
        hideTip()
        persistState()
        if (protractorAttached) {
            protractorView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            protractorAttached = false
        }
        if (chipsAttached) {
            chipsView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            chipsAttached = false
        }
        refreshNotification()
        notifyState()
    }

    // ---------------------------------------------------------------- first-run 사용 팁

    /** Once per service run, and never again once "다시 보지 않기" is ticked. */
    private fun maybeShowTip() {
        if (tipOffered || tipAttached) return
        if (OverlayPrefs.tipDismissed(this)) return
        tipOffered = true
        showTip()
    }

    /** Settings screen "사용 팁 다시 보기": show the tip now, with the saved checkbox state. */
    private fun showTipsNow() {
        tipOffered = true
        hideTip()
        showTip()
    }

    private fun showTip() {
        if (tipAttached) return
        val view = tipView ?: OverlayTipView(this, OverlayPrefs.tipDismissed(this)).also { created ->
            created.onDismiss = { dontShowAgain -> closeTip(dontShowAgain) }
            tipView = created
        }
        val params = tipParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        tipParams = params
        try {
            windowManager.addView(view, params)
            tipAttached = true
        } catch (_: Exception) {
            // A window token that is not ready yet must never take the overlay down with it.
            tipAttached = false
        }
    }

    /** The card's 확인 button: store exactly what the checkbox says, take the tip down, then launch overlay. */
    private fun closeTip(dontShowAgain: Boolean) {
        OverlayPrefs.setTipDismissed(this, dontShowAgain)
        hideTip()
        showOverlay()
    }

    /** Removes the tip window without touching the saved "다시 보지 않기" choice. */
    private fun hideTip() {
        if (tipAttached) {
            tipView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            tipAttached = false
        }
        tipView?.onDismiss = null
        tipView = null
        tipParams = null
    }

    private fun createChips() {
        // The whole bar drags the window; a short press still reaches the chip underneath.
        val container = ControlBar(this, ::beginBarDrag, ::moveBar, ::finishBarDrag).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
            // 50% transparent: the map stays readable behind the bar (v3.3).
            background = roundedBackground(
                Color.argb(128, 13, 27, 42),
                Color.argb(105, 247, 250, 252),
                dp(1f),
            )
        }

        // v3.4: the "360도" label is gone — the bar is only the chips it acts on, one compact row.
        val gearChip = makeChip("⚙️") { openSettingsScreen() }
        val closeChip = makeChip("✕") { exitApp() }
        val lock = makeChip("잠금") { toggleLock() }
        val clear = makeChip("지우기") { clearReadings() }
        lockChip = lock
        clearChip = clear

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (slot in 0 until OverlayView.MAX_READINGS) {
            val chip = makeChip("${slot + 1}") { selectSlot(slot) }
            // Short tap: restore or select. Long press: hide, keeping the angle for the next tap.
            chip.setOnLongClickListener {
                val hidden = protractorView?.hideSlot(slot) ?: false
                if (hidden) {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    updateChips()
                }
                true
            }
            slotChips[slot] = chip
            row.addView(chip)
        }
        row.addView(clear)
        row.addView(lock)
        row.addView(gearChip)
        row.addView(closeChip)

        container.addView(row)

        val savedBar = OverlayPrefs.savedBarPosition(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedBar?.first ?: dp(10f)
            y = savedBar?.second ?: dp(48f)
        }
        // The bar is laid out after this, so its real width is unknown here; keep the restored
        // position roughly on screen and let the first drag clamp it exactly.
        params.x = params.x.coerceIn(0, max(0, screenWidth - dp(240f)))
        params.y = params.y.coerceIn(0, max(0, screenHeight - dp(60f)))
        chipsView = container
        chipsParams = params
        chipsAttached = false
    }

    private fun roundedBackground(fill: Int, stroke: Int, strokeWidth: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(20f).toFloat()
            setColor(fill)
            setStroke(strokeWidth, stroke)
        }

    private fun makeChip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        // Chips sit on the dark, half transparent bar, so their text starts out light.
        setTextColor(Color.argb(235, 247, 250, 252))
        // v3.3: every chip and its touch target is a step bigger than v3.2.
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        includeFontPadding = false
        minWidth = dp(34f)
        minHeight = dp(34f)
        setPadding(dp(9f), dp(7f), dp(9f), dp(7f))
        background = chipBackground(false, false)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(5f) }
    }

    private fun chipBackground(active: Boolean, on: Boolean, color: Int = accentColor): GradientDrawable {
        val fill: Int
        val stroke: Int
        val strokeWidth = dp(if (active) 2f else 1f)
        when {
            active -> {
                fill = color
                stroke = Color.argb(235, 13, 27, 42)
            }

            on -> {
                fill = Color.argb(72, Color.red(color), Color.green(color), Color.blue(color))
                stroke = Color.argb(215, Color.red(color), Color.green(color), Color.blue(color))
            }

            else -> {
                // Slot off: dark translucent slate, clearly dimmer than a live slot.
                fill = Color.argb(135, 58, 72, 88)
                stroke = Color.argb(70, 247, 250, 252)
            }
        }
        return GradientDrawable().apply {
            cornerRadius = dp(15f).toFloat()
            setColor(fill)
            setStroke(strokeWidth, stroke)
        }
    }

    private fun chipTextColor(active: Boolean, on: Boolean, color: Int = accentColor): Int = when {
        active -> if (isDarkColor(color)) Color.parseColor("#F7FAFC") else Color.parseColor("#0D1B2A")
        on -> Color.parseColor("#F7FAFC")
        else -> Color.argb(150, 247, 250, 252)
    }

    private fun isDarkColor(color: Int): Boolean {
        val luminance = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
        return luminance < 150
    }

    private fun selectSlot(slot: Int) {
        if (slot < 0 || slot >= OverlayView.MAX_READINGS) return
        protractorView?.tapSlot(slot)
        updateChips()
    }

    private fun updateChips() {
        lockChip?.text = if (isLocked) "해제" else "잠금"
        lockChip?.setTextColor(
            if (isLocked) Color.parseColor("#FFD9A0") else Color.argb(235, 247, 250, 252),
        )
        lockChip?.background = if (isLocked) {
            roundedBackground(Color.argb(210, 120, 82, 12), Color.parseColor("#E1AC50"), dp(1f))
        } else {
            chipBackground(false, false)
        }

        for (slot in 0 until OverlayView.MAX_READINGS) {
            val chip = slotChips[slot] ?: continue
            val on = slotValues[slot] != null
            val active = activeSlot == slot
            val color = OverlayView.READING_COLORS.getOrElse(slot) { accentColor }
            chip.setTextColor(chipTextColor(active, on, color))
            chip.background = chipBackground(active, on, color)
        }

        val count = slotValues.count { value -> value != null }
        clearChip?.text = "지우기"
        clearChip?.setTextColor(
            if (count > 0) Color.parseColor("#FFB3AD") else Color.argb(150, 247, 250, 252),
        )
    }

    private fun applySettings() {
        accentColor = OverlayPrefs.accentColor(this)
        textScale = OverlayPrefs.textScale(this)
        protractorView?.let { view ->
            view.accentColor = accentColor
            view.textScale = textScale
        }
        updateChips()
        notifyState()
    }

    private fun refreshScreenSize() {
        val metrics = resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
    }

    @Suppress("DEPRECATION")
    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun baseWindowFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    // ---------------------------------------------------------------- controls

    fun toggleLock() {
        isLocked = !isLocked
        val view = protractorView
        val params = protractorParams
        if (view != null && params != null) {
            view.locked = isLocked
            view.alpha = if (isLocked) 0.92f else 1f
            params.flags = if (isLocked) {
                params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Exception) {
            }
        }
        updateChips()
        notifyState()
    }

    fun clearReadings() {
        protractorView?.clearReadings()
        for (index in slotValues.indices) slotValues[index] = null
        activeSlot = -1
        activeReadings = ""
        slotReadings = "_|_|_"
        activeSlotIndex = -1
        updateChips()
        notifyState()
    }

    private fun chipMessage(text: String) {
        clearChip?.text = text
    }

    private fun openSettingsScreen() {
        // The app activity is the only window that shows the React UI; the launcher intent is reused
        // with an extra so MainActivity knows to stay open instead of returning to the overlay.
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) {
            chipMessage("앱을 열 수 없음")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        OverlayModule.requestSettingsScreen()
        // Take the windows off the screen before the settings screen comes forward, and start the
        // activity afterwards so the click that got us here is fully dispatched first.
        Handler(Looper.getMainLooper()).post {
            hideOverlayWindows()
            try {
                startActivity(launch)
            } catch (_: Exception) {
                // Without the activity the settings screen never opens: undo the request and come back.
                OverlayModule.clearSettingsRequest()
                showOverlay()
                chipMessage("설정을 열 수 없음")
            }
        }
    }

    /** ✕ on the bar: close the overlay and the app task together. */
    private fun exitApp() {
        persistState(commit = true)
        OverlayModule.finishApp()
        stopSelf()
    }

    private fun sendAction(action: String) {
        val intent = Intent(this, OverlayService::class.java).setAction(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    /**
     * Rotation or a display-size change can leave the dial larger than the screen. Shrink it around
     * the same centre so it always fits, and let the position clamps pull it back on screen.
     */
    private fun normalizeProtractorSize() {
        val view = protractorView ?: return
        val params = protractorParams ?: return
        if (sizePx <= 0 || !protractorAttached) return
        val maximum = max(dp(180f), min(screenWidth, screenHeight) - dp(8f))
        if (sizePx <= maximum) return
        val centerX = params.x + sizePx / 2f
        val centerY = params.y + sizePx / 2f
        sizePx = maximum
        params.width = sizePx
        params.height = sizePx
        params.x = (centerX - sizePx / 2f).roundToInt()
        params.y = (centerY - sizePx / 2f).roundToInt()
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    private fun clampProtractorPosition() {
        val view = protractorView ?: return
        val params = protractorParams ?: return
        val margin = dp(4f)
        params.x = params.x.coerceIn(-margin, max(0, screenWidth - sizePx) + margin)
        params.y = params.y.coerceIn(0, max(0, screenHeight - sizePx) + margin)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    private fun clampChipsPosition() {
        val view = chipsView ?: return
        val params = chipsParams ?: return
        clampChips(params)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    private fun clampChips(params: WindowManager.LayoutParams) {
        val view = chipsView
        val width = if (view != null && view.width > 0) view.width else screenWidth / 2
        val height = if (view != null && view.height > 0) view.height else dp(80f)
        params.x = params.x.coerceIn(-dp(6f), max(-dp(6f), screenWidth - width + dp(6f)))
        params.y = params.y.coerceIn(0, max(0, screenHeight - height))
    }

    private fun notifyState() {
        OverlayModule.emitState(
            isRunning && !isSuspended,
            isLocked,
            activeReadings,
            slotReadings,
            activeSlotIndex,
        )
    }

    private fun applyWindowPosition(x: Int, y: Int) {
        val view = protractorView ?: return
        val params = protractorParams ?: return
        val margin = dp(4f)
        params.x = x.coerceIn(-margin, max(0, screenWidth - sizePx) + margin)
        params.y = y.coerceIn(0, max(0, screenHeight - sizePx) + margin)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- floating bar drag

    /**
     * The whole control bar drags the window: [ControlBar] reports absolute raw coordinates, so the
     * window follows the finger one-to-one (no shaking) wherever the press started.
     */
    private fun beginBarDrag(rawX: Float, rawY: Float) {
        val params = chipsParams ?: return
        chipsDragStartX = params.x
        chipsDragStartY = params.y
        chipsDragStartRawX = rawX
        chipsDragStartRawY = rawY
    }

    private fun moveBar(rawX: Float, rawY: Float) {
        if (!chipsAttached) return
        val view = chipsView ?: return
        val params = chipsParams ?: return
        params.x = chipsDragStartX + (rawX - chipsDragStartRawX).roundToInt()
        params.y = chipsDragStartY + (rawY - chipsDragStartRawY).roundToInt()
        clampChips(params)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    /** The bar was let go: store where it sits so the next run puts it back there. */
    private fun finishBarDrag() {
        persistWindowGeometry()
    }

    // ---------------------------------------------------------------- saved state

    /**
     * Stores the pins (through [OverlayView.persistPins]) and the window geometry of the moment.
     * [commit] is used on the exit paths so the SharedPreferences file is on disk before the process
     * may be torn down.
     */
    private fun persistState(commit: Boolean = false) {
        protractorView?.persistPins(commit)
        persistWindowGeometry(commit)
    }

    private fun persistWindowGeometry(commit: Boolean = false) {
        val dial = protractorParams
        if (sizePx > 0 && dial != null) {
            OverlayPrefs.saveDial(this, OverlayPrefs.DialGeometry(sizePx, dial.x, dial.y), commit)
        }
        val bar = chipsParams
        if (bar != null) {
            OverlayPrefs.saveBarPosition(this, bar.x, bar.y, commit)
        }
    }

    // ---------------------------------------------------------------- OverlayView.Listener

    override fun onDragStart(rawX: Float, rawY: Float) {
        val params = protractorParams ?: return
        dragStartWinX = params.x
        dragStartWinY = params.y
        dragStartRawX = rawX
        dragStartRawY = rawY
    }

    override fun onDrag(rawX: Float, rawY: Float) {
        // Absolute coordinates only: winX = startWinX + (rawX - startRawX).
        val nextX = dragStartWinX + (rawX - dragStartRawX).roundToInt()
        val nextY = dragStartWinY + (rawY - dragStartRawY).roundToInt()
        applyWindowPosition(nextX, nextY)
    }

    override fun onDragEnd() {
        // Position is already applied on every move; only the last one is worth storing.
        persistWindowGeometry()
    }

    override fun onScaleRequested(
        anchorRawX: Float,
        anchorRawY: Float,
        anchorFracX: Float,
        anchorFracY: Float,
        sizePx: Int,
    ) {
        val view = protractorView ?: return
        val params = protractorParams ?: return
        if (!protractorAttached) return
        val minimum = dp(180f)
        val maximum = min(screenWidth, screenHeight) - dp(8f)
        val next = sizePx.coerceIn(minimum, max(minimum, maximum))
        // The point of the dial that sits between the fingers stays under them while it grows or
        // shrinks, so the dial zooms in place instead of jumping its centre to the touch point.
        val fracX = anchorFracX.coerceIn(0f, 1f)
        val fracY = anchorFracY.coerceIn(0f, 1f)
        val nextX = (anchorRawX - fracX * next).roundToInt()
        val nextY = (anchorRawY - fracY * next).roundToInt()
        val sizeChanged = abs(next - this.sizePx) >= 2
        val moved = abs(nextX - params.x) >= 1 || abs(nextY - params.y) >= 1
        if (!sizeChanged && !moved) return
        val margin = dp(4f)
        this.sizePx = next
        params.width = next
        params.height = next
        params.x = nextX.coerceIn(-margin, max(0, screenWidth - next) + margin)
        params.y = nextY.coerceIn(0, max(0, screenHeight - next) + margin)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    override fun onReadingsChanged(slots: Array<Float?>, activeSlot: Int) {
        for (index in slotValues.indices) {
            slotValues[index] = slots.getOrNull(index)
        }
        this.activeSlot = activeSlot
        activeSlotIndex = activeSlot
        activeReadings = slotValues.filterNotNull().joinToString("|") {
            String.format(java.util.Locale.US, "%.1f", it)
        }
        slotReadings = slotValues.joinToString("|") { value ->
            if (value == null) "_" else String.format(java.util.Locale.US, "%.1f", value)
        }
        updateChips()
        notifyState()
    }

    // ---------------------------------------------------------------- foreground notification

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "360도 각도기 오버레이",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "다른 앱 위에 각도기를 표시하는 동안 실행되는 알림입니다."
            setShowBadge(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(paused: Boolean = false): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, OverlayService::class.java).setAction(if (paused) ACTION_START else ACTION_SUSPEND),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("360도 각도기")
            .setContentText(
                if (paused) {
                    "각도기를 잠시 숨겼습니다. 다시 표시하려면 탭하세요."
                } else {
                    "다른 앱 위에 각도기를 표시하는 중입니다."
                },
            )
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(Notification.PRIORITY_LOW)
            .addAction(0, if (paused) "다시 표시" else "숨김", toggleIntent)
            .addAction(0, "오버레이 끄기", stopIntent)
            .build()
    }

    /** Keeps the persistent notification text in step with the hidden/shown window state. */
    private fun refreshNotification() {
        try {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify(NOTIFICATION_ID, buildNotification(isSuspended))
        } catch (_: Exception) {
        }
    }

    private fun startLauncherWatch() {
        if (!hasUsageStatsPermission()) return
        if (cachedLauncherPackage == null) {
            cachedLauncherPackage = resolveDefaultLauncherPackage()
        }
        if (launcherWatchActive) return
        launcherWatchActive = true
        launcherWatchHandler.removeCallbacks(launcherWatchRunnable)
        launcherWatchHandler.postDelayed(launcherWatchRunnable, 800L)
    }

    private fun stopLauncherWatch() {
        launcherWatchActive = false
        launcherWatchHandler.removeCallbacks(launcherWatchRunnable)
    }

    private fun hasUsageStatsPermission(): Boolean {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveDefaultLauncherPackage(): String? {
        return try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                @Suppress("DEPRECATION")
                packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            info?.activityInfo?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun isLauncherOrRecentsForeground(): Boolean {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return false
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 3000L, now)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isForegroundEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
                } else {
                    @Suppress("DEPRECATION")
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                }
                if (isForegroundEvent && event.timeStamp >= latestTime) {
                    latestTime = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            if (latestPkg == null || latestPkg == packageName) return false
            latestPkg == cachedLauncherPackage ||
                latestPkg == "com.android.systemui" ||
                latestPkg == "com.sec.android.app.launcher" ||
                latestPkg == "com.google.android.apps.nexuslauncher"
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * The floating control bar container.
 *
 * v3.3: one finger only. A press anywhere on the bar that travels further than the system touch
 * slop drags the window; the drag origin is captured at the moment the slop is passed, so the bar
 * starts moving from where the finger is and never jumps. A second finger cancels the drag and the
 * pointer that owns it is tracked by id, so lifting the first finger cannot hand the drag to the
 * other one (that used to make the bar shoot across the screen). A shorter press is left to the
 * chip underneath, so its click still fires.
 */
private class ControlBar(
    context: Context,
    private val onDragStart: (Float, Float) -> Unit,
    private val onDragMove: (Float, Float) -> Unit,
    private val onDragEnd: () -> Unit,
) : LinearLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false
    private var blocked = false

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginPress(event)

            MotionEvent.ACTION_POINTER_DOWN -> stopDrag()

            MotionEvent.ACTION_MOVE -> if (!dragging && !blocked && passedSlop(event)) {
                startDrag(event)
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointerId) stopDrag()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endPress()
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginPress(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (blocked) return true
                if (!dragging) {
                    if (!passedSlop(event)) return true
                    startDrag(event)
                }
                onDragMove(rawX(event), rawY(event))
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                endPress()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun beginPress(event: MotionEvent) {
        activePointerId = event.getPointerId(0)
        downRawX = rawX(event)
        downRawY = rawY(event)
        dragging = false
        blocked = false
    }

    /** The press travelled past the slop: from this exact point the window follows the finger. */
    private fun startDrag(event: MotionEvent) {
        dragging = true
        onDragStart(rawX(event), rawY(event))
    }

    private fun endPress() {
        if (dragging) onDragEnd()
        dragging = false
        blocked = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private fun stopDrag() {
        if (dragging) onDragEnd()
        dragging = false
        blocked = true
    }

    private fun pointerIndex(event: MotionEvent): Int {
        val index = event.findPointerIndex(activePointerId)
        return if (index >= 0) index else 0
    }

    private fun rawX(event: MotionEvent): Float = event.getRawX(pointerIndex(event))

    private fun rawY(event: MotionEvent): Float = event.getRawY(pointerIndex(event))

    private fun passedSlop(event: MotionEvent): Boolean =
        abs(rawX(event) - downRawX) > touchSlop || abs(rawY(event) - downRawY) > touchSlop
}
