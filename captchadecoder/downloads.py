"""Resumable, SHA-256 verified model downloads."""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import sys
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Dict, Iterable, Optional

from .config import _exe_dir as _app_dir, data_dir, models_dir
from .model_registry import (
    ModelFile,
    ModelSpec,
    POINTER_STATES_LINUX_SHA256,
    POINTER_STATES_LINUX_URL,
    get_model,
)

MAX_CHUNK = 256 * 1024


class DownloadError(RuntimeError):
    pass


@dataclass
class DownloadState:
    model_id: str
    status: str = "idle"  # idle, downloading, verifying, ready, error, cancelled
    downloaded: int = 0
    total: int = 0
    file: str = ""
    error: str = ""
    updated_at: float = field(default_factory=time.time)

    def as_dict(self) -> Dict:
        return {
            "model_id": self.model_id,
            "status": self.status,
            "downloaded": self.downloaded,
            "total": self.total,
            "percent": round(self.downloaded * 100.0 / self.total, 1) if self.total else 0.0,
            "file": self.file,
            "error": self.error,
            "updated_at": self.updated_at,
        }


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _fetch_into(url: str, dest: Path, expected_size: int, expected_sha: str,
                on_bytes: Callable[[int], None], cancel: threading.Event,
                retries: int = 3) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_name(dest.name + ".part")
    attempt = 0
    while True:
        if cancel.is_set():
            raise DownloadError("cancelled")
        try:
            have = tmp.stat().st_size if tmp.exists() else 0
            if have > expected_size:
                tmp.unlink(missing_ok=True)
                have = 0
            headers = {"User-Agent": "PerfectOfflineCaptchaDecoder/1.0"}
            if have:
                headers["Range"] = f"bytes={have}-"
            req = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(req, timeout=60) as resp:
                if have and resp.status != 206:
                    have = 0
                    tmp.unlink(missing_ok=True)
                mode = "ab" if have else "wb"
                with tmp.open(mode) as out:
                    while True:
                        if cancel.is_set():
                            raise DownloadError("cancelled")
                        chunk = resp.read(MAX_CHUNK)
                        if not chunk:
                            break
                        out.write(chunk)
                        have += len(chunk)
                        if have > expected_size:
                            raise DownloadError(f"download exceeded expected size for {dest.name}")
                        on_bytes(len(chunk))
            if tmp.stat().st_size != expected_size:
                raise DownloadError(
                    f"size mismatch for {dest.name}: got {tmp.stat().st_size}, expected {expected_size}"
                )
            actual = sha256_file(tmp)
            if actual.lower() != expected_sha.lower():
                tmp.unlink(missing_ok=True)
                raise DownloadError(f"SHA-256 mismatch for {dest.name}: {actual}")
            os.replace(tmp, dest)
            return
        except DownloadError as exc:
            if "cancelled" in str(exc):
                raise
            attempt += 1
            if attempt > retries:
                raise
            time.sleep(min(2 ** attempt, 10))
        except (urllib.error.URLError, OSError, TimeoutError) as exc:
            attempt += 1
            if attempt > retries:
                raise DownloadError(f"failed to download {dest.name}: {exc}") from exc
            time.sleep(min(2 ** attempt, 10))


class ModelManager:
    """Downloads and verifies the selected model into the user data directory."""

    def __init__(self, root: Optional[Path] = None, fetcher=_fetch_into):
        self.root = Path(root) if root else models_dir()
        self._fetcher = fetcher
        self._lock = threading.Lock()
        self._states: Dict[str, DownloadState] = {}
        self._cancels: Dict[str, threading.Event] = {}
        self._threads: Dict[str, threading.Thread] = {}

    def model_dir(self, model_id: str) -> Path:
        return self.root / model_id

    def is_installed(self, model_id: str) -> bool:
        spec = get_model(model_id)
        base = self.model_dir(model_id)
        for f in spec.files:
            p = base / f.dest
            if not p.is_file() or p.stat().st_size != f.size:
                return False
        return self._marker_matches(spec, base)

    def _marker_matches(self, spec: ModelSpec, base: Path) -> bool:
        marker = base / ".verified.json"
        try:
            data = json.loads(marker.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return False
        return data.get("id") == spec.id and data.get("sha256") == {f.dest: f.sha256 for f in spec.files}

    def verify_installed(self, model_id: str) -> bool:
        spec = get_model(model_id)
        base = self.model_dir(model_id)
        for f in spec.files:
            p = base / f.dest
            if not p.is_file() or p.stat().st_size != f.size:
                return False
            if sha256_file(p).lower() != f.sha256.lower():
                return False
        self._write_marker(spec, base)
        return True

    def _write_marker(self, spec: ModelSpec, base: Path) -> None:
        base.mkdir(parents=True, exist_ok=True)
        marker = base / ".verified.json"
        tmp = marker.with_suffix(".tmp")
        tmp.write_text(
            json.dumps(
                {
                    "id": spec.id,
                    "sha256": {f.dest: f.sha256 for f in spec.files},
                    "license": spec.license_weights,
                    "source": spec.source_url,
                },
                indent=2,
            ),
            encoding="utf-8",
        )
        os.replace(tmp, marker)

    def state(self, model_id: str) -> DownloadState:
        with self._lock:
            state = self._states.get(model_id)
            if state is None:
                state = DownloadState(model_id=model_id)
                if self.is_installed(model_id):
                    spec = get_model(model_id)
                    state.status = "ready"
                    state.total = spec.total_bytes
                    state.downloaded = spec.total_bytes
                self._states[model_id] = state
            return state

    def start_download(self, model_id: str) -> bool:
        get_model(model_id)  # validate early
        if self.is_installed(model_id):
            with self._lock:
                self._states[model_id] = DownloadState(
                    model_id=model_id, status="ready",
                    downloaded=get_model(model_id).total_bytes,
                    total=get_model(model_id).total_bytes,
                )
            return False
        with self._lock:
            if self._threads.get(model_id) and self._threads[model_id].is_alive():
                return False
            cancel = threading.Event()
            self._cancels[model_id] = cancel
            state = DownloadState(model_id=model_id, status="downloading")
            spec = get_model(model_id)
            state.total = spec.total_bytes
            self._states[model_id] = state
            thread = threading.Thread(target=self._run_download, args=(model_id, cancel), daemon=True)
            self._threads[model_id] = thread
            thread.start()
        return True

    def cancel_download(self, model_id: str) -> None:
        with self._lock:
            ev = self._cancels.get(model_id)
            if ev:
                ev.set()

    def wait(self, model_id: str, timeout: Optional[float] = None) -> DownloadState:
        thread = self._threads.get(model_id)
        if thread:
            thread.join(timeout)
        return self.state(model_id)

    def _run_download(self, model_id: str, cancel: threading.Event) -> None:
        spec = get_model(model_id)
        base = self.model_dir(model_id)
        state = self.state(model_id)
        try:
            base.mkdir(parents=True, exist_ok=True)
            done = 0
            for f in spec.files:
                if cancel.is_set():
                    raise DownloadError("cancelled")
                if f.role == "processor" and f.size == 0:
                    pass
                dest = base / f.dest
                if dest.is_file() and dest.stat().st_size == f.size and sha256_file(dest).lower() == f.sha256.lower():
                    done += f.size
                    state.downloaded = done
                    continue
                state.file = f.dest

                def add(n: int, _done=done) -> None:
                    state.downloaded = _done + n
                    state.updated_at = time.time()

                self._fetcher(f.url, dest, f.size, f.sha256, add, cancel)
                done += f.size
                state.downloaded = done
            state.status = "verifying"
            state.file = ""
            if not self.verify_installed(model_id):
                raise DownloadError("downloaded files failed verification")
            state.status = "ready"
            state.error = ""
            state.updated_at = time.time()
        except DownloadError as exc:
            state.status = "cancelled" if str(exc) == "cancelled" else "error"
            state.error = "" if state.status == "cancelled" else str(exc)
            state.updated_at = time.time()
        except Exception as exc:  # noqa: BLE001 - surface a typed error to UI/API
            state.status = "error"
            state.error = str(exc)
            state.updated_at = time.time()

    def remove(self, model_id: str) -> None:
        shutil.rmtree(self.model_dir(model_id), ignore_errors=True)
        with self._lock:
            self._states.pop(model_id, None)


def ensure_pointer_states(dest_dir: Optional[Path] = None,
                          fetcher=_fetch_into,
                          platform: Optional[str] = None,
                          cancel: Optional[threading.Event] = None) -> Path:
    """Return the local ``pointer_states`` helper, downloading the pinned Linux build.

    On Windows/macOS a prebuilt binary can be placed beside the application or
    built from ``native/pointer_states`` (see its README).
    """
    platform = platform or sys.platform
    binary_name = "pointer_states.exe" if platform == "win32" else "pointer_states"
    search_dirs = []
    if dest_dir:
        search_dirs.append(Path(dest_dir))
    else:
        search_dirs.append(data_dir() / "bin")
    exe_dir = _app_dir()
    search_dirs.extend([exe_dir, exe_dir / "bin"])
    bundle_dir = getattr(sys, "_MEIPASS", None)
    if bundle_dir:
        search_dirs.extend([Path(bundle_dir), Path(bundle_dir) / "bin"])
    for d in search_dirs:
        cand = d / binary_name
        if cand.is_file() and os.access(cand, os.X_OK):
            return cand
    target_dir = Path(dest_dir) if dest_dir else data_dir() / "bin"
    target = target_dir / binary_name
    if platform.startswith("linux"):
        target_dir.mkdir(parents=True, exist_ok=True)
        if target.exists():
            target.unlink()
        cancel = cancel or threading.Event()
        _fetch_into(POINTER_STATES_LINUX_URL, target, _pointer_size(), POINTER_STATES_LINUX_SHA256,
                    lambda _n: None, cancel)
        target.chmod(0o755)
        return target
    raise DownloadError(
        "pointer_states binary is not bundled for this platform. "
        "Build native/pointer_states and place it in the data bin directory."
    )


def _pointer_size() -> int:
    # The upstream release asset size was 55,800,000+ bytes; obtain exact from
    # constant when pinned, otherwise let the fetcher learn from Content-Length.
    from .model_registry import POINTER_STATES_LINUX_SIZE
    return POINTER_STATES_LINUX_SIZE
