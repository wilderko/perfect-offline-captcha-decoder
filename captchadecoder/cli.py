"""Command line entry points."""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
from pathlib import Path
from typing import List, Optional

from . import APP_NAME, __version__
from .config import DEFAULT_PORT, load_settings
from .downloads import ModelManager
from .engine import FakeEngine
from .model_registry import DESKTOP_MODELS, MODELS, get_model
from .server import ApiServer, DecoderService, pick_free_port


def _service(model: Optional[str] = None, fake: bool = False) -> DecoderService:
    settings = load_settings()
    if model:
        settings["model"] = model
    manager = ModelManager()
    factory = (lambda _mid: FakeEngine()) if fake else None
    return DecoderService(manager=manager, engine_factory=factory, settings=settings)


def maybe_auto_download(service: DecoderService) -> Optional[str]:
    if os.getenv("CAPTCHA_DECODER_AUTO_DOWNLOAD", "1") == "0":
        return None
    if not service.settings.get("auto_download", True):
        return None
    model_id = service.model_id
    if service.manager.is_installed(model_id):
        return None
    service.start_download(model_id)
    return model_id


def cmd_models(_args) -> int:
    manager = ModelManager()
    for m in DESKTOP_MODELS:
        installed = manager.is_installed(m.id)
        print(f"{m.id}\t{m.title}\t{m.download_gb} GB\t{m.license_weights}\t{'installed' if installed else 'not downloaded'}")
    return 0


def cmd_download(args) -> int:
    manager = ModelManager()
    model_id = args.model or load_settings()["model"]
    get_model(model_id)
    if manager.is_installed(model_id):
        print(f"{model_id} is already installed.")
        return 0
    manager.start_download(model_id)
    last = ""
    while True:
        state = manager.state(model_id)
        line = f"{state.status} {state.percent:.1f}% {state.file} {state.error}".strip()
        if line != last:
            print(line, flush=True)
            last = line
        if state.status in ("ready", "error", "cancelled"):
            return 0 if state.status == "ready" else 1
        if not args.wait:
            # Without --wait, keep streaming until done only when attached to a terminal.
            if not sys.stdout.isatty():
                return 0
        time.sleep(0.5)


def cmd_solve(args) -> int:
    from .server import decode_image_payload

    path = Path(args.image)
    if not path.is_file():
        print(f"Image not found: {path}", file=sys.stderr)
        return 2
    service = _service(model=args.model)
    try:
        import base64
        result = service.solve({
            "image": base64.b64encode(path.read_bytes()).decode("ascii"),
            "text_mode": bool(args.text),
        })
    except Exception as exc:  # noqa: BLE001
        print(f"Error: {exc}", file=sys.stderr)
        return 1
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    else:
        ans = result.get("answer") or {}
        if ans.get("action") == "type":
            print(ans.get("text", ""))
        else:
            print(json.dumps(ans, ensure_ascii=False))
    return 0


def cmd_serve(args) -> int:
    service = _service(model=args.model)
    port = args.port or load_settings().get("port", DEFAULT_PORT)
    if not args.port:
        try:
            port = pick_free_port(port)
        except OSError:
            port = pick_free_port(DEFAULT_PORT)
    server = ApiServer(service, port=port)
    server.start()
    print(f"{APP_NAME} {__version__} listening on {server.base_url}", flush=True)
    if not args.no_auto_download:
        started = maybe_auto_download(service)
        if started:
            print(f"Downloading model {started} in the background...", flush=True)
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        pass
    finally:
        server.close()
        service.close()
    return 0


def cmd_smoke_test(_args) -> int:
    import base64
    import json
    import threading
    import urllib.request

    service = DecoderService(manager=ModelManager(), engine_factory=lambda _m: FakeEngine(), settings={"model": "fake"})
    server = ApiServer(service, port=0)
    server.start()
    try:
        with urllib.request.urlopen(server.base_url + "/api/bootstrap", timeout=5) as resp:
            boot = json.loads(resp.read().decode())
        if boot.get("app_id") != "captchadecoder":
            raise RuntimeError("unexpected bootstrap response")
        tiny_png = base64.b64encode(
            b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
            b"\x08\x06\x00\x00\x00\x1f\x15\xc4\x89\x00\x00\x00\rIDATx\x9cc\xf8\xcf\xc0"
            b"\x00\x00\x03\x01\x01\x00\x18\xdd\x8d\xb0\x00\x00\x00\x00IEND\xaeB`\x82"
        ).decode()
        req = urllib.request.Request(
            server.base_url + "/api/solve",
            data=json.dumps({"image": tiny_png}).encode(),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=5) as resp:
            solved = json.loads(resp.read().decode())
        if not solved.get("ok"):
            raise RuntimeError("solve smoke test failed")
        print("smoke-test ok")
        return 0
    finally:
        server.close()
        service.close()


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(prog="captcha-decoder", description=APP_NAME)
    parser.add_argument("--version", action="version", version=f"{APP_NAME} {__version__}")
    sub = parser.add_subparsers(dest="command")

    p = sub.add_parser("models", help="list available models")
    p.set_defaults(func=cmd_models)

    p = sub.add_parser("download", help="download the selected model")
    p.add_argument("--model", choices=list(MODELS))
    p.add_argument("--wait", action="store_true")
    p.set_defaults(func=cmd_download)

    p = sub.add_parser("solve", help="solve a CAPTCHA image")
    p.add_argument("image")
    p.add_argument("--model", choices=list(MODELS))
    p.add_argument("--text", action="store_true", help="text CAPTCHA hint")
    p.add_argument("--json", action="store_true")
    p.set_defaults(func=cmd_solve)

    p = sub.add_parser("serve", help="run the local API server")
    p.add_argument("--port", type=int)
    p.add_argument("--model", choices=list(MODELS))
    p.add_argument("--no-auto-download", action="store_true")
    p.set_defaults(func=cmd_serve)

    p = sub.add_parser("smoke-test", help="self-check the local API")
    p.set_defaults(func=cmd_smoke_test)

    args = parser.parse_args(argv)
    if not getattr(args, "func", None):
        parser.print_help()
        return 2
    return int(args.func(args))


if __name__ == "__main__":
    raise SystemExit(main())
