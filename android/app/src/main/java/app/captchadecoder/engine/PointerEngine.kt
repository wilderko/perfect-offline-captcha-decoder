package app.captchadecoder.engine

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/** Runs the bundled arm64 pointer_states helper (llama.cpp b12819) as a child process. */
class PointerStatesProcess(
    private val binary: File,
    private val gguf: File,
    private val mmproj: File,
    private val cacheDir: File,
    private val threads: Int = 4,
) {
    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: OutputStreamWriter? = null
    val nEmbd: Int get() = _nEmbd
    private var _nEmbd = 0
    val isAlive: Boolean get() = process?.isAlive == true

    fun start() {
        if (process?.isAlive == true) return
        stop()
        if (!binary.isFile) throw EngineNotReady("pointer_states runtime is missing for this ABI")
        binary.setExecutable(true, false)
        val logFile = File(cacheDir, "pointer_states.log")
        val pb = ProcessBuilder(
            binary.absolutePath,
            gguf.absolutePath,
            mmproj.absolutePath,
            "--threads", threads.toString(),
            "--ctx", "2048",
            "--batch", "1024",
            "--cpu",
        )
        pb.redirectError(logFile)
        pb.redirectInput(ProcessBuilder.Redirect.PIPE)
        val started = System.currentTimeMillis()
        val p = pb.start()
        process = p
        reader = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
        writer = OutputStreamWriter(p.outputStream, Charsets.UTF_8)
        val line = reader!!.readLine() ?: throw IllegalStateException(
            "pointer_states exited during model load: ${logFile.readText().takeLast(400)}"
        )
        val ready = JSONObject(line)
        if (!ready.optBoolean("ready")) throw IllegalStateException("pointer_states not ready: $line")
        _nEmbd = ready.getInt("n_embd")
        Log.d("CaptchaDecoder", "pointer_states ready n_embd=$_nEmbd in ${System.currentTimeMillis() - started} ms")
    }

    fun solve(prompt: String, rgb: File, width: Int, height: Int, out: File): PointerStatesReply {
        start()
        val p = process ?: throw IllegalStateException("pointer_states is not running")
        val req = JSONObject()
            .put("prompt", prompt)
            .put("media", JSONArray().put(
                JSONObject().put("rgb", rgb.absolutePath).put("w", width).put("h", height).put("video", false)
            ))
            .put("out", out.absolutePath)
        writer!!.write(req.toString())
        writer!!.write("\n")
        writer!!.flush()
        val line = reader!!.readLine() ?: throw IllegalStateException(
            "pointer_states exited: ${File(cacheDir, "pointer_states.log").readText().takeLast(400)}"
        )
        val reply = JSONObject(line)
        if (!reply.optBoolean("ok")) throw IllegalStateException("pointer_states: ${reply.optString("error", line)}")
        val nEmbd = reply.getInt("n_embd")
        require(nEmbd == this.nEmbd)
        val chunks = reply.getJSONArray("chunks")
        val ids = ArrayList<Int>()
        for (i in 0 until chunks.length()) {
            val c = chunks.getJSONObject(i)
            if (c.has("text")) {
                val arr = c.getJSONArray("text")
                for (j in 0 until arr.length()) ids.add(arr.getInt(j))
            } else if (c.has("media")) {
                val n = c.getInt("media")
                repeat(n) { ids.add(PointerHeads.IMAGE_PAD) }
            }
        }
        val bytes = out.readBytes()
        if (bytes.size % (nEmbd * 4) != 0) throw IllegalStateException("invalid hidden states size ${bytes.size}")
        val nTokens = bytes.size / (nEmbd * 4)
        if (nTokens != ids.size) throw IllegalStateException("token layout mismatch $nTokens vs ${ids.size}")
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val hidden = FloatArray(nTokens * nEmbd)
        fb.get(hidden)
        return PointerStatesReply(nEmbd, ids.toIntArray(), hidden, nTokens)
    }

    fun stop() {
        try { writer?.close() } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        try { process?.destroy() } catch (_: Throwable) {}
        process = null
        reader = null
        writer = null
        _nEmbd = 0
    }
}

data class PointerStatesReply(val nEmbd: Int, val ids: IntArray, val hidden: FloatArray, val nTokens: Int)

/**
 * CaptchaKraken Midnight V2 4B Q4 pointer model (best public CaptchaKraken model)
 * running fully on-device: llama.cpp prefills the board and returns hidden states,
 * the pointer heads run in Kotlin, no text generation and no LM head matrix needed.
 */
class KrakenPointerEngine(
    private val store: ModelStore,
    private val context: Context,
) {
    private val lock = Any()
    private var heads: PointerHeads? = null
    private var runtime: PointerStatesProcess? = null
    private var prompt: String? = null

    @Synchronized
    fun close() {
        try { runtime?.stop() } catch (_: Throwable) {}
        runtime = null
        heads = null
        prompt = null
    }

    fun solve(bitmap: Bitmap): SolveResult {
        synchronized(lock) {
            val modelId = ModelRegistry.DEFAULT_MODEL_ID
            if (!store.isInstalled(modelId)) throw EngineNotReady("Model is not downloaded yet")
            val spec = ModelRegistry.get(modelId)
            ensureLoaded(modelId)
            val board = BoardPrep.prepareBoard(bitmap)
            val w = board.width
            val h = board.height
            val cols = w / 32
            val rows = h / 32
            if (cols <= 0 || rows <= 0) throw IllegalStateException("Invalid board size ${w}x$h")
            val rgb = ByteArray(w * h * 3)
            val pixels = IntArray(w * h)
            board.getPixels(pixels, 0, w, 0, 0, w, h)
            var o = 0
            for (p in pixels) {
                rgb[o++] = ((p shr 16) and 0xFF).toByte()
                rgb[o++] = ((p shr 8) and 0xFF).toByte()
                rgb[o++] = (p and 0xFF).toByte()
            }
            val stamp = System.nanoTime()
            val rgbFile = File(context.cacheDir, "pointer_$stamp.rgb")
            val outFile = File(context.cacheDir, "pointer_$stamp.f32")
            try {
                rgbFile.writeBytes(rgb)
                val started = System.currentTimeMillis()
                val reply = runtime!!.solve(prompt!!, rgbFile, w, h, outFile)
                Log.d("CaptchaDecoder", "pointer prefilled ${reply.nTokens} tokens in ${System.currentTimeMillis() - started} ms")
                val hds = heads ?: throw IllegalStateException("Heads not loaded")
                if (reply.nEmbd != hds.d) throw IllegalStateException("n_embd mismatch ${reply.nEmbd} != ${hds.d}")
                val pos = PointerHeads.positions(reply.ids)
                if (pos.perMoment != cols * rows) {
                    throw IllegalStateException("token grid ${pos.perMoment} != ${cols * rows}")
                }
                val t1 = System.currentTimeMillis()
                val decision = hds(reply.hidden, reply.nTokens, pos, cols, rows)
                Log.d("CaptchaDecoder", "pointer heads in ${System.currentTimeMillis() - t1} ms action=${decision.actionName()}")
                val answer = decision.toAnswerJson()
                return SolveResult(answer, JSONArray().put(answer), "captchakraken-midnight-v2-pointer", intArrayOf(w, h))
            } finally {
                rgbFile.delete()
                outFile.delete()
            }
        }
    }

    private fun ensureLoaded(modelId: String) {
        if (heads != null && runtime?.isAlive == true) return
        if (heads == null) {
            val started = System.currentTimeMillis()
            val files = Safetensors.load(store.file(modelId, "pointer_heads.safetensors")) { it.startsWith("pointer_heads.") }
            heads = PointerHeads(files)
            Log.d("CaptchaDecoder", "pointer heads loaded d=${heads!!.d} in ${System.currentTimeMillis() - started} ms")
        }
        if (runtime?.isAlive != true) {
            val binary = File(context.applicationInfo.nativeLibraryDir, "libpointer_states.so")
            if (!binary.isFile) {
                // Some installers do not extract native libs; fall back to the APK lib dir.
                throw EngineNotReady("pointer_states runtime missing (${binary.absolutePath})")
            }
            runtime = PointerStatesProcess(
                binary,
                store.file(modelId, "Pointer-4B-Q4_K_M.gguf"),
                store.file(modelId, "mmproj-Pointer-4B-F16.gguf"),
                context.cacheDir,
                threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
            ).also { it.start() }
        }
        if (prompt == null) {
            prompt = store.readAsset("pointer_prompt.txt")
        }
    }

}
