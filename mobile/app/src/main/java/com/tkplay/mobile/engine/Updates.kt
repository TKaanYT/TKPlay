package com.tkplay.mobile.engine

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import com.tkplay.mobile.BuildConfig
import com.tkplay.mobile.Screen
import com.tkplay.mobile.data.Lang
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.json
import com.tkplay.mobile.data.tx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Request
import java.io.File
import java.io.IOException

/** `latest.json` of a release. [android]: the release has phone files too. */
@Serializable
data class Latest(val version: String, val notes: Map<String, String> = emptyMap(), val android: Boolean = false)

/** A newer TKPlay. [file]: downloaded and checked; can be installed. */
data class Update(val latest: Latest, val progress: Int = 0, val file: File? = null) {
    val version get() = latest.version
    val notes get() = latest.notes[if (Lang.turkish) "tr" else "en"].orEmpty()
}

/** Finds new versions on the project's GitHub page and installs them when the user agrees. Android itself refuses a file that isn't signed with TKPlay's key. */
object Updates {
    private const val EVERY_MS = 6 * 3600_000L
    /** Tests use their own server. */
    internal var releases = "https://github.com/TKaanYT/TKPlay/releases"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val turn = Mutex()
    private lateinit var app: Context
    private var checkedAt = 0L

    val found = MutableStateFlow<Update?>(null)
    /** The version "Later" was pressed for; Settings still offers it. */
    val later = MutableStateFlow("")

    fun init(context: Context) {
        app = context.applicationContext
        // Only while the app is open, and on its own only over Wi-Fi: an APK is about 60 MB.
        scope.launch {
            Screen.on.collect { on ->
                val due = checkedAt == 0L || SystemClock.elapsedRealtime() - checkedAt > EVERY_MS
                if (on && due && Store.now.settings.autoUpdate && Downloads.onWifi()) runCatching { check() }
            }
        }
    }

    internal fun isNewer(version: String, current: String): Boolean {
        fun numbers(v: String): List<Int>? = v.split('.').map { it.toIntOrNull() ?: return null }.takeIf { it.size == 3 }
        val a = numbers(version) ?: return false
        val b = numbers(current) ?: return false
        return a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: false
    }

    private fun fileName(version: String) = when {
        "arm64-v8a" in Build.SUPPORTED_ABIS -> "TKPlay_${version}_android.apk"
        "armeabi-v7a" in Build.SUPPORTED_ABIS -> "TKPlay_${version}_android_32bit.apk"
        else -> null
    }

    private fun get(url: String) = http.newCall(Request.Builder().url(url).header("User-Agent", "TKPlay/${BuildConfig.VERSION_NAME}").build()).execute()

    /** Finds and downloads a newer version; null when this is the newest one. */
    suspend fun check(): Update? = withContext(Dispatchers.IO) {
        turn.withLock {
            val folder = File(app.cacheDir, "update")
            try {
                val latest = get("$releases/latest/download/latest.json").use {
                    if (it.code == 404) null else { if (!it.isSuccessful) throw IOException(); json.decodeFromString<Latest>(it.body.string()) }
                }
                val name = latest?.takeIf { it.android && isNewer(it.version, BuildConfig.VERSION_NAME) }?.let { fileName(it.version) }
                if (latest == null || name == null) {
                    folder.deleteRecursively()
                    found.value = null
                } else if (found.value?.run { version == latest.version && file?.exists() == true } != true) {
                    found.value = Update(latest)
                    val file = File(folder, name)
                    if (!isTKPlay(file)) {
                        folder.deleteRecursively(); folder.mkdirs()
                        val part = File(folder, "update.part")
                        get("$releases/download/v${latest.version}/$name").use { r ->
                            if (!r.isSuccessful) throw IOException()
                            val total = r.body.contentLength()
                            r.body.byteStream().use { input ->
                                part.outputStream().use { out ->
                                    val buffer = ByteArray(1 shl 16)
                                    var done = 0L
                                    while (true) {
                                        ensureActive()
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        out.write(buffer, 0, n)
                                        done += n
                                        if (total > 0) found.value = Update(latest, (done * 100 / total).toInt())
                                    }
                                }
                            }
                        }
                        if (!part.renameTo(file) || !isTKPlay(file)) throw IOException()
                    }
                    found.value = Update(latest, 100, file)
                }
                checkedAt = SystemClock.elapsedRealtime()
                found.value
            } catch (e: Exception) {
                found.value = null
                if (e is IOException || e is IllegalArgumentException) throw IllegalStateException(tx("Couldn't get the update. Check your internet connection.", "Güncelleme alınamadı. İnternet bağlantını kontrol et."))
                throw e
            }
        }
    }

    /** A whole APK of this app, newer than the installed one. */
    internal var isTKPlay: (File) -> Boolean = { f ->
        val info = if (f.exists()) app.packageManager.getPackageArchiveInfo(f.path, 0) else null
        info != null && info.packageName == app.packageName && PackageInfoCompat.getLongVersionCode(info) > BuildConfig.VERSION_CODE
    }

    /** Hands the file to Android, which asks for confirmation when it needs to. */
    fun install() {
        val file = found.value?.file ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            Downloads.messages.tryEmit(tx("Allow TKPlay to install updates, then come back and tap Update again", "TKPlay'in güncelleme kurmasına izin ver, sonra dönüp yeniden Güncelle'ye dokun"))
            runCatching { app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        scope.launch {
            runCatching {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(app.packageName)
                    setSize(file.length())
                    if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                installer.openSession(installer.createSession(params)).use { session ->
                    session.openWrite("TKPlay", 0, file.length()).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    // Android fills in the result, so the intent must be changeable.
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(PendingIntent.getBroadcast(app, 0, Intent(app, UpdateResult::class.java), flags).intentSender)
                }
            }.onFailure { failed() }
        }
    }

    internal fun failed() { Downloads.messages.tryEmit(tx("Couldn't install the update", "Güncelleme kurulamadı")) }
}

/** Android's answer to the installation. */
class UpdateResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                ?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> Updates.failed()
        }
    }
}
