package __PACKAGE__.overlay

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import java.lang.ref.WeakReference

/**
 * React Native bridge for the system overlay:
 * hasPermission / requestPermission / startOverlay / pauseOverlay / stopOverlay / isRunning /
 * setLocked / clearAngles / getSettings / setSettings / moveTaskToBack / exitApp / consumeLaunchMode.
 *
 * It also carries the launch mode between the native [MainActivity] (which decides whether the app
 * opens on the overlay or on the settings screen) and JavaScript.
 */
class OverlayModule(private val reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    companion object {
        const val NAME = "OverlayModule"
        const val EVENT_STATE_CHANGED = "OverlayStateChanged"
        const val EVENT_LAUNCH_MODE = "OverlayLaunchMode"

        const val LAUNCH_MODE_OVERLAY = "overlay"
        const val LAUNCH_MODE_SETTINGS = "settings"

        @Volatile
        private var instance: OverlayModule? = null

        @Volatile
        private var pendingLaunchMode: String = LAUNCH_MODE_OVERLAY

        /** True while MainActivity is being shown as the settings screen (so it must not hide). */
        @Volatile
        var settingsScreenActive: Boolean = false
            private set

        @Volatile
        private var settingsRequested: Boolean = false

        /** The activity that currently shows the app UI, so the overlay can close the app task. */
        @Volatile
        private var activityRef: WeakReference<Activity>? = null

        /** Called by MainActivity on every resume so [finishApp] has a task to close. */
        fun attachActivity(activity: Activity) {
            activityRef = WeakReference(activity)
        }

        /** Called by the overlay's ⚙️ chip right before it brings the app task forward. */
        fun requestSettingsScreen() {
            settingsRequested = true
        }

        /** MainActivity consumes the request once, so a plain resume does not reopen settings. */
        fun consumeSettingsRequest(): Boolean {
            val requested = settingsRequested
            settingsRequested = false
            return requested
        }

        /** ⚙️ could not open the app: drop the pending request so the next resume is a normal one. */
        fun clearSettingsRequest() {
            settingsRequested = false
        }

        /**
         * ✕ on the overlay bar and on the settings screen: close the app task (finishAffinity) and
         * remove its entry from recents, so nothing of the app is left behind.
         */
        fun finishApp() {
            settingsScreenActive = false
            settingsRequested = false
            Handler(Looper.getMainLooper()).post {
                val activity = activityRef?.get() ?: return@post
                activityRef = null
                // Finish the whole task and drop its entry from the recent-apps list.
                try {
                    activity.finishAndRemoveTask()
                } catch (_: Exception) {
                }
                try {
                    activity.finishAffinity()
                } catch (_: Exception) {
                }
            }
        }

        fun emitState(running: Boolean, locked: Boolean, angles: String, slots: String, activeSlot: Int) {
            instance?.sendState(running, locked, angles, slots, activeSlot)
        }

        /** Called by MainActivity for every launch/intent it handles. */
        fun notifyLaunchMode(mode: String) {
            pendingLaunchMode = mode
            settingsScreenActive = mode == LAUNCH_MODE_SETTINGS
            instance?.sendLaunchMode(mode)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        instance = this
    }

    override fun getName(): String = NAME

    override fun invalidate() {
        if (instance === this) {
            instance = null
        }
        super.invalidate()
    }

    @ReactMethod
    fun hasPermission(promise: Promise) {
        promise.resolve(canDrawOverlays())
    }

    @ReactMethod
    fun requestPermission(promise: Promise) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + reactContext.packageName),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            reactContext.startActivity(intent)
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_settings_unavailable", error.message, error)
        }
    }

    @ReactMethod
    fun startOverlay(promise: Promise) {
        if (!canDrawOverlays()) {
            promise.reject(
                "overlay_permission_missing",
                "다른 앱 위에 표시 권한이 없습니다. Android 설정에서 360도의 권한을 허용해 주세요.",
            )
            return
        }
        try {
            val intent = Intent(reactContext, OverlayService::class.java)
                .setAction(OverlayService.ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                reactContext.startForegroundService(intent)
            } else {
                reactContext.startService(intent)
            }
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_start_failed", error.message, error)
        }
    }

    @ReactMethod
    fun stopOverlay(promise: Promise) {
        try {
            // Starting the service just to stop it would flash the windows on screen, so only a
            // running service is asked to stop.
            if (OverlayService.isRunning) {
                val intent = Intent(reactContext, OverlayService::class.java)
                    .setAction(OverlayService.ACTION_STOP)
                reactContext.startService(intent)
            }
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_stop_failed", error.message, error)
        }
    }

    /**
     * Settings screen: take the windows off the screen while the screen is in front, keeping the
     * service and the measured angles.
     */
    @ReactMethod
    fun pauseOverlay(promise: Promise) {
        try {
            if (OverlayService.isRunning && !OverlayService.isSuspended) {
                sendServiceAction(OverlayService.ACTION_SUSPEND)
            }
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_pause_failed", error.message, error)
        }
    }

    /** Settings screen ✕: stop the overlay and close the app task completely. */
    @ReactMethod
    fun exitApp(promise: Promise) {
        try {
            if (OverlayService.isRunning) {
                val intent = Intent(reactContext, OverlayService::class.java)
                    .setAction(OverlayService.ACTION_STOP)
                reactContext.startService(intent)
            }
            finishApp()
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_exit_failed", error.message, error)
        }
    }

    @ReactMethod
    fun isRunning(promise: Promise) {
        val state = Arguments.createMap()
        state.putBoolean("running", OverlayService.isRunning && !OverlayService.isSuspended)
        state.putBoolean("suspended", OverlayService.isSuspended)
        state.putBoolean("locked", OverlayService.isLocked)
        state.putBoolean("permission", canDrawOverlays())
        state.putBoolean("sectors", true)
        state.putString("angles", OverlayService.activeReadings)
        state.putString("slots", OverlayService.slotReadings)
        state.putInt("activeSlot", OverlayService.activeSlotIndex)
        // v3.5.2: the last startup failure, so the app screen can show why the overlay is not up
        // (notifications may be switched off, and the user should still see the reason).
        state.putString("lastError", OverlayService.lastError)
        promise.resolve(state)
    }

    @ReactMethod
    fun setLocked(locked: Boolean, promise: Promise) {
        if (!OverlayService.isRunning) {
            promise.reject("overlay_not_running", "오버레이가 실행 중이 아닙니다.")
            return
        }
        // v3.5 (M-3): the value travels with the command, so a second tap or a delayed command can
        // never flip the state to the opposite of what the button says.
        try {
            val intent = Intent(reactContext, OverlayService::class.java)
                .setAction(OverlayService.ACTION_SET_LOCKED)
                .putExtra(OverlayService.EXTRA_LOCKED, locked)
            if (OverlayService.isRunning) {
                reactContext.startService(intent)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                reactContext.startForegroundService(intent)
            } else {
                reactContext.startService(intent)
            }
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_lock_failed", error.message, error)
        }
    }

    @ReactMethod
    fun clearAngles(promise: Promise) {
        if (!OverlayService.isRunning) {
            promise.reject("overlay_not_running", "오버레이가 실행 중이 아닙니다.")
            return
        }
        sendServiceAction(OverlayService.ACTION_CLEAR_ANGLES)
        promise.resolve(true)
    }

    /** Settings screen: reads the saved colour and text scale. */
    @ReactMethod
    fun getSettings(promise: Promise) {
        try {
            val map: WritableMap = Arguments.createMap()
            map.putString("accentColor", OverlayPrefs.toHex(OverlayPrefs.accentColor(reactContext)))
            map.putDouble("textScale", OverlayPrefs.textScale(reactContext).toDouble())
            map.putBoolean("tipsDismissed", OverlayPrefs.tipDismissed(reactContext))
            promise.resolve(map)
        } catch (error: Exception) {
            promise.reject("overlay_settings_read_failed", error.message, error)
        }
    }

    /** Settings screen: shows the 사용 팁 again, now if the overlay is running. */
    @ReactMethod
    fun showTips(promise: Promise) {
        try {
            if (OverlayService.isRunning) {
                // The card opens with the saved checkbox state and writes back only what 확인 says.
                // Every way out of the settings screen also closes it (v3.5, R-2), so it cannot be
                // left on top of the launcher.
                sendServiceAction(OverlayService.ACTION_SHOW_TIPS)
                promise.resolve(true)
            } else {
                // No overlay on screen: bring the tip back for the next start.
                OverlayPrefs.setTipDismissed(reactContext, false)
                promise.resolve(false)
            }
        } catch (error: Exception) {
            promise.reject("overlay_tips_failed", error.message, error)
        }
    }

    /**
     * Settings screen: saves the colour and text scale and pushes them into the running service.
     * Passing an empty colour keeps the saved one, so the screen can update only the text scale.
     */
    @ReactMethod
    fun setSettings(accentColor: String, textScale: Double, promise: Promise) {
        try {
            val parsed = if (accentColor.isBlank()) null else OverlayPrefs.parseHex(accentColor)
            if (!accentColor.isBlank() && parsed == null) {
                promise.reject("invalid_color", "색상은 #RRGGBB 형식으로 입력해 주세요.")
                return
            }
            OverlayPrefs.save(reactContext, parsed, textScale.toFloat())
            if (OverlayService.isRunning) {
                sendServiceAction(OverlayService.ACTION_APPLY_SETTINGS)
            }
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_settings_save_failed", error.message, error)
        }
    }

    /** Used by the settings screen's "오버레이로 돌아가기" button. */
    @ReactMethod
    fun moveTaskToBack(promise: Promise) {
        // ReactContextBaseJavaModule#getCurrentActivity is deprecated in RN 0.80+; read it from the
        // application context instead (null when no activity is attached).
        val activity = reactContext.currentActivity
        if (activity == null) {
            promise.resolve(false)
            return
        }
        settingsScreenActive = false
        // v3.5 (R-2): the 사용 팁 opened from the settings screen must never stay on the launcher.
        if (OverlayService.isRunning) {
            try {
                sendServiceAction(OverlayService.ACTION_HIDE_TIP)
            } catch (_: Exception) {
            }
        }
        // Resolve on the UI thread, after the task really moved back; the overlay is asked back only
        // then, so it never flashes on top of the settings screen (v3.5, M-6).
        activity.runOnUiThread {
            val moved = try {
                activity.moveTaskToBack(true)
            } catch (_: Exception) {
                false
            }
            if (moved && OverlayService.isRunning) {
                try {
                    sendServiceAction(OverlayService.ACTION_SHOW_AFTER_LEAVE)
                } catch (_: Exception) {
                }
            }
            promise.resolve(moved)
        }
    }

    /** "settings" when the app was opened from the overlay's ⚙️, otherwise "overlay". */
    @ReactMethod
    fun consumeLaunchMode(promise: Promise) {
        // v3.5 (G-6): the launch mode is consumed, not just reported, so a later plain start of the
        // app cannot be mistaken for another ⚙️ visit.
        promise.resolve(pendingLaunchMode)
        pendingLaunchMode = LAUNCH_MODE_OVERLAY
    }

    @ReactMethod
    fun addListener(eventName: String) {
        // Required by NativeEventEmitter; the module emits OverlayStateChanged / OverlayLaunchMode.
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Required by NativeEventEmitter.
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(reactContext, OverlayService::class.java).setAction(action)
        // A running service is already a foreground service, so a plain start keeps working even
        // while the app task is in the background (v3.5, M-6).
        if (OverlayService.isRunning) {
            reactContext.startService(intent)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            reactContext.startForegroundService(intent)
        } else {
            reactContext.startService(intent)
        }
    }

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(reactContext)

    private fun sendState(running: Boolean, locked: Boolean, angles: String, slots: String, activeSlot: Int) {
        mainHandler.post {
            try {
                val payload: WritableMap = Arguments.createMap().apply {
                    putBoolean("running", running)
                    putBoolean("locked", locked)
                    putBoolean("suspended", OverlayService.isSuspended)
                    putBoolean("sectors", true)
                    putString("angles", angles)
                    putString("slots", slots)
                    putInt("activeSlot", activeSlot)
                    putBoolean("permission", canDrawOverlays())
                }
                reactContext
                    .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                    .emit(EVENT_STATE_CHANGED, payload)
            } catch (_: Exception) {
                // JS context may already be gone; the next isRunning() poll reconciles state.
            }
        }
    }

    private fun sendLaunchMode(mode: String) {
        mainHandler.post {
            try {
                val payload: WritableMap = Arguments.createMap().apply {
                    putString("mode", mode)
                }
                reactContext
                    .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                    .emit(EVENT_LAUNCH_MODE, payload)
            } catch (_: Exception) {
                // No JS bridge yet; consumeLaunchMode() delivers the pending mode later.
            }
        }
    }
}
