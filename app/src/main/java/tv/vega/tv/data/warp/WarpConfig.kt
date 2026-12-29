package tv.vega.tv.data.warp

/**
 * A Cloudflare WARP WireGuard profile.
 *
 * WARP is a normal WireGuard peer: Cloudflare assigns the tunnel address and
 * publishes the edge public key, and the private key never leaves the device.
 * The profile is persisted as the INI text [toIni] produces, which is also the
 * format the tunnel library parses and a format a user could paste in.
 */
data class WarpConfig(
    val privateKey: String,
    val addressV4: String,
    val addressV6: String,
    val peerPublicKey: String,
    val endpoint: String,
    /** Edge candidates registration returned; empty for profiles saved before 1.2.23. */
    val meta: WarpMeta = WarpMeta(),
) {
    /**
     * WireGuard INI for this profile.
     *
     * [includePackage] restricts the tunnel to that app ("split tunnel"): the
     * player brings WARP up for its own traffic only, so the rest of the TV
     * keeps using its normal network while the tunnel is up. Pass an empty
     * string to route every app instead.
     */
    fun toIni(includePackage: String = "tv.vega.tv"): String = buildString {
        appendLine("[Interface]")
        appendLine("PrivateKey = $privateKey")
        val addresses = listOfNotNull(
            addressV4.takeIf { it.isNotBlank() }?.let { "$it/32" },
            addressV6.takeIf { it.isNotBlank() }?.let { "$it/128" },
        )
        if (addresses.isNotEmpty()) appendLine("Address = ${addresses.joinToString(", ")}")
        // Inside the tunnel the system resolver is this address; DoH, when
        // configured, is resolved through it like any other host.
        appendLine("DNS = 1.1.1.1")
        // WireGuard's 1420 default assumes a 1500-byte path. TVs on PPPoE,
        // mobile hotspots or filtered networks can drop the larger packets,
        // which looks like "tunnel up, nothing loads"; 1280 always fits.
        appendLine("MTU = $RECOMMENDED_MTU")
        if (includePackage.isNotBlank()) appendLine("IncludedApplications = $includePackage")
        appendLine("[Peer]")
        appendLine("PublicKey = $peerPublicKey")
        appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
        appendLine("Endpoint = $endpoint")
    }

    companion object {
        const val RECOMMENDED_MTU = 1280
        private val ENDPOINT_LINE = Regex("""(?m)^[ \t]*Endpoint[ \t]*=.*$""")
        private val MTU_LINE = Regex("""(?m)^[ \t]*MTU[ \t]*=.*$""")
        private val INTERFACE_HEADER = Regex("""(?m)^[ \t]*\[Interface][ \t]*$""")

        /**
         * Adds [RECOMMENDED_MTU] to an app-generated profile saved before the
         * MTU line was emitted. Profiles that already set an MTU, or that do
         * not have an [Interface] section, are returned unchanged.
         */
        fun withRecommendedMtu(ini: String): String {
            if (MTU_LINE.containsMatchIn(ini)) return ini
            val header = INTERFACE_HEADER.find(ini) ?: return ini
            val at = header.range.last + 1
            val nl = if (ini.startsWith("\r\n", at)) "\r\n" else "\n"
            return ini.substring(0, at) + nl + "MTU = $RECOMMENDED_MTU" + ini.substring(at)
        }

        /**
         * Returns [ini] with its `Endpoint` line set to [endpoint]. Other
         * lines (keys, addresses, DNS, split-tunnel apps) are untouched. Used
         * only to try an alternate Cloudflare edge for one player session.
         */
        fun withEndpoint(ini: String, endpoint: String): String {
            val clean = endpoint.replace('\r', ' ').replace('\n', ' ').trim()
            val line = "Endpoint = $clean"
            if (ENDPOINT_LINE.containsMatchIn(ini)) {
                return ENDPOINT_LINE.replaceFirst(ini, Regex.escapeReplacement(line))
            }
            val peerHeader = Regex("""(?m)^[ \t]*\[Peer][ \t]*$""").find(ini)
            if (peerHeader != null) {
                val at = peerHeader.range.last + 1
                val nl = if (ini.startsWith("\r\n", at)) "\r\n" else "\n"
                return ini.substring(0, at) + nl + line + ini.substring(at)
            }
            return ini.trimEnd() + "\n" + line + "\n"
        }
    }
}
