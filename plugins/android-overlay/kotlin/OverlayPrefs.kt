package __PACKAGE__.overlay

import android.content.Context
import java.util.Locale

/**
 * SharedPreferences store for the overlay: the look (unified colour + text scale), the use-tip
 * choice, and the state of the last run so a restart continues where the app was closed:
 *
 * - every slot's on/off flag and the angle it holds (also while it is hidden),
 * - which slot was active,
 * - where the dial sat and how big it was, and where the bar sat.
 *
 * The look is read by [OverlayView] every time it is created and pushed into a running
 * [OverlayService] through [OverlayModule.setSettings], so a change in the app's settings screen is
 * visible on the overlay immediately and survives a restart of both the app and the service.
 */
object OverlayPrefs {

    const val PREFS_NAME = "juq_overlay_settings"
    const val KEY_ACCENT_COLOR = "accent_color"
    const val KEY_TEXT_SCALE = "text_scale"

    /** True once the user asked not to see the first-run 사용 팁 again. */
    const val KEY_TIP_DISMISSED = "tip_dismissed"

    /** True once a run has stored its pin state; a fresh install has no saved state at all. */
    const val KEY_HAS_STATE = "has_saved_state"
    const val KEY_ACTIVE_SLOT = "active_slot"
    const val KEY_DIAL_SIZE = "dial_size"
    const val KEY_DIAL_X = "dial_x"
    const val KEY_DIAL_Y = "dial_y"

    /** Transparent margin that was included in [KEY_DIAL_SIZE] (0 for v3.4 and older). */
    const val KEY_DIAL_PAD = "dial_pad"
    const val KEY_BAR_X = "bar_x"
    const val KEY_BAR_Y = "bar_y"

    /** Lock state, kept across restarts like the pins (v3.5, G-7). */
    const val KEY_LOCKED = "locked"

    /** White matches the original protractor look and stays readable over both map themes. */
    val DEFAULT_ACCENT_COLOR: Int = 0xFFF7FAFC.toInt()

    /**
     * Text scale limits. v3.4 uses a 1×–2× range; the app's settings screen shows the same numbers
     * (1.0, 1.5, 2.0) and every stored value outside the range is clamped on read and on save.
     */
    const val MIN_TEXT_SCALE = 1.0f
    const val MAX_TEXT_SCALE = 2.0f
    const val DEFAULT_TEXT_SCALE = 1.0f

    fun accentColor(context: Context): Int =
        preferences(context).getInt(KEY_ACCENT_COLOR, DEFAULT_ACCENT_COLOR)

    fun textScale(context: Context): Float =
        preferences(context)
            .getFloat(KEY_TEXT_SCALE, DEFAULT_TEXT_SCALE)
            .coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE)

    /** Saves only the values that are not null, so the caller can change one of them. */
    fun save(context: Context, accentColor: Int?, textScale: Float?) {
        val editor = preferences(context).edit()
        if (accentColor != null) {
            editor.putInt(KEY_ACCENT_COLOR, accentColor)
        }
        if (textScale != null) {
            editor.putFloat(KEY_TEXT_SCALE, textScale.coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE))
        }
        editor.apply()
    }

    /** True once the user ticked "다시 보지 않기" on the first-run 사용 팁. */
    fun tipDismissed(context: Context): Boolean =
        preferences(context).getBoolean(KEY_TIP_DISMISSED, false)

    /** Remembers the 사용 팁 choice; false brings the tip back on the next overlay start. */
    fun setTipDismissed(context: Context, dismissed: Boolean) {
        preferences(context).edit().putBoolean(KEY_TIP_DISMISSED, dismissed).apply()
    }

    /** True when the protractor was left locked (touch passes through to the map). */
    fun locked(context: Context): Boolean = preferences(context).getBoolean(KEY_LOCKED, false)

    fun setLocked(context: Context, locked: Boolean) {
        preferences(context).edit().putBoolean(KEY_LOCKED, locked).apply()
    }

    /** "#F7FAFC" for the given colour, ignoring the alpha channel. */
    fun toHex(color: Int): String = String.format(Locale.US, "#%06X", 0xFFFFFF and color)

    // ------------------------------------------------------------ saved pin state

    /** False only on a fresh install, before the first run stored anything. */
    fun hasSavedState(context: Context): Boolean =
        preferences(context).getBoolean(KEY_HAS_STATE, false)

    /** True when the pin of [slot] was on screen when the state was saved. */
    fun slotOn(context: Context, slot: Int): Boolean =
        preferences(context).getBoolean(slotOnKey(slot), false)

    /** The angle [slot] held (live or remembered); 0° when nothing was ever stored. */
    fun slotAngle(context: Context, slot: Int): Float =
        normalize(preferences(context).getFloat(slotAngleKey(slot), 0f))

    /** 0·1·2 for the slot that was active, -1 when none was. */
    fun savedActiveSlot(context: Context): Int =
        preferences(context).getInt(KEY_ACTIVE_SLOT, -1)

    /**
     * Stores the three slots and the active slot. [on] says which pins are on screen, [angles] holds
     * the angle of every slot (a hidden slot keeps its last angle here). [commit] writes to disk
     * synchronously, which the ✕ exit and onDestroy use so nothing is lost when the process goes away.
     */
    fun savePins(
        context: Context,
        on: BooleanArray,
        angles: FloatArray,
        activeSlot: Int,
        commit: Boolean = false,
    ) {
        val editor = preferences(context).edit()
        editor.putBoolean(KEY_HAS_STATE, true)
        editor.putInt(KEY_ACTIVE_SLOT, activeSlot)
        for (index in 0 until on.size.coerceAtMost(angles.size)) {
            editor.putBoolean(slotOnKey(index), on[index])
            editor.putFloat(slotAngleKey(index), normalize(angles[index]))
        }
        if (commit) editor.commit() else editor.apply()
    }

    /**
     * Dial window geometry of the last run; null when nothing was stored yet. [DialGeometry.pad] is
     * the transparent margin included in [DialGeometry.size] — 0 for geometry written by v3.4 or
     * older, whose size was the dial itself.
     */
    fun savedDial(context: Context): DialGeometry? {
        val prefs = preferences(context)
        val size = prefs.getInt(KEY_DIAL_SIZE, 0)
        if (size <= 0) return null
        return DialGeometry(
            size,
            prefs.getInt(KEY_DIAL_X, 0),
            prefs.getInt(KEY_DIAL_Y, 0),
            prefs.getInt(KEY_DIAL_PAD, 0),
        )
    }

    fun saveDial(context: Context, geometry: DialGeometry, commit: Boolean = false) {
        val editor = preferences(context).edit()
        editor.putInt(KEY_DIAL_SIZE, geometry.size)
        editor.putInt(KEY_DIAL_X, geometry.x)
        editor.putInt(KEY_DIAL_Y, geometry.y)
        editor.putInt(KEY_DIAL_PAD, geometry.pad)
        if (commit) editor.commit() else editor.apply()
    }

    /** Floating bar position of the last run; null when nothing was stored yet. */
    fun savedBarPosition(context: Context): Pair<Int, Int>? {
        val prefs = preferences(context)
        if (!prefs.contains(KEY_BAR_X) || !prefs.contains(KEY_BAR_Y)) return null
        return prefs.getInt(KEY_BAR_X, 0) to prefs.getInt(KEY_BAR_Y, 0)
    }

    fun saveBarPosition(context: Context, x: Int, y: Int, commit: Boolean = false) {
        val editor = preferences(context).edit()
        editor.putInt(KEY_BAR_X, x)
        editor.putInt(KEY_BAR_Y, y)
        if (commit) editor.commit() else editor.apply()
    }

    data class DialGeometry(val size: Int, val x: Int, val y: Int, val pad: Int = 0)

    private fun slotOnKey(slot: Int) = "slot_${slot}_on"

    private fun slotAngleKey(slot: Int) = "slot_${slot}_angle"

    private fun normalize(angle: Float): Float = ((angle % 360f) + 360f) % 360f

    /** Accepts "#RRGGBB" or "RRGGBB"; returns null for anything else. */
    fun parseHex(value: String?): Int? {
        if (value == null) return null
        val cleaned = value.trim().removePrefix("#")
        if (cleaned.length != 6) return null
        val isHex = cleaned.all { character ->
            character.isDigit() || character in 'a'..'f' || character in 'A'..'F'
        }
        if (!isHex) return null
        return try {
            (0xFF000000.toInt()) or cleaned.toInt(16)
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
