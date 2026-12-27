import re
import unittest
from pathlib import Path

from captchadecoder.model_registry import (
    ANDROID_MODELS,
    DESKTOP_MODELS,
    MODELS,
    POINTER_STATES_LINUX_SHA256,
    processor_files,
)

ROOT = Path(__file__).resolve().parent.parent


class RegistryTest(unittest.TestCase):
    def test_default_is_best_public_captchakraken_model(self):
        self.assertIn("captchakraken-midnight-v2-q4", MODELS)
        spec = MODELS["captchakraken-midnight-v2-q4"]
        self.assertEqual(spec.family, "captchakraken")
        self.assertEqual(spec.license_weights, "LGPL-3.0-only")
        self.assertEqual(spec.quant, "Q4_K_M")
        self.assertTrue(spec.source_url.startswith("https://huggingface.co/CaptchaKraken/"))

    def test_all_files_are_https_and_pinned_with_sha256_and_size(self):
        for spec in MODELS.values():
            for f in spec.files:
                self.assertTrue(f.url.startswith("https://huggingface.co/"), f.url)
                self.assertRegex(f.sha256, r"^[0-9a-f]{64}$", f.dest)
                self.assertGreater(f.size, 0, f.dest)
                self.assertNotIn("..", f.dest)
                self.assertNotIn("/", f.dest)

    def test_desktop_models_expose_gguf_mmproj_heads_and_processor(self):
        for spec in DESKTOP_MODELS:
            roles = {f.role for f in spec.files}
            self.assertTrue({"gguf", "mmproj", "heads", "processor"}.issubset(roles))
            self.assertEqual(len(processor_files(spec.id)), 6)
            self.assertIn("tokenizer.json", [f.dest for f in processor_files(spec.id)])

    def test_android_models_match_android_registry(self):
        kt = (ROOT / "android/app/src/main/java/app/captchadecoder/engine/ModelRegistry.kt").read_text()
        for model_id in ("captchakraken-midnight-v2-q4-android", "ppocrv6-medium-onnx"):
            spec = MODELS[model_id]
            self.assertTrue(spec.android)
            kt_id = model_id[:-len("-android")] if model_id.endswith("-android") else model_id
            self.assertIn(kt_id, kt)
            for f in spec.files:
                self.assertIn(f.sha256, kt)
                self.assertIn(str(f.size).replace("_", ""), kt.replace("_", ""))
        self.assertEqual(MODELS["ppocrv6-medium-onnx"].license_weights, "Apache-2.0")
        self.assertEqual(MODELS["captchakraken-midnight-v2-q4-android"].license_weights, "LGPL-3.0-only")
        self.assertIn("DEFAULT_MODEL_ID = \"captchakraken-midnight-v2-q4\"", kt)
        self.assertEqual(len(MODELS["captchakraken-midnight-v2-q4-android"].files), 3)
        prompt = (ROOT / "android/app/src/main/assets/pointer_prompt.txt").read_text()
        self.assertIn("<__media__>", prompt)
        self.assertEqual(prompt.count("<|quad_end|>"), 49)
        self.assertIn("<|im_start|>user\n", prompt)
        self.assertTrue((ROOT / "android/app/src/main/jniLibs/arm64-v8a/libpointer_states.so").is_file())

    def test_pointer_states_linux_hash_is_pinned(self):
        self.assertRegex(POINTER_STATES_LINUX_SHA256, r"^[0-9a-f]{64}$")
        self.assertEqual(len(POINTER_STATES_LINUX_SHA256), 64)


if __name__ == "__main__":
    unittest.main()
