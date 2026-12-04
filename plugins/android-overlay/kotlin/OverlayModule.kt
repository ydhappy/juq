package __PACKAGE__.overlay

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

/**
 * React Native bridge for the system overlay:
 * hasPermission / requestPermission / startOverlay / stopOverlay / isRunning / setLocked /
 * setSectors / clearAngles.
 */
class OverlayModule(private val reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    companion object {
        const val NAME = "OverlayModule"
        const val EVENT_STATE_CHANGED = "OverlayStateChanged"

        @Volatile
        private var instance: OverlayModule? = null

        fun emitState(running: Boolean, locked: Boolean, sectors: Boolean, angles: String) {
            instance?.sendState(running, locked, sectors, angles)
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
                "다른 앱 위에 표시 권한이 없습니다. Android 설정에서 Juq 360의 권한을 허용해 주세요.",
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
            val intent = Intent(reactContext, OverlayService::class.java)
                .setAction(OverlayService.ACTION_STOP)
            reactContext.startService(intent)
            promise.resolve(true)
        } catch (error: Exception) {
            promise.reject("overlay_stop_failed", error.message, error)
        }
    }

    @ReactMethod
    fun isRunning(promise: Promise) {
        val state = Arguments.createMap()
        state.putBoolean("running", OverlayService.isRunning)
        state.putBoolean("locked", OverlayService.isLocked)
        state.putBoolean("permission", canDrawOverlays())
        state.putString("angles", OverlayService.activeReadings)
        promise.resolve(state)
    }

    @ReactMethod
    fun setLocked(locked: Boolean, promise: Promise) {
        if (!OverlayService.isRunning) {
            promise.reject("overlay_not_running", "오버레이가 실행 중이 아닙니다.")
            return
        }
        if (OverlayService.isLocked != locked) {
            sendServiceAction(OverlayService.ACTION_TOGGLE_LOCK)
        }
        promise.resolve(true)
    }

    @ReactMethod
    fun setSectors(enabled: Boolean, promise: Promise) {
        if (!OverlayService.isRunning) {
            promise.reject("overlay_not_running", "오버레이가 실행 중이 아닙니다.")
            return
        }
        sendServiceAction(OverlayService.ACTION_TOGGLE_SECTORS)
        promise.resolve(true)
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

    @ReactMethod
    fun addListener(eventName: String) {
        // Required by NativeEventEmitter; the module emits OverlayStateChanged events.
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Required by NativeEventEmitter.
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(reactContext, OverlayService::class.java).setAction(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            reactContext.startForegroundService(intent)
        } else {
            reactContext.startService(intent)
        }
    }

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(reactContext)

    private fun sendState(running: Boolean, locked: Boolean, sectors: Boolean, angles: String) {
        mainHandler.post {
            try {
                val payload: WritableMap = Arguments.createMap().apply {
                    putBoolean("running", running)
                    putBoolean("locked", locked)
                    putBoolean("sectors", sectors)
                    putString("angles", angles)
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
}
