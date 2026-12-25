package tv.vega.tv.data.net

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import tv.vega.tv.data.settings.AppSettings
import tv.vega.tv.data.settings.ProxyPref
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Whether the configured external SOCKS5/HTTP proxy is actually usable. */
enum class ProxyStatus { OFF, ACTIVE, UNREACHABLE }

/**
 * Decide whether [pref] should be applied to the HTTP stack. A proxy that
 * nothing is listening on would make every request fail with ECONNREFUSED,
 * so an unreachable one is ignored (direct networking keeps working) and the
 * caller can tell the user in Settings.
 */
fun checkProxy(pref: ProxyPref, reachable: (String, Int) -> Boolean): ProxyStatus = when {
    !pref.enabled -> ProxyStatus.OFF
    reachable(pref.host, pref.port) -> ProxyStatus.ACTIVE
    else -> ProxyStatus.UNREACHABLE
}

/**
 * Shared HTTP stack honoring the DoH and external-proxy settings (mirrors web
 * DnsPreference for DNS-over-HTTPS; the in-app WARP tunnel is a VpnService in
 * [tv.vega.tv.data.warp.WarpSession], not a local proxy).
 *
 * Every client built here shares [adaptiveDns], so a resolver that measured
 * fastest for one video host ([VideoDnsTuner]) applies to the single request
 * and the chunk sockets alike, without rebuilding any client.
 */
object NetClients {
    private const val TAG = "VegaNet"
    private const val PROXY_PROBE_TIMEOUT_MS = 350

    /**
     * Per-host resolver, pinned only after a real measurement.
     *
     * Declared before [http] on purpose: [build] writes its fallback, and
     * Kotlin initializes properties in declaration order. With the old order
     * the object died with an NPE at class init.
     */
    val adaptiveDns = AdaptiveDns()

    /** Outcome of the last [refresh] for the saved external proxy. */
    @Volatile
    var proxyState: ProxyStatus = ProxyStatus.OFF
        private set

    @Volatile
    var http: OkHttpClient = build(null)

    fun build(
        doh: Pair<String, String>?,
        proxy: ProxyPref = ProxyPref(),
        useProxy: Boolean = true,
    ): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
        // An external WARP/VPN client on the TV can expose a local proxy;
        // routing through it changes this app's exit IP without embedding a
        // second tunnel. Only applied when [refresh] confirmed it is listening:
        // a stale 127.0.0.1:1080 setting otherwise breaks every request.
        if (useProxy) proxy.toProxy()?.let { b.proxy(it) }
        val url = when (doh?.first ?: "off") {
            "cloudflare" -> "https://cloudflare-dns.com/dns-query"
            "google" -> "https://dns.google/dns-query"
            "custom" -> doh?.second.orEmpty()
            else -> ""
        }
        adaptiveDns.fallback = if (url.startsWith("https://")) {
            runCatching {
                // A hung DoH server must fail fast instead of stalling
                // every media request (and WARP's resolver check) behind it.
                val bootstrap = OkHttpClient.Builder()
                    .connectTimeout(3, TimeUnit.SECONDS)
                    .readTimeout(3, TimeUnit.SECONDS)
                    .callTimeout(4, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
                DnsOverHttps.Builder().client(bootstrap)
                    .url(url.toHttpUrl()).build()
            }.getOrDefault(Dns.SYSTEM)
        } else {
            Dns.SYSTEM
        }
        b.dns(adaptiveDns)
        return b.build()
    }

    private fun tcpReachable(host: String, port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), PROXY_PROBE_TIMEOUT_MS)
            true
        }
    }.getOrDefault(false)

    suspend fun refresh(context: Context) {
        runCatching {
            val settings = AppSettings(context.applicationContext)
            // A changed resolver setting makes measured pins stale.
            adaptiveDns.clear()
            val pref = settings.snapshotProxy()
            val state = withContext(Dispatchers.IO) {
                checkProxy(pref) { host, port -> tcpReachable(host, port) }
            }
            proxyState = state
            if (pref.enabled) {
                Log.i(TAG, "proxy ${pref.mode} ${pref.host}:${pref.port} -> $state")
            }
            http = build(settings.snapshotDoh(), pref, useProxy = state == ProxyStatus.ACTIVE)
        }
    }
}
