package app.captchadecoder.engine

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln

class EngineNotReady(message: String) : Exception(message)

data class SolveResult(
    val answer: JSONObject,
    val actions: JSONArray,
    val engine: String,
    val size: IntArray,
)

interface AndroidCaptchaEngine {
    fun solve(bitmap: Bitmap, textMode: Boolean): SolveResult
    fun close()
}

/** Board preparation shared by the pointer runtime. */
object BoardPrep {
    private const val MAX_PIXELS = 720 * 720
    private const val SIZE_FACTOR = 64

    /** The board prepared on the same 64 px lattice the CaptchaKraken model was trained on. */
    fun prepareBoard(bitmap: Bitmap): Bitmap {
        val w0 = bitmap.width
        val h0 = bitmap.height
        if (w0 <= 0 || h0 <= 0) return bitmap
        val aspect = h0.toDouble() / w0.toDouble()
        var bestH = SIZE_FACTOR
        var bestW = SIZE_FACTOR
        var bestArea = 0
        var bestErr = Double.MAX_VALUE
        var foundClose = false
        var h = SIZE_FACTOR
        while (h <= 4096 && h * SIZE_FACTOR <= MAX_PIXELS) {
            var w = SIZE_FACTOR
            while (w <= 4096 && h * w <= MAX_PIXELS) {
                val err = abs(ln((h.toDouble() / w.toDouble()) / aspect))
                val area = h * w
                if (err <= 0.1) {
                    if (!foundClose || area > bestArea || (area == bestArea && err < bestErr)) {
                        foundClose = true
                        bestH = h
                        bestW = w
                        bestArea = area
                        bestErr = err
                    }
                } else if (!foundClose && (err < bestErr || (err == bestErr && area > bestArea))) {
                    bestH = h
                    bestW = w
                    bestArea = area
                    bestErr = err
                }
                w += SIZE_FACTOR
            }
            h += SIZE_FACTOR
        }
        if (bitmap.width == bestW && bitmap.height == bestH) return bitmap
        return Bitmap.createScaledBitmap(bitmap, bestW, bestH, true)
    }
}

class PpOcrAndroidEngine(private val store: ModelStore) {
    private val engine = PpOcrEngine(store)

    @Synchronized
    fun solve(bitmap: Bitmap): SolveResult {
        if (!store.isInstalled(ModelRegistry.TEXT_MODEL_ID)) {
            throw EngineNotReady("Text OCR model is not downloaded yet")
        }
        val res = engine.recognize(bitmap, store.readCharset())
        val answer = JSONObject()
            .put("action", "type")
            .put("text", res.text)
            .put("checks", JSONObject().put("confidence", res.confidence))
        return SolveResult(answer, JSONArray().put(answer), "onnx-ppocrv6", intArrayOf(bitmap.width, bitmap.height))
    }

    @Synchronized
    fun close() = engine.close()
}

class CaptchaEngineRouter(
    private val store: ModelStore,
    context: Context,
) : AndroidCaptchaEngine {
    private val kraken = KrakenPointerEngine(store, context)
    private val ppocr = PpOcrAndroidEngine(store)

    @Synchronized
    override fun solve(bitmap: Bitmap, textMode: Boolean): SolveResult {
        val pointerReady = store.isInstalled(ModelRegistry.DEFAULT_MODEL_ID)
        val textReady = store.isInstalled(ModelRegistry.TEXT_MODEL_ID)
        if (textMode) {
            if (textReady) return ppocr.solve(bitmap)
            if (pointerReady) {
                val r = kraken.solve(bitmap)
                if (r.answer.optString("action") != "type") return r
                throw EngineNotReady("Text OCR model is still downloading (38 MB)")
            }
        }
        if (pointerReady) {
            val r = kraken.solve(bitmap)
            if (r.answer.optString("action") == "type" && r.answer.optString("text").isBlank() && textReady) {
                return ppocr.solve(bitmap)
            }
            return r
        }
        if (textReady) return ppocr.solve(bitmap)
        throw EngineNotReady("CaptchaKraken Midnight V2 model is not downloaded yet")
    }

    @Synchronized
    override fun close() {
        kraken.close()
        ppocr.close()
    }
}
