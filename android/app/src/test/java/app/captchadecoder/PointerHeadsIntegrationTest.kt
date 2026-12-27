package app.captchadecoder

import app.captchadecoder.engine.PointerHeads
import app.captchadecoder.engine.Safetensors
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Optional local integration test against real Midnight V2 hidden states produced
 * by the Linux pointer_states helper. Skipped in CI when POINTER_TEST_DIR is absent.
 */
class PointerHeadsIntegrationTest {
    @Test
    fun matchesReferencePackedDecisionVector() {
        val dir = File(System.getenv("POINTER_TEST_DIR") ?: "/tmp/opencode/ckmidnight")
        assumeTrue("reference dir missing", File(dir, "packed_ref.f32").isFile)
        val headsFile = File(dir, "pointer_heads.safetensors")
        assumeTrue("heads missing", headsFile.isFile)
        val tensors = Safetensors.load(headsFile) { it.startsWith("pointer_heads.") }
        val heads = PointerHeads(tensors)
        assertEquals(2560, heads.d)

        val hiddenRaw = File(dir, "sample.f32").readBytes()
        val hiddenFb = ByteBuffer.wrap(hiddenRaw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val hidden = FloatArray(hiddenFb.remaining())
        hiddenFb.get(hidden)
        val nEmbd = 2560
        val nTokens = hidden.size / nEmbd

        val lines = File(dir, "reply.json").readLines()
        val reply = JSONObject(lines.first { it.contains("\"chunks\"") })
        val chunks = reply.getJSONArray("chunks")
        val ids = ArrayList<Int>()
        for (i in 0 until chunks.length()) {
            val c = chunks.getJSONObject(i)
            if (c.has("text")) {
                val arr = c.getJSONArray("text")
                for (j in 0 until arr.length()) ids.add(arr.getInt(j))
            } else {
                repeat(c.getInt("media")) { ids.add(PointerHeads.IMAGE_PAD) }
            }
        }
        assertEquals(nTokens, ids.size)
        val pos = PointerHeads.positions(ids.toIntArray())
        assertEquals(432, pos.perMoment)
        val decision = heads(hidden, nTokens, pos, 36, 12)
        assertEquals("type", decision.actionName())

        val refRaw = File(dir, "packed_ref.f32").readBytes()
        val refFb = ByteBuffer.wrap(refRaw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val ref = FloatArray(refFb.remaining())
        refFb.get(ref)
        val got = decision.packed()
        assertEquals(513, got.size)
        assertEquals(ref.size, got.size)
        var maxDiff = 0f
        var maxAt = -1
        for (i in ref.indices) {
            val d = kotlin.math.abs(ref[i] - got[i])
            if (d > maxDiff) { maxDiff = d; maxAt = i }
        }
        assertTrue("max diff $maxDiff at index $maxAt (ref=${ref.getOrNull(maxAt)} got=${got.getOrNull(maxAt)})", maxDiff < 2e-4f)
    }
}
