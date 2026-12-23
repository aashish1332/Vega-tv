package tv.vega.tv.data.net

import android.content.Context
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import tv.vega.tv.data.settings.AppSettings
import tv.vega.tv.data.settings.ProxyPref
import java.util.concurrent.TimeUnit

/**
 * Shared HTTP stack honoring the DoH and WARP-proxy settings (mirrors web
 * DnsPreference for DNS-over-HTTPS; WARP itself is a device VPN binary and is
 * not embedded - the app can route through a local WARP client's proxy).
 *
 * Every client built here shares [adaptiveDns], so a resolver that measured
 * fastest for one video host ([VideoDnsTuner]) applies to the single request
 * and the chunk sockets alike, without rebuilding any client.
 */
object NetClients {
    /**
     * Per-host resolver, pinned only after a real measurement.
     *
     * Declared before [http] on purpose: [build] writes its fallback, and
     * Kotlin initializes properties in declaration order. With the old order
     * the object died with an NPE at class init.
     */
    val adaptiveDns = AdaptiveDns()

    @Volatile
    var http: OkHttpClient = build(null)

    fun build(doh: Pair<String, String>?, proxy: ProxyPref = ProxyPref()): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
        // A WARP/VPN client on the TV exposes a local proxy; routing through it
        // changes this app's exit IP (and so Pixeldrain's per-IP quota) without
        // embedding the tunnel. The player's clients derive from this one.
        proxy.toProxy()?.let { b.proxy(it) }
        val url = when (doh?.first ?: "off") {
            "cloudflare" -> "https://cloudflare-dns.com/dns-query"
            "google" -> "https://dns.google/dns-query"
            "custom" -> doh?.second.orEmpty()
            else -> ""
        }
        adaptiveDns.fallback = if (url.startsWith("https://")) {
            runCatching {
                val bootstrap = OkHttpClient.Builder().build()
                DnsOverHttps.Builder().client(bootstrap)
                    .url(url.toHttpUrl()).build()
            }.getOrDefault(Dns.SYSTEM)
        } else {
            Dns.SYSTEM
        }
        b.dns(adaptiveDns)
        return b.build()
    }

    suspend fun refresh(context: Context) {
        runCatching {
            val settings = AppSettings(context.applicationContext)
            // A changed resolver setting makes measured pins stale.
            adaptiveDns.clear()
            http = build(settings.snapshotDoh(), settings.snapshotProxy())
        }
    }
}
