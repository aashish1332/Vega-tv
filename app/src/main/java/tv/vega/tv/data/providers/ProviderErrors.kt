package tv.vega.tv.data.providers

import android.util.Log
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val TAG = "VegaProviderError"

/**
 * Turn a provider-layer throw into one sentence a viewer can act on.
 *
 * Provider modules are user-installed third-party scripts. Their failures used
 * to reach the TV verbatim — "Provider getStream timed out after 45000ms (the
 * provider fetch never returned)", "returned object, expected an array", a raw
 * HTML error page quoted back in the message. On a 10-foot screen those read
 * as crashes: the viewer cannot tell a dead provider from a dead app, and the
 * one thing they need to know ("retry", "another server", "reinstall it") is
 * not in the text.
 *
 * So every provider failure gets exactly one of a small set of answers, chosen
 * by what actually happened. The original exception is written to logcat, not
 * to the screen: it is diagnostic data, not a message.
 *
 * [fallback] is used when the throwable is something this function has no
 * specific answer for (a programming error, a storage failure). Callers that
 * know more about the operation can pass a better sentence.
 */
fun readableProviderError(
    e: Throwable,
    fallback: String = "The provider could not answer. Try again in a moment.",
): String {
    Log.w(TAG, "Provider failure: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(600)}", e)
    return providerErrorText(e, fallback)
}

/**
 * Pure mapping used by [readableProviderError] and unit tests. Kept free of
 * Android/logging calls so the message rules can be verified on the JVM.
 */
internal fun providerErrorText(
    e: Throwable,
    fallback: String = "The provider could not answer. Try again in a moment.",
): String {
    if (e is ProviderManager.WafRequired) {
        return "Cloudflare is blocking " +
            (e.host.ifBlank { "the provider" }) +
            ". Solve the check, then retry."
    }
    val raw = e.message.orEmpty().trim()
    val lower = raw.lowercase()
    // Kotlin's error("No provider") carries no state for this function, but
    // underneath it is always either "nothing is installed" or "the stored
    // active provider no longer matches an installed one". Those are different
    // things to tell the viewer, and neither is a provider failure.
    val chain = generateSequence(e) { it.cause }.take(8).toList()
    val networkTypes = chain.filterIsInstance<IOException>()
    val dnsOrConnect = networkTypes.any {
        it is UnknownHostException || it is ConnectException || it is NoRouteToHostException
    }
    val socketTimeout = networkTypes.any { it is SocketTimeoutException }
    val dnsStall = networkTypes.any {
        it is UnknownHostException && it.cause is SocketTimeoutException
    }
    val timeout = isTimeoutFailure(e)

    val lookupTimeout = "The provider's site address could not be looked up in time. Check the connection or DNS setting, then retry."
    val siteUnreachable = "The provider's site could not be reached. Check the connection, then retry."
    val tooSlow = "The provider took too long to answer. Try again in a moment."

    if (raw.isBlank()) return when {
        dnsStall -> lookupTimeout
        dnsOrConnect -> siteUnreachable
        timeout -> tooSlow
        else -> fallback
    }
    if (raw == "No provider" || raw.equals("No active provider", ignoreCase = true)) {
        return "No provider is active. Open Providers, activate one, then retry."
    }
    // A DoH bootstrap timeout is an UnknownHostException whose cause is a
    // SocketTimeoutException and whose message is only the hostname. Recognize
    // that before the generic hostname and timeout rules below.
    if (dnsStall) return lookupTimeout
    // The native bridge hands JS OkHttp's bare exception message. For a dead
    // resolver that is just the hostname (or that hostname after the bridge's
    // "Native fetch failed:" prefix), with no keyword for the rules below.
    val hostOrPrefixed = raw.removePrefix("Native fetch failed:").trim()
    if (HOSTNAME.matches(hostOrPrefixed) && (dnsOrConnect || socketTimeout)) {
        return if (socketTimeout && !dnsOrConnect) tooSlow else siteUnreachable
    }

    // The sandbox timeout is budgeted deliberately (45 s for getStream), so a
    // timeout means the provider's own fetch never returned — not that this
    // box is slow. Retrying once is worthwhile; waiting forever is not.
    if (lower.contains("timed out") ||
        lower.contains("timeout") ||
        lower.contains("etimedout") ||
        timeout
    ) {
        return tooSlow
    }

    if (lower.contains("waf_required")) {
        return "Cloudflare is blocking the provider. Solve the check, then retry."
    }

    if (lower.contains("returned no result") || lower.contains("returned null")) {
        return "The provider returned nothing for this title. It may be offline, or the title may have moved. Try again."
    }

    if (lower.contains("none had a playable link")) {
        return "The provider returned servers but none had a playable link. " +
            "It may need a sign-in for this title — try another server or title."
    }

    if (lower.contains("expected an array") ||
        lower.contains("returned object") ||
        lower.contains("returned string") ||
        lower.contains("returned number") ||
        lower.contains("returned boolean") ||
        lower.contains("invalid data")
    ) {
        return "The provider sent data this app cannot read. Update it on the Providers screen, then retry."
    }

    if (lower.contains("bad invoke envelope") ||
        lower.contains("provider runtime") ||
        lower.contains("runtime failed")
    ) {
        return "The provider's runtime failed to answer. Retry once; if it keeps happening, reinstall the provider."
    }

    if (lower.contains("module load failed") ||
        lower.contains("missing ") && lower.contains(" module") ||
        lower.contains("module failed") ||
        lower.contains("module is empty") ||
        lower.contains("module exceeds")
    ) {
        return "The provider's code could not be loaded. Reinstall it on the Providers screen, then retry."
    }

    if (lower.contains("rate limit") || lower.contains("rate-limit")) {
        return "The provider's update host is rate-limiting requests. Wait a few minutes, then retry."
    }

    // HTTP-shaped failures are common in provider `__error` text ("Request
    // failed with status code 403", "HTTP 503"). Map the status before the
    // generic network branch, because a 403 is not a broken Wi-Fi connection.
    httpStatus(raw)?.let { code ->
        return when (code) {
            401, 403 ->
                "The provider's site refused the request (HTTP $code). Try again later" +
                    ", or solve a challenge if one appears."
            404, 410 ->
                "The provider no longer has this title (HTTP $code). Try another title or provider."
            429 ->
                "The provider is rate-limiting requests (HTTP $code). Wait a minute, then retry."
            in 500..599 ->
                "The provider's site is having trouble (HTTP $code). Try again in a few minutes."
            else ->
                "The provider's site rejected the request (HTTP $code). Try again, or use another provider."
        }
    }

    if (lower.contains("failed to fetch") ||
        lower.contains("fetch failed") ||
        lower.contains("native fetch failed") ||
        lower.contains("failed to connect") ||
        lower.contains("network request failed") ||
        lower.contains("unable to resolve host") ||
        lower.contains("econnrefused") ||
        lower.contains("enotfound") ||
        lower.contains("socket") ||
        lower.contains("connection") ||
        lower.contains("network is unreachable") ||
        lower.contains("no route to host")
    ) {
        return "The provider's site could not be reached. Check the connection, then retry."
    }

    // A pre-invoke failure (missing source registration, a module re-download
    // that could not reach the publish host) arrived without a provable
    // network keyword. Say what failed instead of the generic fallback.
    if (lower.startsWith("unknown source ")) {
        return "This provider's source is not registered. Re-add it on the Providers screen, then retry."
    }
    if (lower.contains("module startup") || lower.contains("retry shortly") ||
        lower.contains("out of sync")
    ) {
        return "The provider's files could not be updated. Update it on the Providers screen, then retry."
    }

    if (lower.contains("not found") || lower.contains("no result")) {
        return "The provider could not find this title. Try another title or provider."
    }

    if (lower.contains("cancelled") || lower.contains("canceled")) {
        return "The load was interrupted. Try again."
    }

    return fallback
}

/**
 * True when [e] is a timeout wearing cancellation's clothes.
 *
 * The sandbox budgets each invoke with `withTimeout` and rethrows its
 * [TimeoutCancellationException] (a [kotlinx.coroutines.CancellationException])
 * so callers can tell a spent budget apart from a caller walking away. Callers
 * that treat every CancellationException as "user cancelled" - as Detail did -
 * swallow real timeouts and leave the screen spinning instead of reporting
 * that the provider took too long.
 */
internal fun isTimeoutFailure(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.take(8).any {
        it is TimeoutCancellationException ||
            it is SocketTimeoutException ||
            (it is InterruptedIOException &&
                (it.message ?: "").contains("timeout", ignoreCase = true))
    }

/** First HTTP status in a provider error string, if it names one. */
private fun httpStatus(raw: String): Int? {
    STATUS.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
    return CODE.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
}

private val STATUS = Regex("""\b(?:HTTP|status(?: code)?)\s*[:=]?\s*(\d{3})\b""", RegexOption.IGNORE_CASE)
private val CODE = Regex("""\bcode\s*[:=]\s*(\d{3})\b""", RegexOption.IGNORE_CASE)
private val HOSTNAME = Regex("""^[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+\.?$""")
