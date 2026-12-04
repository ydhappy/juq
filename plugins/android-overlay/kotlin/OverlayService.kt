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
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foreground service that owns the system overlay windows of the Juq 360 protractor.
 *
 * The protractor itself is one TYPE_APPLICATION_OVERLAY window. A second, small window holds the
 * floating control chips (lock / sectors / clear / close). Locking the protractor adds
 * FLAG_NOT_TOUCHABLE to its window so the map app underneath receives every touch.
 *
 * Dragging is computed from absolute screen coordinates (event.rawX/rawY) against the window
 * position captured when the drag started, so the window does not shake while it moves.
 */
class OverlayService : Service(), OverlayView.Listener {

    companion object {
        const val ACTION_START = "app.juq.overlay.START"
        const val ACTION_STOP = "app.juq.overlay.STOP"
        const val ACTION_TOGGLE_LOCK = "app.juq.overlay.TOGGLE_LOCK"
        const val ACTION_TOGGLE_SECTORS = "app.juq.overlay.TOGGLE_SECTORS"
        const val ACTION_CLEAR_ANGLES = "app.juq.overlay.CLEAR_ANGLES"

        const val CHANNEL_ID = "juq_overlay_channel"
        const val NOTIFICATION_ID = 4201

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isLocked: Boolean = false
            private set

        /** Active readings as "45.2|165.0", empty when nothing is measured. */
        @Volatile
        var activeReadings: String = ""
            private set
    }

    private val windowManager: WindowManager by lazy {
        getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    private var protractorView: OverlayView? = null
    private var protractorParams: WindowManager.LayoutParams? = null
    private var chipsView: LinearLayout? = null
    private var chipsParams: WindowManager.LayoutParams? = null
    private var lockChip: TextView? = null
    private var sectorChip: TextView? = null
    private var clearChip: TextView? = null

    private var sizePx: Int = 0
    private var screenWidth: Int = 0
    private var screenHeight: Int = 0
    private var showSectors: Boolean = false

    // Drag bookkeeping: window origin and finger origin captured at drag start.
    private var dragStartWinX: Int = 0
    private var dragStartWinY: Int = 0
    private var dragStartRawX: Float = 0f
    private var dragStartRawY: Float = 0f

    private val density: Float
        get() = resources.displayMetrics.density

    private fun dp(value: Float): Int = (value * density).toInt()

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        showOverlay()
        notifyState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_LOCK -> toggleLock()
            ACTION_TOGGLE_SECTORS -> toggleSectors()
            ACTION_CLEAR_ANGLES -> clearReadings()
            else -> if (protractorView == null) showOverlay()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshScreenSize()
        clampProtractorPosition()
    }

    override fun onDestroy() {
        isRunning = false
        activeReadings = ""
        protractorView?.let { view ->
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
        if (protractorView == null) {
            val view = OverlayView(this)
            view.listener = this
            view.locked = isLocked
            view.showSectors = showSectors
            view.alpha = if (isLocked) 0.92f else 1f

            sizePx = min((min(screenWidth, screenHeight) * 0.78f).toInt(), dp(460f))
                .coerceAtLeast(dp(200f))
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                overlayWindowType(),
                baseWindowFlags(),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (screenWidth - sizePx) / 2
                y = (screenHeight - sizePx) / 2
            }
            if (isLocked) {
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            protractorView = view
            protractorParams = params
            windowManager.addView(view, params)
        }
        if (chipsView == null) {
            showChips()
        }
        updateChips()
    }

    private fun showChips() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(22f).toFloat()
                setColor(Color.argb(232, 13, 27, 42))
                setStroke(dp(1f), Color.argb(150, 132, 191, 208))
            }
        }
        val brand = TextView(this).apply {
            text = "Juq 360"
            setTextColor(Color.parseColor("#FFB84D"))
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6f), dp(2f), dp(4f), dp(2f))
        }
        lockChip = makeChip("잠금") { toggleLock() }
        sectorChip = makeChip("120°") { toggleSectors() }
        clearChip = makeChip("지우기") { clearReadings() }
        val closeChip = makeChip("닫기") { sendAction(ACTION_STOP) }

        container.addView(brand)
        container.addView(lockChip)
        container.addView(sectorChip)
        container.addView(clearChip)
        container.addView(closeChip)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12f)
            y = dp(56f)
        }
        chipsView = container
        chipsParams = params
        windowManager.addView(container, params)
    }

    private fun makeChip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.parseColor("#0D1B2A"))
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(9f), dp(7f), dp(9f), dp(7f))
        background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(Color.argb(240, 247, 250, 252))
        }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(5f) }
    }

    private fun updateChips() {
        lockChip?.text = if (isLocked) "잠금 해제" else "잠금"
        lockChip?.setTextColor(if (isLocked) Color.parseColor("#9C6100") else Color.parseColor("#0D1B2A"))
        sectorChip?.setTextColor(if (showSectors) Color.parseColor("#075B73") else Color.parseColor("#0D1B2A"))
        sectorChip?.text = if (showSectors) "120° 켜짐" else "120°"
        val count = activeReadings.split('|').count { it.isNotBlank() }
        clearChip?.text = if (count > 0) "지우기 $count" else "지우기"
        clearChip?.setTextColor(if (count > 0) Color.parseColor("#C83E37") else Color.parseColor("#60727E"))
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

    fun toggleSectors() {
        showSectors = !showSectors
        protractorView?.showSectors = showSectors
        updateChips()
        notifyState()
    }

    fun clearReadings() {
        protractorView?.clearReadings()
        activeReadings = ""
        updateChips()
        notifyState()
    }

    private fun sendAction(action: String) {
        val intent = Intent(this, OverlayService::class.java).setAction(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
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

    private fun notifyState() {
        OverlayModule.emitState(isRunning, isLocked, showSectors, activeReadings)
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
        // Position is already applied on every move; nothing to commit.
    }

    override fun onScaleRequested(sizePx: Int) {
        val view = protractorView ?: return
        val params = protractorParams ?: return
        val minimum = dp(180f)
        val maximum = min(screenWidth, screenHeight) - dp(8f)
        val next = sizePx.coerceIn(minimum, max(minimum, maximum))
        if (next == this.sizePx) return
        val centerX = params.x + this.sizePx / 2
        val centerY = params.y + this.sizePx / 2
        this.sizePx = next
        params.width = next
        params.height = next
        params.x = centerX - next / 2
        params.y = centerY - next / 2
        val margin = dp(4f)
        params.x = params.x.coerceIn(-margin, max(0, screenWidth - next) + margin)
        params.y = params.y.coerceIn(0, max(0, screenHeight - next) + margin)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    override fun onMeasured(angle: Float) {
        // The badge inside the view shows the value; the service keeps no extra state for it.
    }

    override fun onReadingsChanged(angles: FloatArray) {
        activeReadings = angles.joinToString("|") { String.format(java.util.Locale.US, "%.1f", it) }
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
            "Juq 360 각도기 오버레이",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "다른 앱 위에 각도기를 표시하는 동안 실행되는 알림입니다."
            setShowBadge(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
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
            .setContentTitle("Juq 360 각도기")
            .setContentText("다른 앱 위에 각도기를 표시하는 중입니다.")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(Notification.PRIORITY_LOW)
            .addAction(0, "오버레이 끄기", stopIntent)
            .build()
    }
}
