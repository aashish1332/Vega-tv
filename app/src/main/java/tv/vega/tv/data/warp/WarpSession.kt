package tv.vega.tv.data.warp

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.StringReader
import java.util.concurrent.Executors

/**
 * Owns the WARP tunnel the player turns on and off.
 *
 * <p>The tunnel lives in this process (the WireGuard library runs its own
 * VpnService), so closing the player - or killing the app - takes it down with
 * it; [stop] is still called explicitly on every player exit.
 *
 * <p>Methods that touch the backend are blocking network/system work and must
 * be called off the main thread.
 */
object WarpSession {
    private const val TAG = "VegaWarp"
    // Tunnel names are limited to 15 chars of [a-zA-Z0-9_=+.-].
    private const val TUNNEL_NAME = "vega-warp"

    private class PlayerTunnel : Tunnel {
        override fun getName(): String = TUNNEL_NAME
        override fun onStateChange(newState: Tunnel.State) {
            // The backend reports a revoked tunnel (another VPN took over, the
            // service was stopped) through this callback, so mirror it instead
            // of leaving isUp stuck at true after the tunnel is gone.
            WarpSession.isUp = newState == Tunnel.State.UP
            Log.i(TAG, "tunnel state $newState")
        }
    }

    private var backend: GoBackend? = null
    private val tunnel = PlayerTunnel()
    // Single daemon thread for teardown requested from the main thread (a
    // composable's onDispose): a blocking backend stop must never stall UI.
    private val stopper = Executors.newSingleThreadExecutor { work ->
        Thread(work, "vega-warp-stop").apply { isDaemon = true }
    }

    @Volatile
    var isUp: Boolean = false
        private set

    /** The consent dialog to show, or null when this app may establish VPN. */
    fun consentIntent(context: Context): Intent? = VpnService.prepare(context)

    /**
     * Brings WARP up with the persisted WireGuard [ini]. Throws when the
     * system refuses the VPN (no consent, another VPN active, bad config).
     */
    @Synchronized
    fun start(context: Context, ini: String) {
        if (isUp) return
        val go = backend ?: GoBackend(context.applicationContext).also { backend = it }
        val config = Config.parse(BufferedReader(StringReader(ini)))
        go.setState(tunnel, Tunnel.State.UP, config)
        isUp = true
        Log.i(TAG, "WARP up (backend=${go.javaClass.simpleName})")
    }

    /** Tears the tunnel down; safe to call when it is already down. */
    @Synchronized
    fun stop() {
        if (!isUp) return
        runCatching { backend?.setState(tunnel, Tunnel.State.DOWN, null) }
            .onFailure { Log.w(TAG, "WARP stop failed", it) }
        isUp = false
        Log.i(TAG, "WARP down")
    }

    /**
     * Off-main teardown for composable disposal. Serialised with [start] and
     * [stop] by the monitor, so a start already in flight always finishes
     * before the tunnel is dropped rather than racing it.
     */
    fun stopAsync() {
        runCatching { stopper.execute { stop() } }
            .onFailure { Log.w(TAG, "WARP stopAsync failed", it) }
    }
}
