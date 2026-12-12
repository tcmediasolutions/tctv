package tv.own.owntv.features.launcher

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * tcTV following tcLauncher's look: its colour (including the colour it takes from the wallpaper), its
 * focus ring, and its wallpaper photo behind tcTV. Read from tcLauncher's AddonBridge ("theme", and the
 * file "wall"), which lets tcTV read and nothing else. Re-read each time tcTV comes to the front.
 * Off in Settings → Appearance → Match tcLauncher, or when tcLauncher isn't installed.
 */
object LauncherLook {
    data class Look(val accent: String, val ring: String, val wallFile: String?, val dim: Int, val radius: Int)

    val look = MutableStateFlow<Look?>(null)
    val enabled = MutableStateFlow(true)
    private val launchers = listOf("app.tclauncher")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wallKey: String? = null
    private var wallFile: String? = null

    fun init(c: Context) { enabled.value = c.getSharedPreferences("tctv_match", 0).getBoolean("on", true) }

    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences("tctv_match", 0).edit().putBoolean("on", on).apply()
        enabled.value = on
        if (on) refresh(c)
    }

    fun refresh(c: Context) = scope.launch {
        if (!enabled.value) return@launch
        val app = c.applicationContext
        for (p in launchers) {
            val json = runCatching { app.contentResolver.call(Uri.parse("content://$p.addon"), "theme", null, null)?.getString("json") }.getOrNull() ?: continue
            val j = runCatching { JSONObject(json) }.getOrNull() ?: continue
            val key = j.optString("wallKey")
            if (!j.optBoolean("photo")) { wallKey = key; wallFile = null }
            else if (key != wallKey) {
                // A new file name per picture: the background only re-blurs when its path changes.
                val dir = File(app.filesDir, "launcher_wall").apply { mkdirs() }
                val f = File(dir, "wall_" + Integer.toHexString(key.hashCode()) + ".jpg")
                val ok = runCatching {
                    app.contentResolver.openInputStream(Uri.parse("content://$p.addon/wall"))?.use { input -> f.outputStream().use { input.copyTo(it) } }
                    f.length() > 1000
                }.getOrDefault(false)
                dir.listFiles()?.filter { it != f }?.forEach { it.delete() }
                wallKey = key; wallFile = if (ok) f.path else null
            }
            look.value = Look(j.optString("accent"), j.optString("ring"), wallFile, j.optInt("dim"), j.optInt("radius", 16))
            return@launch
        }
        look.value = null
    }
}
