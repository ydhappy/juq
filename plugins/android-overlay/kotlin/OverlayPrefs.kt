package __PACKAGE__.overlay

import android.content.Context
import java.util.Locale

/**
 * SharedPreferences store for the overlay look (unified colour + text scale).
 *
 * The values are read by [OverlayView] every time it is created and pushed into a running
 * [OverlayService] through [OverlayModule.setSettings], so a change in the app's settings screen is
 * visible on the overlay immediately and survives a restart of both the app and the service.
 */
object OverlayPrefs {

    const val PREFS_NAME = "juq_overlay_settings"
    const val KEY_ACCENT_COLOR = "accent_color"
    const val KEY_TEXT_SCALE = "text_scale"

    /** True once the user asked not to see the first-run 사용 팁 again. */
    const val KEY_TIP_DISMISSED = "tip_dismissed"

    /** White matches the original protractor look and stays readable over both map themes. */
    val DEFAULT_ACCENT_COLOR: Int = 0xFFF7FAFC.toInt()

    /** Text scale limits; the app mirrors the same range in its settings screen. */
    const val MIN_TEXT_SCALE = 0.75f
    const val MAX_TEXT_SCALE = 1.6f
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

    /** "#F7FAFC" for the given colour, ignoring the alpha channel. */
    fun toHex(color: Int): String = String.format(Locale.US, "#%06X", 0xFFFFFF and color)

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
