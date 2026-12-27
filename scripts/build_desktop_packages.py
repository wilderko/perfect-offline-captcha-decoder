#!/usr/bin/env python3
"""Build clean release archives for Linux, macOS, Windows and browser extensions."""

from __future__ import annotations

import json
import os
import stat
import sys
import tarfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from captchadecoder import __version__ as VERSION  # noqa: E402

DIST = ROOT / "dist"

COMMON_DIRS = ["captchadecoder"]
COMMON_FILES = ["requirements.txt", "pyproject.toml", "README.md", "LICENSE", "CHANGELOG.md", "assets/icon.png"]
EXCLUDED = {"__pycache__", ".DS_Store", "STORE_SUBMISSION.md"}


def _iter_tree(base: Path):
    for p in sorted(base.rglob("*")):
        if any(part in EXCLUDED for part in p.parts) or p.suffix == ".pyc":
            continue
        if p.is_file():
            yield p


def _collect_common():
    out = []
    for d in COMMON_DIRS:
        for f in _iter_tree(ROOT / d):
            out.append((f, f.relative_to(ROOT).as_posix()))
    for rel in COMMON_FILES:
        f = ROOT / rel
        if f.is_file():
            out.append((f, rel))
    return out


def build_linux() -> Path:
    DIST.mkdir(parents=True, exist_ok=True)
    archive = DIST / f"perfect-offline-captcha-decoder-v{VERSION}-linux.tar.gz"
    prefix = f"perfect-offline-captcha-decoder-v{VERSION}-linux"
    files = _collect_common()
    for rel in ["run.sh", "run_desktop.py", "linux/install.sh", "linux/install-linux-app.sh",
                "linux/captcha-decoder.svg", "browser-extension"]:
        p = ROOT / rel
        if p.is_file():
            files.append((p, rel))
        elif p.is_dir():
            for f in _iter_tree(p):
                files.append((f, f.relative_to(ROOT).as_posix()))
    with tarfile.open(archive, "w:gz") as tf:
        for src, rel in files:
            info = tf.gettarinfo(str(src), arcname=f"{prefix}/{rel}")
            if rel.endswith(".sh") or rel == "run_desktop.py":
                info.mode = 0o755
            else:
                info.mode = 0o644
            with src.open("rb") as fh:
                tf.addfile(info, fh)
    return archive


def _add_zip_file(zf: zipfile.ZipFile, src: Path, arcname: str, executable: bool = False) -> None:
    zi = zipfile.ZipInfo(arcname)
    zi.compress_type = zipfile.ZIP_DEFLATED
    zi.external_attr = ((0o100755 if executable else 0o100644) << 16)
    zf.writestr(zi, src.read_bytes())


def build_macos() -> Path:
    DIST.mkdir(parents=True, exist_ok=True)
    archive = DIST / f"perfect-offline-captcha-decoder-v{VERSION}-macos.zip"
    prefix = f"perfect-offline-captcha-decoder-v{VERSION}-macos"
    common = _collect_common()
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for src, rel in common:
            _add_zip_file(zf, src, f"{prefix}/{rel}")
        for rel in ["run.sh", "run_desktop.py", "macos/install-macos.sh",
                    "macos/Perfect Offline Captcha Decoder.app/Contents/Info.plist"]:
            p = ROOT / rel
            if p.is_file():
                _add_zip_file(zf, p, f"{prefix}/{rel}", executable=rel.endswith(".sh") or rel == "run_desktop.py")
        for f in _iter_tree(ROOT / "browser-extension"):
            _add_zip_file(zf, f, f"{prefix}/{f.relative_to(ROOT).as_posix()}")
    return archive


def build_windows() -> Path:
    DIST.mkdir(parents=True, exist_ok=True)
    archive = DIST / f"perfect-offline-captcha-decoder-v{VERSION}-windows.zip"
    prefix = f"perfect-offline-captcha-decoder-v{VERSION}-windows"
    common = _collect_common()
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for src, rel in common:
            _add_zip_file(zf, src, f"{prefix}/{rel}")
        for rel in ["run_desktop.py", "windows/install-windows.ps1", "windows/CaptchaDecoder.bat",
                    "windows/README-PORTABLE.txt"]:
            p = ROOT / rel
            if p.is_file():
                _add_zip_file(zf, p, f"{prefix}/{rel}")
        for f in _iter_tree(ROOT / "browser-extension"):
            _add_zip_file(zf, f, f"{prefix}/{f.relative_to(ROOT).as_posix()}")
    return archive


def build_browser_extension() -> Path:
    """Chrome/Brave/Edge MV3 zip (zero Chrome-only keys removed for CWS)."""
    DIST.mkdir(parents=True, exist_ok=True)
    archive = DIST / f"perfect-offline-captcha-decoder-browser-extension-v{VERSION}.zip"
    ext_dir = ROOT / "browser-extension"
    manifest = json.loads((ext_dir / "manifest.json").read_text(encoding="utf-8"))
    manifest["version"] = VERSION
    manifest.pop("browser_specific_settings", None)
    manifest.setdefault("background", {}).pop("scripts", None)
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("manifest.json", json.dumps(manifest, indent=2, ensure_ascii=False))
        for f in _iter_tree(ext_dir):
            if f.name == "manifest.json" or f.name == "STORE_SUBMISSION.md":
                continue
            _add_zip_file(zf, f, f.relative_to(ext_dir).as_posix())
    return archive


def build_chrome_extension() -> Path:
    DIST.mkdir(parents=True, exist_ok=True)
    archive = DIST / f"perfect-offline-captcha-decoder-chrome-extension-v{VERSION}.zip"
    ext_dir = ROOT / "browser-extension"
    manifest = json.loads((ext_dir / "manifest.json").read_text(encoding="utf-8"))
    manifest["version"] = VERSION
    manifest.pop("browser_specific_settings", None)
    manifest.setdefault("background", {}).pop("scripts", None)
    manifest.pop("commands", None)
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("manifest.json", json.dumps(manifest, indent=2, ensure_ascii=False))
        for f in _iter_tree(ext_dir):
            if f.name in ("manifest.json", "STORE_SUBMISSION.md"):
                continue
            _add_zip_file(zf, f, f.relative_to(ext_dir).as_posix())
    return archive


def build_firefox_extension() -> Path:
    """Firefox/LibreWolf MV3 XPI without Chrome-only service_worker key."""
    DIST.mkdir(parents=True, exist_ok=True)
    archive = DIST / f"perfect-offline-captcha-decoder-firefox-extension-v{VERSION}.xpi"
    ext_dir = ROOT / "browser-extension"
    manifest = json.loads((ext_dir / "manifest.json").read_text(encoding="utf-8"))
    manifest["version"] = VERSION
    manifest.setdefault("background", {}).pop("service_worker", None)
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("manifest.json", json.dumps(manifest, indent=2, ensure_ascii=False))
        for f in _iter_tree(ext_dir):
            if f.name in ("manifest.json", "STORE_SUBMISSION.md"):
                continue
            _add_zip_file(zf, f, f.relative_to(ext_dir).as_posix())
    return archive


def main() -> int:
    built = [
        build_linux(),
        build_macos(),
        build_windows(),
        build_browser_extension(),
        build_chrome_extension(),
        build_firefox_extension(),
    ]
    for fn in built:
        print(f"Built {fn.name} ({fn.stat().st_size / 1024:.1f} KB)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
