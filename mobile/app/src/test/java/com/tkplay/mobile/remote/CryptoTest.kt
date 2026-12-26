package com.tkplay.mobile.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class CryptoTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun ed25519KnownPoints() {
        assertEquals("5866666666666666666666666666666666666666666666666666666666666666", Ed.base.encode().joinToString("") { "%02x".format(it) })
        assertTrue((Ed.base * Ed.l).isZero())
        // RFC 8032 test 1: secret scalar → public key
        val h = java.security.MessageDigest.getInstance("SHA-512")
            .digest(hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte()
        h[31] = ((h[31].toInt() and 127) or 64).toByte()
        assertArrayEquals(
            hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"),
            (Ed.base * BigInteger(1, h.reversedArray())).encode(),
        )
    }

    @Test fun hchachaDraftVector() = assertArrayEquals(
        hex("82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc"),
        XChaCha.hchacha(
            hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"),
            hex("000000090000004a0000000031415927"),
        ),
    )

    @Test fun pairingRoundTripAndWrongPassword() {
        fun pair(pcPw: ByteArray, phonePw: ByteArray): Pair<PairKeys, PairKeys> {
            val phone = Spake2(phonePw); val pc = Spake2(pcPw, client = false)
            fun keys(shared: ByteArray) = PairKeys(shared, "dev", phone.message, pc.message)
            return keys(phone.finish(pc.message)) to keys(pc.finish(phone.message))
        }
        val salt = ByteArray(16) { it.toByte() }
        val good = argon2id("dogru-sifre-1", salt)
        val (a, b) = pair(good, good)
        assertArrayEquals(a.clientConfirm, b.clientConfirm)
        assertArrayEquals(a.serverConfirm, b.serverConfirm)
        assertArrayEquals("selam".toByteArray(), open(b.sealKey, "x", seal(a.sealKey, "x", "selam".toByteArray())))
        val (c, d) = pair(good, argon2id("yanlis-sifre", salt))
        assertFalse(c.clientConfirm.contentEquals(d.clientConfirm))
    }

    @Test fun tamperedBoxIsRejected() {
        val key = ByteArray(32) { 7 }
        val box = seal(key, "aad", "veri".toByteArray())
        assertThrows(Exception::class.java) { open(key, "baska", box) }
        val bad = unb64(box.c).also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(Exception::class.java) { open(key, "aad", box.copy(c = b64(bad))) }
    }
}
