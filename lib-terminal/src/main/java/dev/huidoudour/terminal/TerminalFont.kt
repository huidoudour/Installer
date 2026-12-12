package dev.huidoudour.terminal

import android.content.Context
import androidx.annotation.FontRes

/** Typefaces bundled with the terminal; the toolbar cycles through them in this order. */
enum class TerminalFont(val displayName: String, @FontRes val fontRes: Int) {
    CascadiaMono("Cascadia Mono", R.font.cascadia_mono),
    RobotoMono("Roboto Mono", R.font.roboto_mono);

    companion object {
        private const val PREFS_NAME = "terminal_settings"
        private const val KEY_FONT = "terminal_font"

        /** The last selection survives restarts; the first launch uses the default font. */
        fun current(context: Context): TerminalFont {
            val saved = prefs(context).getString(KEY_FONT, null)
            return entries.firstOrNull { it.name == saved } ?: CascadiaMono
        }

        fun save(context: Context, font: TerminalFont) {
            prefs(context).edit().putString(KEY_FONT, font.name).apply()
        }

        fun next(font: TerminalFont): TerminalFont = entries[(font.ordinal + 1) % entries.size]

        private fun prefs(context: Context) =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
}
