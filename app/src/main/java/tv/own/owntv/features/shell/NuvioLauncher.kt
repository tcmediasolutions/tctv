package tv.own.owntv.features.shell

import android.content.Context
import android.content.Intent

/** TCtv's "Movies & Shows" tile hands over to NuvioTV, installed beside this app. */
object NuvioLauncher {
    /** The GitHub ("full") build, then the Play Store build. */
    private val packages = listOf("com.nuvio.tv", "com.nuvio.app")

    /** Opens NuvioTV; false when neither build is installed. */
    fun launch(context: Context): Boolean {
        val pm = context.packageManager
        for (pkg in packages) {
            val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: continue
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return true
        }
        return false
    }

    /** Opens a title's page in NuvioTV (IMDb id; type "movie" or "series"); false when it is not installed. */
    fun openTitle(context: Context, type: String, id: String): Boolean {
        val pm = context.packageManager
        for (pkg in packages) {
            if (pm.getLaunchIntentForPackage(pkg) == null && pm.getLeanbackLaunchIntentForPackage(pkg) == null) continue
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("nuvio://detail/" + type + "/" + id))
                .setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return false
    }
}
