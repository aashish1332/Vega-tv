package tv.vega.tv.data.warp

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

const val CLOUDFLARE_TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"

/**
 * Pulls the three fields that prove which path carried the request out of
 * Cloudflare's `/cdn-cgi/trace` body (`ip=`, `warp=`, `loc=`). Returns null
 * when the body has no `ip=` line.
 */
fun parseCloudflareTrace(body: String): String? {
    val fields = body.lineSequence()
        .mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
        }
        .toMap()
    val ip = fields["ip"]?.takeIf { it.isNotBlank() } ?: return null
    val warp = fields["warp"] ?: "?"
    val loc = fields["loc"] ?: "?"
    return "ip=$ip warp=$warp loc=$loc"
}

/**
 * True when Cloudflare explicitly says the request did not leave through
 * WARP. A missing trace (null) is not evidence either way and returns false.
 */
fun traceSaysWarpOff(trace: String?): Boolean =
    trace != null && trace.split(' ').any { it == "warp=off" }

/**
 * Fresh client with no proxy and no pooled connections, so the trace leaves
 * through whatever tunnel the OS routes this app over (i.e. WARP while the
 * VpnService is up) instead of reusing a pre-tunnel socket or taking a system
 * proxy shortcut around the tunnel.
 *
 * Returns null when Cloudflare answered but the body carried no `ip=` line.
 * Throws when the request could not be completed (timeout, connection refused,
 * non-2xx), so the caller can record why the check failed.
 *
 * The first WireGuard handshake can take about a second on a fast link and
 * longer on a TV box, so the timeout is generous: this runs once per tunnel
 * attempt and only after WARP has been started.
 */
fun fetchExitTrace(timeoutMs: Long = 6_000L): String? {
    val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()
    client.newCall(Request.Builder().url(CLOUDFLARE_TRACE_URL).build()).execute().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
        return parseCloudflareTrace(r.body?.string().orEmpty())
    }
}
