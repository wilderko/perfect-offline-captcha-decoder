package app.captchadecoder.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class DownloadProgress(
    val status: String = "idle",
    val downloaded: Long = 0L,
    val total: Long = 0L,
    val file: String = "",
    val error: String = "",
) {
    val percent: Float get() = if (total > 0) (downloaded * 100.0 / total).toFloat() else 0f
}

object DownloadCenter {
    val state = MutableStateFlow(DownloadProgress())
}

class ModelDownloader(private val store: ModelStore) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun download(onProgress: (DownloadProgress) -> Unit) = withContext(Dispatchers.IO) {
        val spec = ModelRegistry.androidModel
        val total = spec.totalBytes
        var done = 0L
        try {
            store.dir.mkdirs()
            for (f in spec.files) {
                val dest = store.file(f.dest)
                if (dest.isFile && dest.length() == f.size &&
                    ModelStore.sha256(dest).equals(f.sha256, ignoreCase = true)
                ) {
                    done += f.size
                    onProgress(DownloadProgress("downloading", done, total, f.dest))
                    continue
                }
                val tmp = File(store.dir, f.dest + ".part")
                var have = if (tmp.isFile) tmp.length() else 0L
                if (have > f.size) {
                    tmp.delete()
                    have = 0L
                }
                val builder = Request.Builder().url(f.url).header("User-Agent", "CaptchaDecoderAndroid/1.0")
                if (have > 0) builder.header("Range", "bytes=$have-")
                client.newCall(builder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} for ${f.dest}")
                    if (have > 0 && resp.code != 206) {
                        tmp.delete()
                        have = 0L
                    }
                    resp.body?.byteStream()?.use { input ->
                        FileOutputStream(tmp, have > 0).use { out ->
                            val buf = ByteArray(256 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                have += n
                                onProgress(DownloadProgress("downloading", done + have, total, f.dest))
                            }
                        }
                    }
                }
                if (tmp.length() != f.size) {
                    tmp.delete()
                    throw IllegalStateException("Size mismatch for ${f.dest}")
                }
                if (!ModelStore.sha256(tmp).equals(f.sha256, ignoreCase = true)) {
                    tmp.delete()
                    throw IllegalStateException("SHA-256 mismatch for ${f.dest}")
                }
                dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                done += f.size
                onProgress(DownloadProgress("downloading", done, total, f.dest))
            }
            onProgress(DownloadProgress("verifying", total, total, ""))
            if (!store.verifyInstalled()) throw IllegalStateException("Downloaded model failed verification")
            val ready = DownloadProgress("ready", total, total, "")
            DownloadCenter.state.value = ready
            onProgress(ready)
        } catch (e: Exception) {
            val failed = DownloadProgress("error", done, total, "", e.message ?: "Download failed")
            DownloadCenter.state.value = failed
            onProgress(failed)
            throw e
        }
    }
}
