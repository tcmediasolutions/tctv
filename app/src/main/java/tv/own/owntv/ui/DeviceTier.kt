package tv.own.owntv.ui

import android.app.ActivityManager
import android.content.Context

/**
 * Boxes with about 2 GB of RAM (the onn. 4K Plus) cannot afford per-frame layout animations on top of
 * live video and a big guide. Those boxes get snappier, animation-free navigation; stronger ones keep the motion.
 */
object DeviceTier {
    private const val LOW_END_RAM_BYTES = 2_600_000_000L
    private var cached: Boolean? = null

    fun isLowEnd(context: Context): Boolean = cached ?: run {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        (am?.isLowRamDevice == true || (info.totalMem in 1..LOW_END_RAM_BYTES)).also { cached = it }
    }
}
