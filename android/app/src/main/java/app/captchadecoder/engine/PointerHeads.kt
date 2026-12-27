package app.captchadecoder.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Pure-Kotlin port of CaptchaKraken's pointer heads
 * (captchakraken.pointer.heads + layout.answer, LGPL-3.0-only upstream).
 *
 * Input: final hidden states [n_tokens, 2560] of one prefill from llama.cpp +
 * the token ids returned by pointer_states. Output: the same decision vector
 * and answer schema as the upstream Python implementation (text decoding via
 * the LM head is intentionally omitted; typed CAPTCHAs use the ONNX OCR model).
 */

class FloatTensor(val shape: IntArray, val data: FloatArray)

object Safetensors {
    fun load(file: File, wanted: (String) -> Boolean = { true }): Map<String, FloatTensor> {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val headerLen = buf.long.toInt()
        require(headerLen > 0 && 8 + headerLen <= bytes.size) { "Invalid safetensors header" }
        val header = JSONObject(String(bytes, 8, headerLen, Charsets.UTF_8))
        val dataStart = 8 + headerLen
        val out = HashMap<String, FloatTensor>()
        for (key in header.keys()) {
            if (key == "__metadata__" || !wanted(key)) continue
            val meta = header.getJSONObject(key)
            val dtype = meta.getString("dtype")
            require(dtype == "F32" || dtype == "F16") { "Unsupported dtype $dtype for $key" }
            val shapeArr = meta.getJSONArray("shape")
            val shape = IntArray(shapeArr.length()) { shapeArr.getInt(it) }
            val offs = meta.getJSONArray("data_offsets")
            val start = offs.getInt(0)
            val end = offs.getInt(1)
            val count = if (dtype == "F32") (end - start) / 4 else (end - start) / 2
            val data = if (dtype == "F32") {
                FloatArray(count).also { arr ->
                    val slice = ByteBuffer.wrap(bytes, dataStart + start, end - start).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    slice.get(arr)
                }
            } else {
                val slice = ByteBuffer.wrap(bytes, dataStart + start, end - start).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                FloatArray(count) { i -> halfToFloat(slice.get(i).toInt() and 0xFFFF) }
            }
            out[key] = FloatTensor(shape, data)
        }
        return out
    }

    private fun halfToFloat(h: Int): Float {
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x3FF
        val bits = when (exp) {
            0 -> if (mant == 0) sign else {
                var m = mant
                var e = -14
                while (m and 0x400 == 0) { m = m shl 1; e-- }
                sign or ((e + 127) shl 23) or ((m and 0x3FF) shl 13)
            }
            31 -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }
}

class Linear(private val outDim: Int, private val inDim: Int, private val weight: FloatArray, private val bias: FloatArray?) {
    fun apply(x: FloatArray): FloatArray {
        val y = FloatArray(outDim)
        for (o in 0 until outDim) {
            var s = bias?.get(o) ?: 0f
            val off = o * inDim
            for (i in 0 until inDim) s += weight[off + i] * x[i]
            y[o] = s
        }
        return y
    }
}

class LayerNorm(private val weight: FloatArray, private val bias: FloatArray, private val eps: Float = 1e-5f) {
    fun apply(x: FloatArray): FloatArray {
        val n = x.size
        var mean = 0f
        for (v in x) mean += v
        mean /= n
        var varSum = 0f
        for (v in x) { val d = v - mean; varSum += d * d }
        val inv = 1f / sqrt(varSum / n + eps)
        return FloatArray(n) { i -> (x[i] - mean) * inv * weight[i] + bias[i] }
    }
}

object PointerMath {
    fun softmax(logits: FloatArray): FloatArray {
        var m = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > m) m = v
        val out = FloatArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val e = exp((logits[i] - m).toDouble())
            out[i] = e.toFloat()
            sum += e
        }
        val inv = (1.0 / sum).toFloat()
        for (i in out.indices) out[i] *= inv
        return out
    }

    fun argmax(values: FloatArray): Int {
        var best = 0
        var bestV = Float.NEGATIVE_INFINITY
        for (i in values.indices) if (values[i] > bestV) { bestV = values[i]; best = i }
        return best
    }

    fun topK(values: FloatArray, k: Int): IntArray {
        val idx = values.indices.sortedWith(compareByDescending<Int> { values[it] }.thenBy { it }).take(k)
        return idx.toIntArray()
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun erf(x: Double): Double {
        val sign = if (x < 0) -1.0 else 1.0
        val ax = abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-ax * ax)
        return sign * y
    }

    fun gelu(x: Float): Float = (0.5 * x * (1.0 + erf(x / sqrt(2.0)))).toFloat()
}

data class AltDecision(val token: Int, val dx: Float, val dy: Float, val pPoint: Float)

data class SlotDecision(
    val token: Int,
    val dx: Float,
    val dy: Float,
    val pPoint: Float,
    val element: Int,
    val pElement: Float,
    val alts: List<AltDecision>,
)

data class PointerPositions(
    val q: IntArray,
    val vis: IntArray,
    val moments: IntArray,
    val perMoment: Int,
    val nMoment: Int,
)

class PointerHeads(private val tensors: Map<String, FloatTensor>) {
    val d: Int = tensors.getValue("pointer_heads.pk.weight").shape[1]
    private val dp: Int = tensors.getValue("pointer_heads.pk.weight").shape[0]

    private val action = linear("pointer_heads.action")
    private val count = linear("pointer_heads.count")
    private val dragCount = linear("pointer_heads.drag_count")
    private val pk = linear("pointer_heads.pk")
    private val mq = linear("pointer_heads.mq")
    private val mk = linear("pointer_heads.mk")
    private val offsetNorm = norm("pointer_heads.offset.0")
    private val offset1 = linear("pointer_heads.offset.1")
    private val offset2 = linear("pointer_heads.offset.3")
    private val pq = KINDS.associateWith { linear("pointer_heads.pq.$it") }
    private val elemNorm = KINDS.associateWith { norm("pointer_heads.elem.$it.0") }
    private val elemOut = KINDS.associateWith { linear("pointer_heads.elem.$it.1") }

    private fun linear(prefix: String): Linear {
        val w = tensors.getValue("$prefix.weight")
        val b = tensors.getValue("$prefix.bias")
        return Linear(w.shape[0], w.shape[1], w.data, b.data)
    }

    private fun norm(prefix: String): LayerNorm =
        LayerNorm(tensors.getValue("$prefix.weight").data, tensors.getValue("$prefix.bias").data)

    operator fun invoke(h: FloatArray, nTokens: Int, positions: PointerPositions, cols: Int, rows: Int): PointerDecision {
        require(nTokens * d == h.size) { "hidden states size mismatch" }
        require(positions.q.size == 49) { "expected 49 question markers, got ${positions.q.size}" }
        val qs = Array(positions.q.size) { i -> slice(h, positions.q[i]) }
        val tok = FloatArray(positions.perMoment * d)
        for (t in 0 until positions.perMoment) {
            val src = positions.vis[t] * d
            System.arraycopy(h, src, tok, t * d, d)
        }
        val hm = slice(h, positions.moments[0])
        val momentLogits = FloatArray(positions.nMoment) { m ->
            val hmm = if (positions.nMoment == 1) hm else slice(h, positions.moments[m])
            PointerMath.dot(mk.apply(hmm), mq.apply(qs[48])) * scale()
        }
        val momentProbs = PointerMath.softmax(momentLogits)
        val moment = PointerMath.argmax(momentProbs)
        val tokForMoment = if (positions.nMoment == 1) tok else {
            val per = positions.perMoment
            FloatArray(per * d).also { System.arraycopy(tok, moment * per * d, it, 0, per * d) }
        }
        val actionProbs = PointerMath.softmax(action.apply(qs[0]))
        val countProbs = PointerMath.softmax(count.apply(qs[1]))
        val dragProbs = PointerMath.softmax(dragCount.apply(qs[1]))

        val pkCache = Array(positions.perMoment) { t -> pk.apply(slice(tokForMoment, t)) }

        val slots = ArrayList<SlotDecision>(SLOT_NAMES.size)
        for (s in SLOT_NAMES.indices) {
            val name = SLOT_NAMES[s]
            val kind = KIND_OF_SLOT[s]
            val hq = qs[2 + s]
            val pqV = pq.getValue(kind).apply(hq)
            val p = positions.perMoment
            val logits = FloatArray(p) { t -> PointerMath.dot(pkCache[t], pqV) * scale() }
            val probs = PointerMath.softmax(logits)
            val top = PointerMath.topK(probs, 3)
            val t0 = top[0]
            val off0 = offset(hq, slice(tokForMoment, t0))
            val ep = PointerMath.softmax(elemOut.getValue(kind).apply(elemNorm.getValue(kind).apply(hq)))
            val e0 = PointerMath.argmax(ep)
            val alts = ArrayList<AltDecision>(2)
            for (k in 1..2) {
                if (k < top.size) {
                    val a = top[k]
                    val offA = offset(hq, slice(tokForMoment, a))
                    alts.add(AltDecision(a, offA[0], offA[1], probs[a]))
                } else {
                    alts.add(AltDecision(t0, 0f, 0f, 0f))
                }
            }
            slots.add(SlotDecision(t0, off0[0], off0[1], probs[t0], e0, ep[e0], alts))
        }
        return PointerDecision(
            actionProbs = actionProbs,
            countProbs = countProbs,
            dragCountProbs = dragProbs,
            slots = slots,
            moment = moment,
            momentP = momentProbs[moment],
            cols = cols,
            rows = rows,
        )
    }

    private fun offset(hq: FloatArray, htok: FloatArray): FloatArray {
        val cat = FloatArray(2 * d)
        System.arraycopy(hq, 0, cat, 0, d)
        System.arraycopy(htok, 0, cat, d, d)
        val normed = offsetNorm.apply(cat)
        val h1 = offset1.apply(normed)
        for (i in h1.indices) h1[i] = PointerMath.gelu(h1[i])
        val out = offset2.apply(h1)
        out[0] = out[0].coerceIn(-0.5f, 0.5f)
        out[1] = out[1].coerceIn(-0.5f, 0.5f)
        return out
    }

    private fun slice(h: FloatArray, token: Int): FloatArray {
        val out = FloatArray(d)
        System.arraycopy(h, token * d, out, 0, d)
        return out
    }

    private fun scale(): Float = 1f / sqrt(dp.toFloat())

    companion object {
        val ACTIONS = arrayOf("click", "drag", "slide", "hold", "type", "refresh")
        val KINDS = arrayOf("click", "pick", "drop", "handle")

        val KIND_OF_SLOT: List<String> = buildList {
            repeat(16) { add("click") }
            repeat(4) { add("pick"); add("drop") }
            add("handle"); add("pick"); add("drop")
            add("handle"); add("pick"); add("drop")
        }
        val SLOT_NAMES: List<String> = buildList {
            for (i in 1..16) add("click$i")
            for (i in 1..4) { add("drag$i from"); add("drag$i to") }
            add("slide handle"); add("slide from"); add("slide to")
            add("hold press"); add("hold from"); add("hold to")
        }

        const val Q_END = 248052
        const val VISION_START = 248053
        const val VISION_END = 248054
        const val IMAGE_PAD = 248056
        const val VIDEO_PAD = 248057

        fun positions(ids: IntArray): PointerPositions {
            val q = ids.indices.filter { ids[it] == Q_END }.toIntArray()
            require(q.size == 49) { "expected 49 question markers, got ${q.size}" }
            val visFlag = BooleanArray(ids.size) { ids[it] == IMAGE_PAD || ids[it] == VIDEO_PAD }
            val vis = ids.indices.filter { visFlag[it] }.toIntArray()
            val moments = ids.indices.filter { i -> ids[i] == VISION_END && i > 0 && visFlag[i - 1] }.toIntArray()
            val nMoments = maxOf(moments.size, 1)
            require(vis.isNotEmpty() && vis.size % nMoments == 0) { "invalid vision token count ${vis.size}" }
            return PointerPositions(q, vis, moments, vis.size / nMoments, moments.size.coerceAtLeast(1))
        }
    }
}

data class PointerDecision(
    val actionProbs: FloatArray,
    val countProbs: FloatArray,
    val dragCountProbs: FloatArray,
    val slots: List<SlotDecision>,
    val moment: Int,
    val momentP: Float,
    val cols: Int,
    val rows: Int,
) {
    fun actionName(): String = PointerHeads.ACTIONS[PointerMath.argmax(actionProbs)]

    fun pointOf(slotIndex: Int): List<Int> {
        val s = slots[slotIndex]
        val cols = cols
        val rows = rows
        val r = s.token / cols
        val c = s.token % cols
        val x = ((c + 0.5f + s.dx) / cols * 1000f).coerceIn(0f, 1000f)
        val y = ((r + 0.5f + s.dy) / rows * 1000f).coerceIn(0f, 1000f)
        return listOf(Math.round(x), Math.round(y))
    }

    fun toAnswerJson(): JSONObject {
        val act = actionName()
        val out = JSONObject()
        val checks = JSONObject().put("action_p", round4(actionProbs[PointerMath.argmax(actionProbs)]))
        out.put("action", act)
        when (act) {
            "click", "refresh" -> {
                var n = PointerMath.argmax(countProbs)
                checks.put("count_p", round4(countProbs[n]))
                if (act == "refresh") n = minOf(n, 1)
                val pts = JSONArray()
                for (i in 0 until n) pts.put(JSONArray(pointOf(i)))
                out.put("points", pts)
            }
            "drag" -> {
                val k = PointerMath.argmax(dragCountProbs)
                checks.put("count_p", round4(dragCountProbs[k]))
                val drags = JSONArray()
                for (j in 1..(k + 1)) {
                    val from = 16 + (j - 1) * 2
                    val to = from + 1
                    drags.put(JSONObject().put("from", JSONArray(pointOf(from))).put("to", JSONArray(pointOf(to))))
                }
                out.put("drags", drags)
            }
            "slide" -> {
                out.put("handle", JSONArray(pointOf(24)))
                out.put("from", JSONArray(pointOf(25)))
                out.put("to", JSONArray(pointOf(26)))
            }
            "hold" -> {
                out.put("press", JSONArray(pointOf(27)))
                out.put("from", JSONArray(pointOf(28)))
                out.put("to", JSONArray(pointOf(29)))
            }
            else -> out.put("text", "")
        }
        out.put("checks", checks)
        return out
    }

    fun packed(): FloatArray {
        val parts = ArrayList<Float>()
        fun add(a: FloatArray) { for (v in a) parts.add(v) }
        add(actionProbs); add(countProbs); add(dragCountProbs)
        for (s in slots) add(floatArrayOf(s.token.toFloat(), s.dx, s.dy, s.pPoint, s.element.toFloat(), s.pElement))
        repeat(16) { parts.add(-1f) }
        add(floatArrayOf(moment.toFloat(), momentP))
        for (s in slots) for (a in s.alts) add(floatArrayOf(a.token.toFloat(), a.dx, a.dy, a.pPoint))
        repeat(16) { parts.add(0f) }
        repeat(16) { parts.add(-1f) }
        repeat(16) { parts.add(0f) }
        require(parts.size == 513) { "packed length ${parts.size}" }
        return parts.toFloatArray()
    }

    private fun round4(v: Float): Double = Math.round(v * 10000.0) / 10000.0
}
