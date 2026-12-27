"""Inference engines.

The default desktop engine is CaptchaKraken's public pointer model running
through llama.cpp (``pointer_states``) and the small pointer heads on CPU.  The
model is downloaded on first launch and never bundled with the app.
"""

from __future__ import annotations

import io
import threading
from pathlib import Path
from typing import Any, Dict, List, Optional, Protocol, Sequence

from .downloads import DownloadError, ModelManager, ensure_pointer_states
from .model_registry import ModelSpec, get_model


class EngineNotReady(RuntimeError):
    pass


class CaptchaEngine(Protocol):
    def solve(self, image_bytes: bytes, *, text_mode: bool = False,
              avoid: Optional[List[Dict[str, Any]]] = None) -> Dict[str, Any]:
        ...

    def close(self) -> None:
        ...


class KrakenPointerEngine:
    """Local CaptchaKraken pointer model via llama.cpp."""

    def __init__(
        self,
        model_id: str,
        manager: ModelManager,
        *,
        binary_path: Optional[Path] = None,
        threads: int = 4,
        gpu: bool = False,
    ) -> None:
        self.model_id = model_id
        self.spec: ModelSpec = get_model(model_id)
        self.manager = manager
        self.binary_path = binary_path
        self.threads = max(1, int(threads))
        self.gpu = bool(gpu)
        self._lock = threading.Lock()
        self._service = None
        self._closed = False

    def _load(self):
        if self._service is not None:
            return self._service
        if self._closed:
            raise EngineNotReady("engine is closed")
        if not self.manager.is_installed(self.model_id):
            raise EngineNotReady(
                f"Model {self.model_id} is not downloaded yet. "
                "The application downloads it automatically on first launch."
            )
        try:
            from captchakraken.pointer.llamacpp_engine import LlamaCppPointerService
        except Exception as exc:  # noqa: BLE001
            raise EngineNotReady(
                "CaptchaKraken local runtime is not installed. "
                "Install the desktop requirements (captchakraken[serve-llamacpp])."
            ) from exc
        binary = self.binary_path or ensure_pointer_states()
        folder = self.manager.model_dir(self.model_id)
        try:
            self._service = LlamaCppPointerService(
                str(folder),
                str(binary),
                quant=self.spec.quant,
                gpu=self.gpu,
                threads=self.threads,
                processor=str(folder),
            )
        except Exception as exc:  # noqa: BLE001
            raise EngineNotReady(f"Could not load {self.spec.title}: {exc}") from exc
        return self._service

    def solve(self, image_bytes: bytes, *, text_mode: bool = False,
              avoid: Optional[List[Dict[str, Any]]] = None) -> Dict[str, Any]:
        from PIL import Image

        with self._lock:
            service = self._load()
            try:
                image = Image.open(io.BytesIO(image_bytes))
                image.load()
                image = image.convert("RGB")
            except Exception as exc:  # noqa: BLE001
                raise ValueError("image cannot be decoded") from exc
            if image.width < 16 or image.height < 16:
                raise ValueError("image is too small")
            if image.width * image.height > 24_000_000:
                raise ValueError("image is too large")
            result = service.solve(image=image, avoid=avoid or [], top=3)
        answers = [a for a in (result.get("answers") or []) if isinstance(a, dict)]
        answer = result.get("answer")
        if not isinstance(answer, dict):
            raise RuntimeError("model returned no answer")
        if not answers:
            answers = [answer]
        return {
            "ok": True,
            "model": self.spec.id,
            "model_title": self.spec.title,
            "engine": "captchakraken-llamacpp",
            "size": list(result.get("size") or [image.width, image.height]),
            "answer": answer,
            "actions": answers,
            "text_mode": bool(text_mode),
        }

    def close(self) -> None:
        self._closed = True
        service = self._service
        self._service = None
        if service is not None:
            try:
                service.close()
            except Exception:  # noqa: BLE001
                pass


class TextOcrEngine:
    """Optional ONNX text-CAPTCHA engine using the pinned PP-OCRv6 model."""

    def __init__(self, model_id: str = "ppocrv6-medium-onnx", manager: Optional[ModelManager] = None):
        self.model_id = model_id
        self.spec = get_model(model_id)
        self.manager = manager or ModelManager()
        self._lock = threading.Lock()
        self._engine = None

    def _load(self):
        if self._engine is not None:
            return self._engine
        if not self.manager.is_installed(self.model_id):
            raise EngineNotReady(f"Model {self.model_id} is not downloaded yet.")
        from .onnx_ocr import PpOcrOnnxEngine
        folder = self.manager.model_dir(self.model_id)
        self._engine = PpOcrOnnxEngine(folder / "model_fp16.onnx", folder / "character_list.txt")
        return self._engine

    def solve(self, image_bytes: bytes, *, text_mode: bool = False,
              avoid: Optional[List[Dict[str, Any]]] = None) -> Dict[str, Any]:
        from PIL import Image

        with self._lock:
            engine = self._load()
            image = Image.open(io.BytesIO(image_bytes)).convert("RGB")
            text, confidence = engine.recognize(image)
        if not text:
            raise RuntimeError("OCR returned no text")
        return {
            "ok": True,
            "model": self.spec.id,
            "model_title": self.spec.title,
            "engine": "onnx-ppocrv6",
            "size": [image.width, image.height],
            "answer": {"action": "type", "text": text, "checks": {"confidence": round(confidence, 4)}},
            "actions": [{"action": "type", "text": text, "checks": {"confidence": round(confidence, 4)}}],
            "text_mode": True,
        }

    def close(self) -> None:
        if self._engine is not None:
            try:
                self._engine.close()
            except Exception:  # noqa: BLE001
                pass
            self._engine = None


class FakeEngine:
    """Deterministic engine for tests and smoke runs."""

    def __init__(self, answer: Optional[Dict[str, Any]] = None, model_id: str = "fake"):
        self.answer = answer or {"action": "type", "text": "ABCD", "checks": {"action_p": 1.0}}
        self.model_id = model_id
        self.closed = False

    def solve(self, image_bytes: bytes, *, text_mode: bool = False,
              avoid: Optional[List[Dict[str, Any]]] = None) -> Dict[str, Any]:
        if self.closed:
            raise EngineNotReady("engine is closed")
        return {
            "ok": True,
            "model": self.model_id,
            "model_title": "Fake test model",
            "engine": "fake",
            "size": [320, 120],
            "answer": self.answer,
            "actions": [self.answer],
            "text_mode": bool(text_mode),
        }

    def close(self) -> None:
        self.closed = True
