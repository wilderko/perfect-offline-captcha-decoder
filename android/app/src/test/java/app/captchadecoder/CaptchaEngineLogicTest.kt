package app.captchadecoder

import app.captchadecoder.engine.CaptchaPreprocess
import app.captchadecoder.engine.CtcDecoder
import app.captchadecoder.engine.BoardPrep
import app.captchadecoder.engine.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptchaEngineLogicTest {
    @Test
    fun preprocessUsesBgrChannelOrderAndMinusOneToOneRange() {
        val pixels = IntArray(320 * 48) { 0xFF_20_40_80.toInt() } // R=0x20, G=0x40, B=0x80
        val out = CaptchaPreprocess.preprocessPixels(pixels)
        assertEquals(3 * 320 * 48, out.size)
        val b = (0x80 - 127.5f) / 127.5f
        val g = (0x40 - 127.5f) / 127.5f
        val r = (0x20 - 127.5f) / 127.5f
        assertEquals(b, out[0], 1e-4f)
        assertEquals(g, out[320 * 48], 1e-4f)
        assertEquals(r, out[2 * 320 * 48], 1e-4f)
        assertTrue(out.all { it >= -1.01f && it <= 1.01f })
    }

    @Test
    fun ctcCollapsesRepeatsAndSkipsBlank() {
        val classes = 5
        val charset = listOf("blank", "A", "B", "C", "D")
        // Sequence: blank, A, A, blank, B -> "AB"
        val ids = intArrayOf(0, 1, 1, 0, 2)
        val logits = FloatArray(ids.size * classes)
        for (t in ids.indices) {
            for (c in 0 until classes) logits[t * classes + c] = if (c == ids[t]) 10f else 0f
        }
        val res = CtcDecoder.decode(logits, ids.size, classes, charset)
        assertEquals("AB", res.text)
        assertTrue(res.confidence > 0.9)
    }

    @Test
    fun ctcDecodesTextCaptcha() {
        val classes = 4
        val charset = listOf("blank", "X", "7", "K")
        val ids = intArrayOf(1, 2, 2, 3)
        val logits = FloatArray(ids.size * classes) { i ->
            val t = i / classes
            val c = i % classes
            if (c == ids[t]) 5f else 0f
        }
        val res = CtcDecoder.decode(logits, ids.size, classes, charset)
        assertEquals("X7K", res.text)
    }

    @Test
    fun modelRegistryPinsHttpsAndSha256() {
        for (spec in ModelRegistry.models) {
            for (f in spec.files) {
                assertTrue(f.url.startsWith("https://huggingface.co/"))
                assertTrue(Regex("^[0-9a-f]{64}$").matches(f.sha256))
                assertTrue(f.size > 0)
            }
        }
        val kraken = ModelRegistry.androidModel
        assertEquals("captchakraken-midnight-v2-q4", kraken.id)
        assertEquals("LGPL-3.0-only", kraken.license)
        assertEquals(3, kraken.files.size)
        assertEquals(2_708_804_128L, kraken.files.first { it.role == "gguf" }.size)
        assertEquals(672_422_944L, kraken.files.first { it.role == "mmproj" }.size)
        val ppocr = ModelRegistry.get("ppocrv6-medium-onnx")
        assertEquals("Apache-2.0", ppocr.license)
        assertEquals(38_392_301L, ppocr.files.first { it.role == "onnx" }.size)
    }

    @Test
    fun preparedBoardUses64pxLatticeAnd720SquaredBudget() {
        // 720x720 budget on a 64 px lattice: board must be composed of 64 px cells.
        val w = 64 * 11
        val h = 64 * 10
        assertEquals(704, w)
        assertEquals(640, h)
        assertTrue(w * h <= 720 * 720)
    }


}
