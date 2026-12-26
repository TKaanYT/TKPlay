package com.tkplay.mobile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.remote.RemoteClient
import com.tkplay.mobile.remote.RemoteError
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/** Against a real running TKPlay: -Dtkplay.pc=127.0.0.1:PORT -Dtkplay.password=… */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PcTest {
    @Test fun pairsAndControlsRealDesktop() = runBlocking {
        val pc = System.getProperty("tkplay.pc")
        assumeTrue(pc != null)
        Security.addProvider(FakeKeystore())
        Store.init(ApplicationProvider.getApplicationContext())

        val wrong = runCatching { RemoteClient.pair(pc!!, "yanlis-sifre-9") }.exceptionOrNull()
        assertEquals("bad_password", (wrong as RemoteError).code)

        val paired = RemoteClient.pair(pc!!, System.getProperty("tkplay.password")!!)
        assertTrue(paired.name.isNotBlank() && paired.hostId.isNotBlank())
        assertNotNull(Store.now.pc)
        val watching = launch { RemoteClient.watch() }
        withTimeout(10_000) { RemoteClient.connected.first { it } }
        println("bağlı: ${paired.name}, durum: ${RemoteClient.state.value}")
        suspend fun until(what: String, check: (com.tkplay.mobile.remote.PcState) -> Boolean) {
            val ok = withTimeoutOrNull(8_000) { RemoteClient.state.first(check) } != null
            println("${if (ok) "PASS" else "FAIL"} $what: ${RemoteClient.state.value.copy(queue = emptyList())}")
            assertTrue(what, ok)
            assertEquals(null, RemoteClient.error.value)
        }
        until("bilgisayardaki şarkı görünüyor") { it.trackId != null && it.isPlaying && it.queue.size == 3 }
        RemoteClient.command("playIndex", 0.0); until("başa dön") { it.queueIndex == 0 && it.isPlaying }
        RemoteClient.command("next"); until("sonraki") { it.queueIndex == 1 }
        RemoteClient.command("playIndex", 2.0); until("sıradan seç") { it.queueIndex == 2 }
        assertEquals(false to false, RemoteClient.state.value.let { it.shuffle to it.loop })
        RemoteClient.command("shuffle"); delay(1500); until("karışık aç") { it.shuffle == true }
        RemoteClient.command("loop"); delay(1500); until("tekrarla aç") { it.loop == true && it.shuffle == true }
        RemoteClient.command("shuffle"); delay(1500); until("karışık kapat") { it.shuffle == false && it.loop == true }
        RemoteClient.command("loop"); delay(1500); until("tekrarla kapat") { it.loop == false }
        RemoteClient.command("volume", 0.37); delay(1500); until("ses") { kotlin.math.abs(it.volume - 0.37) < 0.01 }
        RemoteClient.command("toggle"); delay(1500); until("duraklat") { !it.isPlaying }
        RemoteClient.command("seek", 3.0); delay(1500); until("ileri sar") { it.position in 2.5..4.0 }
        watching.cancel()
    }
}

/** The JVM has no Android Keystore; a stand-in kept in memory is enough. */
class FakeKeystore : Provider("AndroidKeyStore", 1.0, "test") {
    init {
        put("KeyStore.AndroidKeyStore", Spi::class.java.name)
        put("KeyGenerator.AES", Gen::class.java.name)
    }

    class Gen : KeyGeneratorSpi() {
        override fun engineInit(random: SecureRandom?) = Unit
        override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
        override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
        override fun engineGenerateKey(): SecretKey = KeyGenerator.getInstance("AES", "SunJCE").apply { init(256) }.generateKey().also { key = it }
    }

    class Spi : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key? = key
        override fun engineGetCertificateChain(alias: String?) = null
        override fun engineGetCertificate(alias: String?) = null
        override fun engineGetCreationDate(alias: String?) = Date()
        override fun engineSetKeyEntry(a: String?, k: Key?, p: CharArray?, c: Array<out java.security.cert.Certificate>?) = Unit
        override fun engineSetKeyEntry(a: String?, k: ByteArray?, c: Array<out java.security.cert.Certificate>?) = Unit
        override fun engineSetCertificateEntry(a: String?, c: java.security.cert.Certificate?) = Unit
        override fun engineDeleteEntry(alias: String?) = Unit
        override fun engineAliases() = Collections.emptyEnumeration<String>()
        override fun engineContainsAlias(alias: String?) = key != null
        override fun engineSize() = 0
        override fun engineIsKeyEntry(alias: String?) = true
        override fun engineIsCertificateEntry(alias: String?) = false
        override fun engineGetCertificateAlias(cert: java.security.cert.Certificate?) = null
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    }

    private companion object { @Volatile var key: SecretKey? = null }
}
