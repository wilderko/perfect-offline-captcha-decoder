"""Pinned model catalogue.

Every model file carries its upstream repository, revision (``main`` resolved to
the commit inspected when this release was built), SHA-256 and license.  A file
is never accepted without a matching hash.  No model is bundled with the
application: it is downloaded after installation/first launch.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Dict, List, Tuple

HF_RESOLVE = "https://huggingface.co/{repo}/resolve/main/{path}"


@dataclass(frozen=True)
class ModelFile:
    role: str
    repo: str
    path: str
    sha256: str
    size: int
    dest: str

    @property
    def url(self) -> str:
        return HF_RESOLVE.format(repo=self.repo, path=self.path)


@dataclass(frozen=True)
class ModelSpec:
    id: str
    title: str
    description: str
    family: str
    license_code: str
    license_weights: str
    license_url: str
    source_url: str
    files: Tuple[ModelFile, ...]
    quant: str
    pc_min_ram_gb: int
    android: bool = False

    @property
    def total_bytes(self) -> int:
        return sum(f.size for f in self.files)

    @property
    def download_gb(self) -> float:
        return round(self.total_bytes / 1_000_000_000, 2)

    def file(self, dest: str) -> ModelFile:
        for f in self.files:
            if f.dest == dest:
                return f
        raise KeyError(dest)


def _hf(role: str, repo: str, path: str, sha256: str, size: int, dest: str | None = None) -> ModelFile:
    return ModelFile(role=role, repo=repo, path=path, sha256=sha256, size=size, dest=dest or path)


_TOKENIZER = "06b9509352d2af50381ab2247e083b80d32d5c0aba91c272ca9ff729b6a0e523"
_TOKENIZER_SIZE = 19989325
_TOK_CONFIG = "0d9f05a417daff0a3db65096b3bbfaf6f9ad30041ba28f76ceeb97274c9b8bae"
_PROC_CONFIG = "1ff9b2b6bb8c369b00fc5eb4b882f48490df3b1f29bb5b310f3212d460543bb5"
_GEN_CONFIG = "62153eb6c69f2e1f426beaa8002b7186437e949c7588167085df14e10e9c0a73"


def _processor_files(repo: str, chat_sha: str, chat_size: int, config_sha: str, config_size: int) -> Tuple[ModelFile, ...]:
    return (
        _hf("processor", repo, "tokenizer.json", _TOKENIZER, _TOKENIZER_SIZE),
        _hf("processor", repo, "tokenizer_config.json", _TOK_CONFIG, 1211),
        _hf("processor", repo, "processor_config.json", _PROC_CONFIG, 1217),
        _hf("processor", repo, "chat_template.jinja", chat_sha, chat_size),
        _hf("processor", repo, "config.json", config_sha, config_size),
        _hf("processor", repo, "generation_config.json", _GEN_CONFIG, 116),
    )


_MODELS: Dict[str, ModelSpec] = {
    "captchakraken-midnight-v2-q4": ModelSpec(
        id="captchakraken-midnight-v2-q4",
        title="CaptchaKraken Midnight V2 4B Q4",
        description=(
            "Best public CaptchaKraken pointer model on Hugging Face: one prefill reads "
            "clicks, grids, drags, sliders, text and animated challenges. Default."
        ),
        family="captchakraken",
        license_code="LGPL-3.0-only",
        license_weights="LGPL-3.0-only",
        license_url="https://huggingface.co/CaptchaKraken/MidnightV2-4B-q4",
        source_url="https://huggingface.co/CaptchaKraken/MidnightV2-4B-GGUF",
        quant="Q4_K_M",
        pc_min_ram_gb=8,
        files=(
            _hf("gguf", "CaptchaKraken/MidnightV2-4B-GGUF", "Pointer-4B-Q4_K_M.gguf",
                "a6665800284fbc8d8a7bc55cb7cb2c32b4dcb865fc7dcfeb2a6ac5c31df6c127",
                2708804128, "Pointer-4B-Q4_K_M.gguf"),
            _hf("mmproj", "CaptchaKraken/MidnightV2-4B-GGUF", "mmproj-Pointer-4B-F16.gguf",
                "7414102a61f2b967389f32eb4d751c5d79a9ea448f0f5e24877adad665110008",
                672422944, "mmproj-Pointer-4B-F16.gguf"),
            _hf("heads", "CaptchaKraken/MidnightV2-4B-GGUF", "pointer_heads.safetensors",
                "891a8ae0751b4729e2d2f920281f028a12d740d90781f3567a369bdc300b3bbb",
                36503564, "pointer_heads.safetensors"),
            *_processor_files(
                "CaptchaKraken/MidnightV2-4B-q4",
                "a4aee8afcf2e0711942cf848899be66016f8d14a889ff9ede07bca099c28f715",
                7756,
                "b674293a4c0df7ba6520b27c86a9f345c4b6e90298bcbf4c9bde1d85f0da4cdf",
                15130,
            ),
        ),
    ),
    "captchakraken-twilight-v2-q4": ModelSpec(
        id="captchakraken-twilight-v2-q4",
        title="CaptchaKraken Twilight V2 2B Q4",
        description=(
            "Lighter CaptchaKraken pointer model (about 2 GB download) for machines with "
            "less RAM or slower connections; same families and action schema."
        ),
        family="captchakraken",
        license_code="LGPL-3.0-only",
        license_weights="LGPL-3.0-only",
        license_url="https://huggingface.co/CaptchaKraken/TwilightV2-2B",
        source_url="https://huggingface.co/CaptchaKraken/TwilightV2-2B-GGUF",
        quant="Q4_K_M",
        pc_min_ram_gb=6,
        files=(
            _hf("gguf", "CaptchaKraken/TwilightV2-2B-GGUF", "TwilightV2-2B-Q4_K_M.gguf",
                "8e0acb2a759cb8ec42b6924c228fd261661420dda1c850dc3f1d119ab64fd989",
                1274396288, "TwilightV2-2B-Q4_K_M.gguf"),
            _hf("mmproj", "CaptchaKraken/TwilightV2-2B-GGUF", "mmproj-TwilightV2-2B-F16.gguf",
                "55c46cda1db24ce1b090abe67ff1f06d3594a0d3a003b7fcf5690e80e121a333",
                668226592, "mmproj-TwilightV2-2B-F16.gguf"),
            _hf("heads", "CaptchaKraken/TwilightV2-2B-GGUF", "pointer_heads.safetensors",
                "841cfa7501ad208398e204e06d39302930db099d06744e4c94760e13391bc9ec",
                29206540, "pointer_heads.safetensors"),
            *_processor_files(
                "CaptchaKraken/TwilightV2-2B",
                "273d8e0e683b885071fb17e08d71e5f2a5ddfb5309756181681de4f5a1822d80",
                7755,
                "ee4f1cbf285a030aa8de2c93c115ba1705f6f4f5c8c64635500eeaebbd39a9e6",
                3884,
            ),
        ),
    ),
    "captchakraken-midnight-v2-q4-android": ModelSpec(
        id="captchakraken-midnight-v2-q4-android",
        title="CaptchaKraken Midnight V2 4B Q4",
        description=(
            "Best public CaptchaKraken pointer model on Hugging Face (84% end-to-end, "
            "75.1% on 1,067 real boards). Runs on-device on Android through llama.cpp "
            "pointer_states + Kotlin pointer heads; clicks, grids, drags, sliders, hold."
        ),
        family="captchakraken",
        license_code="LGPL-3.0-only",
        license_weights="LGPL-3.0-only",
        license_url="https://huggingface.co/CaptchaKraken/MidnightV2-4B-q4",
        source_url="https://huggingface.co/CaptchaKraken/MidnightV2-4B-GGUF",
        quant="Q4_K_M",
        pc_min_ram_gb=6,
        android=True,
        files=(
            _hf("gguf", "CaptchaKraken/MidnightV2-4B-GGUF", "Pointer-4B-Q4_K_M.gguf",
                "a6665800284fbc8d8a7bc55cb7cb2c32b4dcb865fc7dcfeb2a6ac5c31df6c127",
                2708804128, "Pointer-4B-Q4_K_M.gguf"),
            _hf("mmproj", "CaptchaKraken/MidnightV2-4B-GGUF", "mmproj-Pointer-4B-F16.gguf",
                "7414102a61f2b967389f32eb4d751c5d79a9ea448f0f5e24877adad665110008",
                672422944, "mmproj-Pointer-4B-F16.gguf"),
            _hf("heads", "CaptchaKraken/MidnightV2-4B-GGUF", "pointer_heads.safetensors",
                "891a8ae0751b4729e2d2f920281f028a12d740d90781f3567a369bdc300b3bbb",
                36503564, "pointer_heads.safetensors"),
        ),
    ),
    "ppocrv6-medium-onnx": ModelSpec(
        id="ppocrv6-medium-onnx",
        title="CaptchaOCR PP-OCRv6 Medium (ONNX)",
        description=(
            "On-device text-CAPTCHA OCR model for Android (Apache-2.0, about 38 MB). "
            "The Android application downloads this model automatically on first launch."
        ),
        family="ppocr",
        license_code="Apache-2.0",
        license_weights="Apache-2.0",
        license_url="https://huggingface.co/Titlehhhh/captchaocr-ppocrv6-medium_onnx",
        source_url="https://huggingface.co/Titlehhhh/captchaocr-ppocrv6-medium_onnx",
        quant="fp16",
        pc_min_ram_gb=2,
        android=True,
        files=(
            _hf("onnx", "Titlehhhh/captchaocr-ppocrv6-medium_onnx", "model_fp16.onnx",
                "a7337c33fefc75f4acd8bf1b370faa1cc857661913975fb590033336348272e4",
                38392301, "model_fp16.onnx"),
            _hf("charset", "Titlehhhh/captchaocr-ppocrv6-medium_onnx", "character_list.txt",
                "2d9459c069bda46507987315b49615e123a55aae04aff40142e3dcd8d4a2b18b",
                75111, "character_list.txt"),
        ),
    ),
}

MODELS: Dict[str, ModelSpec] = _MODELS
DESKTOP_MODELS: List[ModelSpec] = [m for m in _MODELS.values() if not m.android and m.family == "captchakraken"]
ANDROID_MODELS: List[ModelSpec] = [m for m in _MODELS.values() if m.android]

# Upstream llama.cpp helper for the CaptchaKraken pointer heads. Linux release is
# pinned; Windows/macOS builds are produced from native/pointer_states in CI.
POINTER_STATES_LINUX_URL = (
    "https://github.com/CaptchaKraken/CaptchaKraken/releases/download/"
    "pointer-states-b12819/pointer_states-linux-x86_64"
)
POINTER_STATES_LINUX_SHA256 = "70fd71385e92f567daadaaf1827beb30e2f08419c5b454acfb68bbf55e5133b9"
POINTER_STATES_LINUX_SIZE = 55_858_152


def get_model(model_id: str) -> ModelSpec:
    try:
        return _MODELS[model_id]
    except KeyError as exc:
        raise KeyError(f"Unknown model: {model_id}") from exc


def processor_files(model_id: str) -> List[ModelFile]:
    return [f for f in get_model(model_id).files if f.role == "processor"]
