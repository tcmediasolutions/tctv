package tv.own.owntv.ui.perf

/**
 * tcTV: switches for the rendering optimisations, so each can be measured on and off on the same build
 * (`adb shell settings put global tctv_perf <bits>`, then restart the app). Unset = all on.
 */
object TcPerf {
    const val SEMANTICS_GATE = 1
    const val BAKED_STAGE = 2
    const val NO_HIDDEN_FILLS = 4
    const val LIST_CACHE_WINDOW = 8
    const val GUIDE_LITE_SCROLL = 16
    const val GUIDE_TAP_SLIDE = 32
    const val GUIDE_DEFER_HEADER = 64
    const val LIST_DEFER_PANE = 128

    @Volatile private var flags = -1

    fun init(context: android.content.Context) {
        flags = runCatching {
            android.provider.Settings.Global.getInt(context.contentResolver, "tctv_perf", -1)
        }.getOrDefault(-1)
    }

    fun on(bit: Int): Boolean = flags and bit != 0
}
