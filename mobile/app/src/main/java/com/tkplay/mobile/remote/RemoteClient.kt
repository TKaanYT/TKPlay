package com.tkplay.mobile.remote

import com.tkplay.mobile.data.tx
import android.os.Build
import com.tkplay.mobile.data.PairedPc
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.json
import com.tkplay.mobile.engine.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

@Serializable
data class PcState(
    val trackId: String? = null, val title: String? = null, val artist: String? = null, val thumbnail: String? = null,
    val mediaType: String? = null, val isPlaying: Boolean = false, val position: Double = 0.0, val duration: Double = 0.0,
    val volume: Double = 1.0, val muted: Boolean = false, val queueIndex: Int = -1, val queue: List<PcTrack> = emptyList(),
    /** PCs before 1.8.14 don't send these two (null). */
    val shuffle: Boolean? = null, val loop: Boolean? = null,
)

@Serializable
data class PcTrack(val id: String = "", val title: String = "", val artist: String = "", val duration: Double? = null)

data class FoundPc(val name: String, val address: String)

class RemoteError(val code: String, message: String) : IOException(message)

/** Connects to TKPlay on the PC (protocol version 2). */
object RemoteClient {
    const val PORT = 47821
    private const val MAGIC = "TKPLAY_DISCOVER_V1"
    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var session: Pair<String, SessionKeys>? = null

    val state = MutableStateFlow(PcState())
    val error = MutableStateFlow<String?>(null)
    val connected = MutableStateFlow(false)
    private val coverState = MutableStateFlow<Pair<String, ByteArray>?>(null)
    val cover: StateFlow<Pair<String, ByteArray>?> = coverState

    /** Finds the PCs with TKPlay on the same network. */
    suspend fun discover(): List<FoundPc> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, FoundPc>()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 400
            val targets = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast } + InetAddress.getByName("255.255.255.255")
            val payload = MAGIC.toByteArray()
            val until = System.currentTimeMillis() + 2400
            var round = 0
            while (System.currentTimeMillis() < until) {
                if (round++ % 2 == 0) targets.distinct().forEach { t ->
                    runCatching { socket.send(DatagramPacket(payload, payload.size, t, PORT + 1)) }
                }
                try {
                    val p = DatagramPacket(ByteArray(1024), 1024)
                    socket.receive(p)
                    val o = json.parseToJsonElement(String(p.data, 0, p.length)) as? JsonObject ?: continue
                    if (o.str("app") != "TKPlay") continue
                    val host = "${p.address.hostAddress}:${o.str("port") ?: PORT}"
                    found[host] = FoundPc(o.str("name") ?: tx("PC", "Bilgisayar"), host)
                } catch (_: SocketTimeoutException) {
                } catch (_: IllegalArgumentException) {
                }
            }
        }
        found.values.toList()
    }

    fun normalizeAddress(raw: String): String {
        val a = raw.trim().removePrefix("http://").removeSuffix("/")
        return if (':' in a) a else "$a:$PORT"
    }

    suspend fun pair(address: String, password: String): PairedPc = withContext(Dispatchers.IO) {
        val host = normalizeAddress(address)
        val info = call(Request.Builder().url("http://$host/api/info").build())
        if (info.str("app") != "TKPlay") throw RemoteError("not_tkplay", tx("TKPlay isn't at this address.", "Bu adreste TKPlay yok."))
        val salt = (info["pairing"] as? JsonObject)?.str("salt")
            ?: throw RemoteError("no_password", tx("No connection password is set on the PC.", "Bilgisayarda bağlantı şifresi belirlenmemiş."))
        val deviceId = Store.now.deviceId
        val spake = Spake2(argon2id(password, unb64(salt)))
        val start = post(host, "pair/start", buildJsonObject {
            put("deviceId", deviceId)
            put("deviceName", "${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL}".take(60))
            put("msgA", b64(spake.message))
        })
        val msgB = unb64(start.str("msgB")!!)
        val keys = PairKeys(spake.finish(msgB), deviceId, spake.message, msgB)
        val finish = post(host, "pair/finish", buildJsonObject {
            put("pairingId", start.str("pairingId")); put("confirm", b64(keys.clientConfirm))
        })
        // The PC must prove that it knows the password too; otherwise it may be someone in between.
        if (!java.security.MessageDigest.isEqual(unb64(finish.str("confirm")!!), keys.serverConfirm))
            throw RemoteError("bad_host", tx("Couldn't verify the PC.", "Bilgisayar doğrulanamadı."))
        val box = json.decodeFromJsonElement(SealedBox.serializer(), finish["grant"]!!)
        val grant = json.parseToJsonElement(open(keys.sealKey, "TKPLAY-V2|pair", box).decodeToString()) as JsonObject
        val pc = PairedPc(
            hostId = grant.str("hostId") ?: "", name = grant.str("hostName") ?: tx("PC", "Bilgisayar"),
            address = host, deviceId = deviceId, sealedKey = KeyVault.seal(unb64(grant.str("deviceKey")!!)),
        )
        session = null
        error.value = null
        Store.update { it.copy(pc = pc) }
        pc
    }

    fun forget() {
        session = null
        connected.value = false
        error.value = null
        state.value = PcState()
        coverState.value = null
        Store.update { it.copy(pc = null) }
    }

    private fun rpc(method: String, params: JsonElement = JsonNull): JsonElement {
        val pc = Store.now.pc ?: throw RemoteError("no_pc", tx("The PC isn't connected.", "Bilgisayar bağlı değil."))
        val keys = session?.takeIf { it.first == pc.sealedKey }?.second
            ?: SessionKeys(KeyVault.open(pc.sealedKey), pc.deviceId).also { session = pc.sealedKey to it }
        val id = b64(randomBytes(16))
        val box = keys.sealRequest(buildJsonObject {
            put("ts", System.currentTimeMillis()); put("id", id); put("m", method); put("p", params)
        }.toString().toByteArray())
        val answer = post(pc.address, "rpc", buildJsonObject {
            put("v", 2); put("d", pc.deviceId); put("n", box.n); put("c", box.c)
        })
        val plain = keys.openResponse(SealedBox(answer.str("n")!!, answer.str("c")!!)).decodeToString()
        val o = json.parseToJsonElement(plain) as JsonObject
        if (o.str("rid") != id) throw RemoteError("bad_reply", tx("The answer belongs to another request.", "Yanıt başka bir isteğe ait."))
        if ((o["ok"] as? JsonPrimitive)?.content != "true") throw RemoteError(o.str("error") ?: "failed", tx("The PC didn't accept the command.", "Bilgisayar komutu kabul etmedi."))
        return o["result"] ?: JsonNull
    }

    fun command(action: String, value: Double? = null) {
        // Reacts at the touch: the real state comes with the next request.
        when (action) {
            "toggle" -> state.value = state.value.copy(isPlaying = !state.value.isPlaying)
            "volume" -> state.value = state.value.copy(volume = value ?: 0.0, muted = false)
            "mute" -> state.value = state.value.copy(muted = !state.value.muted)
            "seek" -> state.value = state.value.copy(position = value ?: 0.0)
            "shuffle" -> state.value = state.value.copy(shuffle = state.value.shuffle != true)
            "loop" -> state.value = state.value.copy(loop = state.value.loop != true)
            "playIndex" -> state.value = state.value.let { s ->
                val i = value?.toInt() ?: -1
                val t = s.queue.getOrNull(i)
                if (t == null) s else s.copy(queueIndex = i, trackId = t.id, title = t.title, artist = t.artist, position = 0.0, duration = t.duration ?: s.duration)
            }
        }
        scope.launch {
            runCatching {
                rpc("command", buildJsonObject { put("action", action); if (value != null) put("value", value) })
            }.onFailure(::report)
        }
    }

    /** Follows the state while the remote screen is open. */
    suspend fun watch() = withContext(Dispatchers.IO) {
        var coverFor: String? = null
        while (isActive) {
            runCatching {
                val s = json.decodeFromJsonElement(PcState.serializer(), rpc("state"))
                state.value = s
                connected.value = true
                error.value = null
                if (s.trackId != coverFor) {
                    coverFor = s.trackId
                    coverState.value = null
                    val c = if (s.trackId == null) null else rpc("cover") as? JsonObject
                    c?.str("data")?.let { coverState.value = s.trackId!! to unb64(it) }
                }
            }.onFailure(::report)
            delay(if (connected.value) 900 else 2500)
        }
    }

    private fun report(e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) return
        connected.value = false
        error.value = when {
            e is RemoteError && e.code == "unknown_device" -> tx("The PC doesn't recognize this phone. Remove the connection and pair again.", "Bilgisayar bu telefonu tanımıyor. Bağlantıyı kaldırıp yeniden eşleş.")
            e is RemoteError -> e.message
            e is IOException -> tx("Can't reach the PC. Is TKPlay open, and are you on the same Wi-Fi?", "Bilgisayara ulaşılamıyor. TKPlay açık mı, aynı Wi-Fi ağında mısınız?")
            else -> tx("Couldn't make a secure connection. Pair again.", "Bağlantı güvenli biçimde kurulamadı. Yeniden eşleş.")
        }
    }

    private fun post(host: String, path: String, body: JsonObject): JsonObject = call(
        Request.Builder().url("http://$host/api/v2/$path").post(body.toString().toRequestBody("application/json".toMediaType())).build()
    )

    private fun call(request: Request): JsonObject = http.newCall(request).execute().use { r ->
        val o = runCatching { json.parseToJsonElement(r.body.string()) as JsonObject }.getOrNull()
        if (!r.isSuccessful) throw RemoteError(o?.str("error") ?: "http", o?.str("message") ?: tx("The PC turned the request down (HTTP ${r.code}).", "Bilgisayar isteği geri çevirdi (HTTP ${r.code})."))
        o ?: throw RemoteError("bad_reply", tx("Couldn't read the answer.", "Yanıt okunamadı."))
    }
}
