package tv.own.owntv

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * TCtv's black box. Writes plain-text files that adb can read, so a failure on a box can be
 * diagnosed afterwards without a debug build:
 *  - events.log: why the previous process died, crashes, screen rebuilds, memory pressure, a memory sample
 *  - logcat.log: this app's own log output (core included), rotated
 * Files live in the app's external files folder (diag), capped at a few MB, and nothing leaves the TV.
 */
object Diagnostics {
    private const val TAG = "TCtvDiag"
    private const val MAX_BYTES = 2_000_000L
    private const val SAMPLE_MS = 15_000L

    private var dir: File? = null
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** adb shell touch /sdcard/Android/data/tv.own.owntv/files/diag/on */
    fun switchedOn(app: Application) = File(app.getExternalFilesDir("diag"), "on").exists()

    fun install(app: Application) {
        runCatching {
            dir = (app.getExternalFilesDir("diag") ?: File(app.filesDir, "diag")).apply { mkdirs() }
            event("process start pid=${android.os.Process.myPid()} sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.firstOrNull()}")
            logPreviousExits(app)
            watchCrashes()
            watchScreens(app)
            watchMemory(app)
            captureLogcat()
        }.onFailure { Log.w(TAG, "Diagnostics unavailable: ${it.message}") }
    }

    private fun event(text: String) {
        val d = dir ?: return
        runCatching { append(File(d, "events.log"), "${stamp.format(Date())} $text\n") }
    }

    @Synchronized
    private fun append(file: File, text: String) {
        if (file.length() > MAX_BYTES) {
            val old = File(file.path + ".old")
            old.delete()
            file.renameTo(old)
        }
        file.appendText(text)
    }

    private fun logPreviousExits(app: Application) {
        if (Build.VERSION.SDK_INT < 30) return
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        runCatching {
            am.getHistoricalProcessExitReasons(app.packageName, 0, 6).forEach {
                event("previous exit: reason=${it.reason} status=${it.status}" + " pssKb=${it.pss} rssKb=${it.rss}" + " at=${stamp.format(Date(it.timestamp))} desc=${it.description}")
            }
        }
    }

    private fun watchCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            event("CRASH on thread ${thread.name}: ${Log.getStackTraceString(error)}")
            previous?.uncaughtException(thread, error)
        }
    }

    private fun watchScreens(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) = event("screen created ${a.javaClass.simpleName} restored=${b != null}")
            override fun onActivityDestroyed(a: Activity) =
                event("screen destroyed ${a.javaClass.simpleName} configChange=${a.isChangingConfigurations} finishing=${a.isFinishing}")
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityResumed(a: Activity) = event("screen resumed ${a.javaClass.simpleName}")
            override fun onActivityPaused(a: Activity) = event("screen paused ${a.javaClass.simpleName}")
            override fun onActivityStopped(a: Activity) = event("screen stopped ${a.javaClass.simpleName}")
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
        })
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(c: Configuration) =
                event("config changed fontScale=${c.fontScale} density=${c.densityDpi}" + " uiMode=${c.uiMode} locale=${c.locales[0]}")
            override fun onLowMemory() = event("LOW MEMORY")
            override fun onTrimMemory(level: Int) = event("trim memory level=$level")
        })
    }

    private fun watchMemory(app: Application) {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        Thread({
            while (true) {
                runCatching {
                    val rt = Runtime.getRuntime()
                    val info = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
                    event(
                        "memory heapUsedMb=${(rt.totalMemory() - rt.freeMemory()) shr 20} heapMaxMb=${rt.maxMemory() shr 20} " +
                            "nativeMb=${Debug.getNativeHeapAllocatedSize() shr 20} deviceAvailMb=${info.availMem shr 20} lowMem=${info.lowMemory}",
                    )
                }
                Thread.sleep(SAMPLE_MS)
            }
        }, "tctv-diag-memory").apply { isDaemon = true }.start()
    }

    /** An app can read its own log lines; this keeps them in a file that survives a restart. */
    private fun captureLogcat() {
        val d = dir ?: return
        Thread({
            runCatching {
                val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-v", "threadtime"))
                val out = File(d, "logcat.log")
                proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { append(out, it + "\n") } }
            }.onFailure { event("logcat capture stopped: ${it.message}") }
        }, "tctv-diag-logcat").apply { isDaemon = true }.start()
    }
}
