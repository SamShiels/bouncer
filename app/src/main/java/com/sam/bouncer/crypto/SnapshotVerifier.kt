package com.sam.bouncer.crypto

import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECFieldFp
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.EllipticCurve

/**
 * Verify-only ECDSA (SHA-256, P-256) for the community snapshot signature.
 *
 * The server signs with Go's crypto/ecdsa (ASN.1 DER over SHA-256 of the
 * exact served bytes), and Android's JCA has "SHA256withECDSA" on P-256 from
 * API 21 (minSdk is 26), so both sides use platform stdlib — no third-party
 * crypto, no hand-rolled field math.
 *
 * The public key is the SEC1 uncompressed point 04 ‖ x ‖ y as hex (130 hex
 * chars), pinned at compile time in [com.sam.bouncer.data.sources.SnapshotSource].
 * Verification runs at snapshot sync (a few hundred curve ops on a ~KB
 * payload) — never on the call-screening hot path, which stays in-memory.
 *
 * The P-256 domain parameters are hardcoded rather than fetched from ECGen:
 * the Android compile stubs omit ECGen and the ECPublic interface entirely,
 * and the parameters are fixed for the curve (RFC 5480 §5.2.2). The Android
 * spec classes are the Java-11-style EllipticCurve-based ones on every API
 * level from 26 up, so no version branching is needed.
 * SnapshotVerifierTest asserts the constants match the platform's own
 * secp256r1 parameters.
 *
 * [verify] is total: it never throws. Any malformed input (bad key, bad
 * signature encoding, off-curve point) or a failed equation yields false,
 * which the caller surfaces as a visible sync error — never silent trust.
 */
object SnapshotVerifier {

    /** SEC1 uncompressed point: 0x04 prefix ‖ x ‖ y. */
    const val PUBLIC_KEY_BYTES = 65

    /** P-256 (secp256r1) curve constants, RFC 5480 §5.2.2. */
    private const val P256_P = "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"
    private const val P256_A = "ffffffff00000001000000000000000000000000fffffffffffffffffffffffc"
    private const val P256_B = "5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b"
    private const val P256_GX = "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"
    private const val P256_GY = "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"
    private const val P256_N = "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"

    /**
     * P-256 domain parameters. Internal so the unit tests can assert they
     * equal the platform's secp256r1 parameters.
     */
    internal val p256Params: ECParameterSpec = ECParameterSpec(
        EllipticCurve(
            ECFieldFp(BigInteger(1, hexToBytes(P256_P, 32))),
            BigInteger(1, hexToBytes(P256_A, 32)),
            BigInteger(1, hexToBytes(P256_B, 32)),
        ),
        ECPoint(BigInteger(1, hexToBytes(P256_GX, 32)), BigInteger(1, hexToBytes(P256_GY, 32))),
        BigInteger(1, hexToBytes(P256_N, 32)),
        1,
    )

    fun verify(publicKeyHex: String, message: ByteArray, signature: ByteArray): Boolean {
        return try {
            val point = hexToBytes(publicKeyHex, PUBLIC_KEY_BYTES)
            if (point[0] != 0x04.toByte()) return false
            val pub = KeyFactory.getInstance("EC").generatePublic(
                ECPublicKeySpec(
                    ECPoint(
                        BigInteger(1, point.copyOfRange(1, 33)),
                        BigInteger(1, point.copyOfRange(33, 65)),
                    ),
                    p256Params,
                )
            )
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(pub)
            verifier.update(message)
            verifier.verify(signature)
        } catch (e: Exception) {
            false
        }
    }

    /** Decode a fixed-length hex string; throws [IllegalArgumentException] on bad input. */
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
}
