package com.tkplay.mobile.remote

import com.tkplay.mobile.data.tx
import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.ChaChaEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.util.Pack
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

// The exact counterpart of remote_crypto.rs on the PC.

private val rng = SecureRandom()

fun randomBytes(n: Int) = ByteArray(n).also(rng::nextBytes)
fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trim())

internal fun sha256(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").apply { parts.forEach(::update) }.digest()

internal fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, size: Int = 32): ByteArray {
    val out = ByteArray(size)
    HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(ikm, salt, info.toByteArray())) }.generateBytes(out, 0, size)
    return out
}

internal fun hmac(key: ByteArray, data: ByteArray): ByteArray = HMac(SHA256Digest()).run {
    init(KeyParameter(key)); update(data, 0, data.size); ByteArray(32).also { doFinal(it, 0) }
}

internal fun argon2id(password: String, salt: ByteArray): ByteArray {
    val out = ByteArray(32)
    Argon2BytesGenerator().apply {
        init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(19 * 1024).withIterations(2).withParallelism(1).withSalt(salt).build()
        )
    }.generateBytes(password.toByteArray(), out)
    return out
}

/** XChaCha20-Poly1305: the first 16 bytes of the 24-byte nonce are turned into a subkey with HChaCha20. */
internal object XChaCha {
    fun hchacha(key: ByteArray, nonce16: ByteArray): ByteArray {
        val state = IntArray(16)
        intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574).copyInto(state)
        Pack.littleEndianToInt(key, 0, state, 4, 8)
        Pack.littleEndianToInt(nonce16, 0, state, 12, 4)
        val x = IntArray(16)
        ChaChaEngine.chachaCore(20, state, x)
        // chachaCore adds the input at the end; HChaCha20 wants it without that.
        val out = ByteArray(32)
        for (i in 0..3) {
            Pack.intToLittleEndian(x[i] - state[i], out, i * 4)
            Pack.intToLittleEndian(x[12 + i] - state[12 + i], out, 16 + i * 4)
        }
        return out
    }

    fun run(encrypt: Boolean, key: ByteArray, nonce: ByteArray, aad: ByteArray, data: ByteArray): ByteArray {
        require(nonce.size == 24)
        val cipher = ChaCha20Poly1305()
        val sub = KeyParameter(hchacha(key, nonce.copyOf(16)))
        cipher.init(encrypt, AEADParameters(sub, 128, ByteArray(4) + nonce.copyOfRange(16, 24), aad))
        val out = ByteArray(cipher.getOutputSize(data.size))
        val n = cipher.processBytes(data, 0, data.size, out, 0)
        cipher.doFinal(out, n)
        return out
    }
}

@Serializable
data class SealedBox(val n: String, val c: String)

internal fun seal(key: ByteArray, aad: String, plain: ByteArray): SealedBox {
    val nonce = randomBytes(24)
    return SealedBox(b64(nonce), b64(XChaCha.run(true, key, nonce, aad.toByteArray(), plain)))
}

internal fun open(key: ByteArray, aad: String, box: SealedBox): ByteArray =
    XChaCha.run(false, key, unb64(box.n), aad.toByteArray(), unb64(box.c))

/**
 * Ed25519 point operations (used once, only while pairing; not constant-time,
 * so the same random number is never used twice).
 */
internal object Ed {
    private val two = BigInteger.TWO
    val p: BigInteger = two.pow(255) - BigInteger("19")
    val l: BigInteger = two.pow(252) + BigInteger("27742317777372353535851937790883648493")
    private val d = (BigInteger("-121665") * BigInteger("121666").modInverse(p)).mod(p)
    private val sqrtM1 = two.modPow((p - BigInteger.ONE) / BigInteger("4"), p)

    /** Extended coordinates (X:Y:Z:T). */
    class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger) {
        operator fun plus(o: Point): Point {
            val a = ((y - x) * (o.y - o.x)).mod(p)
            val b = ((y + x) * (o.y + o.x)).mod(p)
            val c = (t * two * d * o.t).mod(p)
            val dd = (z * two * o.z).mod(p)
            val e = b - a; val f = dd - c; val g = dd + c; val h = b + a
            return Point((e * f).mod(p), (g * h).mod(p), (f * g).mod(p), (e * h).mod(p))
        }

        operator fun unaryMinus() = Point((-x).mod(p), y, z, (-t).mod(p))

        operator fun times(k: BigInteger): Point {
            var r = zero
            for (i in k.bitLength() - 1 downTo 0) {
                r += r
                if (k.testBit(i)) r += this
            }
            return r
        }

        fun isZero() = x.signum() == 0 && y == z

        fun encode(): ByteArray {
            val zi = z.modInverse(p)
            val ax = (x * zi).mod(p)
            val out = le((y * zi).mod(p))
            if (ax.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }
    }

    val zero = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    val base = decode(le((BigInteger("4") * BigInteger("5").modInverse(p)).mod(p)))

    private fun le(v: BigInteger): ByteArray {
        val be = v.toByteArray()
        return ByteArray(32) { i -> be.getOrElse(be.size - 1 - i) { 0 } }
    }

    fun decode(b: ByteArray): Point {
        require(b.size == 32) { tx("Invalid point", "Geçersiz nokta") }
        val odd = b[31].toInt() and 0x80 != 0
        val be = b.reversedArray().also { it[0] = (it[0].toInt() and 0x7f).toByte() }
        val y = BigInteger(1, be)
        require(y < p) { tx("Invalid point", "Geçersiz nokta") }
        val y2 = y * y
        val x2 = ((y2 - BigInteger.ONE) * (d * y2 + BigInteger.ONE).modInverse(p)).mod(p)
        var x = x2.modPow((p + BigInteger("3")) / BigInteger("8"), p)
        if ((x * x - x2).mod(p).signum() != 0) x = (x * sqrtM1).mod(p)
        require((x * x - x2).mod(p).signum() == 0) { tx("Invalid point", "Geçersiz nokta") }
        if (x.testBit(0) != odd) x = (-x).mod(p)
        return Point(x, y, BigInteger.ONE, (x * y).mod(p))
    }
}

/** SPAKE2 (Ed25519). [client] true: the phone ("A"), false: the PC ("B", only in the test). */
internal class Spake2(private val secret: ByteArray, private val client: Boolean = true) {
    private val pw = BigInteger(1, hkdf(secret, ByteArray(0), "SPAKE2 pw", 48)).mod(Ed.l)
    private val scalar = BigInteger(1, randomBytes(64)).mod(Ed.l)
    private val own = (Ed.base * scalar + (if (client) M else N) * pw).encode()
    val message = byteArrayOf(if (client) A else B) + own

    fun finish(peer: ByteArray): ByteArray {
        require(peer.size == 33 && peer[0] == if (client) B else A) { tx("Invalid pairing message", "Geçersiz eşleşme mesajı") }
        val other = peer.copyOfRange(1, 33)
        val k = (Ed.decode(other) + -((if (client) N else M) * pw)) * scalar
        // A small-order point would make the shared key guessable.
        require(!(k * BigInteger("8")).isZero()) { tx("Invalid pairing message", "Geçersiz eşleşme mesajı") }
        val (x, y) = if (client) own to other else other to own
        return sha256(sha256(secret), sha256(ID_CLIENT), sha256(ID_SERVER), x, y, k.encode())
    }

    private companion object {
        const val A: Byte = 0x41
        const val B: Byte = 0x42
        val ID_CLIENT = "tkplay-mobile".toByteArray()
        val ID_SERVER = "tkplay-desktop".toByteArray()
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val M = Ed.decode(hex("15cfd18e385952982b6a8f8c7854963b58e34388c8e6dae891db756481a02312"))
        val N = Ed.decode(hex("f04f2e7eb734b2a8f8b472eaf9c3c632576ac64aea650b496a8a20ff00e583c3"))
    }
}

/** The keys both sides share after pairing. */
internal class PairKeys(shared: ByteArray, deviceId: String, msgA: ByteArray, msgB: ByteArray) {
    private val transcript = sha256(
        "TKPLAY-PAIR-V2".toByteArray(),
        *listOf(deviceId.toByteArray(), msgA, msgB).flatMap { listOf(Pack.intToBigEndian(it.size), it) }.toTypedArray(),
    )
    val clientConfirm = hmac(hkdf(shared, transcript, "tkplay v2 confirm client"), transcript)
    val serverConfirm = hmac(hkdf(shared, transcript, "tkplay v2 confirm server"), transcript)
    val sealKey = hkdf(shared, transcript, "tkplay v2 pair seal")
}

/** Session keys derived from the device key, separate for each direction. */
internal class SessionKeys(deviceKey: ByteArray, private val deviceId: String) {
    private val c2s = hkdf(deviceKey, deviceId.toByteArray(), "tkplay v2 session c2s")
    private val s2c = hkdf(deviceKey, deviceId.toByteArray(), "tkplay v2 session s2c")
    fun sealRequest(plain: ByteArray) = seal(c2s, "TKPLAY-V2|c2s|$deviceId", plain)
    fun openResponse(box: SealedBox) = open(s2c, "TKPLAY-V2|s2c|$deviceId", box)
}
