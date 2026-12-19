package tv.vega.tv.data.net

import android.content.Context
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import tv.vega.tv.data.settings.AppSettings
import java.util.concurrent.TimeUnit

/**
 * Shared HTTP stack honoring the DoH setting (mirrors web DnsPreference for
 * DNS-over-HTTPS; WARP/ByeDPI are device VPN binaries and stay out of the
 * lightweight TV build - system Private DNS covers the same need).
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

    fun build(doh: Pair<String, String>?): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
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
            // A changed resolver setting makes measured pins stale.
            adaptiveDns.clear()
            http = build(AppSettings(context.applicationContext).snapshotDoh())
        }
    }
}
