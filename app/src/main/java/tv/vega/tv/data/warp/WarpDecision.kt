package tv.vega.tv.data.warp

/** WARP must beat the direct path by at least this factor to be kept. */
const val WARP_SPEED_MARGIN = 1.3

/**
 * A stream slower than this through every resolver (KB/s) would buffer on a
 * TV: 600 KB/s is about 4.8 Mbit/s, the bitrate of a 1080p stream.
 */
const val WARP_SLOW_KBPS = 600.0

/**
 * True only when the stream is slow through ALL DNS resolvers, i.e. no
 * resolver delivered at least [slowKbps].
 *
 * A failed probe is 0.0 / non-finite and counts as slow. When no resolver
 * measured anything the path is not known to be fast, so WARP may be tried.
 */
fun shouldTryWarp(dnsSpeedsKbps: List<Double>, slowKbps: Double = WARP_SLOW_KBPS): Boolean {
    if (!(slowKbps > 0.0)) return false
    val best = dnsSpeedsKbps.filter { it.isFinite() }.maxOrNull() ?: return true
    return best < slowKbps
}

/**
 * Pure path decision for the player's WARP comparison.
 *
 * Both arguments are KB/s measured by the same bounded probe. A failed probe
 * is 0.0; WARP is kept only when it actually delivered data and either the
 * direct probe also failed or WARP is clearly faster than direct.
 */
fun shouldKeepWarp(directKbps: Double, warpKbps: Double): Boolean {
    if (!directKbps.isFinite() || !warpKbps.isFinite()) return false
    if (warpKbps <= 0.0) return false
    if (directKbps <= 0.0) return true
    return warpKbps > directKbps * WARP_SPEED_MARGIN
}

/** What the player badge shows about the WARP tunnel. */
enum class WarpPhase { CHECKING, CONNECTING, CONNECTED, NOT_NEEDED, NOT_CONNECTED }

/**
 * A stall re-runs WARP only after a settled verdict that left no tunnel. An
 * assessment already in flight must finish (restarting it would discard the
 * measurement, consent or probe), and a connected tunnel is never torn down.
 */
fun shouldRetryWarpOnStall(phase: WarpPhase?): Boolean =
    phase == WarpPhase.NOT_NEEDED || phase == WarpPhase.NOT_CONNECTED

/**
 * Visibility of the WARP badge in the player. The badge is part of the player
 * chrome, not a permanent overlay: it appears with the controls and hides with
 * them, and yields to the menu panel, the auto-next card and a server switch
 * (the moments the rest of the chrome is withdrawn). WARP state itself is
 * unaffected; the badge shows its live state again as soon as the chrome is
 * back.
 */
fun shouldShowWarpBadge(
    showUI: Boolean,
    menuOpen: Boolean,
    switching: Boolean,
    autoNext: Boolean,
): Boolean = showUI && !menuOpen && !switching && !autoNext

/**
 * How long playback may wait for the first WARP verdict before starting the
 * direct path. It covers measuring resolvers plus a short tunnel proof, not
 * the VPN consent dialog (the user decides how long that stays up): after
 * this the stream starts direct, and a later CONNECTED verdict re-prepares it
 * through the tunnel.
 */
const val WARP_PLAYBACK_HEAD_START_MS = 12_000L

/**
 * After a verdict, does playback already prepared for [link] need to be
 * re-prepared because the path it started on is not the chosen one?
 *
 * Direct playback started while WARP was still being proved must be rebuilt
 * once WARP is connected. A playback started on WARP must be rebuilt when the
 * tunnel was dropped. Nothing to do when [link] was not prepared yet: the
 * playback effect starts on the final path by itself.
 *
 * [preparedOnStaleTunnel] covers the tunnel instance changing under an
 * already-prepared item: playback prepared through a tunnel that has since
 * been torn down (for example the previous link's, before this link's own
 * assessment stopped it) is dead no matter what the new verdict is, even if
 * the new verdict is also CONNECTED. It only applies when the prepare really
 * used a tunnel; direct playback is identified by [preparedWithWarp] alone.
 */
fun warpNeedsPlaybackReload(
    verdict: WarpPhase,
    preparedForLink: String?,
    preparedWithWarp: Boolean,
    link: String,
    preparedOnStaleTunnel: Boolean = false,
): Boolean {
    if (link.isBlank() || preparedForLink != link) return false
    if (preparedWithWarp && preparedOnStaleTunnel) return true
    return preparedWithWarp != (verdict == WarpPhase.CONNECTED)
}

/**
 * True when the settled verdict says playback for [link] is going through
 * WARP, but the tunnel is no longer up: the system or another VPN took the
 * VPN interface away behind the player's back, so the verdict is stale and
 * the badge must not keep claiming "connected".
 */
fun warpTunnelDropped(
    warpConfigured: Boolean,
    verdictForLink: String?,
    link: String,
    phase: WarpPhase?,
    tunnelUp: Boolean,
): Boolean =
    warpConfigured &&
        link.isNotBlank() &&
        verdictForLink == link &&
        phase == WarpPhase.CONNECTED &&
        !tunnelUp

/**
 * While WARP is configured and the verdict for [link] is still pending, or a
 * verdict's re-prepare has been requested but not completed, a playback error
 * or slow-buffer failover belongs to the path being replaced: it must not
 * abandon the stream WARP is fixing or about to fix. Once the verdict is
 * settled and playback for [link] is prepared at the latest [reloadRev],
 * ordinary failover resumes — including when a connected verdict had to
 * re-prepare direct because the tunnel was already down (nothing is left for
 * WARP to switch to).
 *
 * [preparedAtRev] is the reload revision the last successful prepare for
 * [link] started at, and [reloadRev] the latest one requested. They differ
 * while a requested re-prepare (direct to WARP, or WARP to direct after a
 * dropped tunnel) has not landed yet. A prepare that failed outright leaves
 * the revisions equal, so the error is still shown instead of held forever.
 */
fun shouldHoldFailover(
    warpConfigured: Boolean,
    verdictForLink: String?,
    link: String,
    preparedAtRev: Int,
    reloadRev: Int,
): Boolean {
    if (!warpConfigured) return false
    if (link.isBlank()) return false
    if (verdictForLink != link) return true
    return preparedAtRev != reloadRev
}

/**
 * Persistent WARP indicator state. [detail] is a short human reason or the
 * measured speeds, shown next to the phase label.
 */
data class WarpUiState(val phase: WarpPhase, val detail: String) {
    val label: String
        get() = when (phase) {
            WarpPhase.CHECKING -> "WARP: checking stream…"
            WarpPhase.CONNECTING -> "WARP: connecting…"
            WarpPhase.CONNECTED -> "WARP: connected"
            WarpPhase.NOT_NEEDED -> "WARP: not connected"
            WarpPhase.NOT_CONNECTED -> "WARP: not connected"
        }
}

/** One-line DNS score list such as "current 320 KB/s · system failed". */
fun formatDnsSpeeds(speeds: List<Pair<String, Double>>): String {
    if (speeds.isEmpty()) return "no resolver measured"
    return speeds.joinToString(" · ") { (label, kbps) ->
        if (kbps.isFinite() && kbps > 0.0) "$label ${kbps.toInt()} KB/s" else "$label failed"
    }
}
