package tv.vega.tv.data.warp

import java.security.SecureRandom

/** Result of building one WireGuard handshake initiation for a probe. */
internal class WarpInitiation(
    val senderIndex: Int,
    val packet: ByteArray,
    val ephemeralPrivate: ByteArray,
    val hash: ByteArray,
    val chainingKey: ByteArray,
)

/**
 * Minimal WireGuard Noise_IKpsk2 handshake for the WARP endpoint preflight.
 *
 * <p>An initiation is 148 bytes and a valid response proves the edge (a) is
 * reachable over the probed UDP address/port, (b) knows the registered peer's
 * private key, and (c) derived the same handshake keys. Cloudflare's WARP edge
 * answers with a 92-byte response, or stays silent when the edge/port is
 * blocked; a cookie reply (type 3) is not counted as a usable handshake.
 */
internal object WarpHandshake {
    private val CONSTRUCTION = "Noise_IKpsk2_25519_ChaChaPoly_BLAKE2s".toByteArray(Charsets.US_ASCII)
    private val IDENTIFIER = "WireGuard v1 zx2c4 Jason@zx2c4.com".toByteArray(Charsets.US_ASCII)
    private val MAC1_PREFIX = "mac1----".toByteArray(Charsets.US_ASCII)
    private val ZERO_PSK = ByteArray(32)

    fun createInitiation(
        privateKey: ByteArray,
        publicKey: ByteArray,
        peerPublicKey: ByteArray,
        senderIndex: Int,
        ephemeralSeed: ByteArray,
        timestampSeconds: Long,
        timestampNanos: Int,
    ): WarpInitiation {
        require(privateKey.size == 32 && publicKey.size == 32 && peerPublicKey.size == 32)
        var chainingKey = WarpCrypto.blake2s(CONSTRUCTION)
        var hash = WarpCrypto.blake2s(chainingKey + IDENTIFIER)
        hash = WarpCrypto.blake2s(hash + peerPublicKey)

        val (ephemeralPrivate, ephemeralPublic) = WarpCrypto.keyPairFromSeed(ephemeralSeed)
        hash = WarpCrypto.blake2s(hash + ephemeralPublic)
        chainingKey = WarpCrypto.kdf(chainingKey, ephemeralPublic, 1)

        var k = WarpCrypto.kdf(chainingKey, WarpCrypto.x25519(ephemeralPrivate, peerPublicKey), 2)
        chainingKey = k.copyOfRange(0, 32)
        var key = k.copyOfRange(32, 64)
        val encryptedStatic = WarpCrypto.aeadSeal(key, 0L, publicKey, hash)
        hash = WarpCrypto.blake2s(hash + encryptedStatic)

        k = WarpCrypto.kdf(chainingKey, WarpCrypto.x25519(privateKey, peerPublicKey), 2)
        chainingKey = k.copyOfRange(0, 32)
        key = k.copyOfRange(32, 64)
        val tai = ByteArray(12)
        putBe64(tai, 0, timestampSeconds + (1L shl 62))
        putBe32(tai, 8, timestampNanos)
        val encryptedTimestamp = WarpCrypto.aeadSeal(key, 0L, tai, hash)
        hash = WarpCrypto.blake2s(hash + encryptedTimestamp)

        val packet = ByteArray(148)
        packet[0] = 1
        putLe32(packet, 4, senderIndex)
        System.arraycopy(ephemeralPublic, 0, packet, 8, 32)
        System.arraycopy(encryptedStatic, 0, packet, 40, 48)
        System.arraycopy(encryptedTimestamp, 0, packet, 88, 28)
        val mac1Key = WarpCrypto.blake2s(MAC1_PREFIX + peerPublicKey)
        val mac1 = WarpCrypto.blake2s(packet.copyOfRange(0, 116), 16, mac1Key)
        System.arraycopy(mac1, 0, packet, 116, 16)
        // mac2 stays all zero until the edge sends a cookie; Cloudflare's
        // consumer edge accepts that for a single probe.
        return WarpInitiation(senderIndex, packet, ephemeralPrivate, hash, chainingKey)
    }

    /**
     * True only when [response] is a handshake response (type 2) for [init]
     * with a valid MAC and an authenticated (empty) payload.
     */
    fun verifyResponse(
        init: WarpInitiation,
        privateKey: ByteArray,
        publicKey: ByteArray,
        peerPublicKey: ByteArray,
        response: ByteArray,
    ): Boolean {
        // Header layout: Type (u32 at 0), Sender (u32 at 4), Receiver (u32 at 8).
        // The receiver echoes the sender index of our initiation. A type-2
        // response is exactly 92 bytes (148 for type 1, 64 for type 3) and its
        // three reserved bytes must be zero.
        if (response.size != 92) return false
        if (le32(response, 0) != 2 || response[1] != 0.toByte() ||
            response[2] != 0.toByte() || response[3] != 0.toByte()
        ) return false
        if (le32(response, 8) != init.senderIndex) return false
        val responseMac1Key = WarpCrypto.blake2s(MAC1_PREFIX + publicKey)
        val expectedMac1 = WarpCrypto.blake2s(response.copyOfRange(0, 60), 16, responseMac1Key)
        if (!constantTimeEquals(expectedMac1, response.copyOfRange(60, 76))) return false

        val remoteEphemeral = response.copyOfRange(12, 44)
        val encryptedEmpty = response.copyOfRange(44, 60)
        var hash = WarpCrypto.blake2s(init.hash + remoteEphemeral)
        var chainingKey = WarpCrypto.kdf(init.chainingKey, remoteEphemeral, 1)
        chainingKey = WarpCrypto.kdf(chainingKey, WarpCrypto.x25519(init.ephemeralPrivate, remoteEphemeral), 1)
        chainingKey = WarpCrypto.kdf(chainingKey, WarpCrypto.x25519(privateKey, remoteEphemeral), 1)
        val keys = WarpCrypto.kdf(chainingKey, ZERO_PSK, 3)
        val tau = keys.copyOfRange(32, 64)
        val key = keys.copyOfRange(64, 96)
        hash = WarpCrypto.blake2s(hash + tau)
        val plain = WarpCrypto.aeadOpen(key, 0L, encryptedEmpty, hash) ?: return false
        return plain.isEmpty()
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    private fun putLe32(out: ByteArray, off: Int, value: Int) {
        out[off] = value.toByte()
        out[off + 1] = (value ushr 8).toByte()
        out[off + 2] = (value ushr 16).toByte()
        out[off + 3] = (value ushr 24).toByte()
    }

    private fun putBe64(out: ByteArray, off: Int, value: Long) {
        var v = value
        for (i in 7 downTo 0) {
            out[off + i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
    }

    private fun putBe32(out: ByteArray, off: Int, value: Int) {
        out[off] = (value ushr 24).toByte()
        out[off + 1] = (value ushr 16).toByte()
        out[off + 2] = (value ushr 8).toByte()
        out[off + 3] = value.toByte()
    }

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
}
