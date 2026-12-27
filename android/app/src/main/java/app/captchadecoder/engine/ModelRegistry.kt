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
}

object ModelRegistry {
    const val ANDROID_MODEL_ID = "ppocrv6-medium-onnx"

    val androidModel = CaptchaModelSpec(
        id = ANDROID_MODEL_ID,
        title = "CaptchaOCR PP-OCRv6 Medium (ONNX)",
        description = "On-device text CAPTCHA OCR model downloaded from Hugging Face. Runs 100% offline with ONNX Runtime.",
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

    const val INPUT_WIDTH = 320
    const val INPUT_HEIGHT = 48
    const val TIME_STEPS = 40
    const val CLASS_COUNT = 18_762
}
