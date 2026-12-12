package tv.own.owntv.ui.perf

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics

/**
 * tcTV: the whole app's semantics tree, only for something that reads it.
 *
 * Compose keeps its accessibility tree up to date whenever ANY accessibility service is on, not just a
 * screen reader. Plenty of TVs run one that never reads the screen — a remote-button remapper such as TV
 * Quick Actions, Button Mapper — and then every frame of a scroll also rebuilds and diffs the semantics
 * of every row (and a 100 ms loop re-checks it while idle): ~16 % of the main thread while scrolling the
 * guide on an onn 4K box (simpleperf, 2026-12-05). Views (TiviMate) pay far less for the same thing.
 *
 * So with no screen reader (no touch exploration, no spoken or braille feedback service) the root is
 * collapsed to one empty node. D-pad focus, clicks and keys don't use semantics, so nothing changes for
 * the user; the moment TalkBack (or any spoken-feedback service) turns on, the full tree is back.
 */
@Composable
fun rememberSemanticsGate(): Modifier {
    if (!TcPerf.on(TcPerf.SEMANTICS_GATE)) return Modifier
    val context = LocalContext.current
    val am = remember(context) { context.getSystemService(AccessibilityManager::class.java) } ?: return Modifier
    var reader by remember(am) { mutableStateOf(screenReaderOn(am)) }
    DisposableEffect(am) {
        val state = AccessibilityManager.AccessibilityStateChangeListener { reader = screenReaderOn(am) }
        val touch = AccessibilityManager.TouchExplorationStateChangeListener { reader = screenReaderOn(am) }
        am.addAccessibilityStateChangeListener(state)
        am.addTouchExplorationStateChangeListener(touch)
        onDispose {
            am.removeAccessibilityStateChangeListener(state)
            am.removeTouchExplorationStateChangeListener(touch)
        }
    }
    return if (reader) Modifier else NoSemantics
}

private val NoSemantics = Modifier.clearAndSetSemantics { }

private fun screenReaderOn(am: AccessibilityManager): Boolean = am.isEnabled && (
    am.isTouchExplorationEnabled ||
        am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_SPOKEN or AccessibilityServiceInfo.FEEDBACK_BRAILLE,
        ).isNotEmpty()
    )

/**
 * tcTV: the other half of [rememberSemanticsGate]. A cleared root still leaves Compose walking and diffing
 * the whole tree whenever it believes accessibility is on — it decides that from "any service enabled",
 * cached in its delegate's `_enabledServices`. With no screen reader we hand it an empty list (what it
 * would see with no service at all), so its 100 ms semantics loop and per-frame structure events stop.
 * Re-applied on every accessibility change, because Compose resets that cache then. Best-effort: if a
 * Compose update renames the field, nothing happens and the gate above still applies.
 * The field is kept by name in proguard-rules.pro.
 */
fun quietComposeAccessibility(root: android.view.View) {
    val am = root.context.getSystemService(AccessibilityManager::class.java) ?: return
    val quiet = !screenReaderOn(am)
    fun visit(v: android.view.View) {
        if (v.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView") {
            val d = androidx.core.view.ViewCompat.getAccessibilityDelegate(v) ?: return
            runCatching {
                val f = d.javaClass.getDeclaredField("_enabledServices").apply { isAccessible = true }
                f.set(d, if (quiet) emptyList<AccessibilityServiceInfo>() else null)
            }
            return
        }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
    }
    visit(root)
}

/** Keeps [quietComposeAccessibility] applied for the life of [activity]'s window. */
fun keepComposeAccessibilityQuiet(activity: android.app.Activity) {
    val am = activity.getSystemService(AccessibilityManager::class.java) ?: return
    val root = activity.window.decorView
    val apply = { root.post { quietComposeAccessibility(root) }; Unit }
    am.addAccessibilityStateChangeListener { apply() }
    am.addTouchExplorationStateChangeListener { apply() }
    root.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
        // Once, after the content (and its AndroidComposeView) exists.
        override fun onGlobalLayout() { root.viewTreeObserver.removeOnGlobalLayoutListener(this); apply() }
    })
}
