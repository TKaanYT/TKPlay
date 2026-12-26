package com.tkplay.mobile.remote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the PC's key with a hardware key that can't be taken out of the phone. */
object KeyVault {
    private const val ALIAS = "tkplay-pc"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build()
            )
        }.generateKey()
    }

    fun seal(plain: ByteArray): String = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key())
        b64(iv + doFinal(plain))
    }

    fun open(sealed: String): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        val raw = unb64(sealed)
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        doFinal(raw, 12, raw.size - 12)
    }
}
