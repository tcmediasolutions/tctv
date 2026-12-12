package tv.own.owntv.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.unit.Dp

/**
 * How round tcTV's corners are, relative to its own design (1 = as designed). With "Match tcLauncher"
 * on it follows tcLauncher's corner setting (tcLauncher 16 = tcTV as designed; 8 = half as round).
 * Every Stage shape, glass panel and focus ring goes through it, so shapes and their rings stay in step.
 */
object CornerScale {
    val f = mutableFloatStateOf(1f)
    fun fromLauncher(radius: Int?) { f.floatValue = if (radius == null) 1f else (radius / 16f).coerceIn(0.25f, 2f) }
}

/** The corner [r] as drawn now (see [CornerScale]). */
fun corner(r: Dp): Dp = r * CornerScale.f.floatValue

/** RoundedCornerShape(r) with tcLauncher-matched corners. */
fun stageRounded(r: Dp) = RoundedCornerShape(corner(r))
