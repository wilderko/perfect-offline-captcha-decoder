package app.captchadecoder.engine

data class ModelFileSpec(
    val role: String,
    val repo: String,
    val path: String,
    val sha256: String,
    val size: Long,
    val dest: String,
) {
    val url: String get() = "https://huggingface.co/$repo/resolve/main/$path"
}

data class CaptchaModelSpec(
    val id: String,
    val title: String,
    val description: String,
    val license: String,
    val sourceUrl: String,
    val files: List<ModelFileSpec>,
) {
    val totalBytes: Long get() = files.sumOf { it.size }
    val downloadGb: Double get() = totalBytes / 1_000_000_000.0
}

object ModelRegistry {
    const val DEFAULT_MODEL_ID = "captchakraken-midnight-v2-q4"
    const val TEXT_MODEL_ID = "ppocrv6-medium-onnx"

    /**
     * Best public CaptchaKraken pointer model on Hugging Face (Midnight V2 4B Q4):
     * 84% end-to-end on the published 298 kind x client benchmark and 75.1% on
     * 1,067 real boards. Runs on-device via llama.cpp pointer_states + Kotlin heads.
     */
    val krakenV12 = CaptchaModelSpec(
        id = DEFAULT_MODEL_ID,
        title = "CaptchaKraken Midnight V2 4B Q4",
        description = "Best public CaptchaKraken pointer model (Hugging Face): clicks, grids, drags, sliders, hold and animated challenges. About 3.42 GB download, runs fully offline on-device.",
        license = "LGPL-3.0-only",
        sourceUrl = "https://huggingface.co/CaptchaKraken/MidnightV2-4B-q4",
        files = listOf(
            ModelFileSpec(
                role = "gguf",
                repo = "CaptchaKraken/MidnightV2-4B-GGUF",
                path = "Pointer-4B-Q4_K_M.gguf",
                sha256 = "a6665800284fbc8d8a7bc55cb7cb2c32b4dcb865fc7dcfeb2a6ac5c31df6c127",
                size = 2_708_804_128L,
                dest = "Pointer-4B-Q4_K_M.gguf",
            ),
            ModelFileSpec(
                role = "mmproj",
                repo = "CaptchaKraken/MidnightV2-4B-GGUF",
                path = "mmproj-Pointer-4B-F16.gguf",
                sha256 = "7414102a61f2b967389f32eb4d751c5d79a9ea448f0f5e24877adad665110008",
                size = 672_422_944L,
                dest = "mmproj-Pointer-4B-F16.gguf",
            ),
            ModelFileSpec(
                role = "heads",
                repo = "CaptchaKraken/MidnightV2-4B-GGUF",
                path = "pointer_heads.safetensors",
                sha256 = "891a8ae0751b4729e2d2f920281f028a12d740d90781f3567a369bdc300b3bbb",
                size = 36_503_564L,
                dest = "pointer_heads.safetensors",
            ),
        ),
    )

    /** Lightweight 38 MB text-CAPTCHA fallback (Apache-2.0). */
    val ppocrV6 = CaptchaModelSpec(
        id = TEXT_MODEL_ID,
        title = "CaptchaOCR PP-OCRv6 Medium (ONNX)",
        description = "Small Apache-2.0 text CAPTCHA OCR model (about 38 MB), used as a fast text-only fallback.",
        license = "Apache-2.0",
        sourceUrl = "https://huggingface.co/Titlehhhh/captchaocr-ppocrv6-medium_onnx",
        files = listOf(
            ModelFileSpec(
                role = "onnx",
                repo = "Titlehhhh/captchaocr-ppocrv6-medium_onnx",
                path = "model_fp16.onnx",
                sha256 = "a7337c33fefc75f4acd8bf1b370faa1cc857661913975fb590033336348272e4",
                size = 38_392_301L,
                dest = "model_fp16.onnx",
            ),
            ModelFileSpec(
                role = "charset",
                repo = "Titlehhhh/captchaocr-ppocrv6-medium_onnx",
                path = "character_list.txt",
                sha256 = "2d9459c069bda46507987315b49615e123a55aae04aff40142e3dcd8d4a2b18b",
                size = 75_111L,
                dest = "character_list.txt",
            ),
        ),
    )

    val models: List<CaptchaModelSpec> = listOf(krakenV12, ppocrV6)

    val androidModel: CaptchaModelSpec get() = krakenV12

    fun get(modelId: String): CaptchaModelSpec =
        models.firstOrNull { it.id == modelId }
            ?: throw IllegalArgumentException("Unknown model: $modelId")

    const val INPUT_WIDTH = 320
    const val INPUT_HEIGHT = 48
    const val TIME_STEPS = 40
    const val CLASS_COUNT = 18_762
}
