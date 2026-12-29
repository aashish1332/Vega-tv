package tv.vega.tv.data.warp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class WarpCryptoTest {
    @Test fun blake2sMatchesRfcVectors() {
        assertEquals(
            "508c5e8c327c14e2e1a72ba34eeb452f37458b209ed63a294d999b4c86675982",
            WarpCrypto.blake2s("abc".toByteArray()).hex(),
        )
        assertEquals(
            "da5b50d8f2073c6d2bc49dc3f556bde3",
            WarpCrypto.blake2s("abc".toByteArray(), 16, ByteArray(32) { 'k'.code.toByte() }).hex(),
        )
    }

    @Test fun x25519MatchesRfc7748() {
        val scalar = hexBytes("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4")
        val u = hexBytes("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
        assertEquals(
            "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552",
            WarpCrypto.x25519(scalar, u).hex(),
        )
    }

    @Test fun chacha20Poly1305MatchesWireGuardNonceFormat() {
        val key = ByteArray(32) { it.toByte() }
        val sealed = WarpCrypto.aeadSeal(key, 0L, "hello wireguard".toByteArray(), "aad".toByteArray())
        assertEquals("70dd2e5dc2c6d1b861043b14ce312adfb8faca3ba4ff8f4c86a752018a28f3", sealed.hex())
        assertEquals("hello wireguard", String(WarpCrypto.aeadOpen(key, 0L, sealed, "aad".toByteArray())!!))
        assertNull(WarpCrypto.aeadOpen(key, 1L, sealed, "aad".toByteArray()))
        assertNull(WarpCrypto.aeadOpen(key, 0L, sealed, "bad".toByteArray()))
    }

    @Test fun emptyPlaintextTagMatchesReference() {
        val key = ByteArray(32) { it.toByte() }
        val sealed = WarpCrypto.aeadSeal(key, 0L, ByteArray(0), "aad".toByteArray())
        assertEquals("1c0dba18c5fc585d0681e81d1d52d734", sealed.hex())
        assertTrue(WarpCrypto.aeadOpen(key, 0L, sealed, "aad".toByteArray())!!.isEmpty())
    }

    @Test fun chacha20Poly1305MultiBlockCounterMatchesReference() {
        // 35-byte plaintext exercises a second ChaCha20 block; WireGuard's
        // nonce is 4 zero bytes followed by a little-endian 64-bit counter.
        val key = ByteArray(32) { (it + 1).toByte() }
        val plain = "wireguard-multiblock-vector-0123456".toByteArray()
        val aad = "seventeen-byte-aad".toByteArray()
        assertEquals(35, plain.size)
        assertEquals(18, aad.size)
        val expected =
            "21f2d6630ee469b2c2b02f4daec002b453fecd47072144bbad8cb331ffdfc07dd3c08272f193b6fab1a275dcd5b992283ff0ad"
        assertEquals(expected, WarpCrypto.aeadSeal(key, 5L, plain, aad).hex())
        assertEquals(String(plain), String(WarpCrypto.aeadOpen(key, 5L, hexBytes(expected), aad)!!))
    }

    @Test fun wireGuardInitiationAndResponseMatchReferenceVector() {
        val cKeys = WarpCrypto.keyPairFromSeed(ByteArray(32) { it.toByte() })
        val sPub = WarpCrypto.keyPairFromSeed(ByteArray(32) { (it + 32).toByte() }).second
        val eSeed = ByteArray(32) { (it + 64).toByte() }
        val init = WarpHandshake.createInitiation(
            privateKey = cKeys.first,
            publicKey = cKeys.second,
            peerPublicKey = sPub,
            senderIndex = 0x11223344,
            ephemeralSeed = eSeed,
            timestampSeconds = 1_700_000_000L,
            timestampNanos = 123_456_789,
        )
        assertEquals(
            "010000004433221179a631eede1bf9c98f12032cdeadd0e7a079398fc786b88cc846ec89af85a51af0225eb421886af8f54fb31289d49dcd82b0f6f3279d40d7cff913fece0c64ad226eef3320755b393b72f16842c8d7ee78a74e937e3f2a8888af21d4107acafc883eb2b80e9607c1077fb89fca8507dee6a6e818c6a8f3a6cd70f56400000000000000000000000000000000",
            init.packet.hex(),
        )
        assertEquals("client_pub", "j0DFrbaPJWJK5bIU6nZ6bslNgp09e14a0bpvPiE4KF8=", b64(cKeys.second))
        // Reference response built with the WireGuard message layout
        // Type(4)=2, Sender(4), Receiver(4)=our sender index, then Noise
        // fields and MACs. The preceding initiation vector already covers the
        // BLAKE2s IV fix; this response covers the real header offsets.
        val response = hexBytes(
            "020000008877665544332211675dd574ed7789310b3d2e7681f3790b466c773b1521fecf36577958371ea52fcb2f9477544c6f9e54a652fb4942912be9e3041634150c891baae26b188673b900000000000000000000000000000000",
        )
        assertTrue(
            WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, sPub, response),
        )
        // Wrong receiver index, flipped ciphertext byte, and a cookie (type 3)
        // must all be rejected.
        val wrongIndex = response.copyOf().also { it[8] = (it[8] + 1).toByte() }
        assertFalse(WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, sPub, wrongIndex))
        val tampered = response.copyOf().also { it[50] = (it[50].toInt() xor 1).toByte() }
        assertFalse(WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, sPub, tampered))
        val cookie = response.copyOf().also { it[0] = 3 }
        assertFalse(WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, sPub, cookie))
        assertFalse(WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, sPub, response.copyOf(91)))
        // Flipping the Sender field must not matter to the responder; only
        // Receiver identifies our initiation. Flipping the first MAC must fail.
        val wrongMac = response.copyOf().also { it[60] = (it[60].toInt() xor 1).toByte() }
        assertFalse(WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, sPub, wrongMac))
    }

    @Test fun wireGuardHandshakeInteroperatesWithLiveCloudflareEdge() {
        // Captured on 2026-12-29 against Cloudflare's consumer WARP edge at
        // 188.114.97.1:2408. The client public key below was registered with
        // /v0a5641/reg, the initiation (including the TAI64N timestamp) was
        // accepted, and the edge returned this 92-byte response. It pins the
        // whole initiator construction (BLAKE2s, KDF, X25519,
        // ChaCha20-Poly1305, MAC1) and the response verification against a
        // real Cloudflare peer, not just a local simulation.
        val cKeys = WarpCrypto.keyPairFromSeed(ByteArray(32) { 0x44 })
        val serverPub = Base64.getDecoder()
            .decode("bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=")
        assertEquals(
            "/y7kVgHsG2cxDHeQQEWFrmlzMe7hwfjPJBlzHB//Pms=",
            b64(cKeys.second),
        )
        val init = WarpHandshake.createInitiation(
            privateKey = cKeys.first,
            publicKey = cKeys.second,
            peerPublicKey = serverPub,
            senderIndex = 0x1A2B3C4D,
            ephemeralSeed = ByteArray(32) { 0x24 },
            timestampSeconds = 1_798_500_000L,
            timestampNanos = 123_456_789,
        )
        assertEquals(
            "010000004d3c2b1a04bcd2e0d00f2cce5fe8f1c6c2fbec5c07fa56e3aa5c88a5689975d8" +
                "8b3fce05b206098034716ba48ca5076adeabe114e63e81b939edbec8cce31684b6b57c2cd0" +
                "95ce455a937a885345e083816ab6215088c6735fb4ad0a4af4178fc16db0e0270809af09" +
                "0c41edcc62b4b207801d797809ee94e90ad2a518d523b700000000000000000000000000000000",
            init.packet.hex(),
        )
        val liveResponse = hexBytes(
            "02000000006f8b004d3c2b1aa0619ac43368071f52f24c89cc0478618c7fb4afa7564851" +
                "2bfcab5e84332333c3fd66446fbc4641580347aabfaf34adca17d67b1541eea3a1a72c10" +
                "9a84370300000000000000000000000000000000",
        )
        assertEquals(92, liveResponse.size)
        assertTrue(
            WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, serverPub, liveResponse),
        )
        // Same real response with a different client identity must not verify.
        val otherKeys = WarpCrypto.keyPairFromSeed(ByteArray(32) { 0x45 })
        assertFalse(
            WarpHandshake.verifyResponse(init, otherKeys.first, otherKeys.second, serverPub, liveResponse),
        )
        // A response with trailing bytes beyond the 92-byte message is not a
        // valid WireGuard response either (type-2 messages are exact).
        assertFalse(
            WarpHandshake.verifyResponse(
                init, cKeys.first, cKeys.second, serverPub, liveResponse + ByteArray(4),
            ),
        )
        // Reserved bytes after the first are zero in protocol messages.
        val badReserved = liveResponse.copyOf().also { it[1] = 1 }
        assertFalse(
            WarpHandshake.verifyResponse(init, cKeys.first, cKeys.second, serverPub, badReserved),
        )
    }

    @Test fun handshakeKeysAreReadFromThePersistedIni() {
        val cKeys = WarpCrypto.keyPairFromSeed(ByteArray(32) { it.toByte() })
        val sPub = WarpCrypto.keyPairFromSeed(ByteArray(32) { (it + 32).toByte() }).second
        val ini = WarpConfig(
            privateKey = b64(cKeys.first),
            addressV4 = "172.16.0.2",
            addressV6 = "2606:4700:110::1",
            peerPublicKey = b64(sPub),
            endpoint = "engage.cloudflareclient.com:2408",
        ).toIni()
        val parsed = WarpSession.handshakeKeys(ini)
        assertNotNull(parsed)
        assertEquals(b64(cKeys.second), b64(parsed!!.publicKey))
        assertEquals(b64(cKeys.first), b64(parsed.privateKey))
        assertEquals(b64(sPub), b64(parsed.peerPublicKey))
        assertEquals(WarpEndpoint("engage.cloudflareclient.com", 2408), WarpSession.persistedEndpoint(ini))
        assertNull(WarpSession.handshakeKeys("not a config"))
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
}
