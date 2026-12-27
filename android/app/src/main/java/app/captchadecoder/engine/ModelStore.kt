package app.captchadecoder.engine

import android.content.Context
import java.io.File
import java.security.MessageDigest

class ModelStore(context: Context) {
    val dir: File = File(context.filesDir, "models/${ModelRegistry.ANDROID_MODEL_ID}")

    fun file(dest: String): File = File(dir, dest)
    fun modelFile(): File = file("model_fp16.onnx")
    fun charsetFile(): File = file("character_list.txt")
    private fun markerFile(): File = File(dir, ".verified")

    fun isInstalled(): Boolean {
        val spec = ModelRegistry.androidModel
        if (!markerFile().isFile) return false
        for (f in spec.files) {
            val local = file(f.dest)
            if (!local.isFile || local.length() != f.size) return false
        }
        return true
    }

    fun verifyInstalled(): Boolean {
        val spec = ModelRegistry.androidModel
        for (f in spec.files) {
            val local = file(f.dest)
            if (!local.isFile || local.length() != f.size) return false
            if (!sha256(local).equals(f.sha256, ignoreCase = true)) return false
        }
        dir.mkdirs()
        markerFile().writeText(
            spec.files.joinToString("\n") { "${it.dest}=${it.sha256}" },
            Charsets.UTF_8,
        )
        return true
    }

    fun readCharset(): List<String> {
        val lines = charsetFile().readLines(Charsets.UTF_8)
        if (lines.isEmpty()) throw IllegalStateException("Empty captcha charset")
        return lines
    }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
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
