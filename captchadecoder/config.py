"""Local data paths and persisted settings.

Everything stays inside the per-user data directory unless the application
runs in portable mode (a ``portable.txt`` file beside the executable).  No
network destination beyond the explicitly pinned Hugging Face / GitHub URLs in
:mod:`captchadecoder.model_registry` is ever used.
"""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path
from typing import Any, Dict

from . import APP_ID

DEFAULT_PORT = 8790
DEFAULT_MODEL = "captchakraken-midnight-v2-q4"
DEFAULT_SETTINGS: Dict[str, Any] = {
    "port": DEFAULT_PORT,
    "model": DEFAULT_MODEL,
    "auto_solve": True,
    "auto_download": True,
    "threads": 4,
    "gpu": False,
}


def _exe_dir() -> Path:
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parent.parent


def is_portable() -> bool:
    return (_exe_dir() / "portable.txt").is_file()


def data_dir() -> Path:
    override = os.getenv("CAPTCHA_DECODER_DATA_DIR", "").strip()
    if override:
        return Path(override).expanduser().resolve()
    if is_portable():
        return _exe_dir() / "data"
    if sys.platform == "win32":
        base = os.getenv("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / APP_ID
    if sys.platform == "darwin":
        return Path.home() / "Library" / "Application Support" / APP_ID
    base = os.getenv("XDG_DATA_HOME") or str(Path.home() / ".local" / "share")
    return Path(base) / APP_ID


def models_dir() -> Path:
    return data_dir() / "models"


def settings_path() -> Path:
    return data_dir() / "settings.json"


def load_settings() -> Dict[str, Any]:
    settings = dict(DEFAULT_SETTINGS)
    try:
        raw = json.loads(settings_path().read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return settings
    if isinstance(raw, dict):
        if isinstance(raw.get("port"), int) and 1024 <= raw["port"] <= 65535:
            settings["port"] = raw["port"]
        if isinstance(raw.get("model"), str) and raw["model"].strip():
            settings["model"] = raw["model"].strip()
        for key in ("auto_solve", "auto_download", "gpu"):
            if isinstance(raw.get(key), bool):
                settings[key] = raw[key]
        if isinstance(raw.get("threads"), int) and 1 <= raw["threads"] <= 64:
            settings["threads"] = raw["threads"]
    return settings


def save_settings(settings: Dict[str, Any]) -> None:
    data_dir().mkdir(parents=True, exist_ok=True)
    tmp = settings_path().with_suffix(".json.tmp")
    tmp.write_text(json.dumps(settings, indent=2, ensure_ascii=False), encoding="utf-8")
    os.replace(tmp, settings_path())
