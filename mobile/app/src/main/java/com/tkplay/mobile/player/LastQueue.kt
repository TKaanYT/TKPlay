package com.tkplay.mobile.player

import android.content.Context
import android.util.AtomicFile
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.json
import kotlinx.serialization.Serializable
import java.io.File

/** Where a closed player stopped: when the app opens again the same song continues from the same second. */
@Serializable
data class LastQueue(val tracks: List<Track>, val index: Int, val positionMs: Long, val shuffle: Boolean = false, val repeat: Int = 0) {
    companion object {
        private fun file(c: Context) = AtomicFile(File(c.filesDir, "sira.json"))

        fun exists(c: Context) = file(c).baseFile.exists()

        fun load(c: Context): LastQueue? =
            runCatching { json.decodeFromString(serializer(), file(c).readFully().decodeToString()) }.getOrNull()?.takeIf { it.tracks.isNotEmpty() }

        @Synchronized
        fun save(c: Context, q: LastQueue?) {
            val f = file(c)
            if (q == null || q.tracks.isEmpty()) return f.delete()
            runCatching {
                val out = f.startWrite()
                try { out.write(json.encodeToString(serializer(), q).encodeToByteArray()); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
            }
        }
    }
}
