package tv.own.owntv.features.sports

import android.content.Context

/** What tapping a live score does: just open the match page, preview the best channel, or go full screen once it plays.
 *  Default FULL (tapping a game should just play it); a choice made in Settings, Sports is kept. */
enum class TapMode {
    OFF, PREVIEW, FULL;

    companion object {
        private const val PREFS = "tctv_sports"
        private const val KEY = "tap_mode"

        fun get(context: Context): TapMode =
            runCatching { valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, FULL.name).orEmpty()) }
                .getOrDefault(FULL)

        fun set(context: Context, mode: TapMode) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, mode.name).commit()
        }
    }
}
