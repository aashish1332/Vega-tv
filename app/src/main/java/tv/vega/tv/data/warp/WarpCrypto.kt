package tv.vega.tv.data.warp

import com.wireguard.crypto.Curve25519
import java.math.BigInteger

/**
 * The cryptography a WireGuard handshake needs, and nothing else.
 *
 * <p>WARP's registered endpoint hostname resolves to a fixed edge address and
 * Cloudflare publishes several equivalent anycast edges. Before raising the
 * VPN the player sends a real WireGuard handshake initiation to each candidate
 * and keeps the ones that authenticate an answer, so an unreachable or
 * UDP-blocked edge is skipped instead of becoming a dead tunnel. Doing that
 * needs BLAKE2s, HMAC/HKDF over BLAKE2s, X25519 and ChaCha20-Poly1305; the
 * Androidx/Java platform has none of them, and the WireGuard AAR (already a
 * dependency) only exposes X25519.
 *
 * <p>This is probe-side only: it never carries user traffic or keys other
 * than the WARP registration's own profile. Session traffic stays inside the
 * WireGuard library.
 */
internal object WarpCrypto {
    private val IV = intArrayOf(
        0x6A09E667, -0x4498517B, 0x3C6EF372, -0x5AB00AC6,
        0x510E527F, -0x64FA9774, 0x1F83D9AB, 0x5BE0CD19,
    )

    private val SIGMA = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
        intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
        intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
        intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
        intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
        intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
        intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
        intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
        intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
        intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
    )

    private val POLY1305_P = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5))
    private val CHACHA_CONSTANTS = intArrayOf(0x61707865, 0x3320646E, 0x79622D32, 0x6B206574)

    /** BLAKE2s with optional key (up to 32 bytes) and digest length 1..32. */
    fun blake2s(data: ByteArray, outLen: Int = 32, key: ByteArray = ByteArray(0)): ByteArray {
        require(outLen in 1..32) { "bad BLAKE2s output length" }
        require(key.size <= 32) { "bad BLAKE2s key length" }
        val h = IV.copyOf()
        h[0] = h[0] xor (0x01010000 xor (key.size shl 8) xor outLen)

        var t = 0L
        fun block(bytes: ByteArray, off: Int, len: Int, last: Boolean) {
            val m = IntArray(16)
            for (i in 0 until 16) {
                val o = off + i * 4
                val b0 = if (o < off + len) bytes[o].toInt() and 0xFF else 0
                val b1 = if (o + 1 < off + len) bytes[o + 1].toInt() and 0xFF else 0
                val b2 = if (o + 2 < off + len) bytes[o + 2].toInt() and 0xFF else 0
                val b3 = if (o + 3 < off + len) bytes[o + 3].toInt() and 0xFF else 0
                m[i] = b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
            }
            t += len
            val v = IntArray(16)
            System.arraycopy(h, 0, v, 0, 8)
            System.arraycopy(IV, 0, v, 8, 8)
            v[12] = v[12] xor t.toInt()
            v[13] = v[13] xor (t ushr 32).toInt()
            if (last) v[14] = v[14] xor -1
            for (r in 0 until 10) {
                val s = SIGMA[r]
                g(v, 0, 4, 8, 12, m[s[0]], m[s[1]])
                g(v, 1, 5, 9, 13, m[s[2]], m[s[3]])
                g(v, 2, 6, 10, 14, m[s[4]], m[s[5]])
                g(v, 3, 7, 11, 15, m[s[6]], m[s[7]])
                g(v, 0, 5, 10, 15, m[s[8]], m[s[9]])
                g(v, 1, 6, 11, 12, m[s[10]], m[s[11]])
                g(v, 2, 7, 8, 13, m[s[12]], m[s[13]])
                g(v, 3, 4, 9, 14, m[s[14]], m[s[15]])
            }
            for (i in 0 until 8) h[i] = h[i] xor v[i] xor v[i + 8]
        }

        if (key.isNotEmpty()) {
            val keyBlock = ByteArray(64)
            System.arraycopy(key, 0, keyBlock, 0, key.size)
            block(keyBlock, 0, 64, last = false)
        }
        var off = 0
        while (data.size - off > 64) {
            block(data, off, 64, last = false)
            off += 64
        }
        block(data, off, data.size - off, last = true)
        val out = ByteArray(outLen)
        for (i in 0 until outLen) out[i] = (h[i ushr 2] ushr (8 * (i and 3))).toByte()
        return out
    }

    private fun g(v: IntArray, a: Int, b: Int, c: Int, d: Int, x: Int, y: Int) {
        var va = v[a] + v[b] + x
        var vd = Integer.rotateRight(v[d] xor va, 16)
        var vc = v[c] + vd
        var vb = Integer.rotateRight(v[b] xor vc, 12)
        va += vb + y
        vd = Integer.rotateRight(vd xor va, 8)
        vc += vd
        vb = Integer.rotateRight(vb xor vc, 7)
        v[a] = va; v[b] = vb; v[c] = vc; v[d] = vd
    }

    fun hmacBlake2s(key: ByteArray, data: ByteArray): ByteArray {
        val k = if (key.size > 64) blake2s(key) else key
        val ipad = ByteArray(64) { i -> (((if (i < k.size) k[i].toInt() else 0) xor 0x36)).toByte() }
        val opad = ByteArray(64) { i -> (((if (i < k.size) k[i].toInt() else 0) xor 0x5c)).toByte() }
        return blake2s(opad + blake2s(ipad + data))
    }

    /** HKDF-style extract/expand exactly as WireGuard/Noise defines KDF1..3. */
    fun kdf(key: ByteArray, input: ByteArray, n: Int): ByteArray {
        require(n in 1..3)
        val temp = hmacBlake2s(key, input)
        val out = ByteArray(32 * n)
        var prev = ByteArray(0)
        for (i in 1..n) {
            prev = hmacBlake2s(temp, prev + byteArrayOf(i.toByte()))
            System.arraycopy(prev, 0, out, (i - 1) * 32, 32)
        }
        return out
    }

    /** X25519 via the constant-time Curve25519 already shipped in the WireGuard AAR. */
    fun x25519(scalar: ByteArray, point: ByteArray): ByteArray {
        require(scalar.size == 32 && point.size == 32)
        val out = ByteArray(32)
        Curve25519.eval(out, 0, scalar, point)
        return out
    }

    fun keyPairFromSeed(seed: ByteArray): Pair<ByteArray, ByteArray> {
        require(seed.size == 32)
        val priv = seed.copyOf()
        // WireGuard clamps generated private keys; mirror that for fixed seeds.
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = ((priv[31].toInt() and 127) or 64).toByte()
        val base = ByteArray(32).also { it[0] = 9 }
        return priv to x25519(priv, base)
    }

    /** RFC 8439 ChaCha20-Poly1305 with WireGuard's 4-zero-byte + LE counter nonce. */
    fun aeadSeal(key: ByteArray, counter: Long, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val nonce = wireGuardNonce(counter)
        val polyKey = chachaBlock(key, 0, nonce).copyOfRange(0, 32)
        val cipher = xorChaCha(key, 1L, nonce, plaintext)
        val tag = poly1305(polyKey, macData(aad, cipher))
        return cipher + tag
    }

    /** Returns the plaintext, or null when the tag does not authenticate. */
    fun aeadOpen(key: ByteArray, counter: Long, cipherAndTag: ByteArray, aad: ByteArray): ByteArray? {
        if (cipherAndTag.size < 16) return null
        val nonce = wireGuardNonce(counter)
        val cipher = cipherAndTag.copyOfRange(0, cipherAndTag.size - 16)
        val tag = cipherAndTag.copyOfRange(cipherAndTag.size - 16, cipherAndTag.size)
        val polyKey = chachaBlock(key, 0, nonce).copyOfRange(0, 32)
        val expected = poly1305(polyKey, macData(aad, cipher))
        if (!constantTimeEquals(expected, tag)) return null
        return xorChaCha(key, 1L, nonce, cipher)
    }

    private fun wireGuardNonce(counter: Long): ByteArray {
        val nonce = ByteArray(12)
        var c = counter
        for (i in 0 until 8) {
            nonce[4 + i] = (c and 0xFF).toByte()
            c = c ushr 8
        }
        return nonce
    }

    private fun xorChaCha(key: ByteArray, firstCounter: Long, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var counter = firstCounter
        var off = 0
        while (off < data.size) {
            val stream = chachaBlock(key, counter, nonce)
            val n = minOf(64, data.size - off)
            for (i in 0 until n) out[off + i] = (data[off + i].toInt() xor stream[i].toInt()).toByte()
            off += n
            counter++
        }
        return out
    }

    private fun chachaBlock(key: ByteArray, counter: Long, nonce: ByteArray): ByteArray {
        val s = IntArray(16)
        System.arraycopy(CHACHA_CONSTANTS, 0, s, 0, 4)
        for (i in 0 until 8) s[4 + i] = leInt(key, i * 4)
        s[12] = counter.toInt()
        s[13] = leInt(nonce, 0)
        s[14] = leInt(nonce, 4)
        s[15] = leInt(nonce, 8)
        val x = s.copyOf()
        repeat(10) {
            quarter(x, 0, 4, 8, 12)
            quarter(x, 1, 5, 9, 13)
            quarter(x, 2, 6, 10, 14)
            quarter(x, 3, 7, 11, 15)
            quarter(x, 0, 5, 10, 15)
            quarter(x, 1, 6, 11, 12)
            quarter(x, 2, 7, 8, 13)
            quarter(x, 3, 4, 9, 14)
        }
        val out = ByteArray(64)
        for (i in 0 until 16) {
            val w = x[i] + s[i]
            out[i * 4] = w.toByte()
            out[i * 4 + 1] = (w ushr 8).toByte()
            out[i * 4 + 2] = (w ushr 16).toByte()
            out[i * 4 + 3] = (w ushr 24).toByte()
        }
        return out
    }

    private fun quarter(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 16)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 12)
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 8)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 7)
    }

    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun macData(aad: ByteArray, cipher: ByteArray): ByteArray {
        val aadPad = (16 - aad.size % 16) % 16
        val cPad = (16 - cipher.size % 16) % 16
        val out = ByteArray(aad.size + aadPad + cipher.size + cPad + 16)
        var off = 0
        System.arraycopy(aad, 0, out, off, aad.size); off += aad.size + aadPad
        System.arraycopy(cipher, 0, out, off, cipher.size); off += cipher.size + cPad
        putLe64(out, off, aad.size.toLong())
        putLe64(out, off + 8, cipher.size.toLong())
        return out
    }

    private fun poly1305(key: ByteArray, data: ByteArray): ByteArray {
        val rBytes = key.copyOfRange(0, 16)
        rBytes[3] = (rBytes[3].toInt() and 15).toByte()
        rBytes[7] = (rBytes[7].toInt() and 15).toByte()
        rBytes[11] = (rBytes[11].toInt() and 15).toByte()
        rBytes[15] = (rBytes[15].toInt() and 15).toByte()
        rBytes[4] = (rBytes[4].toInt() and 252).toByte()
        rBytes[8] = (rBytes[8].toInt() and 252).toByte()
        rBytes[12] = (rBytes[12].toInt() and 252).toByte()
        val r = BigInteger(1, rBytes.reversedArray())
        val s = BigInteger(1, key.copyOfRange(16, 32).reversedArray())
        var acc = BigInteger.ZERO
        var off = 0
        while (off < data.size) {
            val n = minOf(16, data.size - off)
            val block = ByteArray(n + 1)
            System.arraycopy(data, off, block, 0, n)
            block[n] = 1
            acc = acc.add(BigInteger(1, block.reversedArray())).multiply(r).mod(POLY1305_P)
            off += n
        }
        acc = acc.add(s)
        val tag = acc.toByteArray()
        val le = ByteArray(16)
        for (i in 0 until minOf(16, tag.size)) le[i] = tag[tag.size - 1 - i]
        return le
    }

    private fun putLe64(out: ByteArray, off: Int, value: Long) {
        var v = value
        for (i in 0 until 8) {
            out[off + i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}

/** Unused helper kept internal so arrays compare cleanly in tests. */
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

internal fun hexBytes(s: String): ByteArray =
    ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
