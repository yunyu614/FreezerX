package dev.freezerx.app.license

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-Kotlin RFC 8032 Ed25519 signature verifier.
 *
 * Android's built-in Conscrypt JCA provider does not expose `KeyFactory("Ed25519")` on many
 * Android 12–17 OEM ROMs (Xiaomi HyperOS, ColorOS, OriginOS, etc.). Implementing RFC 8032
 * verification directly with [BigInteger] and standard `SHA-512` guarantees 100% universal
 * compatibility across every Android device with zero third-party dependencies.
 */
internal object Ed25519Verifier {
    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val I = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

    // Base point B
    private val BY = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
    private val BX = recoverX(BY, false)!!
    private val B = Point(BX, BY, BigInteger.ONE, BX.multiply(BY).mod(P))

    private data class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    /**
     * Verifies an RFC 8032 Ed25519 signature.
     * @param spkiOrRawPub Either 32-byte raw public key or 44-byte X.509 SPKI-encoded Ed25519 public key.
     */
    fun verify(spkiOrRawPub: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != 64) return false
        val pub32 = when (spkiOrRawPub.size) {
            32 -> spkiOrRawPub
            44 -> spkiOrRawPub.copyOfRange(12, 44) // Strip standard 12-byte SPKI header (30 2a 30 05 06 03 2b 65 70 03 21 00)
            else -> return false
        }

        val aPoint = decodePoint(pub32) ?: return false
        val rBytes = signature.copyOfRange(0, 32)
        val sBytes = signature.copyOfRange(32, 64)
        val rPoint = decodePoint(rBytes) ?: return false
        val s = decodeLittleEndian(sBytes)
        if (s >= L) return false

        val sha512 = MessageDigest.getInstance("SHA-512")
        sha512.update(rBytes)
        sha512.update(pub32)
        sha512.update(message)
        val k = decodeLittleEndian(sha512.digest()).mod(L)

        val lhs = scalarMul(B, s)
        val rhs = pointAdd(rPoint, scalarMul(aPoint, k))
        return pointsEqual(lhs, rhs)
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val rev = ByteArray(bytes.size)
        for (i in bytes.indices) rev[i] = bytes[bytes.size - 1 - i]
        return BigInteger(1, rev)
    }

    private fun recoverX(y: BigInteger, sign: Boolean): BigInteger? {
        if (y >= P) return null
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val v3 = v.multiply(v).mod(P).multiply(v).mod(P)
        val v7 = v3.multiply(v3).mod(P).multiply(v).mod(P)
        val exp = P.subtract(BigInteger.valueOf(5)).shiftRight(3)
        var x = u.multiply(v3).mod(P).multiply(u.multiply(v7).mod(P).modPow(exp, P)).mod(P)
        val check = v.multiply(x).mod(P).multiply(x).mod(P)
        if (check != u) {
            if (check == P.subtract(u).mod(P)) {
                x = x.multiply(I).mod(P)
            } else {
                return null
            }
        }
        if (x == BigInteger.ZERO && sign) return null
        if (x.testBit(0) != sign) x = P.subtract(x).mod(P)
        return x
    }

    private fun decodePoint(enc: ByteArray): Point? {
        if (enc.size != 32) return null
        val copy = enc.copyOf()
        val sign = (copy[31].toInt() and 0x80) != 0
        copy[31] = (copy[31].toInt() and 0x7F).toByte()
        val y = decodeLittleEndian(copy)
        val x = recoverX(y, sign) ?: return null
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun pointAdd(p: Point, q: Point): Point {
        val a = p.y.subtract(p.x).mod(P).multiply(q.y.subtract(q.x).mod(P)).mod(P)
        val b = p.y.add(p.x).mod(P).multiply(q.y.add(q.x).mod(P)).mod(P)
        val c = BigInteger.valueOf(2).multiply(p.t).mod(P).multiply(q.t).mod(P).multiply(D).mod(P)
        val d = BigInteger.valueOf(2).multiply(p.z).mod(P).multiply(q.z).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return Point(
            e.multiply(f).mod(P),
            g.multiply(h).mod(P),
            f.multiply(g).mod(P),
            e.multiply(h).mod(P),
        )
    }

    private fun scalarMul(point: Point, scalar: BigInteger): Point {
        var res = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
        var addend = point
        var k = scalar
        while (k > BigInteger.ZERO) {
            if (k.testBit(0)) res = pointAdd(res, addend)
            addend = pointAdd(addend, addend)
            k = k.shiftRight(1)
        }
        return res
    }

    private fun pointsEqual(p: Point, q: Point): Boolean {
        val xEq = p.x.multiply(q.z).mod(P) == q.x.multiply(p.z).mod(P)
        val yEq = p.y.multiply(q.z).mod(P) == q.y.multiply(p.z).mod(P)
        return xEq && yEq
    }
}
