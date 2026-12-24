package tv.vega.tv.data.warp

/** WARP must beat the direct path by at least this factor to be kept. */
const val WARP_SPEED_MARGIN = 1.3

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
