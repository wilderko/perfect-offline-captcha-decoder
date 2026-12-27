"""Loopback-only HTTP API used by the browser extensions and the desktop UI."""

from __future__ import annotations

import base64
import binascii
import json
import math
import re
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Callable, Dict, Optional, Tuple
from urllib.parse import urlparse

from . import APP_NAME, __version__
from .config import DEFAULT_PORT, load_settings
from .downloads import DownloadError, ModelManager
from .engine import CaptchaEngine, EngineNotReady, KrakenPointerEngine, TextOcrEngine
from .model_registry import DESKTOP_MODELS, MODELS, get_model

MAX_BODY_BYTES = 12 * 1024 * 1024
MAX_IMAGE_BYTES = 10 * 1024 * 1024
ALLOWED_ORIGIN_PREFIXES = ("chrome-extension://", "moz-extension://", "safari-web-extension://")
LOCAL_HOSTS = {"127.0.0.1", "localhost", "::1", "[::1]"}

BASE64_RE = re.compile(r"^[A-Za-z0-9+/=\s]+$")


def is_allowed_origin(origin: Optional[str]) -> bool:
    if not origin:
        return True
    if origin.startswith(ALLOWED_ORIGIN_PREFIXES):
        return True
    try:
        u = urlparse(origin)
        return u.scheme == "http" and (u.hostname or "").lower() in LOCAL_HOSTS
    except ValueError:
        return False


def decode_image_payload(payload: Dict[str, Any]) -> bytes:
    raw = payload.get("image")
    if not isinstance(raw, str) or not raw.strip():
        raise ValueError("missing base64 image")
    if raw.startswith("data:"):
        comma = raw.find(",")
        if comma < 0:
            raise ValueError("invalid data URL")
        raw = raw[comma + 1:]
    raw = "".join(raw.split())
    if len(raw) > int(MAX_IMAGE_BYTES * 1.4):
        raise ValueError("image is too large")
    if not BASE64_RE.match(raw):
        raise ValueError("invalid base64 image")
    try:
        data = base64.b64decode(raw, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise ValueError("invalid base64 image") from exc
    if not data:
        raise ValueError("empty image")
    if len(data) > MAX_IMAGE_BYTES:
        raise ValueError("image is too large")
    return data


_humanize_lock = threading.Lock()
_humanize_motions: Dict[str, Any] = {}


def humanize_trajectory(payload: Dict[str, Any]) -> Dict[str, Any]:
    """Human mouse path between two viewport points.

    Uses CaptchaKraken's myuri motion model (recorded human movement profiles and
    timing) so the browser extension plays the same trained trajectories the
    desktop solver uses. Falls back to an error the extension handles locally if
    the optional humanization stack is unavailable.
    """
    def point(name: str):
        value = payload.get(name)
        if not isinstance(value, (list, tuple)) or len(value) != 2:
            raise ValueError(f"{name} must be [x, y]")
        try:
            x, y = float(value[0]), float(value[1])
        except (TypeError, ValueError) as exc:
            raise ValueError(f"{name} must contain numbers") from exc
        if not (math.isfinite(x) and math.isfinite(y)):
            raise ValueError(f"{name} must be finite")
        if abs(x) > 20000 or abs(y) > 20000:
            raise ValueError(f"{name} is out of range")
        return x, y

    start = point("from")
    end = point("to")
    if math.hypot(end[0] - start[0], end[1] - start[1]) > 6000:
        raise ValueError("move is too long")
    speed = str(payload.get("speed") or "human").lower()
    if speed not in ("human", "fast"):
        speed = "human"
    try:
        from captchakraken import humanize as H
    except Exception as exc:  # noqa: BLE001
        raise RuntimeError("humanizer unavailable") from exc
    with _humanize_lock:
        motion = _humanize_motions.get(speed)
        if motion is None:
            try:
                motion = H.Motion(speed=H.Speed(speed))
            except Exception:
                motion = H.Motion()
            _humanize_motions[speed] = motion
        points, timings = H.trajectory(start, end, motion)
    out = []
    for (x, y), t in zip(points, timings):
        if len(out) >= 4000:
            break
        out.append([round(float(x), 2), round(float(y), 2), round(float(t), 1)])
    if not out:
        out = [[end[0], end[1], 0.0]]
    return {"ok": True, "engine": "captchakraken-myuri", "points": out}


class DecoderService:
    """Holds the selected engine and download state; shared by UI and HTTP."""

    def __init__(self, manager: Optional[ModelManager] = None,
                 engine_factory: Optional[Callable[[str], CaptchaEngine]] = None,
                 settings: Optional[Dict[str, Any]] = None):
        self.settings = settings if settings is not None else load_settings()
        self.manager = manager or ModelManager()
        self._engine_factory = engine_factory
        self._engine: Optional[CaptchaEngine] = None
        self._engine_for: Optional[str] = None
        self._lock = threading.Lock()

    @property
    def model_id(self) -> str:
        model_id = str(self.settings.get("model") or "captchakraken-midnight-v2-q4")
        return model_id if model_id in MODELS else "captchakraken-midnight-v2-q4"

    def _create_engine(self, model_id: str) -> CaptchaEngine:
        if self._engine_factory:
            return self._engine_factory(model_id)
        spec = get_model(model_id)
        if spec.family == "ppocr":
            return TextOcrEngine(model_id, self.manager)
        return KrakenPointerEngine(
            model_id,
            self.manager,
            threads=int(self.settings.get("threads") or 4),
            gpu=bool(self.settings.get("gpu")),
        )

    def engine(self) -> CaptchaEngine:
        model_id = self.model_id
        with self._lock:
            if self._engine is None or self._engine_for != model_id:
                if self._engine is not None:
                    self._engine.close()
                self._engine = self._create_engine(model_id)
                self._engine_for = model_id
            return self._engine

    def model_status(self) -> Dict[str, Any]:
        model_id = self.model_id
        installed = self.manager.is_installed(model_id)
        state = self.manager.state(model_id)
        return {
            "id": model_id,
            "installed": installed,
            "download": state.as_dict(),
            "models": [
                {
                    "id": m.id,
                    "title": m.title,
                    "description": m.description,
                    "license": m.license_weights,
                    "size_bytes": m.total_bytes,
                    "download_gb": m.download_gb,
                    "selected": m.id == model_id,
                }
                for m in DESKTOP_MODELS
            ],
        }

    def start_download(self, model_id: Optional[str] = None) -> Dict[str, Any]:
        target = model_id or self.model_id
        get_model(target)
        started = self.manager.start_download(target)
        return {"ok": True, "started": started, "download": self.manager.state(target).as_dict()}

    def solve(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        image = decode_image_payload(payload)
        avoid = payload.get("avoid") or []
        if not isinstance(avoid, list) or len(avoid) > 32 or not all(isinstance(a, dict) for a in avoid):
            raise ValueError("avoid must be a list of at most 32 actions")
        text_mode = bool(payload.get("text_mode"))
        try:
            result = self.engine().solve(image, text_mode=text_mode, avoid=avoid)
        except EngineNotReady as exc:
            raise RuntimeError(str(exc)) from exc
        result["ok"] = True
        result.setdefault("image_bytes", len(image))
        return result

    def close(self) -> None:
        with self._lock:
            if self._engine is not None:
                self._engine.close()
                self._engine = None
                self._engine_for = None


class ApiServer:
    def __init__(self, service: DecoderService, host: str = "127.0.0.1", port: int = DEFAULT_PORT):
        if host not in LOCAL_HOSTS:
            raise ValueError("server must bind to loopback")
        self.service = service
        self.host = host
        self.port = port
        self._httpd: Optional[ThreadingHTTPServer] = None
        self._thread: Optional[threading.Thread] = None

    @property
    def base_url(self) -> str:
        return f"http://127.0.0.1:{self.port}"

    def start(self) -> None:
        service = self.service

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, fmt, *args):
                return

            def _cors(self):
                origin = self.headers.get("Origin")
                if origin and is_allowed_origin(origin):
                    self.send_header("Access-Control-Allow-Origin", origin)
                    self.send_header("Vary", "Origin")
                    self.send_header("Access-Control-Allow-Headers", "Content-Type")
                    self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")

            def _send(self, code: int, obj: Dict[str, Any]):
                raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
                self.send_response(code)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.send_header("Cache-Control", "no-store")
                self._cors()
                self.end_headers()
                self.wfile.write(raw)

            def _origin_ok(self) -> bool:
                return is_allowed_origin(self.headers.get("Origin"))

            def do_OPTIONS(self):  # noqa: N802
                if not self._origin_ok():
                    return self._send(403, {"ok": False, "error": "origin not allowed"})
                self.send_response(204)
                self._cors()
                self.send_header("Content-Length", "0")
                self.end_headers()

            def do_GET(self):  # noqa: N802
                if not self._origin_ok():
                    return self._send(403, {"ok": False, "error": "origin not allowed"})
                path = urlparse(self.path).path.rstrip("/") or "/"
                if path in ("/", "/api/health", "/health"):
                    return self._send(200, {"ok": True, "app": APP_NAME, "version": __version__})
                if path == "/api/bootstrap":
                    status = service.model_status()
                    return self._send(200, {
                        "ok": True,
                        "app": APP_NAME,
                        "app_id": "captchadecoder",
                        "version": __version__,
                        "port": self.server.server_address[1],
                        "model": status,
                    })
                if path == "/api/models":
                    return self._send(200, {"ok": True, "model": service.model_status()})
                if path == "/api/models/status":
                    return self._send(200, {"ok": True, "download": service.manager.state(service.model_id).as_dict()})
                return self._send(404, {"ok": False, "error": "not found"})

            def do_POST(self):  # noqa: N802
                if not self._origin_ok():
                    return self._send(403, {"ok": False, "error": "origin not allowed"})
                length = int(self.headers.get("Content-Length") or 0)
                if length <= 0 or length > MAX_BODY_BYTES:
                    return self._send(413 if length > MAX_BODY_BYTES else 400,
                                      {"ok": False, "error": "invalid request body size"})
                raw = self.rfile.read(length)
                try:
                    payload = json.loads(raw.decode("utf-8"))
                    if not isinstance(payload, dict):
                        raise ValueError("body must be a JSON object")
                except (ValueError, UnicodeDecodeError) as exc:
                    return self._send(400, {"ok": False, "error": f"invalid JSON: {exc}"})
                path = urlparse(self.path).path.rstrip("/")
                if path == "/api/solve":
                    try:
                        result = service.solve(payload)
                    except ValueError as exc:
                        return self._send(400, {"ok": False, "error": str(exc)})
                    except RuntimeError as exc:
                        return self._send(503, {"ok": False, "error": str(exc), "model_not_ready": True})
                    except Exception as exc:  # noqa: BLE001
                        return self._send(500, {"ok": False, "error": f"solve failed: {exc}"})
                    return self._send(200, result)
                if path == "/api/humanize":
                    try:
                        result = humanize_trajectory(payload)
                    except ValueError as exc:
                        return self._send(400, {"ok": False, "error": str(exc)})
                    except RuntimeError as exc:
                        return self._send(503, {"ok": False, "error": str(exc)})
                    return self._send(200, result)
                if path == "/api/models/download":
                    model_id = payload.get("id")
                    if model_id is not None and not isinstance(model_id, str):
                        return self._send(400, {"ok": False, "error": "invalid model id"})
                    try:
                        result = service.start_download(model_id)
                    except KeyError as exc:
                        return self._send(404, {"ok": False, "error": str(exc)})
                    return self._send(200, result)
                return self._send(404, {"ok": False, "error": "not found"})

        class Server(ThreadingHTTPServer):
            daemon_threads = True
            allow_reuse_address = True

        self._httpd = Server((self.host, self.port), Handler)
        self.port = self._httpd.server_address[1]
        self._thread = threading.Thread(target=self._httpd.serve_forever, daemon=True)
        self._thread.start()

    def close(self) -> None:
        if self._httpd is not None:
            self._httpd.shutdown()
            self._httpd.server_close()
            self._httpd = None
        if self._thread is not None:
            self._thread.join(timeout=3)
            self._thread = None


def pick_free_port(start: int = DEFAULT_PORT, host: str = "127.0.0.1") -> int:
    for port in range(start, start + 10):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                s.bind((host, port))
                return port
            except OSError:
                continue
    raise OSError("no free loopback port")
