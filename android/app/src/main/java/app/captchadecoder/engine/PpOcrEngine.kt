package app.captchadecoder.engine

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.exp

data class DecodeResult(val text: String, val confidence: Double)

object CaptchaPreprocess {
    const val WIDTH = ModelRegistry.INPUT_WIDTH
    const val HEIGHT = ModelRegistry.INPUT_HEIGHT
    private const val PIXELS = WIDTH * HEIGHT

    /**
     * ARGB pixels of a 320x48 image -> CHW float32, BGR channel order,
     * normalised to [-1, 1] as required by CaptchaOCR PP-OCRv6 Medium.
     */
    fun preprocessPixels(pixels: IntArray, width: Int = WIDTH, height: Int = HEIGHT): FloatArray {
        require(width == WIDTH && height == HEIGHT) { "Expected ${WIDTH}x$HEIGHT pixels" }
        require(pixels.size >= PIXELS) { "Expected $PIXELS pixels" }
        val out = FloatArray(3 * PIXELS)
        for (i in 0 until PIXELS) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = (b.toFloat() - 127.5f) / 127.5f
            out[PIXELS + i] = (g.toFloat() - 127.5f) / 127.5f
            out[2 * PIXELS + i] = (r.toFloat() - 127.5f) / 127.5f
        }
        return out
    }
}

object CtcDecoder {
    /** Greedy CTC decode over [timeSteps, classes] logits. Index 0 is blank. */
    fun decode(logits: FloatArray, timeSteps: Int, classes: Int, charset: List<String>): DecodeResult {
        require(timeSteps > 0 && classes > 0) { "Invalid logits shape" }
        require(logits.size >= timeSteps * classes) { "Logits buffer too small" }
        val sb = StringBuilder()
        var prev = -1
        var confSum = 0.0
        var confCount = 0
        for (t in 0 until timeSteps) {
            val offset = t * classes
            var best = 0
            var bestVal = Float.NEGATIVE_INFINITY
            for (c in 0 until classes) {
                val v = logits[offset + c]
                if (v > bestVal) {
                    bestVal = v
                    best = c
                }
            }
            if (best != 0 && best != prev && best < charset.size) {
                sb.append(charset[best])
                var sum = 0.0
                for (c in 0 until classes) {
                    val v = logits[offset + c] - bestVal
                    if (v > -20f) sum += exp(v.toDouble())
                }
                if (sum > 0.0) {
                    confSum += 1.0 / sum
                    confCount++
                }
            }
            prev = best
        }
        return DecodeResult(sb.toString(), if (confCount > 0) confSum / confCount else 0.0)
    }
}

class PpOcrEngine(private val store: ModelStore) {
    private val lock = Any()
    @Volatile private var env: OrtEnvironment? = null
    @Volatile private var session: OrtSession? = null
    @Volatile private var inputName: String = ""

    fun load() {
        if (session != null) return
        synchronized(lock) {
            if (session != null) return
            if (!store.isInstalled(ModelRegistry.TEXT_MODEL_ID)) {
                throw IllegalStateException("Model is not downloaded yet")
            }
            val environment = OrtEnvironment.getEnvironment()
            try { environment.setTelemetry(false) } catch (_: Throwable) {}
            val options = OrtSession.SessionOptions()
            options.setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            val modelFile = store.file(ModelRegistry.TEXT_MODEL_ID, "model_fp16.onnx")
            val s = environment.createSession(modelFile.absolutePath, options)
            env = environment
            session = s
            inputName = s.inputNames.first()
            store.readCharset(ModelRegistry.TEXT_MODEL_ID)
        }
    }

    fun recognize(bitmap: Bitmap, charset: List<String> = store.readCharset(ModelRegistry.TEXT_MODEL_ID)): DecodeResult {
        load()
        synchronized(lock) {
            val activeSession = session ?: throw IllegalStateException("Engine not loaded")
            val environment = env ?: throw IllegalStateException("Engine not loaded")
            val scaled = if (bitmap.width == ModelRegistry.INPUT_WIDTH && bitmap.height == ModelRegistry.INPUT_HEIGHT) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, ModelRegistry.INPUT_WIDTH, ModelRegistry.INPUT_HEIGHT, true)
            }
            val pixels = IntArray(ModelRegistry.INPUT_WIDTH * ModelRegistry.INPUT_HEIGHT)
            scaled.getPixels(pixels, 0, ModelRegistry.INPUT_WIDTH, 0, 0, ModelRegistry.INPUT_WIDTH, ModelRegistry.INPUT_HEIGHT)
            val data = CaptchaPreprocess.preprocessPixels(pixels)
            val shape = longArrayOf(1, 3, ModelRegistry.INPUT_HEIGHT.toLong(), ModelRegistry.INPUT_WIDTH.toLong())
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape).use { input ->
                activeSession.run(mapOf(inputName to input)).use { output ->
                    val tensor = output.get(0) as OnnxTensor
                    val buffer = tensor.floatBuffer
                    val logits = FloatArray(buffer.remaining())
                    buffer.get(logits)
                    val classes = charset.size
                    val steps = logits.size / classes
                    return CtcDecoder.decode(logits, steps, classes, charset)
                }
            }
        }
    }

    fun close() {
        synchronized(lock) {
            try { session?.close() } catch (_: Throwable) {}
            session = null
            env = null
        }
    }
}
