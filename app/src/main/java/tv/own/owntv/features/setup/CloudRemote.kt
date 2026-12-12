package tv.own.owntv.features.setup

import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import tv.own.owntv.core.companion.CompanionPayload
import tv.own.owntv.core.model.SourceType
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * tcTV: Add a playlist › From your phone, from any network. The TV makes a P-256 key pair and opens a 20-minute
 * session at tclauncher.app with only its name and public key; the phone page (tclauncher.app/tv) seals the
 * playlist to that key (ECDH, SHA-256 of the secret + [LABEL] as the AES-GCM key, the code as associated data),
 * so the server only ever holds ciphertext. The TV long-polls, opens it, and hands it to the Add form exactly like
 * the LAN page does ([tv.own.owntv.core.companion.CompanionController.deliver]).
 */
internal object CloudRemote {
    private const val BASE = "https://tclauncher.pages.dev"
    private const val PAGE = "https://tclauncher.app/tv/?c="
    private const val LABEL = "tctv-pair-v1"
    private val json = "application/json".toMediaType()
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()

    class Session(val code: String, val token: String, val expires: Long, val keys: KeyPair) {
        val pretty: String get() = code.chunked(3).joinToString("-")
        val url: String get() = PAGE + code
    }
    class Gone : Exception()

    suspend fun start(tvName: String): Session = withContext(Dispatchers.IO) {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val state = JSONObject().put("kind", "tctv").put("tv", tvName)
            .put("pub", Base64.encodeToString(keys.public.encoded, Base64.NO_WRAP))
        val body = JSONObject().put("state", state).toString().toRequestBody(json)
        http.newCall(Request.Builder().url("$BASE/api/pair").post(body).build()).execute().use { r ->
            val j = JSONObject(r.body!!.string())
            if (!r.isSuccessful) error(j.optString("error"))
            Session(j.getString("code"), j.getString("token"), j.getLong("expires"), keys)
        }
    }

    /** Waits up to ~25 s for the phone. The new seq, and the playlist when one arrived. Throws [Gone]. */
    suspend fun next(s: Session, seq: Int): Pair<Int, CompanionPayload?> = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("$BASE/api/pair/${s.code}?token=${s.token}&seq=$seq&wait=1").build()).execute().use { r ->
            if (r.code == 404) throw Gone()
            val j = JSONObject(r.body!!.string())
            val sealed = j.optJSONObject("changes")?.optJSONObject("sealed")
            j.optInt("seq", seq) to sealed?.let { open(s, it) }
        }
    }

    fun end(s: Session) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { http.newCall(Request.Builder().url("$BASE/api/pair/${s.code}?token=${s.token}").delete().build()).execute().close() }
        }
    }

    private fun open(s: Session, sealed: JSONObject): CompanionPayload? = runCatching {
        fun part(k: String) = Base64.decode(sealed.getString(k), Base64.DEFAULT)
        val phone = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(part("pub")))
        val secret = KeyAgreement.getInstance("ECDH").apply { init(s.keys.private); doPhase(phone, true) }.generateSecret()
        val key = MessageDigest.getInstance("SHA-256").digest(secret + LABEL.toByteArray())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, part("iv")))
            updateAAD(s.code.toByteArray())
        }
        val p = JSONObject(String(cipher.doFinal(part("data")), Charsets.UTF_8))
        CompanionPayload(
            type = if (p.optString("type") == "XTREAM") SourceType.XTREAM else SourceType.M3U,
            name = p.optString("name").take(60),
            server = p.optString("server").trim().take(2000),
            user = p.optString("user").trim().take(200),
            pass = p.optString("pass").take(200),
            epgUrl = p.optString("epgUrl").trim().take(2000),
        )
    }.getOrNull()
}
