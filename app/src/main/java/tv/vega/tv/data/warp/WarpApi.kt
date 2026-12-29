package tv.vega.tv.data.warp

import com.wireguard.crypto.KeyPair
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Cloudflare's consumer WARP registration, the same flow the 1.1.1.1 app and
 * wgcf use.
 *
 * <p>The endpoint is an unofficial client API, not a documented public one:
 * it can change without notice, so callers must treat a null result as normal
 * and keep the direct path working. The request shape mirrors wgcf's
 * [registrationRequest]: only the public key and a timestamp are required,
 * and the private key is generated here and never sent.
 */
object WarpApi {
    private const val BASE = "https://api.cloudflareclient.com"
    // Version the current 1.1.1.1 client negotiates; the API rejects unknown
    // paths, so this moves with Cloudflare's client releases.
    private const val VERSION = "v0a5641"
    private const val USER_AGENT = "1.1.1.1/6.38.9-5641 (Android 16.0.0)"
    private const val CLIENT_VERSION = "a-6.38.9-5641"

    /** Registers a new WARP device, or returns null when the API refuses. */
    fun register(client: OkHttpClient = OkHttpClient()): WarpConfig? = runCatching {
        val keys = KeyPair()
        val tos = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())
        val payload = JSONObject()
            .put("key", keys.publicKey.toBase64())
            .put("install_id", "")
            .put("fcm_token", "")
            .put("tos", tos)
            .put("model", "PC")
            .put("serial_number", "")
            .put("locale", "en_US")
            .put("os_version", "16.0.0")
            .put("key_type", "curve25519")
            .put("tunnel_type", "wireguard")
            .toString()
        val request = Request.Builder()
            .url("$BASE/$VERSION/reg")
            .header("User-Agent", USER_AGENT)
            .header("CF-Client-Version", CLIENT_VERSION)
            .post(payload.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val json = JSONObject(response.body?.string().orEmpty())
            val config = json.getJSONObject("config")
            val addresses = config.getJSONObject("interface").getJSONObject("addresses")
            val peer = config.getJSONArray("peers").getJSONObject(0)
            val endpoint = peer.getJSONObject("endpoint")
            val v4 = endpoint.optString("v4")
            val v6 = endpoint.optString("v6")
            val declaredHost = endpoint.optString("host").takeIf { it.isNotBlank() }
            val ports = endpoint.optJSONArray("ports")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optInt(i).takeIf { it in 1..65535 } }
            }.orEmpty()
            val host = declaredHost ?: run {
                val fallbackV4 = v4.substringBefore(':').ifBlank { "engage.cloudflareclient.com" }
                val port = ports.firstOrNull() ?: 2408
                "$fallbackV4:$port"
            }
            WarpConfig(
                privateKey = keys.privateKey.toBase64(),
                addressV4 = addresses.optString("v4"),
                addressV6 = addresses.optString("v6"),
                peerPublicKey = peer.getString("public_key"),
                endpoint = host,
                meta = WarpMeta(registered = warpRegisteredEndpoints(v4, v6, declaredHost, ports)),
            )
        }
    }.getOrNull()
}
