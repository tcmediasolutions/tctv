package tv.own.owntv.features.live

import android.content.Context

/**
 * tcTV: Settings → Preload the next channel. While a channel plays full screen, the one channel-up (or
 * down, whichever way the user last zapped) would land on starts downloading beside it, so the zap plays
 * from that copy at once instead of waiting on the provider. Off by default: it uses a second connection.
 */
object ZapPreload {
    private const val PREFS = "tctv_live"
    private const val KEY = "preload_next"
    private const val FORCE_KEY = "tctv_preload"
    private const val BLOCKED_KEY = "preload_blocked"

    /** How long a channel plays before its neighbour starts preloading: a held key never preloads. */
    const val SETTLE_MS = 2_500L

    fun on(context: Context): Boolean {
        // Measurement switch (adb shell settings put global tctv_preload 0|1), like TcPerf's.
        val forced = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, FORCE_KEY, -1) }.getOrDefault(-1)
        if (forced >= 0) return forced == 1
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    /** A playlist that dropped the channel on screen when a preload connected: it allows one stream. */
    fun isBlocked(context: Context, sourceId: Long): Boolean =
        sourceId.toString() in context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(BLOCKED_KEY, emptySet()).orEmpty()

    fun block(context: Context, sourceId: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = prefs.getStringSet(BLOCKED_KEY, emptySet()).orEmpty() + sourceId.toString()
        prefs.edit().putStringSet(BLOCKED_KEY, now).apply()
    }

    /** Switching it (off or on) forgets the blocked playlists: a plan or Dispatcharr may have changed. */
    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).remove(BLOCKED_KEY).apply()
        if (!on) {
            org.koin.core.context.GlobalContext.getOrNull()
                ?.getOrNull<tv.own.owntv.core.timeshift.TimeshiftManager>()?.dropPreload()
        }
    }
}
