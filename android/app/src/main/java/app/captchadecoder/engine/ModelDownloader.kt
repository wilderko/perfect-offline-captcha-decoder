package app.captchadecoder.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit

data class DownloadProgress(
    val status: String = "idle",
    val downloaded: Long = 0L,
    val total: Long = 0L,
    val file: String = "",
    val error: String = "",
    val modelId: String = "",
) {
    val percent: Float get() = if (total > 0) (downloaded * 100.0 / total).toFloat() else 0f
}

object DownloadCenter {
    val state = MutableStateFlow(DownloadProgress())
}

class ModelDownloader(context: Context) {
    private val appContext = context.applicationContext
    private val store = ModelStore(appContext)
    private val dispatcher = Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 32
    }
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .dispatcher(dispatcher)
        .build()

    suspend fun download(modelId: String, onProgress: (DownloadProgress) -> Unit) = withContext(Dispatchers.IO) {
        val spec = ModelRegistry.get(modelId)
        val total = spec.totalBytes
        var done = 0L
        try {
            val dir = store.internalDir(modelId)
            dir.mkdirs()
            for (f in spec.files) {
                val dest = File(dir, f.dest)
                if (dest.isFile && dest.length() == f.size &&
                    ModelStore.sha256(dest).equals(f.sha256, ignoreCase = true)
                ) {
                    done += f.size
                    onProgress(DownloadProgress("downloading", done, total, f.dest, "", modelId))
                    continue
                }
                if (f.size >= 8L * 1024 * 1024) {
                    downloadLarge(f, dir, done, total, modelId, onProgress)
                } else {
                    downloadSmall(f, dir, done, total, modelId, onProgress)
                }
                if (!ModelStore.sha256(dest).equals(f.sha256, ignoreCase = true)) {
                    dest.delete()
                    throw IllegalStateException("SHA-256 mismatch for ${f.dest}")
                }
                done += f.size
                onProgress(DownloadProgress("downloading", done, total, f.dest, "", modelId))
            }
            onProgress(DownloadProgress("verifying", total, total, "", "", modelId))
            if (!store.verifyAndMark(modelId, dir)) throw IllegalStateException("Downloaded model failed verification")
            val ready = DownloadProgress("ready", total, total, "", "", modelId)
            DownloadCenter.state.value = ready
            onProgress(ready)
        } catch (e: Exception) {
            val failed = DownloadProgress("error", done, total, "", e.message ?: "Download failed", modelId)
            DownloadCenter.state.value = failed
            onProgress(failed)
            throw e
        }
    }

    private fun downloadSmall(
        f: ModelFileSpec,
        dir: File,
        done: Long,
        total: Long,
        modelId: String,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        val dest = File(dir, f.dest)
        val tmp = File(dir, f.dest + ".part")
        var have = if (tmp.isFile) tmp.length() else 0L
        if (have > f.size) {
            tmp.delete()
            have = 0L
        }
        val builder = Request.Builder().url(f.url).header("User-Agent", "CaptchaDecoderAndroid/1.1")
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
                    var last = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        have += n
                        val now = System.currentTimeMillis()
                        if (now - last > 300) {
                            last = now
                            onProgress(DownloadProgress("downloading", done + have, total, f.dest, "", modelId))
                        }
                    }
                }
            }
        }
        if (tmp.length() != f.size) {
            tmp.delete()
            throw IllegalStateException("Size mismatch for ${f.dest}")
        }
        dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    private fun downloadLarge(
        f: ModelFileSpec,
        dir: File,
        baseDone: Long,
        total: Long,
        modelId: String,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        val partsDir = File(dir, f.dest + ".parts")
        partsDir.mkdirs()
        val chunk = 16L * 1024 * 1024
        val count = ((f.size + chunk - 1) / chunk).toInt()
        val downloaded = AtomicLong(baseDone)
        val lastReport = AtomicLong(0L)
        val reportLock = Any()

        fun report(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastReport.get() < 350) return
            synchronized(reportLock) {
                if (!force && now - lastReport.get() < 350) return
                lastReport.set(now)
                val p = DownloadProgress("downloading", downloaded.get(), total, f.dest, "", modelId)
                DownloadCenter.state.value = p
                onProgress(p)
            }
        }

        report(true)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until count).map { i ->
                pool.submit {
                    val start = i * chunk
                    val end = minOf(start + chunk - 1, f.size - 1)
                    val want = end - start + 1
                    val part = File(partsDir, "c%05d".format(i))
                    if (part.isFile && part.length() == want) {
                        downloaded.addAndGet(want)
                        report()
                        return@submit
                    }
                    val tmp = File(partsDir, part.name + ".tmp")
                    var lastError: Exception? = null
                    for (attempt in 1..5) {
                        try {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            tmp.delete()
                            val req = Request.Builder()
                                .url(f.url)
                                .header("Range", "bytes=$start-$end")
                                .header("User-Agent", "CaptchaDecoderAndroid/1.1")
                                .build()
                            client.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                                resp.body?.byteStream()?.use { input ->
                                    FileOutputStream(tmp).use { out ->
                                        val buf = ByteArray(256 * 1024)
                                        while (true) {
                                            val n = input.read(buf)
                                            if (n <= 0) break
                                            out.write(buf, 0, n)
                                        }
                                    }
                                }
                            }
                            if (tmp.length() != want) throw IllegalStateException("Short chunk $i")
                            if (!tmp.renameTo(part)) {
                                tmp.copyTo(part, overwrite = true)
                                tmp.delete()
                            }
                            downloaded.addAndGet(want)
                            report()
                            return@submit
                        } catch (e: InterruptedException) {
                            throw e
                        } catch (e: Exception) {
                            lastError = e
                            tmp.delete()
                            try { Thread.sleep(minOf(1500L * attempt, 5000L)) } catch (_: InterruptedException) { throw InterruptedException() }
                        }
                    }
                    throw IllegalStateException("Chunk $i failed: ${lastError?.message}", lastError)
                }
            }
            var failure: Exception? = null
            for (future in futures) {
                try {
                    future.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    failure = (e.cause as? Exception) ?: e
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    failure = InterruptedException()
                    break
                }
            }
            pool.shutdownNow()
            if (failure != null) throw failure
        } finally {
            pool.shutdownNow()
        }
        report(true)
        val tmpDest = File(dir, f.dest + ".assembling")
        val buffer = ByteArray(1024 * 1024)
        FileOutputStream(tmpDest).use { out ->
            for (i in 0 until count) {
                val part = File(partsDir, "c%05d".format(i))
                part.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
        if (tmpDest.length() != f.size) {
            tmpDest.delete()
            throw IllegalStateException("Size mismatch after assembling ${f.dest}")
        }
        val dest = File(dir, f.dest)
        dest.delete()
        if (!tmpDest.renameTo(dest)) {
            tmpDest.copyTo(dest, overwrite = true)
            tmpDest.delete()
        }
        partsDir.deleteRecursively()
    }
}
