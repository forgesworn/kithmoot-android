package dev.forgesworn.kithmoot.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.compositionLocalOf

/**
 * Which look the person chose. SYSTEM follows the phone's light, dark and
 * contrast settings and is the state of a phone that has never chosen, so it
 * stores nothing: choosing it again removes the key. The stored strings are
 * the same words the web app keeps, never the enum names.
 */
enum class Appearance(val stored: String?) {
    SYSTEM(null),
    LIGHT("light"),
    DARK("dark"),
    CONTRAST_LIGHT("contrast-light"),
    CONTRAST_DARK("contrast-dark");

    companion object {
        internal const val PREFS = "kithmoot.display"
        internal const val KEY = "appearance"

        /** An unknown or missing value is SYSTEM, never an error. */
        fun fromStored(value: String?): Appearance = entries.firstOrNull { it.stored != null && it.stored == value } ?: SYSTEM

        fun load(prefs: SharedPreferences): Appearance = fromStored(prefs.getString(KEY, null))

        fun save(prefs: SharedPreferences, choice: Appearance) {
            val edit = prefs.edit()
            val stored = choice.stored
            if (stored == null) edit.remove(KEY) else edit.putString(KEY, stored)
            edit.apply()
        }

        fun load(context: Context): Appearance = load(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

        fun save(context: Context, choice: Appearance) = save(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), choice)
    }
}

/**
 * The colour vision palette, a modifier over any [Appearance]: meanings in
 * blue, yellow and pink instead of red and green. STANDARD stores nothing.
 */
enum class Palette(val stored: String?) {
    STANDARD(null),
    BLUE_YELLOW("blue-yellow");

    companion object {
        internal const val KEY = "palette"

        fun fromStored(value: String?): Palette = entries.firstOrNull { it.stored != null && it.stored == value } ?: STANDARD

        fun load(prefs: SharedPreferences): Palette = fromStored(prefs.getString(KEY, null))

        fun save(prefs: SharedPreferences, choice: Palette) {
            val edit = prefs.edit()
            val stored = choice.stored
            if (stored == null) edit.remove(KEY) else edit.putString(KEY, stored)
            edit.apply()
        }

        fun load(context: Context): Palette = load(context.getSharedPreferences(Appearance.PREFS, Context.MODE_PRIVATE))

        fun save(context: Context, choice: Palette) = save(context.getSharedPreferences(Appearance.PREFS, Context.MODE_PRIVATE), choice)
    }
}

/** The current choices and the way to change them, for the settings control. */
class AppearanceSetting(
    val appearance: Appearance,
    val palette: Palette,
    val setAppearance: (Appearance) -> Unit,
    val setPalette: (Palette) -> Unit,
)

val LocalAppearanceSetting = compositionLocalOf { AppearanceSetting(Appearance.SYSTEM, Palette.STANDARD, {}, {}) }
