package tv.vega.tv.data.warp

import com.wireguard.config.Config
import com.wireguard.config.InetEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import java.util.Base64

class WarpConfigTest {
    private val clientKeys = WarpCrypto.keyPairFromSeed(ByteArray(32) { 0x11 })
    private val serverKeys = WarpCrypto.keyPairFromSeed(ByteArray(32) { 0x22 })
    private val config = WarpConfig(
        privateKey = b64(clientKeys.first),
        addressV4 = "172.16.0.2",
        addressV6 = "2606:4700:110::1",
        peerPublicKey = b64(serverKeys.second),
        endpoint = "engage.cloudflareclient.com:2408",
    )

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun parse(ini: String): Config =
        Config.parse(BufferedReader(StringReader(ini)))

    @Test fun generatedIniCarriesSafeMtuAndSplitTunnel() {
        val ini = config.toIni()
        assertTrue(ini.contains("MTU = 1280"))
        assertTrue(ini.contains("DNS = 1.1.1.1"))
        assertTrue(ini.contains("IncludedApplications = tv.vega.tv"))
        assertTrue(ini.contains("Endpoint = engage.cloudflareclient.com:2408"))
        assertEquals(ini, WarpConfig.withRecommendedMtu(ini))
        assertEquals(1, Regex("""(?m)^MTU""").findAll(ini).count())
    }

    @Test fun generatedProfileIsAcceptedByWireGuardWithAllFields() {
        val parsed = parse(config.toIni())
        val iface = parsed.`interface`
        assertEquals(1280, iface.mtu.get())
        assertEquals(setOf("tv.vega.tv"), iface.includedApplications)
        assertEquals(1, iface.dnsServers.size)
        assertEquals("1.1.1.1", iface.dnsServers.first().hostAddress)
        assertEquals(b64(clientKeys.second), iface.keyPair.publicKey.toBase64())
        val peer = parsed.peers.single()
        assertEquals(b64(serverKeys.second), peer.publicKey.toBase64())
        // 0.0.0.0/0 and ::/0: one IPv4 and one IPv6 default route, both /0.
        val routes = peer.allowedIps.toList()
        assertEquals(2, routes.size)
        assertTrue(routes.any { it.address.address.size == 4 && it.mask == 0 })
        assertTrue(routes.any { it.address.address.size == 16 && it.mask == 0 })
        assertEquals("engage.cloudflareclient.com", peer.endpoint.get().host)
        assertEquals(2408, peer.endpoint.get().port)
        // The preflight reads the same keys the tunnel will use, so its
        // handshake is made with the registered identity.
        val keys = WarpSession.handshakeKeys(config.toIni())
        assertTrue(keys != null)
        org.junit.Assert.assertArrayEquals(clientKeys.first, keys!!.privateKey)
        org.junit.Assert.assertArrayEquals(clientKeys.second, keys.publicKey)
        org.junit.Assert.assertArrayEquals(serverKeys.second, keys.peerPublicKey)
        // A malformed profile is reported as unreadable (null), never a crash.
        assertTrue(WarpSession.handshakeKeys("not a wireguard profile") == null)
        assertTrue(WarpSession.persistedEndpoint("not a wireguard profile") == null)
    }

    @Test fun ipv6EndpointOverrideParsesAsWireGuardInetEndpoint() {
        // The override is written as "[2606:...]:2408"; the WireGuard config
        // parser must accept it and expose a bare IPv6 host with the port.
        val v6 = "2606:4700:d0::a29f:c001"
        val ini = WarpConfig.withEndpoint(config.toIni(), "[$v6]:2408")
        val parsed = parse(ini)
        val endpoint = parsed.peers.single().endpoint.get()
        // WireGuard's InetEndpoint exposes IPv6 hosts in brackets and parses
        // the bracketed form without attempting DNS resolution.
        assertEquals("[$v6]", endpoint.host)
        assertEquals(2408, endpoint.port)
        // A numeric IPv6 literal resolves immediately (no DNS lookup needed);
        // WireGuard returns a fresh copy with the expanded IPv6 text.
        assertTrue(endpoint.resolved.isPresent)
        assertEquals(2408, endpoint.resolved.get().port)
        assertEquals(endpoint, InetEndpoint.parse("[$v6]:2408"))
        // WarpSession strips the brackets so the persisted endpoint compares
        // equal to registration's bare-host candidates and labels cleanly.
        assertEquals(WarpEndpoint(v6, 2408), WarpSession.persistedEndpoint(ini))
        assertEquals(B6_LABEL, WarpSession.persistedEndpoint(ini)!!.label())
        // An IPv4 override behaves the same way.
        val v4 = parse(WarpConfig.withEndpoint(config.toIni(), "188.114.97.1:500"))
            .peers.single().endpoint.get()
        assertEquals("188.114.97.1", v4.host)
        assertEquals(500, v4.port)
        assertEquals(WarpEndpoint("188.114.97.1", 500), WarpSession.persistedEndpoint(WarpConfig.withEndpoint(config.toIni(), "188.114.97.1:500")))
        assertEquals(1280, parse(ini).`interface`.mtu.get())
    }

    private companion object {
        const val B6_LABEL = "[2606:4700:d0::a29f:c001]:2408"
    }

    @Test fun oldProfileGetsMtuOnceUnderInterface() {
        val old = """
            [Interface]
            PrivateKey = aaa
            Address = 172.16.0.2/32
            DNS = 1.1.1.1

            [Peer]
            PublicKey = bbb
            Endpoint = engage.cloudflareclient.com:2408
        """.trimIndent()
        val upgraded = WarpConfig.withRecommendedMtu(old)
        val lines = upgraded.lines()
        val mtuAt = lines.indexOf("MTU = 1280")
        assertTrue(mtuAt > lines.indexOf("[Interface]"))
        assertTrue(mtuAt < lines.indexOf("[Peer]"))
        assertTrue(upgraded.contains("DNS = 1.1.1.1"))
        // Idempotent.
        assertEquals(upgraded, WarpConfig.withRecommendedMtu(upgraded))
    }

    @Test fun customMtuAndUnknownProfileAreLeftAlone() {
        val custom = "[Interface]\nPrivateKey = aaa\nMTU = 1400\n[Peer]\nPublicKey = bbb\n"
        assertEquals(custom, WarpConfig.withRecommendedMtu(custom))
        val noInterface = "[Peer]\nPublicKey = bbb\n"
        assertEquals(noInterface, WarpConfig.withRecommendedMtu(noInterface))
    }

    @Test fun endpointOverrideComposesWithMtuUpgrade() {
        val old = "[Interface]\nPrivateKey = aaa\n[Peer]\nPublicKey = bbb\nEndpoint = engage.cloudflareclient.com:2408\n"
        val prepared = WarpConfig.withEndpoint(WarpConfig.withRecommendedMtu(old), "188.114.98.1:2408")
        assertTrue(prepared.contains("MTU = 1280"))
        assertTrue(prepared.contains("Endpoint = 188.114.98.1:2408"))
        assertFalse(prepared.contains("engage.cloudflareclient.com"))
    }

    @Test fun crlfProfilesKeepTheirLineEndingsOnMtuAndEndpointUpgrade() {
        val crlf = "[Interface]\r\nPrivateKey = aaa\r\n[Peer]\r\nPublicKey = bbb\r\nEndpoint = engage.cloudflareclient.com:2408\r\n"
        val upgraded = WarpConfig.withEndpoint(WarpConfig.withRecommendedMtu(crlf), "162.159.192.4:2408")
        assertEquals(
            "[Interface]\r\nMTU = 1280\r\nPrivateKey = aaa\r\n[Peer]\r\nPublicKey = bbb\r\nEndpoint = 162.159.192.4:2408\r\n",
            upgraded,
        )
        // No lone LF was introduced anywhere.
        assertEquals(0, Regex("(?<!\\r)\\n").findAll(upgraded).count())
        assertEquals(6, Regex("\\r\\n").findAll(upgraded).count())
    }
}
