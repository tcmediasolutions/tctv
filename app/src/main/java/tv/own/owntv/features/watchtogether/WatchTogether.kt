package tv.own.owntv.features.watchtogether

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import tv.own.owntv.player.OwnTVPlayer
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.math.abs

/**
 * Watch Together: keep several OwnTV boxes on the same channel and in step.
 *
 * One box is the LEADER: while it plays, it broadcasts what it plays (stream URL, title, position,
 * how much it has buffered) on the LAN four times a second. FOLLOWER boxes switch to the same stream
 * and nudge their playback speed (0.95x–1.10x, pitch-corrected) until they line up with the leader:
 *  - live: both boxes pull the same stream from the same server (Dispatcharr shares one upstream), so
 *    "seconds behind the server" = buffered ms. Matching buffers lines the pictures up.
 *  - VOD: match positions (corrected for packet age); big gaps jump with a seek.
 * Set with adb (see AdbSyncReceiver): mode lead | follow | off. Stored, so it survives restarts.
 */
object WatchTogether {
    private const val TAG = "WatchTogether"
    private const val PORT = 47555
    private const val PREFS = "watch_together"
    const val PREFS_NAME = PREFS
    private const val KEY_MODE = "mode"
    private enum class Key { peers, secret }
    val KEY_PEERS: String = Key.peers.name
    const val MODE_LEAD = "lead"
    const val MODE_FOLLOW = "follow"
    const val MODE_OFF = "off"
    private const val BEACON_MS = 250L
    private const val IDLE_MS = 1000L
    private const val STALE_MS = 2500L
    private const val DEADBAND_MS = 40L

    private var job: Job? = null
    private val speedScope = CoroutineScope(Dispatchers.Main)
    // Optional shared secret (set with adb like the mode): packets are then AES-GCM sealed, so the stream URL (Xtream
    // URLs carry the login) isn't readable on the network and a stray packet can't make this box play something.
    private fun cipherKey(ctx: Context): javax.crypto.spec.SecretKeySpec? = ctx.getSharedPreferences(PREFS, 0).getString(Key.secret.name, null)
        ?.takeIf { it.isNotBlank() }?.let { javax.crypto.spec.SecretKeySpec(java.security.MessageDigest.getInstance(HASH).digest(it.toByteArray()), AES) }
    private fun seal(k: javax.crypto.spec.SecretKeySpec?, b: ByteArray): ByteArray { if (k == null) return b
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val c = javax.crypto.Cipher.getInstance(GCM).apply { init(javax.crypto.Cipher.ENCRYPT_MODE, k, javax.crypto.spec.GCMParameterSpec(128, iv)) }
        return iv + c.doFinal(b) }
    private fun open(k: javax.crypto.spec.SecretKeySpec?, b: ByteArray): ByteArray? { if (k == null) return b
        if (b.size < 29) return null
        return runCatching { javax.crypto.Cipher.getInstance(GCM).apply { init(javax.crypto.Cipher.DECRYPT_MODE, k, javax.crypto.spec.GCMParameterSpec(128, b, 0, 12)) }.doFinal(b, 12, b.size - 12) }.getOrNull() }
    private const val HASH = "SHA-256"; private const val AES = "AES"; private const val GCM = "AES/GCM/NoPadding"
    private var lock: WifiManager.MulticastLock? = null
    @Volatile private var lastSwitchAt = 0L
    @Volatile private var speedSet = 1.0

    fun mode(ctx: Context): String = ctx.getSharedPreferences(PREFS, 0).getString(KEY_MODE, MODE_OFF) ?: MODE_OFF

    fun setMode(ctx: Context, scope: CoroutineScope, mode: String) {
        ctx.getSharedPreferences(PREFS, 0).edit().putString(KEY_MODE, mode).apply()
        start(ctx, scope)
    }

    fun start(ctx: Context, scope: CoroutineScope) {
        job?.cancel(); job = null
        lock?.let { runCatching { it.release() } }; lock = null
        val app = ctx.applicationContext
        if (mode(app) != MODE_LEAD && mode(app) != MODE_FOLLOW) return // off: don't build the player just to find that out
        val player = runCatching { GlobalContext.get().get<OwnTVPlayer>() }.getOrNull() ?: return
        when (mode(app)) {
            MODE_LEAD -> job = scope.launch(Dispatchers.IO) { lead(app, player) }
            MODE_FOLLOW -> { val k = cipherKey(app)
                lock = (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock(TAG)?.apply { setReferenceCounted(false); acquire() }
                job = scope.launch(Dispatchers.IO) { follow(player, k) }
            }
            else -> scope.launch(Dispatchers.Main) { if (speedSet != 1.0) { player.setSpeed(1.0); speedSet = 1.0 } }
        }
        Log.i(TAG, "mode=" + mode(app))
    }

    private suspend fun lead(ctx: Context, player: OwnTVPlayer) {
        val k = cipherKey(ctx)
        DatagramSocket().use { sock ->
            sock.broadcast = true
            // Wi-Fi boxes often drop the all-ones broadcast: also send to the subnet's own broadcast
            // address and straight to any peers set with adb (extra "peers", comma separated).
            val targets = buildList {
                add(InetAddress.getByName("255.255.255.255"))
                runCatching { java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast } }.getOrNull()?.let { addAll(it) }
                ctx.getSharedPreferences(PREFS, 0).getString(KEY_PEERS, null)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                    ?.forEach { p -> runCatching { InetAddress.getByName(p) }.getOrNull()?.let { add(it) } }
            }.distinct()
            val name = Build.MODEL ?: ""
            var lastLog = 0L
            while (coroutineContext.isActive) {
                // Browsing Live TV plays in the ExoPlayer preview pane, not the full-screen player: lead with
                // whichever one is actually showing something.
                val preview = runCatching { GlobalContext.get().get<tv.own.owntv.player.LivePreviewEngine>() }.getOrNull()
                    ?.takeIf { player.currentMediaUrl == null && it.state.value == tv.own.owntv.player.LivePreviewEngine.State.PLAYING }
                val url = player.currentMediaUrl ?: preview?.currentUrl
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastLog > 10_000) { lastLog = nowMs; Log.i(TAG, listOf(MODE_LEAD, url != null, preview != null, targets.size).toString()) }
                if (url != null) {
                    val msg = JSONObject()
                        .put("u", url).put("n", (if (preview != null) preview.currentMeta.value.title else player.currentTitle) ?: "").put("l", preview != null || player.isLiveContent)
                        .put("p", if (preview != null) 0L else player.position.value).put("b", if (preview != null) 0L else player.bufferedMs.value)
                        .put("g", preview != null || player.isPlaying.value).put("t", System.currentTimeMillis()).put("d", name)
                        .toString().toByteArray().let { seal(k, it) }
                    for (to in targets) runCatching { sock.send(DatagramPacket(msg, msg.size, to, PORT)) }.onFailure { if (nowMs == lastLog) Log.w(TAG, listOf(to, it.message).toString()) }
                }
                delay(if (url != null) BEACON_MS else IDLE_MS) // nothing playing: once a second
            }
        }
    }

    private suspend fun follow(player: OwnTVPlayer, k: javax.crypto.spec.SecretKeySpec?) {
        DatagramSocket(null).use { sock ->
            sock.reuseAddress = true; sock.broadcast = true; sock.soTimeout = 1000
            sock.bind(java.net.InetSocketAddress(PORT))
            val buf = ByteArray(4096)
            var lastHeard = 0L
            while (coroutineContext.isActive) {
                val pkt = DatagramPacket(buf, buf.size)
                val got = runCatching { sock.receive(pkt) }.isSuccess
                val now = System.currentTimeMillis()
                if (!got) {
                    if (now - lastHeard > STALE_MS) speed(player, 1.0)
                    continue
                }
                val plain = open(k, pkt.data.copyOf(pkt.length)) ?: continue
                val j = runCatching { JSONObject(String(plain)) }.getOrNull() ?: continue
                lastHeard = now
                withContext(Dispatchers.Main) { align(player, j, now) }
            }
        }
    }

    private fun align(player: OwnTVPlayer, j: JSONObject, now: Long) {
        val url = j.optString("u"); val live = j.optBoolean("l")
        if (url.isEmpty()) return
        if (player.currentMediaUrl != url) {
            if (now - lastSwitchAt > 6000) {
                lastSwitchAt = now
                Log.i(TAG, "switching to leader stream")
                player.play(url, title = j.optString("n"), isLive = live)
            }
            return
        }
        if (j.optBoolean("g") != player.isPlaying.value) { player.togglePlayPause(); return }
        if (now - lastSwitchAt < 3000) return
        // diff > 0: this box is behind the leader.
        val diff = if (live) {
            player.bufferedMs.value - j.optLong("b")
        } else {
            val age = (now - j.optLong("t")).coerceIn(0, 1500)
            j.optLong("p") + (if (j.optBoolean("g")) age else 0) - player.position.value
        }
        if (!live && abs(diff) > 4000) { player.seekBy(diff); speed(player, 1.0); return }
        val target = when {
            abs(diff) <= DEADBAND_MS -> 1.0
            else -> (1.0 + diff / 6000.0).coerceIn(0.95, 1.10)
        }
        speed(player, target)
    }

    private fun speed(player: OwnTVPlayer, s: Double) {
        if (abs(s - speedSet) < 0.004) return
        speedSet = s
        speedScope.launch { player.setSpeed(s) }
    }
}
