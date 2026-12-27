"""Optional ONNX text-CAPTCHA OCR (PP-OCRv6 Medium, Apache-2.0).

Used by the Android application (Kotlin implementation) and available on
desktop when ``onnxruntime`` is installed.  Kept small and dependency-light so
unit tests can exercise CTC decoding without a model file.
"""

from __future__ import annotations

from pathlib import Path
from typing import Dict, List, Sequence, Tuple


class PpOcrOnnxEngine:
    def __init__(self, model_path: Path, charset_path: Path):
        import onnxruntime as ort

        self.charset = charset_path.read_text(encoding="utf-8").splitlines()
        if not self.charset:
            raise ValueError("empty captcha charset")
        self.session = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
        self.input_name = self.session.get_inputs()[0].name

    def recognize(self, image) -> Tuple[str, float]:
        import numpy as np
        from PIL import Image

        # PP-OCRv6 small/medium captcha checkpoint: RGB, BGR channel order,
        # 320x48, normalised to [-1, 1].
        resized = image.convert("RGB").resize((320, 48), Image.Resampling.BILINEAR)
        arr = np.asarray(resized, dtype=np.float32) / 255.0
        arr = (arr - 0.5) / 0.5
        arr = arr[:, :, ::-1]  # RGB -> BGR as in the original processor
        tensor = np.ascontiguousarray(arr.transpose(2, 0, 1)[None, ...], dtype=np.float32)
        logits = self.session.run(None, {self.input_name: tensor})[0]
        return ctc_decode(logits[0], self.charset)

    def close(self) -> None:
        self.session = None


def ctc_decode(logits: Sequence[Sequence[float]], charset: Sequence[str]) -> Tuple[str, float]:
    """Greedy CTC decode of [T, C] logits. Index 0 is blank."""
    if len(logits) == 0:
        return "", 0.0
    import math

    chars: List[str] = []
    prev = -1
    probs: List[float] = []
    for row in logits:
        vals = [float(v) for v in row]
        best = max(range(len(vals)), key=lambda i: vals[i])
        if best != 0 and best != prev:
            if best < len(charset):
                chars.append(charset[best])
                m = max(vals)
                denom = sum(math.exp(v - m) for v in vals)
                probs.append(1.0 / denom if denom > 0 else 0.0)
        prev = best
    confidence = sum(probs) / len(probs) if probs else 0.0
    return "".join(chars), confidence
