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
        if (includePackage.isNotBlank()) appendLine("IncludedApplications = $includePackage")
        appendLine("[Peer]")
        appendLine("PublicKey = $peerPublicKey")
        appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
        appendLine("Endpoint = $endpoint")
    }
}
