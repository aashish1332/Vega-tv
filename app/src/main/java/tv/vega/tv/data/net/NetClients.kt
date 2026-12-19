package tv.vega.tv.data.net

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import tv.vega.tv.data.settings.AppSettings
import java.util.concurrent.TimeUnit

/**
 * Shared HTTP stack honoring the DoH setting (mirrors web DnsPreference for
 * DNS-over-HTTPS; WARP/ByeDPI are device VPN binaries and stay out of the
 * lightweight TV build - system Private DNS covers the same need).
 *
 * "auto" races the candidates on the actual network at launch and keeps the
 * fastest for the session. It measures, it does not assume: on a network where
 * every resolver reaches the same edge the race keeps the current choice.
 */
object NetClients {
    @Volatile
    var http: OkHttpClient = build(null)

    /** Winner of the last auto race, for Settings. Empty when auto is off. */
    @Volatile
    var autoChoice: String = ""

    /** The mode the shared client was last built for. */
    @Volatile
    private var appliedMode: String = "off"

    private const val DOH_CLOUDFLARE = "https://cloudflare-dns.com/dns-query"
    private const val DOH_GOOGLE = "https://dns.google/dns-query"

    /**
     * One small download per candidate. It ranks resolvers by what they
     * actually deliver, and 64 KB is small enough to hide behind normal
     * playback traffic.
     */
    private const val PROBE_URL = "https://speed.cloudflare.com/__down?bytes=65536"
    private const val PROBE_TIMEOUT_MS = 4_000L
    /** A candidate must be this much faster before it replaces the current one. */
    private const val PROBE_SIGNIFICANT = 1.25

    fun build(doh: Pair<String, String>?): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
        val url = dohUrl(doh?.first ?: "off", doh?.second.orEmpty())
        if (url.startsWith("https://")) {
            runCatching {
                val bootstrap = OkHttpClient.Builder().build()
                b.dns(
                    DnsOverHttps.Builder().client(bootstrap)
                        .url(url.toHttpUrl()).build(),
                )
            }
        }
        return b.build()
    }

    private fun dohUrl(mode: String, custom: String): String = when (mode) {
        "cloudflare" -> DOH_CLOUDFLARE
        "google" -> DOH_GOOGLE
        "custom" -> custom
        else -> ""
    }

    /**
     * Races every resolver candidate and returns the fastest.
     *
     * [current] is kept unless another candidate is at least
     * [PROBE_SIGNIFICANT] times faster, so measurement noise cannot flip the
     * resolver on every launch. A failed candidate scores zero and cannot win.
     * Runs on IO; the caller applies the result to future requests only.
     */
    suspend fun chooseFastest(current: String, custom: String): String = coroutineScope {
        val candidates = buildList {
            add("off" to "")
            add("cloudflare" to DOH_CLOUDFLARE)
            add("google" to DOH_GOOGLE)
            if (custom.startsWith("https://")) add("custom" to custom)
        }
        val results = candidates.map { (mode, url) ->
            async(Dispatchers.IO) { mode to measure(mode, url) }
        }.awaitAll()
        val best = results.filter { it.second > 0.0 }.maxByOrNull { it.second }
            ?: return@coroutineScope current
        val baseline = results.firstOrNull { it.first == current }?.second ?: 0.0
        if (baseline > 0.0 && best.second < baseline * PROBE_SIGNIFICANT) current else best.first
    }

    /** KB/s from one bounded download through [mode]'s resolver, or 0. */
    private fun measure(mode: String, dohUrl: String): Double {
        val client = build(mode to dohUrl).newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        return try {
            val start = System.nanoTime()
            client.newCall(Request.Builder().url(PROBE_URL).build()).execute().use { res ->
                if (!res.isSuccessful) return 0.0
                val bytes = res.body?.bytes()?.size ?: 0
                val ms = (System.nanoTime() - start) / 1_000_000.0
                if (ms <= 0.0) 0.0 else bytes / ms
            }
        } catch (_: Throwable) {
            0.0
        } finally {
            client.connectionPool.evictAll()
        }
    }

    suspend fun refresh(context: Context) {
        runCatching {
            val doh = AppSettings(context.applicationContext).snapshotDoh()
            val applied = if (doh.first == "auto") {
                val winner = withTimeoutOrNull(PROBE_TIMEOUT_MS + 1_000L) {
                    chooseFastest(appliedMode, doh.second)
                } ?: appliedMode
                autoChoice = winner
                winner to dohUrl(winner, doh.second)
            } else {
                autoChoice = ""
                doh
            }
            http = build(applied)
            appliedMode = applied.first
        }
    }
}
