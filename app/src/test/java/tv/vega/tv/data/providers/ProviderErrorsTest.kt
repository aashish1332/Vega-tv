package tv.vega.tv.data.providers

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Detail used to fall through to the generic "Could not load this title. Try
 * again." for every message without a known keyword - including the
 * no-provider state, a raw hostname from OkHttp, and pre-invoke failures.
 */
class ProviderErrorsTest {
    private val generic = "Could not load this title. Try again."

    @Test
    fun noProviderIsNotReportedAsGeneric() {
        val msg = providerErrorText(IllegalStateException("No provider"), generic)
        assertEquals("No provider is active. Open Providers, activate one, then retry.", msg)
    }

    @Test
    fun bareHostnameWithUnknownHostCauseReadsAsSiteUnreachable() {
        val e = UnknownHostException("4khdhub.lol")
        assertEquals(
            "The provider's site could not be reached. Check the connection, then retry.",
            providerErrorText(e, generic),
        )
    }

    @Test
    fun nativeFetchPrefixWithBareHostnameIsMapped() {
        val e = IllegalStateException("Native fetch failed: 4khdhub.lol")
        assertEquals(
            "The provider's site could not be reached. Check the connection, then retry.",
            providerErrorText(e, generic),
        )
    }

    @Test
    fun dnsStallIsCalledOut() {
        // Shape produced by the 1.2.21 DoH bootstrap probe: a 3 s connect
        // timeout surfaces as UnknownHostException with only the hostname.
        val timeout = SocketTimeoutException("Connect timed out")
        val e = UnknownHostException("4khdhub.lol").apply { initCause(timeout) }
        assertTrue(providerErrorText(e, generic).contains("looked up in time"))
    }

    @Test
    fun socketTimeoutReadsAsTooSlow() {
        val e = IllegalStateException("read failed", SocketTimeoutException("Read timed out"))
        assertEquals(
            "The provider took too long to answer. Try again in a moment.",
            providerErrorText(e, generic),
        )
    }

    @Test
    fun preInvokeSourceAndModuleFailuresAreExplained() {
        val source = providerErrorText(IllegalStateException("Unknown source Zenda-Cross"), generic)
        assertTrue(source.startsWith("This provider's source"))
        val module = providerErrorText(
            IllegalStateException("meta.js belongs to 4khdhub v2.23, expected 4khdhub v2.22. Retry shortly."),
            generic,
        )
        assertTrue(module.startsWith("The provider's files could not be updated"))
        // Empty/oversized module bodies from a pre-invoke re-download used to
        // fall through to the generic Detail message too.
        assertTrue(
            providerErrorText(IllegalStateException("meta module is empty"), generic)
                .startsWith("The provider's code could not be loaded"),
        )
        assertTrue(
            providerErrorText(IllegalStateException("meta module exceeds 2MB"), generic)
                .startsWith("The provider's code could not be loaded"),
        )
    }

    @Test
    fun nativeFetchFailureWithMessageIsMapped() {
        val e = IllegalStateException("getMeta failed: Native fetch failed: request timed out")
        assertTrue(providerErrorText(e, generic).contains("took too long"))
        val eof = IllegalStateException("getMeta failed: Native fetch failed: unexpected end of stream")
        assertEquals(
            "The provider's site could not be reached. Check the connection, then retry.",
            providerErrorText(eof, generic),
        )
    }

    @Test
    fun timeoutCancellationIsRecognisedAsTimeoutNotCancellation() {
        val tce = runBlocking {
            runCatching { withTimeout(100L) { delay(10_000L) } }
        }.exceptionOrNull()!!
        assertTrue(tce is kotlinx.coroutines.TimeoutCancellationException)
        assertTrue(isTimeoutFailure(tce))
        assertTrue(isTimeoutFailure(IllegalStateException("wrapper", tce)))
        assertTrue(isTimeoutFailure(SocketTimeoutException("Read timed out")))
        assertTrue(
            isTimeoutFailure(
                UnknownHostException("4khdhub.lol").apply { initCause(SocketTimeoutException("connect")) },
            ),
        )
        assertEquals(
            "The provider took too long to answer. Try again in a moment.",
            providerErrorText(tce, generic),
        )
    }

    @Test
    fun networkChainIsNotMistakenForTimeoutCancellation() {
        // Connect failures are plain IOExceptions; only actual timeouts are.
        assertFalse(isTimeoutFailure(ConnectException("Connection refused")))
    }

    @Test
    fun unknownFailureStillUsesCallerFallback() {
        assertEquals(generic, providerErrorText(IllegalStateException("something odd"), generic))
    }
}
