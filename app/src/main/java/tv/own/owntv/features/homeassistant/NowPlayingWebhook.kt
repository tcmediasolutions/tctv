package tv.own.owntv.features.homeassistant

import android.util.Log
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** What the TV is playing right now on live TV, as sent to Home Assistant. Every field but [channel] is optional. */
data class NowPlaying(
    val channel: String,
    val channelNumber: String? = null,
    /** The EPG channel id from the playlist (tvg-id), e.g. "wxyz.us". */
    val tvgId: String? = null,
    val logo: String? = null,
    val program: String? = null,
    val category: String? = null,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val description: String? = null,
)

/** Pure JSON/event logic, kept free of Android types so it is unit-testable on the JVM. */
object NowPlayingEvents {
    const val CHANNEL_CHANGED = "channel_changed"
    const val PROGRAM_CHANGED = "program_changed"
    const val STOPPED = "stopped"

    /** Which event [now] is, given what was [last] reported (null = nothing playing); null = nothing to send. */
    fun eventFor(last: NowPlaying?, now: NowPlaying?): String? = when {
        now == null -> if (last != null) STOPPED else null
        last == null || channelKey(last) != channelKey(now) -> CHANNEL_CHANGED
        last.program != now.program || last.startMs != now.startMs -> PROGRAM_CHANGED
        else -> null
    }

    private fun channelKey(n: NowPlaying) = (n.tvgId ?: "") + "|" + n.channel + "|" + (n.channelNumber ?: "")

    private fun iso(ms: Long, zone: ZoneId): String =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(ms).atZone(zone).toOffsetDateTime())

    fun esc(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append("\"").toString()
    }

    /** The webhook body. "stopped" carries only the event name. Times are ISO-8601 with the UTC offset. */
    fun json(event: String, n: NowPlaying?, zone: ZoneId = ZoneId.systemDefault()): String {
        val parts = mutableListOf("\"event\":${esc(event)}")
        if (n != null) {
            parts += "\"channel\":${esc(n.channel)}"
            n.channelNumber?.let { parts += "\"channel_number\":${esc(it)}" }
            n.tvgId?.let { parts += "\"tvg_id\":${esc(it)}" }
            n.logo?.let { parts += "\"logo\":${esc(it)}" }
            n.program?.let { parts += "\"program\":${esc(it)}" }
            n.category?.let { parts += "\"category\":${esc(it)}" }
            n.startMs?.let { parts += "\"start\":${esc(iso(it, zone))}" }
            n.endMs?.let { parts += "\"end\":${esc(iso(it, zone))}" }
            n.description?.let { parts += "\"description\":${esc(it)}" }
        }
        return parts.joinToString(prefix = "{", postfix = "}", separator = ",")
    }
}

/**
 * Posts "now playing" changes to a Home Assistant webhook ([url], e.g.
 * http://homeassistant.local:8123/api/webhook/<your-webhook-id>). A blank [url] disables it. Fire-and-forget:
 * posts are queued in order on a background scope, time out quickly, and failures are logged, never shown.
 */
class NowPlayingWebhook(private val url: String) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).writeTimeout(4, TimeUnit.SECONDS)
        .build()
    private val lock = Any()
    private var last: NowPlaying? = null

    val enabled: Boolean get() = url.isNotBlank()

    /** Report the current state; sends an event only when the channel or programme changed (or playback stopped). */
    fun update(now: NowPlaying?) {
        if (!enabled) return
        val event: String
        synchronized(lock) {
            event = NowPlayingEvents.eventFor(last, now) ?: return
            last = now
        }
        val body = NowPlayingEvents.json(event, now)
        scope.launch { mutex.withLock { post(body) } }
    }

    private fun post(body: String) {
        try {
            val req = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) Log.w(TAG, "Home Assistant webhook answered HTTP ${r.code}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Home Assistant webhook failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private companion object { const val TAG = "HaNowPlaying" }
}
