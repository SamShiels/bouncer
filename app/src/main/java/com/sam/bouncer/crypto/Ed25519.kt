package com.sam.bouncer.crypto

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Verify-only Ed25519 (RFC 8032) for the community snapshot signature.
 *
 * The JDK has no Ed25519 before Android 12 (API 31) and minSdk is 26, so
 * this is a small pure-Kotlin implementation: [BigInteger] field arithmetic
 * mod p, affine point operations. Verification runs at snapshot sync (a few
 * hundred field ops on a ~KB payload) — never on the call-screening hot
 * path, which stays in-memory.
 *
 * The server signs with Go's crypto/ed25519 (the RFC reference), so this
 * must accept exactly the RFC 8032 wire format: 64-byte signature R ‖ S,
 * 32-byte public keys, all little-endian scalars. Invalid points (off the
 * curve, x=0 with odd sign, s ≥ L) are rejected per RFC 8032 §5.1/§5.6.
 */
object Ed25519 {

    const val PUBLIC_KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    /** The field prime: 2^255 − 19. */
    private val P =
        BigInteger("7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffed", 16)
    /** The group order L. */
    private val L =
        BigInteger("1000000000000000000000000000000014def9dea2f79cd65812631a5cf5d3ed", 16)
    /** d = −121665/121666 mod p (curve constant). */
    private val D =
        BigInteger("52036cee2b6ffe738cc740797779e89800700a4d4141d8ab75eb4dca135978a3", 16)
    /** √−1 = 2^((p−1)/4) mod p (p ≡ 5 mod 8). */
    private val SQRT_M1 = BigInteger.valueOf(2)
        .modPow(P.minus(BigInteger.ONE).shiftRight(2), P)

    private data class Pt(val x: BigInteger, val y: BigInteger, val inf: Boolean = false)

    /** Base point B: y = 4/5 mod p, x recovered with even parity (RFC 8032 §3.2). */
    private val B: Pt by lazy {
        val y = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
        val x = sqrtForEvenX(xSquareOf(y)) ?: error("base point failed to decompress")
        // Twisted Edwards with a = -1: y² = 1 + x² + d·x²·y² (RFC 8032 §3.1).
        val y2 = y.multiply(y).mod(P)
        val x2 = x.multiply(x).mod(P)
        check(y2 == BigInteger.ONE.add(x2).add(D.multiply(x2).multiply(y2).mod(P)).mod(P)) {
            "base point is not on the curve"
        }
        Pt(x, y)
    }

    /**
     * Verify an RFC 8032 Ed25519 signature: 64 bytes R ‖ S (little-endian
     * scalars) over [message], checked against [publicKey] (32-byte LE y
     * encoding, bit 0 = x parity).
     */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) return false
        val A = decompress(publicKey) ?: return false
        val rEnc = signature.copyOfRange(0, 32)
        val R = decompress(rEnc) ?: return false
        val s = le32(signature.copyOfRange(32, 64))
        if (s >= L) return false // non-canonical
        // h = SHA-512(R || A || M) mod L — over the raw encodings.
        val digest = MessageDigest.getInstance("SHA-512").digest(
            publicKey + rEnc + message
        )
        val h = BigInteger(byteArrayOf(0) + digest).mod(L) // zero byte: unsigned
        return eq(smul(s, B), add(R, smul(h, A)))
    }

    /** Decode a 32-byte hex key; throws [IllegalArgumentException] on bad input. */
    fun decodeKey(hex: String): ByteArray = hexToBytes(hex, PUBLIC_KEY_BYTES)

    /** Decode a hex string of exactly [expected] bytes. */
    fun hexToBytes(hex: String, expected: Int): ByteArray {
        val h = hex.trim()
        if (h.length != expected * 2) {
            throw IllegalArgumentException("expected ${expected * 2} hex chars, got ${h.length}")
        }
        val out = ByteArray(expected)
        for (i in 0 until expected) {
            // Character.digit returns -1 for non-hex chars; Char.digitToInt
            // would throw on "a"–"f", breaking every real key.
            val hi = Character.digit(h[2 * i], 16)
            val lo = Character.digit(h[2 * i + 1], 16)
            if (hi < 0 || lo < 0) throw IllegalArgumentException("non-hex character in key")
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    // ---------- internals ----------

    /** 32-byte little-endian → magnitude. */
    private fun le32(bytes: ByteArray): BigInteger {
        // android.jar's public API lacks BigInteger(int signum, byte[] magnitude),
        // so a zero byte is prepended to force a positive big-endian reading.
        val rev = ByteArray(bytes.size + 1)
        for (i in bytes.indices) rev[i + 1] = bytes[bytes.size - 1 - i]
        return BigInteger(rev)
    }

    /** x² from y: (y²−1)/(d·y²+1); null when the denominator vanishes. */
    private fun xSquareOf(y: BigInteger): BigInteger? {
        val y2 = y.multiply(y).mod(P)
        val den = y2.multiply(D).add(BigInteger.ONE).mod(P)
        if (den.signum() == 0) return null
        return y2.subtract(BigInteger.ONE).mod(P)
            .multiply(den.modInverse(P)).mod(P)
    }

    /** Square root for p ≡ 5 (mod 8): x = x2^((p+3)/8), else x·√−1. */
    private fun sqrt(x2: BigInteger): BigInteger? {
        val x0 = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x0.multiply(x0).mod(P) == x2) return x0
        val x1 = x0.multiply(SQRT_M1).mod(P)
        return if (x1.multiply(x1).mod(P) == x2) x1 else null
    }

    private fun sqrtForEvenX(x2: BigInteger?): BigInteger? {
        val x = x2?.let { sqrt(it) } ?: return null
        return if (x.testBit(0)) P.subtract(x) else x
    }

    /**
     * Decode a 32-byte point encoding (LE y; bit 0 of byte 0 = x parity).
     * Null when off the curve, or x=0 with odd sign (RFC 8032 §5.1).
     */
    private fun decompress(enc: ByteArray): Pt? {
        val y = le32(enc)
        if (y >= P) return null
        val sign = enc[0].toInt() and 1
        val x2 = xSquareOf(y) ?: return null
        if (x2.signum() == 0) {
            // x = 0 is a valid point only with even parity.
            return if (sign == 0) Pt(BigInteger.ZERO, y) else null
        }
        val x = sqrt(x2) ?: return null
        return Pt(if (x.testBit(0) != (sign == 1)) P.subtract(x) else x, y)
    }

    private fun inv(v: BigInteger): BigInteger = v.mod(P).modInverse(P)

    private fun add(p: Pt, q: Pt): Pt {
        if (p.inf) return q
        if (q.inf) return p
        if (p.x == q.x) {
            return if (p.y == q.y) dbl(p) else Pt(BigInteger.ZERO, BigInteger.ZERO, true)
        }
        val m = q.y.subtract(p.y).mod(P).multiply(inv(q.x.subtract(p.x))).mod(P)
        val x3 = m.multiply(m).subtract(D).subtract(p.x).subtract(q.x).mod(P)
        val y3 = m.multiply(p.x.subtract(x3)).subtract(p.y).mod(P)
        return Pt(x3, y3)
    }

    private fun dbl(p: Pt): Pt {
        if (p.inf) return p
        if (p.y.signum() == 0) return Pt(BigInteger.ZERO, BigInteger.ZERO, true)
        val x1 = p.x
        val y1 = p.y
        val m = x1.multiply(x1).multiply(BigInteger.valueOf(3))
            .add(D.multiply(x1).multiply(BigInteger.valueOf(2)))
            .add(BigInteger.ONE).mod(P)
            .multiply(inv(BigInteger.valueOf(2).multiply(y1).mod(P)))
            .mod(P)
        val x3 = m.multiply(m).subtract(D).subtract(x1).multiply(BigInteger.valueOf(2)).mod(P)
        val y3 = m.multiply(x1.subtract(x3)).subtract(y1).mod(P)
        return Pt(x3, y3)
    }

    private fun smul(k: BigInteger, p: Pt): Pt {
        var acc = Pt(BigInteger.ZERO, BigInteger.ZERO, true)
        if (k.signum() <= 0) return acc
        for (i in k.bitLength() - 1 downTo 0) {
            acc = dbl(acc)
            if (k.testBit(i)) acc = add(acc, p)
        }
        return acc
    }

    private fun eq(a: Pt, b: Pt): Boolean =
        if (a.inf || b.inf) a.inf && b.inf else a.x == b.x && a.y == b.y
}
