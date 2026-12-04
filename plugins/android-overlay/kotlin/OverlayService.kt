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
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foreground service that owns the system overlay windows of the 360° protractor.
 *
 * The protractor itself is one TYPE_APPLICATION_OVERLAY window. A second, small window holds the
 * floating control bar:
 *
 *   row 1: ⋮⋮ (drag the bar) · 360도
 *   row 2: 1 · 2 · 3 · 지우기 · 잠금 · ⚙️ · ✕
 *
 * `1` · `2` · `3` switch a reading slot on, make it the active slot, or switch it off when the same
 * slot is already active ([OverlayView.toggleSlot]). ⚙️ opens the app's settings screen, which is the
 * only path to the app UI. Locking the protractor adds FLAG_NOT_TOUCHABLE so the map underneath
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
        const val EXTRA_SLOT = "slot"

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

        /** All three slots as "45.2|_|165.0" ("_" = slot off). */
        @Volatile
        var slotReadings: String = "_|_|_"
            private set

        @Volatile
        var activeSlotIndex: Int = -1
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
    private var clearChip: TextView? = null
    private var brandChip: TextView? = null
    private val slotChips = arrayOfNulls<TextView>(OverlayView.MAX_READINGS)

    private var sizePx: Int = 0
    private var screenWidth: Int = 0
    private var screenHeight: Int = 0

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
        accentColor = OverlayPrefs.accentColor(this)
        textScale = OverlayPrefs.textScale(this)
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
            ACTION_CLEAR_ANGLES -> clearReadings()
            ACTION_SELECT_SLOT -> selectSlot(intent.getIntExtra(EXTRA_SLOT, -1))
            ACTION_APPLY_SETTINGS -> applySettings()
            else -> if (protractorView == null) showOverlay()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshScreenSize()
        clampProtractorPosition()
        clampChipsPosition()
    }

    override fun onDestroy() {
        isRunning = false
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
        if (protractorView == null) {
            val view = OverlayView(this)
            view.listener = this
            view.locked = isLocked
            view.accentColor = accentColor
            view.textScale = textScale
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
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7f), dp(5f), dp(7f), dp(5f))
            background = roundedBackground(Color.argb(236, 13, 27, 42), Color.argb(150, 132, 191, 208), dp(1f))
        }

        val brand = TextView(this).apply {
            text = "360도"
            setTextColor(Color.parseColor("#FFB84D"))
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6f), dp(2f), dp(4f), dp(2f))
            gravity = Gravity.CENTER_VERTICAL
            setOnTouchListener { _, event -> handleChipsDrag(event) }
        }
        brandChip = brand

        val handle = TextView(this).apply {
            text = "⋮⋮"
            setTextColor(Color.parseColor("#B8ECF5"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(7f), dp(4f), dp(7f), dp(4f))
            contentDescription = "메뉴바 이동"
            setOnTouchListener { _, event -> handleChipsDrag(event) }
        }

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(handle)
            addView(brand)
        }

        val gearChip = makeChip("⚙️") { openSettingsScreen() }
        val closeChip = makeChip("✕") { sendAction(ACTION_STOP) }
        val lock = makeChip("잠금") { toggleLock() }
        val clear = makeChip("지우기") { clearReadings() }
        lockChip = lock
        clearChip = clear

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (slot in 0 until OverlayView.MAX_READINGS) {
            val chip = makeChip("${slot + 1}") { selectSlot(slot) }
            slotChips[slot] = chip
            row2.addView(chip)
        }
        row2.addView(clear)
        row2.addView(lock)
        row2.addView(gearChip)
        row2.addView(closeChip)

        container.addView(row1)
        container.addView(row2)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(10f)
            y = dp(48f)
        }
        chipsView = container
        chipsParams = params
        windowManager.addView(container, params)
    }

    private fun roundedBackground(fill: Int, stroke: Int, strokeWidth: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(20f).toFloat()
            setColor(fill)
            setStroke(strokeWidth, stroke)
        }

    private fun makeChip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.parseColor("#0D1B2A"))
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        background = chipBackground(false, false)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(4f) }
    }

    private fun chipBackground(active: Boolean, on: Boolean): GradientDrawable {
        val fill: Int
        val stroke: Int
        val strokeWidth = dp(if (active) 2f else 1f)
        when {
            active -> {
                fill = accentColor
                stroke = Color.argb(220, 13, 27, 42)
            }

            on -> {
                fill = Color.argb(70, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
                stroke = Color.argb(160, 13, 27, 42)
            }

            else -> {
                fill = Color.argb(242, 247, 250, 252)
                stroke = Color.argb(90, 96, 114, 126)
            }
        }
        return GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(fill)
            setStroke(strokeWidth, stroke)
        }
    }

    private fun chipTextColor(active: Boolean, on: Boolean): Int = when {
        active -> if (isDarkColor(accentColor)) Color.parseColor("#F7FAFC") else Color.parseColor("#0D1B2A")
        on -> Color.parseColor("#0D1B2A")
        else -> Color.parseColor("#60727E")
    }

    private fun isDarkColor(color: Int): Boolean {
        val luminance = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
        return luminance < 150
    }

    private fun selectSlot(slot: Int) {
        if (slot < 0 || slot >= OverlayView.MAX_READINGS) return
        protractorView?.toggleSlot(slot)
        updateChips()
    }

    private fun updateChips() {
        lockChip?.text = if (isLocked) "잠금 해제" else "잠금"
        lockChip?.setTextColor(if (isLocked) Color.parseColor("#9C6100") else Color.parseColor("#0D1B2A"))
        lockChip?.background = if (isLocked) {
            roundedBackground(Color.parseColor("#FFF0D0"), Color.parseColor("#E1AC50"), dp(1f))
        } else {
            chipBackground(false, false)
        }

        for (slot in 0 until OverlayView.MAX_READINGS) {
            val chip = slotChips[slot] ?: continue
            val on = slotValues[slot] != null
            val active = activeSlot == slot
            chip.setTextColor(chipTextColor(active, on))
            chip.background = chipBackground(active, on)
        }

        val count = slotValues.count { value -> value != null }
        clearChip?.text = if (count > 0) "지우기 $count" else "지우기"
        clearChip?.setTextColor(if (count > 0) Color.parseColor("#C83E37") else Color.parseColor("#60727E"))
        brandChip?.setTextColor(accentColor)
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
        try {
            startActivity(launch)
        } catch (_: Exception) {
            chipMessage("설정을 열 수 없음")
        }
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
        OverlayModule.emitState(isRunning, isLocked, activeReadings, slotReadings, activeSlotIndex)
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

    /** Drags the floating control bar with absolute screen coordinates so it does not shake. */
    private fun handleChipsDrag(event: MotionEvent): Boolean {
        val view = chipsView ?: return false
        val params = chipsParams ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                chipsDragStartX = params.x
                chipsDragStartY = params.y
                chipsDragStartRawX = event.rawX
                chipsDragStartRawY = event.rawY
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                params.x = chipsDragStartX + (event.rawX - chipsDragStartRawX).roundToInt()
                params.y = chipsDragStartY + (event.rawY - chipsDragStartRawY).roundToInt()
                clampChips(params)
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (_: Exception) {
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
            else -> return false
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
            .setContentTitle("360도 각도기")
            .setContentText("다른 앱 위에 각도기를 표시하는 중입니다.")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(Notification.PRIORITY_LOW)
            .addAction(0, "오버레이 끄기", stopIntent)
            .build()
    }
}
