package app.captchadecoder.engine

import android.content.Context
import android.util.Log
import java.io.File
import java.security.MessageDigest

class ModelStore(context: Context) {
    private val appContext = context.applicationContext

    fun internalDir(modelId: String): File = File(appContext.filesDir, "models/$modelId")

    private fun externalDir(modelId: String): File? =
        appContext.getExternalFilesDir(null)?.let { File(it, "models/$modelId") }

    fun dirs(modelId: String): List<File> = listOfNotNull(internalDir(modelId), externalDir(modelId))

    private fun markerFile(dir: File): File = File(dir, ".verified")

    private fun markerContent(modelId: String): String =
        ModelRegistry.get(modelId).files.joinToString("\n") { "${it.dest}=${it.sha256}" }

    private fun markerMatches(dir: File, modelId: String): Boolean =
        try {
            markerFile(dir).isFile && markerFile(dir).readText(Charsets.UTF_8).trim() == markerContent(modelId).trim()
        } catch (_: Exception) {
            false
        }

    private fun filesPresent(dir: File, modelId: String): Boolean {
        val spec = ModelRegistry.get(modelId)
        return spec.files.all { f ->
            val local = File(dir, f.dest)
            local.isFile && local.length() == f.size
        }
    }

    fun isInstalled(modelId: String): Boolean {
        val result = dirs(modelId).any { filesPresent(it, modelId) && markerMatches(it, modelId) }
        if (!result) {
            for (d in dirs(modelId)) {
                Log.d("CaptchaDecoder", "check $modelId dir=${d.absolutePath} exists=${d.exists()} present=${filesPresent(d, modelId)} marker=${markerMatches(d, modelId)}")
            }
        }
        return result
    }

    fun activeDir(modelId: String): File =
        dirs(modelId).firstOrNull { filesPresent(it, modelId) && markerMatches(it, modelId) }
            ?: dirs(modelId).firstOrNull { filesPresent(it, modelId) }
            ?: internalDir(modelId)

    fun file(modelId: String, dest: String): File = File(activeDir(modelId), dest)

    /** Verify every pinned SHA-256 in [dir] and write the marker file. */
    fun verifyAndMark(modelId: String, dir: File = internalDir(modelId)): Boolean {
        val spec = ModelRegistry.get(modelId)
        for (f in spec.files) {
            val local = File(dir, f.dest)
            if (!local.isFile || local.length() != f.size) return false
            if (!sha256(local).equals(f.sha256, ignoreCase = true)) return false
        }
        dir.mkdirs()
        markerFile(dir).writeText(markerContent(modelId), Charsets.UTF_8)
        return true
    }

    fun readAsset(name: String): String =
        appContext.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    fun readCharset(modelId: String = ModelRegistry.TEXT_MODEL_ID): List<String> {
        val lines = file(modelId, "character_list.txt").readLines(Charsets.UTF_8)
        if (lines.isEmpty()) throw IllegalStateException("Empty captcha charset")
        return lines
    }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1024 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
