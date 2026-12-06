package __PACKAGE__.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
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

        /** Absolute lock command (v3.5, M-3): the extra [EXTRA_LOCKED] decides, never a toggle. */
        const val ACTION_SET_LOCKED = "app.juq.overlay.SET_LOCKED"
        const val ACTION_CLEAR_ANGLES = "app.juq.overlay.CLEAR_ANGLES"
        const val ACTION_APPLY_SETTINGS = "app.juq.overlay.APPLY_SETTINGS"

        /** Settings screen: show the 사용 팁 again, right away when the overlay is running. */
        const val ACTION_SHOW_TIPS = "app.juq.overlay.SHOW_TIPS"

        /** Take the 사용 팁 window down (v3.5, R-2): the app left the screen it was opened on. */
        const val ACTION_HIDE_TIP = "app.juq.overlay.HIDE_TIP"

        /** The app task is really hidden now: attach the windows a deferred ACTION_START held back. */
        const val ACTION_SHOW_DEFERRED = "app.juq.overlay.SHOW_DEFERRED"

        /**
         * "오버레이로 돌아가기": bring the windows back once the app task is behind the map again,
         * never on top of the settings screen (v3.5, M-6).
         */
        const val ACTION_SHOW_AFTER_LEAVE = "app.juq.overlay.SHOW_AFTER_LEAVE"

        /** Hide both windows while the settings screen is in front, keeping the service and readings. */
        const val ACTION_SUSPEND = "app.juq.overlay.SUSPEND"
        const val EXTRA_LOCKED = "locked"

        const val CHANNEL_ID = "juq_overlay_channel"
        const val NOTIFICATION_ID = 4201

        /** Transparent touch margin around the dial inside its window (v3.5, M-1). */
        const val SURFACE_PADDING_DP = 48f

        /** Smallest dial the user can pinch down to; the window adds the padding on top of it. */
        const val MIN_DIAL_DP = 180f

        /** The tip closes itself after this long so it can never sit on the launcher unobserved. */
        const val TIP_AUTO_CLOSE_MS = 180_000L

        /** The first-run card appears this long after the dial, when the app task is already behind. */
        const val TIP_SHOW_DELAY_MS = 700L

        /** How often the service checks that its windows are still on screen (v3.5.2). */
        const val WATCHDOG_INTERVAL_MS = 3_000L

        /**
         * Attach levels, tried in order (v3.5.3): the v3.5 window, then the exact v3.4 window, then a
         * minimal one. A device that rejects one geometry still gets its dial.
         */
        val ATTACH_MODES = intArrayOf(0, 1, 2)

        /**
         * Last failure seen while starting the overlay (v3.5.1). It is written into the persistent
         * notification and reported to JS, so a device that could not show the dial says why instead
         * of looking like the app simply closed itself.
         */
        @Volatile
        var lastError: String? = null
            private set

        /** Records a startup failure without ever letting it reach the process crash handler. */
        fun recordError(stage: String, error: Throwable) {
            val message = "$stage: ${error.javaClass.simpleName}: ${error.message ?: "원인 미상"}"
            lastError = message
            Log.e("JuqOverlay", message, error)
        }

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
            send(context, ACTION_SUSPEND)
        }

        /**
         * Called by MainActivity when the app leaves the screen (Home, recents, back to the map).
         *
         * v3.5.2: this only closes a tip that was opened **from the settings screen** (v3.5, R-2).
         * The first-run tip is shown while the app is still in front and the launch path hides the
         * app right after ([moveTaskToBack] → `onStop`), so closing "the tip" here removed it in the
         * same instant it appeared: the card flashed once and the user could never read it. The
         * service decides which tip it is holding ([OverlayService.tipFromSettings]).
         */
        fun dismissTipIfShown(context: Context) {
            if (!isRunning) return
            send(context, ACTION_HIDE_TIP)
        }

        /** The app task is hidden (MainActivity.onStop): let a held-back ACTION_START show itself. */
        fun flushDeferredShow(context: Context) {
            if (!isRunning) return
            send(context, ACTION_SHOW_DEFERRED)
        }

        /** Starts the (already running or about to run) service with one command. */
        private fun send(context: Context, action: String) {
            try {
                val intent = Intent(context.applicationContext, OverlayService::class.java)
                    .setAction(action)
                if (isRunning) {
                    // The service is already a foreground service: a plain start keeps the window
                    // commands working even when the app task itself is in the background.
                    context.startService(intent)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                // A command that cannot be delivered must never crash the caller (activity, JS).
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

    /** Transparent margin around the dial inside its window (v3.5, M-1). */
    private var padPx: Int = 0

    /** System bar / cutout insets of the current display, so windows never sit under them (M-9). */
    private var insetLeft: Int = 0
    private var insetTop: Int = 0
    private var insetRight: Int = 0
    private var insetBottom: Int = 0

    /** ACTION_START arrived while the settings screen was still in front (M-6). */
    private var deferredShow: Boolean = false

    /**
     * Which geometry the dial window is built with (v3.5.3).
     *
     * 0 = v3.5 geometry (touch padding + system-bar insets), 1 = the exact v3.4 window (dial only,
     * `resources.displayMetrics`, no insets), 2 = a minimal window (fresh view, no layout flags).
     * A failing level moves to the next one, and only when every level failed is the overlay
     * reported as not running.
     */
    private var attachMode: Int = 0

    /** The lowest level that actually put the dial on screen, so a re-attach does not repeat it. */
    private var preferredAttachMode: Int = 0

    /** The level the current [protractorParams] was built with. */
    private var builtAttachMode: Int = 0

    /** Set once the control bar could not be built, so a broken bar is not rebuilt every command. */
    private var chipsBroken: Boolean = false

    /**
     * True while the visible card was opened by the settings screen's "사용 팁 다시 보기".
     * Only such a card is closed when the app leaves the screen (v3.5.2): the first-run card belongs
     * to the map and stays until the user closes it.
     */
    private var tipFromSettings: Boolean = false

    private var tipAutoClose: Runnable? = null

    /**
     * v3.5.2: the dial is a system window, and the system can take it away without telling the
     * service (another overlay app taking the layer, a policy change, a display switch). Until now
     * the service kept believing it was "표시 중" while nothing was on screen. This check puts the
     * windows back when they are gone, and does nothing while they are fine.
     */
    private val windowWatchdog = object : Runnable {
        override fun run() {
            try {
                if (isRunning && !isSuspended) {
                    val dialGone = protractorView?.isAttachedToWindow != true
                    val barGone = chipsView?.isAttachedToWindow != true
                    if (dialGone) {
                        protractorAttached = false
                        showOverlay()
                    } else if (barGone) {
                        chipsAttached = false
                        showOverlay()
                    }
                }
            } catch (error: Throwable) {
                recordError("창 상태 점검", error)
            }
            if (isRunning) {
                Handler(Looper.getMainLooper()).postDelayed(this, WATCHDOG_INTERVAL_MS)
            }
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
        // v3.5.1: the foreground notification is posted first and on its own, so the system never
        // kills this service for missing its startForeground() deadline because something below
        // threw. Nothing that runs afterwards may take the process down.
        if (!startForegroundSafely()) {
            lastError = "포그라운드 알림을 게시하지 못했습니다."
            stopSelf()
            return
        }
        try {
            bootOverlay()
        } catch (error: Throwable) {
            recordError("오버레이 초기화", error)
            failOverlay(permissionMissing = !Settings.canDrawOverlays(this))
        }
    }

    /**
     * Posts the persistent notification with the special-use type, falling back to a plain one and
     * then to a minimal one (v3.5.1). Returns false only when no notification could be posted at all.
     */
    private fun startForegroundSafely(): Boolean {
        try {
            createNotificationChannel()
        } catch (error: Throwable) {
            recordError("알림 채널", error)
        }
        val notification = try {
            buildNotification()
        } catch (error: Throwable) {
            recordError("알림 생성", error)
            buildFallbackNotification()
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            return true
        } catch (error: Throwable) {
            recordError("포그라운드 전환", error)
        }
        // Some devices refuse the declared type (missing manifest merge, policy): a plain foreground
        // service still keeps the overlay alive, so that is worth one more try.
        return try {
            startForeground(NOTIFICATION_ID, buildFallbackNotification())
            true
        } catch (error: Throwable) {
            recordError("포그라운드 전환(재시도)", error)
            false
        }
    }

    /** The part of the startup that may fail on a particular device without killing the process. */
    private fun bootOverlay() {
        isSuspended = false
        accentColor = OverlayPrefs.accentColor(this)
        textScale = OverlayPrefs.textScale(this)
        // v3.5 (G-7): the lock survives a restart, like the pins and the window position.
        isLocked = OverlayPrefs.locked(this)
        padPx = dp(SURFACE_PADDING_DP)
        refreshMetrics()
        // v3.5 (M-4): without the overlay permission no window can be attached. Report it instead of
        // telling the app "표시 중" while nothing is on screen.
        if (!Settings.canDrawOverlays(this)) {
            isRunning = false
            notifyState()
            refreshNotification(failed = true, permissionMissing = true)
            // v3.5.1: leave the reason on screen as an ordinary, dismissible notification instead of
            // letting it vanish with the service.
            detachForegroundNotification()
            stopSelf()
            return
        }
        // v3.5.3: "표시 중" is reported only when the dial is really on screen. MainActivity waits for
        // this flag before it hides the app, so the window is added while the app is still in front —
        // the exact state v3.4 attached it in — instead of while the task is going to the background.
        val shown = showOverlay()
        isRunning = shown
        notifyState()
        if (!shown) return
        // v3.5.2: from now on the windows are checked, so one that the system removes comes back.
        Handler(Looper.getMainLooper()).removeCallbacks(windowWatchdog)
        Handler(Looper.getMainLooper()).postDelayed(windowWatchdog, WATCHDOG_INTERVAL_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            handleCommand(intent)
        } catch (error: Throwable) {
            // v3.5.1: a command that cannot be carried out must never crash the service.
            recordError("서비스 명령(${intent?.action ?: "재시작"})", error)
            if (!isRunning) stopSelf()
            return if (intent?.action == ACTION_STOP) START_NOT_STICKY else START_STICKY
        }
        // v3.5 (M-7): the system may restart the service after memory pressure; START_STICKY brings
        // it back with a null intent, which restores the saved state.
        return if (intent?.action == ACTION_STOP) START_NOT_STICKY else START_STICKY
    }

    private fun handleCommand(intent: Intent?) {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                OverlayModule.finishApp()
            }

            ACTION_SET_LOCKED -> setLocked(intent.getBooleanExtra(EXTRA_LOCKED, isLocked))
            ACTION_CLEAR_ANGLES -> clearReadings()
            ACTION_APPLY_SETTINGS -> applySettings()
            ACTION_SUSPEND -> hideOverlayWindows()
            ACTION_SHOW_TIPS -> showTipsNow()
            // v3.5.2: the launch path calls this from MainActivity.onStop, which the same launch
            // triggers through moveTaskToBack. Only a card the settings screen opened is taken down
            // there; the first-run card on the map must survive its own launch.
            ACTION_HIDE_TIP -> if (tipFromSettings) hideTip()
            ACTION_SHOW_AFTER_LEAVE -> requestShow(defer = true)
            ACTION_SHOW_DEFERRED -> {
                if (deferredShow) {
                    deferredShow = false
                    showOverlay()
                }
            }
            // ACTION_START (and a plain service start) shows or re-shows the windows, so returning
            // from the settings screen brings the overlay back with the saved colour and text size.
            // A null intent is the system restarting a killed service: showOverlay() restores the
            // dial from the saved pins and window geometry.
            else -> requestShow()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        try {
            refreshMetrics()
            normalizeProtractorSize()
            clampProtractorPosition()
            clampChipsPosition()
            persistWindowGeometry()
        } catch (error: Throwable) {
            recordError("화면 구성 변경", error)
        }
    }

    override fun onDestroy() {
        // The ✕ exit, the notification's "오버레이 끄기" and a system stop all pass here: store the
        // pins and the window geometry synchronously so the next run opens exactly on this state.
        try {
            persistState(commit = true)
        } catch (error: Throwable) {
            recordError("상태 저장", error)
        }
        isRunning = false
        isSuspended = false
        deferredShow = false
        Handler(Looper.getMainLooper()).removeCallbacks(windowWatchdog)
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
        sizePx = 0
        notifyState()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- overlay windows

    /**
     * v3.5 (M-6): the settings screen is still in front when "오버레이로 돌아가기" asks for the
     * overlay back. Attaching the windows right then draws them over the settings UI for a frame, so
     * the request is held until the app task is really hidden (MainActivity.onStop →
     * [ACTION_SHOW_DEFERRED]), with a short fallback in case that callback never arrives.
     */
    private fun requestShow(defer: Boolean = false) {
        if (!defer && !OverlayModule.settingsScreenActive &&
            isRunning && !isSuspended &&
            protractorAttached && chipsAttached &&
            protractorView?.isAttachedToWindow == true &&
            chipsView?.isAttachedToWindow == true
        ) {
            // v3.5.4: 중복 ACTION_START 무시 — 이미 정상 표시 중이면 재부착하지 않는다.
            return
        }
        if (defer || OverlayModule.settingsScreenActive) {
            deferredShow = true
            Handler(Looper.getMainLooper()).postDelayed({
                // MainActivity.onStop normally shows this long before the fallback fires; the
                // fallback only covers a device that never reports the stop (for example split
                // screen), where working again beats staying hidden.
                if (deferredShow) {
                    deferredShow = false
                    showOverlay()
                }
            }, 900L)
            return
        }
        deferredShow = false
        showOverlay()
    }

    private fun showOverlay(): Boolean {
        // v3.5.3: every attach level is tried in turn and **no exception is thrown away**. v3.5.2
        // swallowed the `addView` failure of the dial, so the v3.4 fallback never ran and the toast
        // had no reason to show ("잠시 후 다시 켜 주세요."). Now the class and message of the real
        // failure travel to the toast, the notification and the app screen.
        var lastFailure: Throwable? = null
        var level = preferredAttachMode.coerceIn(0, ATTACH_MODES.size - 1)
        while (level < ATTACH_MODES.size) {
            attachMode = ATTACH_MODES[level]
            if (protractorParams != null && builtAttachMode != attachMode) {
                // A window built for another level has the wrong size, padding or flags: build it again.
                detachWindows()
                protractorView = null
                protractorParams = null
            }
            try {
                if (attachOverlay()) {
                    preferredAttachMode = attachMode
                    return true
                }
                // False here means the overlay permission is gone; failOverlay() already told why.
                return false
            } catch (error: Throwable) {
                lastFailure = error
                recordError(if (level == 0) "창 표시" else "창 표시(${modeName(attachMode)})", error)
                detachWindows()
                level += 1
            }
        }
        lastFailure?.let { failure ->
            Log.e(
                "JuqOverlay",
                "ATTACH_ALL_FAILED ${failure.javaClass.name}: ${failure.message ?: "원인 미상"}",
                failure,
            )
        }
        failOverlay(permissionMissing = !Settings.canDrawOverlays(this))
        return false
    }

    private fun modeName(mode: Int): String = when (mode) {
        1 -> "v3.4 기하"
        2 -> "최소 창"
        else -> "기본"
    }

    /**
     * Adds one window and reports the real outcome (v3.5.3).
     *
     * Returns null when the window is on screen. "Already added" is success — a re-attach race must
     * not tear the overlay down — and it is decided by the view's parent, not by a flag. Every other
     * exception is recorded (so [lastError] carries the class and message) and handed back, so the
     * caller can try the next level instead of silently ending the overlay.
     */
    private fun addWindow(
        label: String,
        view: View,
        params: WindowManager.LayoutParams,
        attempt: Int,
    ): Throwable? {
        // ASCII marker first (v3.5.3): R8 에서 문자열 연결이 합쳐져도 logcat·CI 게이트가 같은
        // 문자열로 찾을 수 있게 한다("원판 창 부착 성공" 같은 조합 문자열은 dex 에 그대로 남지 않는다).
        Log.i(
            "JuqOverlay",
            "ATTACH_TRY ${attempt + 1}/${ATTACH_MODES.size} label=$label " +
                "size=${params.width}x${params.height} at=${params.x},${params.y} " +
                "type=${params.type} flags=0x${Integer.toHexString(params.flags)} " +
                "mode=${modeName(attachMode)}",
        )
        return try {
            windowManager.addView(view, params)
            Log.i("JuqOverlay", "ATTACH_OK label=$label mode=${modeName(attachMode)} size=${params.width}")
            null
        } catch (error: Exception) {
            if (view.parent != null || view.isAttachedToWindow) {
                Log.w("JuqOverlay", "ATTACH_ALREADY label=$label (이미 붙어 있음 — 예외 무시)", error)
                null
            } else {
                recordError("$label 창 부착", error)
                Log.e(
                    "JuqOverlay",
                    "ATTACH_FAIL label=$label mode=${modeName(attachMode)} " +
                        "${error.javaClass.name}: ${error.message}",
                    error,
                )
                error
            }
        }
    }

    /** Takes every window down and forgets the attach flags, keeping the readings and the state. */
    private fun detachWindows() {
        hideTip()
        protractorView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
        chipsView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
        protractorAttached = false
        chipsAttached = false
    }

    /**
     * Attaches the dial and the control bar. Returns true when both windows are on screen; a window
     * that cannot be attached now (permission revoked, display switched) is reported as "not
     * running" instead of leaving the app believing the overlay is up (v3.5, M-4).
     */
    private fun attachOverlay(): Boolean {
        refreshMetricsForMode()
        if (!Settings.canDrawOverlays(this)) {
            failOverlay(permissionMissing = true)
            return false
        }
        isSuspended = false
        // A window the system removed (display change, policy app) leaves the flags behind: trust
        // the view, not the flag, so it is attached again instead of being skipped.
        if (protractorAttached && protractorView?.isAttachedToWindow != true) protractorAttached = false
        if (chipsAttached && chipsView?.isAttachedToWindow != true) chipsAttached = false
        val protractor = if (attachMode >= 2) {
            // Last level: the view that failed twice is thrown away and a plain one is built, in
            // case the failure was a state the window manager kept on that instance.
            protractorView = null
            protractorParams = null
            createProtractorView()
        } else {
            protractorView ?: createProtractorView()
        }
        val protractorWindowParams = protractorParams
        if (!protractorAttached && protractorWindowParams != null) {
            // Fresh windows and windows coming back from the settings screen both pass here; the
            // view keeps its measured angles and window position while it is detached.
            // Detaching clears the view's listener, so it is restored before it goes back on screen.
            protractor.listener = this
            protractor.surfacePadding = if (attachMode == 0) padPx else 0
            protractor.accentColor = accentColor
            protractor.textScale = textScale
            protractor.locked = isLocked
            protractor.alpha = if (isLocked) 0.92f else 1f
            val dialFailure = addWindow("원판", protractor, protractorWindowParams, attachMode)
            if (dialFailure != null) {
                protractorAttached = false
                // v3.5.3: hand the real exception to showOverlay(), which tries the next level.
                // Keeping it here is what made v3.5.2 end the overlay without a reason.
                throw dialFailure
            }
            protractorAttached = true
        }
        if (chipsView == null) createChips()
        val chips = chipsView
        val chipsWindowParams = chipsParams
        if (!chipsAttached && chips != null && chipsWindowParams != null) {
            // The bar is a convenience: a dial on screen with no bar is still a usable overlay.
            chipsAttached = addWindow("메뉴바", chips, chipsWindowParams, attachMode) == null
        }
        if (!protractorAttached) {
            // Nothing of the overlay is usable without the dial; do not report "표시 중".
            throw IllegalStateException("원판 창을 표시할 수 없습니다.")
        }
        // The dial owns the three slots; push them into the chips so a window that came back from
        // the settings screen shows exactly the angles that are still on it.
        onReadingsChanged(protractor.slotValues(), protractor.activeSlot)
        updateChips()
        refreshNotification()
        // v3.5 (G-17): only now does the bar have a real width, so the restored position can be
        // clamped against the bar the user actually has.
        chips?.post { if (chipsAttached) clampChipsPosition() }
        maybeShowTip()
        return true
    }

    /** A window could not be put on screen: stop pretending it is running (v3.5, M-4). */
    private fun failOverlay(permissionMissing: Boolean) {
        isRunning = false
        protractorAttached = false
        chipsAttached = false
        deferredShow = false
        notifyState()
        refreshNotification(failed = true, permissionMissing = permissionMissing)
        // v3.5.1: the explanation stays as a normal notification the user can dismiss.
        detachForegroundNotification()
        // v3.5.2: a notification can be switched off (POST_NOTIFICATIONS), and then the user would
        // only see the app "close itself". A toast is shown without that permission and names the
        // stage that failed, so the reason is on screen whatever the notification settings are.
        showFailureToast(permissionMissing)
        // v3.5.4: 오버레이가 실패하면 설정 화면을 열어 권한·사용 팁을 바로 확인할 수 있게 한다.
        try {
            OverlayModule.requestSettingsScreen()
            packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                startActivity(launchIntent)
            }
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    /** Says out loud why the dial could not be shown (v3.5.2). */
    private fun showFailureToast(permissionMissing: Boolean) {
        val reason = when {
            permissionMissing -> "‘다른 앱 위에 표시’ 권한을 허용해 주세요."
            !lastError.isNullOrBlank() -> lastError
            else -> "잠시 후 다시 켜 주세요."
        }
        try {
            Handler(Looper.getMainLooper()).post {
                try {
                    android.widget.Toast.makeText(
                        this,
                        "360도: 오버레이를 표시하지 못했습니다 — $reason",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** Leaves the current notification in place while the service stops (v3.5.1). */
    private fun detachForegroundNotification() {
        try {
            stopForeground(STOP_FOREGROUND_DETACH)
        } catch (error: Throwable) {
            recordError("포그라운드 해제", error)
        }
    }

    /** Builds the dial window (not attached yet) and its starting position. */
    private fun createProtractorView(): OverlayView {
        val view = OverlayView(this)
        view.listener = this
        view.locked = isLocked
        view.surfacePadding = if (attachMode == 0) padPx else 0
        view.accentColor = accentColor
        view.textScale = textScale
        view.alpha = if (isLocked) 0.92f else 1f

        // v3.4: the dial opens at the size and place it was left at, so the pins land on the same
        // spot of the map they were measured on. A saved size that no longer fits is clamped.
        // v3.5: the saved size is the window size; geometry saved by v3.4 or older (pad 0) stored
        // the dial itself, so it is converted instead of shrinking the dial by the new padding.
        // v3.5.1: the whole calculation is guarded - a device that reports an odd display size falls
        // back to a centred dial that fits, instead of stopping the overlay with an exception.
        // v3.5.3: level 1 and 2 build exactly the v3.4 window (no padding, no insets, v3.4 clamp),
        // because that is the window every earlier release managed to attach on this device.
        val pad = if (attachMode == 0) padPx else 0
        val left = if (attachMode == 0) insetLeft else 0
        val top = if (attachMode == 0) insetTop else 0
        val right = if (attachMode == 0) insetRight else 0
        val bottom = if (attachMode == 0) insetBottom else 0
        val width = screenWidth.coerceAtLeast(dp(240f))
        val height = screenHeight.coerceAtLeast(dp(240f))
        val saved = OverlayPrefs.savedDial(this)
        var windowSize: Int
        var windowX: Int
        var windowY: Int
        try {
            if (attachMode == 0) {
                val minDial = dp(MIN_DIAL_DP)
                val minWindow = minDial + pad * 2
                val maxWindow = max(minWindow, min(width - left - right, height - top - bottom))
                val defaultDial = min((min(width, height) * 0.78f).toInt(), dp(460f))
                    .coerceAtLeast(minDial)
                windowSize = if (saved == null) {
                    (defaultDial + pad * 2).coerceAtMost(maxWindow)
                } else {
                    (saved.size + (pad - saved.pad) * 2).coerceIn(minWindow, maxWindow)
                }
                val desiredX = if (saved == null) (width - windowSize) / 2 else saved.x - (pad - saved.pad)
                val desiredY = if (saved == null) (height - windowSize) / 2 else saved.y - (pad - saved.pad)
                windowX = desiredX.coerceIn(left, max(left, width - right - windowSize))
                windowY = desiredY.coerceIn(top, max(top, height - bottom - windowSize))
            } else {
                // v3.4 geometry, line for line.
                val defaultSize = min((min(width, height) * 0.78f).toInt(), dp(460f))
                    .coerceAtLeast(dp(200f))
                val maximum = max(dp(180f), min(width, height) - dp(8f))
                windowSize = saved?.size?.coerceIn(dp(180f), maximum) ?: defaultSize
                windowX = (saved?.x ?: (width - windowSize) / 2)
                    .coerceIn(0, max(0, width - windowSize))
                windowY = (saved?.y ?: (height - windowSize) / 2)
                    .coerceIn(0, max(0, height - windowSize))
            }
        } catch (error: Throwable) {
            recordError("원판 기하 계산", error)
            val short = min(width, height)
            windowSize = (short * 0.72f).toInt().coerceIn(min(dp(180f), short), short)
            windowX = ((width - windowSize) / 2).coerceAtLeast(0)
            windowY = ((height - windowSize) / 2).coerceAtLeast(0)
        }
        sizePx = windowSize
        // v3.5.3: the last level drops the layout flags that can make a window manager refuse the
        // window altogether, and asks for nothing but "not focusable".
        val flags = if (attachMode >= 2) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        } else {
            baseWindowFlags()
        }
        val params = WindowManager.LayoutParams(
            windowSize,
            windowSize,
            overlayWindowType(),
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = windowX
            y = windowY
        }
        if (isLocked) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        protractorView = view
        protractorParams = params
        protractorAttached = false
        builtAttachMode = attachMode
        return view
    }

    /**
     * Takes both windows off the screen without stopping the service, so the settings screen and the
     * Android launcher are never covered. Readings, lock state and window positions are kept.
     */
    private fun hideOverlayWindows() {
        isSuspended = true
        deferredShow = false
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
        tipFromSettings = false
        // v3.5.2: the card is put on screen a moment after the dial, not in the same call that
        // attaches it. The launch path hides the app right after this (moveTaskToBack → onStop), and
        // adding a full screen window while the activity is being torn down is the one interaction
        // between the tip and the launch that is worth avoiding altogether.
        Handler(Looper.getMainLooper()).postDelayed({
            if (!isRunning || isSuspended || !protractorAttached || tipAttached || !tipOffered) return@postDelayed
            if (OverlayModule.settingsScreenActive) return@postDelayed
            if (OverlayPrefs.tipDismissed(this)) return@postDelayed
            showTip()
        }, TIP_SHOW_DELAY_MS)
    }

    /**
     * Settings screen "사용 팁 다시 보기": show the tip now, with the saved checkbox state.
     *
     * The settings screen is a suspended overlay, so the card is drawn on top of it while the user
     * looks at it; every way out of that screen (확인 · ✕ · BACK · outside tap · Home · recents ·
     * 오버레이로 돌아가기) also takes the card down (v3.5, R-2), so it can never be left behind on the
     * launcher.
     */
    private fun showTipsNow() {
        tipOffered = true
        hideTip()
        tipFromSettings = true
        showTip()
    }

    private fun showTip() {
        if (tipAttached) return
        // v3.5 (R-2): the card is a convenience, never a reason for the overlay to fail.
        try {
            showTipWindow()
        } catch (error: Throwable) {
            recordError("사용 팁 표시", error)
            tipAttached = false
            tipView = null
            tipParams = null
        }
    }

    private fun showTipWindow() {
        if (tipAttached) return
        val view = tipView ?: OverlayTipView(this, OverlayPrefs.tipDismissed(this)).also { created ->
            created.onDismiss = { dontShowAgain -> closeTip(dontShowAgain) }
            tipView = created
        }
        val params = tipParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            // v3.5.1: not focusable, exactly like v3.4. A focusable overlay window is one more
            // system-facing difference on devices this app cannot be tested on, and the card already
            // closes itself through ✕ · 확인 · a tap outside · the 180 s timer.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        tipParams = params
        try {
            windowManager.addView(view, params)
            tipAttached = true
        } catch (_: Throwable) {
            // A window token that is not ready yet must never take the overlay down with it.
            tipAttached = false
        }
        tipAutoClose?.let { schedule -> Handler(Looper.getMainLooper()).removeCallbacks(schedule) }
        val autoClose = Runnable { hideTip() }
        tipAutoClose = autoClose
        Handler(Looper.getMainLooper()).postDelayed(autoClose, TIP_AUTO_CLOSE_MS)
    }

    /** The card's 확인 button: store exactly what the checkbox says, then take the window down. */
    private fun closeTip(dontShowAgain: Boolean) {
        OverlayPrefs.setTipDismissed(this, dontShowAgain)
        hideTip()
    }

    /** Removes the tip window without touching the saved "다시 보지 않기" choice. */
    private fun hideTip() {
        tipAutoClose?.let { schedule ->
            Handler(Looper.getMainLooper()).removeCallbacks(schedule)
            tipAutoClose = null
        }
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
        tipFromSettings = false
    }

    private fun createChips() {
        if (chipsBroken) return
        try {
            buildChips()
        } catch (error: Throwable) {
            // v3.5.1: a bar that cannot be built leaves the dial usable instead of crashing.
            recordError("메뉴바 생성", error)
            chipsView = null
            chipsParams = null
            chipsAttached = false
            chipsBroken = true
        }
    }

    private fun buildChips() {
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
        // position roughly on screen and let the post-layout clamp (G-17) fix it exactly.
        params.x = params.x.coerceIn(insetLeft, max(insetLeft, screenWidth - insetRight - dp(240f)))
        params.y = params.y.coerceIn(insetTop, max(insetTop, screenHeight - insetBottom - dp(60f)))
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
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        includeFontPadding = false
        minWidth = dp(34f)
        // v3.5 (G-3): a 48dp tall touch target; the pill that is drawn is 34dp tall (see
        // chipBackground), so the target grows without making the bar heavier.
        minHeight = dp(48f)
        setPadding(dp(9f), dp(7f), dp(9f), dp(7f))
        background = chipBackground(false, false)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(5f) }
    }

    /**
     * The chip pill: a 34dp tall rounded shape inside a view whose touch target is 48dp tall.
     * [InsetDrawable] keeps the drawn pill small while the whole 48dp height reacts to taps.
     */
    private fun chipBackground(active: Boolean, on: Boolean, color: Int = accentColor): Drawable {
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
        val shape = GradientDrawable().apply {
            cornerRadius = dp(15f).toFloat()
            setColor(fill)
            setStroke(strokeWidth, stroke)
        }
        val inset = ((48f - 34f) / 2f * density).toInt()
        return InsetDrawable(shape, 0, inset, 0, inset)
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
        try {
            applyChipState()
        } catch (error: Throwable) {
            recordError("메뉴바 갱신", error)
            chipsBroken = true
        }
    }

    private fun applyChipState() {
        lockChip?.text = if (isLocked) "해제" else "잠금"
        lockChip?.setTextColor(
            if (isLocked) Color.parseColor("#FFD9A0") else Color.argb(235, 247, 250, 252),
        )
        lockChip?.background = if (isLocked) {
            InsetDrawable(
                roundedBackground(Color.argb(210, 120, 82, 12), Color.parseColor("#E1AC50"), dp(1f)),
                0,
                ((48f - 34f) / 2f * density).toInt(),
                0,
                ((48f - 34f) / 2f * density).toInt(),
            )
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

    /**
     * Display size and the system bar / cutout insets of the current display (v3.5, M-9).
     * `minSdkVersion` is 33, so `currentWindowMetrics` is always available here.
     */
    private fun refreshMetrics() {
        try {
            // A service's own context is not tied to a display window, so the insets have to come
            // from a context created for the default display (v3.5, M-9).
            val display = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            val metricsContext = if (display != null) createDisplayContext(display) else this
            val metrics = metricsContext.getSystemService(WindowManager::class.java).currentWindowMetrics
            val bounds = metrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            insetLeft = insets.left
            insetTop = insets.top
            insetRight = insets.right
            insetBottom = insets.bottom
        } catch (_: Exception) {
            val metrics = resources.displayMetrics
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
            insetLeft = 0
            insetTop = 0
            insetRight = 0
            insetBottom = 0
        }
    }

    /**
     * Transparent margin of the window actually on screen: none on the fallback levels, because
     * those build the v3.4 window (v3.5.3).
     */
    private fun windowPad(): Int = if (attachMode == 0) padPx else 0

    /** Metrics for the current attach level: v3.5 reads the display, v3.4 read the resources. */
    private fun refreshMetricsForMode() {
        if (attachMode == 0) refreshMetrics() else refreshMetricsLegacy()
    }

    /**
     * Exactly what v3.4 did (v3.5.3): the full `resources.displayMetrics` of the process and no
     * insets at all. It is the fallback geometry on a device that rejects the v3.5 window.
     */
    private fun refreshMetricsLegacy() {
        try {
            val metrics = resources.displayMetrics
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
        } catch (error: Throwable) {
            recordError("화면 크기(v3.4)", error)
        }
        insetLeft = 0
        insetTop = 0
        insetRight = 0
        insetBottom = 0
    }

    private fun usableWidth(): Int = (screenWidth - insetLeft - insetRight).coerceAtLeast(dp(120f))

    private fun usableHeight(): Int = (screenHeight - insetTop - insetBottom).coerceAtLeast(dp(120f))

    /** Clamps a dial window of [sizePx] so it never hides under the status / navigation bar (M-9). */
    private fun clampDialX(x: Int): Int =
        x.coerceIn(insetLeft, max(insetLeft, screenWidth - insetRight - sizePx))

    private fun clampDialY(y: Int): Int =
        y.coerceIn(insetTop, max(insetTop, screenHeight - insetBottom - sizePx))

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
        setLocked(!isLocked)
    }

    /**
     * Applies an absolute lock state (v3.5, M-3). The chip and the settings screen both say what the
     * state should be, so a delayed or duplicated command can never flip the opposite way.
     */
    fun setLocked(locked: Boolean) {
        if (isLocked != locked) {
            isLocked = locked
            OverlayPrefs.setLocked(this, locked)
        }
        val view = protractorView
        val params = protractorParams
        if (view != null && params != null) {
            view.locked = locked
            view.alpha = if (locked) 0.92f else 1f
            params.flags = if (locked) {
                params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            if (protractorAttached) {
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (_: Exception) {
                }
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
        // v3.5 (G-5): the 지우기 label is borrowed for a moment; put it back so the bar never keeps
        // an error message as a button label.
        Handler(Looper.getMainLooper()).postDelayed({ updateChips() }, 2500L)
    }

    /**
     * ⚙️: bring the app's settings screen to the front. The windows are **not** hidden here: the
     * activity hides them when it is actually resumed ([OverlayModule]
     * → OverlayService.suspendIfRunning), so a blocked activity start leaves the overlay working
     * instead of a hidden overlay with no way back (v3.5, M-5).
     */
    private fun openSettingsScreen() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) {
            chipMessage("앱을 열 수 없음")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        OverlayModule.requestSettingsScreen()
        Handler(Looper.getMainLooper()).post {
            val started = try {
                startActivity(launch)
                true
            } catch (_: Exception) {
                false
            }
            if (!started) {
                // Without the activity the settings screen never opens: undo the request and stay.
                OverlayModule.clearSettingsRequest()
                chipMessage("설정을 열 수 없음")
                return@post
            }
            // Android may silently block a background activity start. If the settings screen is not
            // in front shortly after, keep the overlay working and say so.
            Handler(Looper.getMainLooper()).postDelayed({
                if (!OverlayModule.settingsScreenActive) {
                    OverlayModule.clearSettingsRequest()
                    if (!isSuspended) showOverlay()
                    chipMessage("설정을 열 수 없음")
                }
            }, 1200L)
        }
    }

    /** ✕ on the bar: close the overlay and the app task together. */
    private fun exitApp() {
        persistState(commit = true)
        OverlayModule.finishApp()
        stopSelf()
    }

    /**
     * Rotation or a display-size change can leave the dial larger than the screen. Shrink it around
     * the same centre so it always fits, and let the position clamps pull it back on screen.
     */
    private fun normalizeProtractorSize() {
        val view = protractorView ?: return
        val params = protractorParams ?: return
        if (sizePx <= 0 || !protractorAttached) return
        val minWindow = dp(MIN_DIAL_DP) + windowPad() * 2
        val maximum = max(minWindow, min(usableWidth(), usableHeight()))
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
        params.x = clampDialX(params.x)
        params.y = clampDialY(params.y)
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
        val width = if (view != null && view.width > 0) view.width else dp(240f)
        val height = if (view != null && view.height > 0) view.height else dp(80f)
        params.x = params.x.coerceIn(insetLeft, max(insetLeft, screenWidth - insetRight - width))
        params.y = params.y.coerceIn(insetTop, max(insetTop, screenHeight - insetBottom - height))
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
        params.x = clampDialX(x)
        params.y = clampDialY(y)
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
            OverlayPrefs.saveDial(
                this,
                OverlayPrefs.DialGeometry(sizePx, dial.x, dial.y, windowPad()),
                commit,
            )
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
        val minWindow = dp(MIN_DIAL_DP) + windowPad() * 2
        val maximum = max(minWindow, min(usableWidth(), usableHeight()))
        val next = sizePx.coerceIn(minWindow, maximum)
        // The point of the dial that sits between the fingers stays under them while it grows or
        // shrinks, so the dial zooms in place instead of jumping its centre to the touch point.
        val fracX = anchorFracX.coerceIn(0f, 1f)
        val fracY = anchorFracY.coerceIn(0f, 1f)
        val nextX = (anchorRawX - fracX * next).roundToInt()
        val nextY = (anchorRawY - fracY * next).roundToInt()
        val sizeChanged = abs(next - this.sizePx) >= 2
        val moved = abs(nextX - params.x) >= 1 || abs(nextY - params.y) >= 1
        if (!sizeChanged && !moved) return
        this.sizePx = next
        params.width = next
        params.height = next
        params.x = clampDialX(nextX)
        params.y = clampDialY(nextY)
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
    private fun buildNotification(
        paused: Boolean = false,
        failed: Boolean = false,
        permissionMissing: Boolean = false,
    ): Notification {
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
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("360도 동작 중")
            .setContentText(
                when {
                    failed && permissionMissing -> "표시할 수 없음 — ‘다른 앱 위에 표시’ 권한을 확인해 주세요."
                    failed -> "표시할 수 없음 — ${failureNote()}"
                    paused -> "설정 화면에서 각도기를 잠시 숨겼습니다."
                    else -> "다른 앱 위에서 각도기 오버레이가 실행 중입니다."
                },
            )
            .setStyle(
                // The failure reason is often longer than one line; a big text expands fully.
                Notification.BigTextStyle().bigText(
                    when {
                        failed && permissionMissing -> "표시할 수 없음 — ‘다른 앱 위에 표시’ 권한을 확인해 주세요."
                        failed -> "표시할 수 없음 — ${failureNote()}"
                        paused -> "설정 화면에서 각도기를 잠시 숨겼습니다."
                        else -> "다른 앱 위에서 각도기 오버레이가 실행 중입니다."
                    },
                ),
            )
            .setContentIntent(contentIntent)
            .setOngoing(!failed)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setAutoCancel(failed)
            .setShowWhen(false)
            .setPriority(Notification.PRIORITY_LOW)
            .addAction(0, "오버레이 끄기", stopIntent)
            .build()
    }

    /** One short line that says why the overlay could not be shown (v3.5.1). */
    private fun failureNote(): String {
        val detail = lastError?.take(160)
        return if (detail.isNullOrBlank()) {
            "잠시 후 앱에서 다시 켜 주세요."
        } else {
            "잠시 후 다시 켜 주세요. ($detail)"
        }
    }

    /** The smallest notification that still satisfies startForeground() on any device (v3.5.1). */
    @Suppress("DEPRECATION")
    private fun buildFallbackNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("360도 각도기")
            .setContentText("오버레이를 준비하고 있습니다.")
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(Notification.PRIORITY_LOW)
            .build()
    }

    /** Keeps the persistent notification text in step with the hidden/shown window state. */
    private fun refreshNotification(failed: Boolean = false, permissionMissing: Boolean = false) {
        try {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify(
                NOTIFICATION_ID,
                buildNotification(isSuspended, failed, permissionMissing),
            )
        } catch (error: Throwable) {
            recordError("알림 갱신", error)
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
